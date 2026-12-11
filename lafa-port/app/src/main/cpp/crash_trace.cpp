// Crash backtrace for the camera-teardown SIGSEGV (2026-11-12, round 58 continuation 46).
//
// The camera process dies right after it leaves the foreground: the vendor APS worker
// (APSRefFrameProcessor::workingThread, cmdType APS_UNINIT) faults, libmedia_breakpad catches the
// signal, its dump fails ("succeeded: 0") and the process is gone. That leaves no tombstone, so
// the only way to see where it faults is to take the signal ourselves.
//
// This file installs a SIGSEGV/SIGABRT/SIGBUS handler *after* the camera has started (so it sits in
// front of breakpad's), writes the faulting thread's call stack to a file, and then chains to the
// previous handler unchanged - the process must still die the way it did before.
//
// Everything is marker gated: files/jiege/crash_trace starts the tracer, nothing happens without it.
#include <android/log.h>
#include <csignal>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <pthread.h>
#include <unistd.h>
#include <ucontext.h>

namespace {

constexpr char kMarker[] = "/data/user/0/com.oplus.camera/files/jiege/crash_trace";
constexpr char kOut[] = "/data/user/0/com.oplus.camera/files/jiege/crash_trace.log";
constexpr int kFrames = 48;

struct Previous {
    struct sigaction segv {};
    struct sigaction abrt {};
    struct sigaction bus {};
    bool haveSegv = false;
    bool haveAbrt = false;
    bool haveBus = false;
};

Previous g_previous;
volatile int g_installed = 0;

void put(int fd, const char *text) {
    if (!text || fd < 0) return;
    size_t left = std::strlen(text);
    while (left > 0) {
        ssize_t written = write(fd, text, left);
        if (written <= 0) return;
        text += written;
        left -= size_t(written);
    }
}

// Only raw writes and dladdr here: the thread is already faulting, so no allocation and no libc
// calls that can take a lock we do not own.
void note(int fd, int depth, uintptr_t pc) {
    Dl_info info {};
    char line[384];
    if (dladdr(reinterpret_cast<void *>(pc), &info) && info.dli_fname) {
        const char *base = std::strrchr(info.dli_fname, '/');
        base = base ? base + 1 : info.dli_fname;
        uintptr_t imageBase = uintptr_t(info.dli_fbase);
        unsigned long offset = imageBase != 0 ? (unsigned long)(pc - imageBase) : 0UL;
        if (info.dli_sname && info.dli_saddr) {
            unsigned long delta = (unsigned long)(pc - uintptr_t(info.dli_saddr));
            std::snprintf(line, sizeof line, "#%02d 0x%016lx %s+0x%lx %s+0x%lx\n", depth,
                          (unsigned long)pc, base, offset, info.dli_sname, delta);
        } else {
            std::snprintf(line, sizeof line, "#%02d 0x%016lx %s+0x%lx\n", depth,
                          (unsigned long)pc, base, offset);
        }
    } else {
        std::snprintf(line, sizeof line, "#%02d 0x%016lx <unknown>\n", depth,
                      (unsigned long)pc);
    }
    put(fd, line);
}

// ARM64 frame-pointer walk (x29 chain: [fp] = caller fp, [fp+8] = return address). Vendor libraries
// are built with frame pointers on this ROM, so this reaches the frames above the signal trampoline;
// a broken chain simply ends the walk.
// Stack scan for return addresses: with the frame-pointer chain broken (vendor code without FP), the
// only way up is to look for words that point into a mapped library's text. Heuristic, but the
// candidates come out in stack order, which is close to call order.
void scanStack(int fd, uintptr_t sp, int from) {
    if (sp == 0) return;
    auto *words = reinterpret_cast<const uintptr_t *>(sp);
    int shown = 0;
    int index = from;
    for (int i = 0; i < 1024 && shown < 40; i++) {
        uintptr_t value = 0;
        // Reading is done word by word; the mapping is a stack, so this does not fault in practice.
        value = words[i];
        if (value < 0x1000) continue;
        Dl_info info {};
        if (!dladdr(reinterpret_cast<void *>(value), &info) || !info.dli_fname) continue;
        const char *base = std::strrchr(info.dli_fname, '/');
        base = base ? base + 1 : info.dli_fname;
        uintptr_t imageBase = uintptr_t(info.dli_fbase);
        unsigned long offset = imageBase != 0 ? (unsigned long)(value - imageBase) : 0UL;
        char line[384];
        if (info.dli_sname && info.dli_saddr) {
            std::snprintf(line, sizeof line, "  [sp+0x%03x] 0x%016lx %s+0x%lx %s+0x%lx\n", i * 8,
                          (unsigned long)value, base, offset, info.dli_sname,
                          (unsigned long)(value - uintptr_t(info.dli_saddr)));
        } else {
            std::snprintf(line, sizeof line, "  [sp+0x%03x] 0x%016lx %s+0x%lx\n", i * 8,
                          (unsigned long)value, base, offset);
        }
        put(fd, line);
        shown++;
        index++;
    }
    (void)index;
}

// A wild x29 that still lands near the stack would make the handler fault again, and that signal
// is blocked while we run: the process would hang instead of dying, which is exactly what this
// file promises not to do. Only walk a frame pointer that lies inside this thread's own stack.
bool inCurrentStack(uintptr_t fp) {
    pthread_attr_t attr;
    if (pthread_getattr_np(pthread_self(), &attr) != 0) return false;
    void *base = nullptr;
    size_t size = 0;
    int ok = pthread_attr_getstack(&attr, &base, &size);
    pthread_attr_destroy(&attr);
    if (ok != 0 || base == nullptr || size < 32) return false;
    uintptr_t low = reinterpret_cast<uintptr_t>(base);
    uintptr_t high = low + size;
    return fp >= low && fp + 2 * sizeof(uintptr_t) <= high;
}

void walkFrames(int fd, uintptr_t pc, uintptr_t sp, uintptr_t fp) {
    int depth = 0;
    note(fd, depth++, pc);
    uintptr_t previous = 0;
    for (int i = 0; i < kFrames && fp != 0; i++) {
        if (fp <= sp || fp < 4096 || (fp & 0x7) != 0) break;
        if (fp - sp > 8u * 1024u * 1024u) break;  // not the same stack any more
        if (!inCurrentStack(fp)) break;
        auto *frame = reinterpret_cast<const uintptr_t *>(fp);
        uintptr_t next = frame[0];
        uintptr_t ret = frame[1];
        if (ret == 0 || ret == previous) break;
        note(fd, depth++, ret);
        previous = ret;
        if (next <= fp) break;  // must move up the stack
        fp = next;
    }
}

void chain(int signal, siginfo_t *info, void *context) {
    const struct sigaction *previous = nullptr;
    if (signal == SIGSEGV && g_previous.haveSegv) previous = &g_previous.segv;
    else if (signal == SIGABRT && g_previous.haveAbrt) previous = &g_previous.abrt;
    else if (signal == SIGBUS && g_previous.haveBus) previous = &g_previous.bus;
    if (previous && (previous->sa_flags & SA_SIGINFO) && previous->sa_sigaction) {
        previous->sa_sigaction(signal, info, context);
        return;
    }
    if (previous && !(previous->sa_flags & SA_SIGINFO) && previous->sa_handler != SIG_DFL &&
        previous->sa_handler != SIG_IGN) {
        previous->sa_handler(signal);
        return;
    }
    // Nothing usable behind us: reproduce the default behaviour so the process still dies.
    struct sigaction restore {};
    restore.sa_handler = SIG_DFL;
    sigemptyset(&restore.sa_mask);
    sigaction(signal, &restore, nullptr);
    raise(signal);
}

void handler(int signal, siginfo_t *info, void *context) {
    int fd = open(kOut, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (fd >= 0) {
        auto *uc = static_cast<ucontext_t *>(context);
        uintptr_t pc = 0;
        uintptr_t sp = 0;
        uintptr_t fp = 0;
        if (uc) {
            pc = uintptr_t(uc->uc_mcontext.pc);
            sp = uintptr_t(uc->uc_mcontext.sp);
            fp = uintptr_t(uc->uc_mcontext.regs[29]);
        }
        char head[256];
        std::snprintf(head, sizeof head, "\n=== signal %d tid %d fault %p pc %p ===\n", signal,
                      int(gettid()), info ? info->si_addr : nullptr, reinterpret_cast<void *>(pc));
        put(fd, head);
        char regs[512];
        if (uc) {
            auto &m = uc->uc_mcontext;
            std::snprintf(regs, sizeof regs,
                          "x0 %016lx x1 %016lx x2 %016lx x3 %016lx\n"
                          "x8 %016lx x9 %016lx x19 %016lx x20 %016lx\n"
                          "x21 %016lx x22 %016lx x23 %016lx x24 %016lx\n"
                          "x28 %016lx x29 %016lx x30 %016lx sp %016lx\n",
                          (unsigned long)m.regs[0], (unsigned long)m.regs[1],
                          (unsigned long)m.regs[2], (unsigned long)m.regs[3],
                          (unsigned long)m.regs[8], (unsigned long)m.regs[9],
                          (unsigned long)m.regs[19], (unsigned long)m.regs[20],
                          (unsigned long)m.regs[21], (unsigned long)m.regs[22],
                          (unsigned long)m.regs[23], (unsigned long)m.regs[24],
                          (unsigned long)m.regs[28], (unsigned long)m.regs[29],
                          (unsigned long)m.regs[30], (unsigned long)sp);
            put(fd, regs);
        }
        walkFrames(fd, pc, sp, fp);
        put(fd, "  -- stack scan --\n");
        scanStack(fd, sp, 0);
        close(fd);
    }
    chain(signal, info, context);
}

void install(int signal, struct sigaction *save, bool *have) {
    struct sigaction action {};
    action.sa_sigaction = handler;
    action.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&action.sa_mask);
    if (sigaction(signal, &action, save) == 0) *have = true;
}

void *installLater(void *) {
    // Late enough that libmedia_breakpad has registered its own handlers, early enough to catch the
    // teardown fault (that one arrives ~6 s after the camera is backgrounded).
    sleep(5);
    if (access(kMarker, F_OK) != 0) return nullptr;
    install(SIGSEGV, &g_previous.segv, &g_previous.haveSegv);
    install(SIGABRT, &g_previous.abrt, &g_previous.haveAbrt);
    install(SIGBUS, &g_previous.bus, &g_previous.haveBus);
    __atomic_store_n(&g_installed, 1, __ATOMIC_RELEASE);
    int fd = open(kOut, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (fd >= 0) {
        char line[128];
        std::snprintf(line, sizeof line, "tracer installed (pid %d)\n", int(getpid()));
        put(fd, line);
        close(fd);
    }
    __android_log_print(ANDROID_LOG_INFO, "CrashTrace", "tracer installed");
    return nullptr;
}

}  // namespace

// Called once from native_init in the camera process; a marker starts the tracer, and without one
// this returns immediately.
void installCrashTrace() {
    if (access(kMarker, F_OK) != 0) return;
    pthread_t thread;
    if (pthread_create(&thread, nullptr, installLater, nullptr) == 0) {
        pthread_detach(thread);
    }
}
