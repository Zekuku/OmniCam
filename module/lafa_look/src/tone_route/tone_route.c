// X9/X10 BasicTone router shim — instrumented re-implementation of the Muse 1.0.13 shim.
//
// Behaviour is byte-for-byte equivalent to the shipped 8,960 B shim:
//   * init()  -> calls X9.init() then X10.init(), keeps both handles in a 16-byte
//                container and returns it as the algo handle (0xffff on failure).
//   * process()-> dispatches to X10 when params->palette != 0 and capMode is 6 or 8,
//                otherwise to X9.
//   * release()-> releases BOTH backends and frees the container.
//   * status() -> forwards to the X9 backend.
//
// Added only for diagnosis/experiment (no algorithm change):
//   * one log line per init/process/release with tid, caller (module+offset) and
//     parameters that reach the backends;
//   * a live-container registry that reports UNKNOWN / DUP releases;
//   * optional guard: if $CAM_FILES/jiege/tone_route_guard exists, a release that
//     targets a container we already released becomes a no-op instead of a double free.
//
// Build: see build.sh (aarch64-linux-android30-clang -shared -fPIC).
#define LOG_TAG "X10ToneRoute"

#include <android/log.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/syscall.h>

#define API_X9_PATH "/odm/lib64/libBasicTonePhotoX9.so"
#define API_X10_PATH "/odm/lib64/libBasicTonePhotoX10.so"
#define GUARD_PATH "/data/user/0/com.oplus.camera/files/jiege/tone_route_guard"
#define VERSION_STR "X9/X10 photo-portrait palette router 1.0.14-diag"

#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// ---------------------------------------------------------------- algo api table
typedef int (*fn_init_t)(void **handle, void *params);
typedef int (*fn_process_t)(void *h, void *a, void *b, void *params, void *c);
typedef int (*fn_release_t)(void *h, void *arg);

typedef struct {
    void *fn[8];  // 0 version 1 log_level 2 status 3 init 4/5 parameters 6 process 7 release
} algo_api_t;

static algo_api_t g_api[2];  // [0] X9, [1] X10
static int g_ready;

static pthread_once_t g_once = PTHREAD_ONCE_INIT;
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

// ---------------------------------------------------------------- container + registry
// The first 16 bytes must stay { h9, h10 } and in that order: process() indexes this
// block by backend number, exactly like the shipped shim.
typedef struct {
    void *h9;
    void *h10;
    unsigned seq;
    int live;
} slot_t;

#define NSLOT 64
static slot_t g_slots[NSLOT];
static unsigned g_seq;
static unsigned g_inits, g_releases, g_procs;

static const char *caller_tag(void *ra, char *buf, size_t n) {
    Dl_info di;
    if (ra && dladdr(ra, &di) && di.dli_fname) {
        const char *base = strrchr(di.dli_fname, '/');
        base = base ? base + 1 : di.dli_fname;
        snprintf(buf, n, "%s+0x%lx", base, (unsigned long)((char *)ra - (char *)di.dli_fbase));
    } else {
        snprintf(buf, n, "%p", ra);
    }
    return buf;
}

static int tid(void) { return (int)syscall(__NR_gettid); }

static unsigned long ts_ms(void) {
    static struct timespec t0;
    static int started;
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    if (!started) { t0 = now; started = 1; }
    return (unsigned long)((now.tv_sec - t0.tv_sec) * 1000L + (now.tv_nsec - t0.tv_nsec) / 1000000L);
}

// Deliberately no __builtin_return_address(1): the caller libraries may be built
// without frame pointers and a bogus x29 chain would segfault the camera process.

static int guard_on(void) { return access(GUARD_PATH, F_OK) == 0; }

// Pick a registry slot: prefer a never-used one, then the oldest released one. The
// released entries are what makes a duplicate/unknown release visible in the log.
static slot_t *slot_take_locked(void) {
    for (int i = 0; i < NSLOT; i++) {
        if (g_slots[i].seq == 0) return &g_slots[i];
    }
    slot_t *oldest = &g_slots[0];
    for (int i = 1; i < NSLOT; i++) {
        if (g_slots[i].live) continue;
        if (!oldest->live || g_slots[i].seq < oldest->seq) oldest = &g_slots[i];
    }
    return oldest->live ? NULL : oldest;
}

// ---------------------------------------------------------------- backend loading
static void load(void) {
    const char *paths[2] = {API_X9_PATH, API_X10_PATH};
    for (int i = 0; i < 2; i++) {
        void *h = dlopen(paths[i], RTLD_NOW);
        if (!h) {
            ALOGE("dlopen %s: %s", paths[i], dlerror());
            return;
        }
        void *(*getapi)(void *) = (void *(*)(void *))dlsym(h, "getAlgoAPI");
        int rc = getapi ? 0 : -1;
        if (getapi) {
            getapi(&g_api[i]);
        }
        if (rc != 0 || !g_api[i].fn[3] || !g_api[i].fn[6] || !g_api[i].fn[7]) {
            ALOGE("invalid API: %s", paths[i]);
            return;
        }
    }
    g_ready = 1;
    ALOGI("backends ready (x9=%p x10=%p)", g_api[0].fn[3], g_api[1].fn[3]);
}

// ---------------------------------------------------------------- api entry points
static const char *shim_version(void) { return VERSION_STR; }

static int shim_log_level(int level) { return level; }

static const char *shim_status(int v) {
    pthread_once(&g_once, load);
    if (g_ready && g_api[0].fn[2]) {
        return ((const char *(*)(int))g_api[0].fn[2])(v);
    }
    return "BasicTone backend load failed";
}

static int shim_parameters(void) { return 0; }

static int shim_init(void **out, void *params) {
    char cb[192];
    void *ra = __builtin_return_address(0);
    if (!out) return 0xffff;
    *out = NULL;
    if (!params) return 0xffff;
    pthread_once(&g_once, load);
    if (!g_ready) {
        ALOGE("init refused: backend load failed");
        return 0xffff;
    }

    slot_t *s = (slot_t *)calloc(1, sizeof(slot_t));
    if (!s) return 0xffff;

    int r9 = ((fn_init_t)g_api[0].fn[3])(&s->h9, params);
    if (r9) {
        if (s->h9 && g_api[0].fn[7]) ((fn_release_t)g_api[0].fn[7])(s->h9, NULL);
        free(s);
        ALOGE("init #%u failed x9 rc=%d caller=%s", g_inits + 1, r9, caller_tag(ra, cb, sizeof cb));
        return r9;
    }
    if (!s->h9) {
        free(s);
        ALOGE("init x9 returned no handle");
        return 0xffff;
    }

    int r10 = ((fn_init_t)g_api[1].fn[3])(&s->h10, params);
    if (r10) {
        if (g_api[0].fn[7]) ((fn_release_t)g_api[0].fn[7])(s->h9, NULL);
        if (s->h10 && g_api[1].fn[7]) ((fn_release_t)g_api[1].fn[7])(s->h10, NULL);
        free(s);
        ALOGE("init #%u failed x10 rc=%d caller=%s", g_inits + 1, r10, caller_tag(ra, cb, sizeof cb));
        return r10;
    }
    if (!s->h10) {
        if (g_api[0].fn[7]) ((fn_release_t)g_api[0].fn[7])(s->h9, NULL);
        free(s);
        ALOGE("init x10 returned no handle");
        return 0xffff;
    }

    pthread_mutex_lock(&g_lock);
    unsigned seq = ++g_seq;
    slot_t *slot = slot_take_locked();
    if (slot) {
        slot->h9 = s->h9;
        slot->h10 = s->h10;
        slot->seq = seq;
        slot->live = 1;
    }
    unsigned n = ++g_inits;
    pthread_mutex_unlock(&g_lock);

    *out = s;
    int mode = params ? *(int *)((char *)params + 0x10) : -1;
    int pal = params ? ((unsigned char *)params)[0x68] : -1;
    int w20 = params ? *(int *)((char *)params + 0x14) : -1;
    ALOGI("init #%u seq=%u t=%lums tid=%d caller=%s p=%p mode=%d w20=%d pal=%d h9=%p h10=%p",
          n, seq, ts_ms(), tid(), caller_tag(ra, cb, sizeof cb), params, mode, w20, pal, s->h9, s->h10);
    return 0;
}

static int shim_process(void *h, void *a, void *b, void *params, void *c) {
    if (!h || !params) return 0xffff;
    int mode = *(int *)((char *)params + 0x10);
    unsigned pal = ((unsigned char *)params)[0x68];
    int use10 = (pal != 0) && (mode == 6 || mode == 8);
    ALOGI("mode=%d palette=%u backend=X%d t=%lums tid=%d h=%p", mode, pal, use10 ? 10 : 9, ts_ms(), tid(), h);
    slot_t *s = (slot_t *)h;
    void *bh = use10 ? s->h10 : s->h9;
    if (!bh) return 0xffff;
    pthread_mutex_lock(&g_lock);
    g_procs++;
    pthread_mutex_unlock(&g_lock);
    return ((fn_process_t)g_api[use10 ? 1 : 0].fn[6])(bh, a, b, params, c);
}

static int shim_release(void *h, void *arg) {
    char cb[192];
    void *ra = __builtin_return_address(0);
    if (!h) return 0;
    slot_t *s = (slot_t *)h;

    int state = -1;  // -1 unknown, 0 already released, 1 live
    pthread_mutex_lock(&g_lock);
    for (int i = 0; i < NSLOT; i++) {
        if (g_slots[i].h9 == s->h9 && g_slots[i].h10 == s->h10 && g_slots[i].seq != 0) {
            state = g_slots[i].live ? 1 : 0;
            if (state) g_slots[i].live = 0;
            break;
        }
    }
    unsigned n = ++g_releases;
    pthread_mutex_unlock(&g_lock);

    if (state == 0 && guard_on()) {
        ALOGE("release #%u DUP-GUARDED tid=%d caller=%s h=%p (already released; skipping backend destroy)",
              n, tid(), caller_tag(ra, cb, sizeof cb), h);
        return 0;
    }
    ALOGI("release #%u t=%lums state=%s tid=%d caller=%s h=%p h9=%p h10=%p arg=%p",
          n, ts_ms(), state == 1 ? "live" : (state == 0 ? "DUP" : "UNKNOWN"), tid(),
          caller_tag(ra, cb, sizeof cb), h, s->h9, s->h10, arg);

    int r9 = 0, r10 = 0;
    if (g_api[0].fn[7]) r9 = ((fn_release_t)g_api[0].fn[7])(s->h9, arg);
    if (g_api[1].fn[7]) r10 = ((fn_release_t)g_api[1].fn[7])(s->h10, arg);
    free(s);
    return r9 == 0 ? r10 : r9;
}

// Prove which copy of the router is actually mapped in the camera process.
__attribute__((constructor)) static void shim_ctor(void) {
    ALOGI("router loaded: %s pid=%d init=%p release=%p", VERSION_STR, (int)getpid(),
          (void *)shim_init, (void *)shim_release);
}

__attribute__((visibility("default"))) int getAlgoAPI(void *out) {
    ALOGI("getAlgoAPI out=%p t=%lums tid=%d", out, ts_ms(), tid());
    if (!out) return 0;
    void **t = (void **)out;
    t[0] = (void *)shim_version;
    t[1] = (void *)shim_log_level;
    t[2] = (void *)shim_status;
    t[3] = (void *)shim_init;
    t[4] = (void *)shim_parameters;
    t[5] = (void *)shim_parameters;
    t[6] = (void *)shim_process;
    t[7] = (void *)shim_release;
    return 0;
}
