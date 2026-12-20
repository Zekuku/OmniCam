// POP adjust panel, self-drawn (round 66).
//
// The four POP sliders (光感 / 色温 / 色调 / 自然饱和度) never produced the right pixels: rounds
// 60-65 measured the whole vendor chain - the app-side combined LUT only carries luminance, the
// engine's BasicTone keeps iCoWa/iCyMa at zero, and Muse's native NOPs are not safe on this build
// (the camera crashed). So the look is drawn here instead.
//
// It runs on the same Meishe render output the POP light leak uses (MsRenderHDRTexture, the RGBA8
// frame the viewfinder shows *and* the live-photo encoder samples), so preview and live clip get the
// same numbers from one implementation. The still is a different buffer (P010 through
// MsRenderHdrHostBuffer) and is not covered here yet.
//
// The texture is HLG-encoded 8-bit, so the maths is done in the encoded domain - it is a look, not a
// colorimetric conversion:
//   light  : gain plus a contrast pivot around 0.5
//   temp   : red up / blue down (positive = warmer)
//   tone   : magenta (red+blue up, green down) for positive, the reverse for negative
//   vibrance: pull toward luma, stronger on already muted pixels
//
// The texture cannot be sampled while it is the render target, so the transform renders into a
// scratch texture and is then blitted back. Every GL object is kept per EGL context and the caller's
// state is restored, the same way pop_glow.cpp does it.
//
// Gate: PopAdjustNative.java pushes the four values and an "active" flag (POP mode only). Values of
// zero in every slot skip the pass entirely.

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <map>
#include <sys/mman.h>
#include <thread>
#include <unistd.h>
#include <vector>

#include "native_hooks.h"
#include "pop_adjust_still.h"  // F4: row-pair P010 loop, host-testable

namespace {

constexpr const char *TAG = "MusePopAdjust";

/**
 * Logcat plus the file probe: the main log buffer (256 KiB) drops the camera's startup lines within
 * seconds, which hid the pass diagnostics for rounds 66-68. The file is the one hookProbe writes.
 */
void adjustLog(const char *fmt, ...) {
    char line[320];
    va_list args;
    va_start(args, fmt);
    vsnprintf(line, sizeof line, fmt, args);
    va_end(args);
    __android_log_print(ANDROID_LOG_INFO, TAG, "%s", line);
    hookProbe(line);
}

std::atomic<bool> gActive{false};
std::atomic<float> gSat{0.0f};
std::atomic<float> gLight{0.0f};
std::atomic<float> gTone{0.0f};
std::atomic<float> gTemp{0.0f};
std::atomic<bool> gPreviewOn{true};   // A/B switch from Java (marker pop_adjust_gl_off)
std::atomic<long long> gLastPreviewAt{0};  // ms of the last preview pass (any path)
std::atomic<long long> gLastMeisheAt{0};  // ms of the last pass drawn from the Meishe hook

const char *kVertex = R"(#version 300 es
out vec2 vUv;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vUv = vec2(p.x, 1.0 - p.y);
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
)";

const char *kAdjustFragment = R"(#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uSrc;
uniform float uSat;
uniform float uLight;
uniform float uTone;
uniform float uTemp;
out vec4 fragColor;

// Round 72: highlights used to be clipped per channel at 1.0. Each channel reaches 1.0 at a
// different input, so the clip contour shifted hue and showed up as coloured bands on smooth
// gradients (the M4.2 彩虹纹 report). The luma now rolls off through a C1 shoulder and all three
// channels are scaled by the same factor, so the hue is preserved and no channel clips alone.
float shoulder(float y) {
    const float knee = 0.75;
    if (y <= knee) return y;
    return knee + (1.0 - knee) * (1.0 - exp(-(y - knee) / (1.0 - knee)));
}

void main() {
    vec3 c = texture(uSrc, vUv).rgb;

    // 光感: overall level plus a gentle contrast around the mid point.
    c *= 1.0 + 0.45 * uLight;
    c = (c - 0.5) * (1.0 + 0.22 * uLight) + 0.5;

    // 色温: positive is warmer.
    c.r *= 1.0 + 0.20 * uTemp;
    c.b *= 1.0 - 0.20 * uTemp;

    // 色调: positive leans magenta, negative leans green.
    c.r *= 1.0 + 0.12 * uTone;
    c.b *= 1.0 + 0.12 * uTone;
    c.g *= 1.0 - 0.10 * uTone;

    // 自然饱和度: mix toward luma, stronger where the colour is already weak.
    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    float spread = max(max(c.r, c.g), c.b) - min(min(c.r, c.g), c.b);
    float vibrance = uSat * (1.0 - clamp(spread * 1.6, 0.0, 1.0));
    c = mix(vec3(luma), c, 1.0 + 1.2 * vibrance);

    // Luminance-preserving shoulder; a negative luma keeps the plain ratio (shoulder(y) == y).
    float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
    if (y > 1e-5) c *= shoulder(y) / y;
    fragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
)";

const char *kCopyFragment = R"(#version 300 es
precision highp float;
in vec2 vUv;
uniform sampler2D uSrc;
uniform float uDither;
out vec4 fragColor;

// 4x4 Bayer, -0.5..+0.5 LSB. The scratch is 16F, but the caller's texture is 8-bit, so the last
// quantisation is where a smooth HLG gradient still bands; the dither spends that error instead.
const float kDither[16] = float[16](
     0.0,  8.0,  2.0, 10.0,
    12.0,  4.0, 14.0,  6.0,
     3.0, 11.0,  1.0,  9.0,
    15.0,  7.0, 13.0,  5.0);

void main() {
    vec3 c = texture(uSrc, vUv).rgb;
    ivec2 p = ivec2(mod(gl_FragCoord.xy, 4.0));
    float d = (kDither[p.y * 4 + p.x] + 0.5) / 16.0 - 0.5;
    fragColor = vec4(c + d * uDither, 1.0);
}
)";

// GL state the Meishe pipeline may rely on after we run.
struct SavedGl {
    GLint fbo, program, vao, active, tex0, viewport[4];
    GLboolean blend, depth, scissor, stencil, cull;
    void save() {
        glGetIntegerv(GL_FRAMEBUFFER_BINDING, &fbo);
        glGetIntegerv(GL_CURRENT_PROGRAM, &program);
        glGetIntegerv(GL_VERTEX_ARRAY_BINDING, &vao);
        glGetIntegerv(GL_ACTIVE_TEXTURE, &active);
        glActiveTexture(GL_TEXTURE0);
        glGetIntegerv(GL_TEXTURE_BINDING_2D, &tex0);
        glGetIntegerv(GL_VIEWPORT, viewport);
        blend = glIsEnabled(GL_BLEND);
        depth = glIsEnabled(GL_DEPTH_TEST);
        scissor = glIsEnabled(GL_SCISSOR_TEST);
        stencil = glIsEnabled(GL_STENCIL_TEST);
        cull = glIsEnabled(GL_CULL_FACE);
    }
    void restore() const {
        auto set = [](GLenum cap, GLboolean on) { on ? glEnable(cap) : glDisable(cap); };
        set(GL_BLEND, blend);
        set(GL_DEPTH_TEST, depth);
        set(GL_SCISSOR_TEST, scissor);
        set(GL_STENCIL_TEST, stencil);
        set(GL_CULL_FACE, cull);
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        glBindSampler(0, 0);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, GLuint(tex0));
        glActiveTexture(GLenum(active));
        glBindVertexArray(GLuint(vao));
        glUseProgram(GLuint(program));
        glBindFramebuffer(GL_FRAMEBUFFER, GLuint(fbo));
    }
};

GLuint compile(GLenum type, const char *source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512];
        glGetShaderInfoLog(shader, sizeof log, nullptr, log);
        adjustLog("shader: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

GLuint link(const char *fragment) {
    GLuint vs = compile(GL_VERTEX_SHADER, kVertex);
    GLuint fs = compile(GL_FRAGMENT_SHADER, fragment);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return 0;
    }
    GLuint program = glCreateProgram();
    glAttachShader(program, vs);
    glAttachShader(program, fs);
    glLinkProgram(program);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(program, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[512];
        glGetProgramInfoLog(program, sizeof log, nullptr, log);
        adjustLog("program: %s", log);
        glDeleteProgram(program);
        return 0;
    }
    return program;
}

struct GlState {
    GLuint adjust = 0, copy = 0, vao = 0;
    GLuint scratch = 0, scratchFbo = 0;
    int width = 0, height = 0;
    int format = 0;  // internal format the scratch was allocated with (0 = not allocated yet)
};

std::map<EGLContext, GlState> gStates;

/** Fullscreen triangle into `fbo`, sampling `source` with the given program. */
void drawInto(GLuint fbo, int width, int height, GLuint program, GLuint source, float dither) {
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glViewport(0, 0, width, height);
    glUseProgram(program);
    glUniform1i(glGetUniformLocation(program, "uSrc"), 0);
    glUniform1f(glGetUniformLocation(program, "uDither"), dither);
    glBindSampler(0, 0);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, source);
    glDrawArrays(GL_TRIANGLES, 0, 3);
}

bool targetFbo(GLuint texture, int width, int height, GLuint &fbo) {
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
    GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    if (status != GL_FRAMEBUFFER_COMPLETE) {
        static std::atomic<int> failed{0};
        if (failed.fetch_add(1) < 5)
            adjustLog("fbo incomplete 0x%x tex=%u %dx%d", status, texture, width, height);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glDeleteFramebuffers(1, &fbo);
        fbo = 0;
        return false;
    }
    return true;
}

// ---- still: the same look on the host P010 buffer ---------------------------------------------
//
// The still never goes through MsRenderHDRTexture on this ROM (measured 11-09: every preview call is
// 1920x1440), it is the P010 host buffer MsRenderHdrHostBuffer renders into, which pop_glow.cpp
// already writes its light leak into. The four sliders are applied here in the same HLG encoded
// domain as the preview shader, so the still matches the viewfinder.
//
// The descriptor is duplicated from pop_glow.cpp on purpose: that file's P010 path is verified and
// must not change.

struct P010Still {
    uint8_t *y = nullptr, *uv = nullptr;
    int strideY = 0, strideUV = 0, w = 0, h = 0;
    int matrix = 2, range = 1;
    float kr = 0.2627f, kb = 0.0593f;
    float yScale = 876.0f, cScale = 896.0f;
    float yOff = 0.0f;   // 64 for limited range, set by adjustP010Still
    bool msb = false;

    uint16_t get(const uint16_t *p) const { return msb ? uint16_t(*p >> 6) : uint16_t(*p & 0x3ff); }
    void put(uint16_t *p, uint16_t code) const { *p = msb ? uint16_t(code << 6) : code; }
    uint16_t *row(int r) const { return reinterpret_cast<uint16_t *>(y + size_t(r) * strideY); }
    uint16_t *u(int x, int r) const { return reinterpret_cast<uint16_t *>(uv + size_t(r) * strideUV + size_t(x) * 4); }
    uint16_t *v(int x, int r) const { return reinterpret_cast<uint16_t *>(uv + size_t(r) * strideUV + size_t(x) * 4 + 2); }
};

bool readP010Still(const void *info, P010Still &img) {
    if (!info) return false;
    const auto *p = static_cast<const uint8_t *>(info);
    img.y = *reinterpret_cast<uint8_t *const *>(p + 0x00);
    img.uv = *reinterpret_cast<uint8_t *const *>(p + 0x08);
    img.strideY = *reinterpret_cast<const int *>(p + 0x20);
    img.strideUV = *reinterpret_cast<const int *>(p + 0x24);
    img.w = *reinterpret_cast<const int *>(p + 0x30) & ~1;
    img.h = *reinterpret_cast<const int *>(p + 0x34) & ~1;
    img.matrix = *reinterpret_cast<const int *>(p + 0x44);
    img.range = *reinterpret_cast<const int *>(p + 0x48);
    if (!img.y || !img.uv || img.w < 2 || img.h < 2 || img.strideY < img.w * 2 || img.strideUV < img.w * 2)
        return false;
    if (img.matrix == 1) { img.kr = 0.2126f; img.kb = 0.0722f; }
    bool full = img.range == 1;
    img.yScale = full ? 1023.0f : 876.0f;
    img.cScale = full ? 1023.0f : 896.0f;
    img.yOff = full ? 0.0f : 64.0f;   // F4: the transform lives in the header, so set it here
    for (int r = 0; r < img.h && !img.msb; r += 97) {
        const uint16_t *row = img.row(r);
        for (int x = 0; x < img.w; x += 13)
            if (row[x] > 1023u) { img.msb = true; break; }
    }
    return true;
}

void adjustP010Still(P010Still &img) {
    const pop_still::Values v{gSat.load(), gLight.load(), gTone.load(), gTemp.load()};
    if (v.sat == 0.0f && v.light == 0.0f && v.tone == 0.0f && v.temp == 0.0f) return;
    // F4: one row pair per block; both luma rows are written and the U/V pair only once, so no row
    // is skipped and no pixel is transformed twice (see pop_adjust_still.h).
    int threads = std::clamp(int(std::thread::hardware_concurrency()), 1, 8);
    std::vector<std::thread> pool;
    pool.reserve(size_t(threads));
    for (int t = 0; t < threads; t++)
        pool.emplace_back([&, t] { pop_still::adjustAll(img, v, t, threads); });
    for (auto &t : pool) t.join();
}

}  // namespace

/**
 * Called from Java right before the camera's own preview composite (gl.o.p0) draws the final
 * texture to the screen. The POP 基础 look never reaches the Meishe chain, so this is the only
 * place its viewfinder frame can be adjusted (measured 11-10: p0 samples a 1920x1440 GL_RGB10_A2
 * texture, then eglSwapBuffers). The Meishe path already drew this frame when a filter is active,
 * so a recent gLastPreviewAt means "skip" to avoid a double application.
 */
void popAdjustBaseTexture(unsigned int texture, int width, int height, int internalFormat) {
    if (!gActive.load()) return;  // silent outside POP: the p0 hook fires for every UI draw
    static std::atomic<int> seen{0};
    int n = seen.fetch_add(1);
    long long now = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    const char *skip = nullptr;
    if (!gPreviewOn.load()) skip = "marker";
    else if (gSat.load() == 0.0f && gLight.load() == 0.0f && gTone.load() == 0.0f && gTemp.load() == 0.0f)
        skip = "values zero";
    else if (width < 1000 || height < 700) skip = "not the preview";   // UI / thumbnail textures
    else if (now - gLastMeisheAt.load() < 150) skip = "meishe already drew";
    if (skip) {
        if (n < 20) adjustLog("base #%d tex=%u %dx%d ifmt=%d skip: %s", n, texture, width, height, internalFormat, skip);
        return;
    }
    if (n < 20)
        adjustLog("base #%d tex=%u %dx%d ifmt=%d apply sat=%.2f light=%.2f tone=%.2f temp=%.2f", n, texture,
                  width, height, internalFormat, double(gSat.load()), double(gLight.load()), double(gTone.load()),
                  double(gTemp.load()));
    // Diagnostic: paint the texture solid magenta to answer "is this texture on screen at all".
    if (access("/data/user/0/com.oplus.camera/files/jiege/pop_base_magenta", F_OK) == 0) {
        GLuint fbo = 0;
        if (targetFbo(texture, width, height, fbo)) {
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            glClearColor(1.0f, 0.0f, 1.0f, 1.0f);
            glClear(GL_COLOR_BUFFER_BIT);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(1, &fbo);
        }
        return;
    }
    popAdjustTexture(texture, width, height, internalFormat, true);
}

/** Called from soft_light.cpp on the still's host P010 buffer, after the light leak. */
void popAdjustHostBuffer(const void *info) {
    static std::atomic<int> seen{0};
    int n = seen.fetch_add(1);
    if (!gActive.load() || !gPreviewOn.load()) {
        if (n < 3) adjustLog("still skipped #%d active=%d preview=%d", n, int(gActive.load()), int(gPreviewOn.load()));
        return;
    }
    if (gSat.load() == 0.0f && gLight.load() == 0.0f && gTone.load() == 0.0f && gTemp.load() == 0.0f) {
        if (n < 3) adjustLog("still skipped #%d: all four values zero", n);
        return;
    }
    // The POP 基础 look never reaches MsRenderHDRTexture (measured 11-09: no hdr hook calls for
    // minutes), so the viewfinder has no adjustment there. Keep the still consistent with it: only
    // touch the P010 frame when the preview pass ran for this shot.
    long long nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    if (nowMs - gLastPreviewAt.load() > 2000) {
        if (n < 3) adjustLog("still skipped #%d: preview not adjusted (POP 基础?)", n);
        return;
    }
    P010Still img;
    if (!readP010Still(info, img)) {
        if (n < 3) adjustLog("still #%d: no P010 descriptor", n);
        return;
    }
    auto start = std::chrono::steady_clock::now();
    adjustP010Still(img);
    if (n < 5 || n % 50 == 0)
        adjustLog("still #%d %dx%d sat=%.2f light=%.2f tone=%.2f temp=%.2f took %lld ms", n, img.w, img.h,
                  double(gSat.load()), double(gLight.load()), double(gTone.load()), double(gTemp.load()),
                  (long long)std::chrono::duration_cast<std::chrono::milliseconds>(
                      std::chrono::steady_clock::now() - start).count());
}

/** Called from soft_light.cpp on every filtered preview frame, after the light leak. */
void popAdjustTexture(unsigned int texture, int width, int height, int internalFormat, bool base) {
    static std::atomic<int> entered{0};
    int e = entered.fetch_add(1);
    bool active = gActive.load(), preview = gPreviewOn.load();
    float sat = gSat.load(), light = gLight.load(), tone = gTone.load(), temp = gTemp.load();
    if (e < 5 || e % 300 == 0)
        adjustLog("called #%d tex=%u %dx%d active=%d preview=%d sat=%.2f light=%.2f tone=%.2f temp=%.2f", e,
                  texture, width, height, int(active), int(preview), double(sat), double(light), double(tone),
                  double(temp));
    // Round 69: log every change of the gate and of the four values. A slider drag and the panel's
    // reset must show up as a value change followed by a gate change; without that a "reset leaves
    // the picture warm" report cannot be told apart from "the frame was never redrawn".
    const char *gateName = "run";
    bool run = true;
    if (!active) { run = false; gateName = "POP mode off"; }
    else if (!preview) { run = false; gateName = "drawing off (marker)"; }
    else if (width <= 0 || height <= 0) { run = false; gateName = "empty texture"; }
    else if (sat == 0.0f && light == 0.0f && tone == 0.0f && temp == 0.0f) { run = false; gateName = "all four values zero"; }
    static std::atomic<const char *> lastGate{nullptr};
    if (lastGate.exchange(gateName) != gateName)
        adjustLog("gate: %s (tex=%u %dx%d)", gateName, texture, width, height);
    static std::atomic<long long> lastValueLog{0};
    static float lastSat = NAN, lastLight = NAN, lastTone = NAN, lastTemp = NAN;
    if (sat != lastSat || light != lastLight || tone != lastTone || temp != lastTemp) {
        long long now = std::chrono::duration_cast<std::chrono::milliseconds>(
                            std::chrono::steady_clock::now().time_since_epoch()).count();
        if (now - lastValueLog.load() > 150) {
            lastValueLog.store(now);
            lastSat = sat; lastLight = light; lastTone = tone; lastTemp = temp;
            adjustLog("values sat=%.2f light=%.2f tone=%.2f temp=%.2f", double(sat), double(light), double(tone),
                      double(temp));
        }
    }
    if (!run) return;
    long long nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    gLastPreviewAt.store(nowMs);
    if (!base) gLastMeisheAt.store(nowMs);
    EGLContext ctx = eglGetCurrentContext();
    if (ctx == EGL_NO_CONTEXT) {
        static std::atomic<bool> logged{false};
        if (!logged.exchange(true)) adjustLog("gate: no EGL context on this thread");
        return;
    }

    SavedGl saved;
    saved.save();

    GlState &s = gStates[ctx];
    if (!s.adjust) {
        s.adjust = link(kAdjustFragment);
        s.copy = link(kCopyFragment);
        if (s.adjust && s.copy) glGenVertexArrays(1, &s.vao);
    }
    if (!s.adjust || !s.copy || !s.vao) {
        saved.restore();
        return;
    }
    // Round 72: the four sliders gain before they clamp, and an 8-bit intermediate turned a smooth
    // HLG gradient into visible steps on top of the clip bands. The scratch is therefore 16-bit
    // float whenever the caller did not name a format; a driver that cannot render to RGBA16F falls
    // back to RGBA8 (the copy pass is dithered either way, so only the caller's 8-bit write
    // quantises). glTexStorage2D keeps the immutable-storage path the RGB10_A2 caller needs.
    GLint want = internalFormat ? GLint(internalFormat) : GL_RGBA16F;
    if (s.scratch == 0 || s.width != width || s.height != height || s.format != want) {
        for (;;) {
            if (s.scratch) glDeleteTextures(1, &s.scratch);
            s.scratch = 0;
            if (s.scratchFbo) {
                glDeleteFramebuffers(1, &s.scratchFbo);
                s.scratchFbo = 0;
            }
            glGenTextures(1, &s.scratch);
            glBindTexture(GL_TEXTURE_2D, s.scratch);
            glTexStorage2D(GL_TEXTURE_2D, 1, want, width, height);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            s.width = width;
            s.height = height;
            s.format = want;
            if (targetFbo(s.scratch, width, height, s.scratchFbo)) break;
            if (want == GL_RGBA8) {
                saved.restore();
                return;
            }
            want = GL_RGBA8;   // half-float is not colour-renderable here: use the 8-bit fallback
        }
        static std::atomic<int> scratchLog{0};
        if (scratchLog.fetch_add(1) < 8) adjustLog("scratch %dx%d ifmt=0x%x", width, height, s.format);
    }

    glDisable(GL_BLEND);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_CULL_FACE);
    glBindVertexArray(s.vao);

    // Pass 1: transform the frame into the scratch texture.
    glBindFramebuffer(GL_FRAMEBUFFER, s.scratchFbo);
    glViewport(0, 0, width, height);
    glUseProgram(s.adjust);
    glUniform1i(glGetUniformLocation(s.adjust, "uSrc"), 0);
    glUniform1f(glGetUniformLocation(s.adjust, "uSat"), gSat.load());
    glUniform1f(glGetUniformLocation(s.adjust, "uLight"), gLight.load());
    glUniform1f(glGetUniformLocation(s.adjust, "uTone"), gTone.load());
    glUniform1f(glGetUniformLocation(s.adjust, "uTemp"), gTemp.load());
    glBindSampler(0, 0);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, texture);
    glDrawArrays(GL_TRIANGLES, 0, 3);

    // Pass 2: copy the result back into the caller's texture.
    GLuint back = 0;
    if (targetFbo(texture, width, height, back)) {
        glBindVertexArray(s.vao);
        const bool tenBit = s.format == GL_RGB10_A2 || s.format == GL_RGBA16F ||
                           s.format == GL_RGB10_A2UI;
        drawInto(back, width, height, s.copy, s.scratch, 0.5f / (tenBit ? 1023.0f : 255.0f));
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glDeleteFramebuffers(1, &back);
    }

    static std::atomic<int> frames{0};
    int n = frames.fetch_add(1);
    // Diagnostic (round 70): is the written texture really the one the screen draw samples?
    // Only while a slider is actually far from neutral, otherwise the pass is an identity copy.
    static std::atomic<int> checked{0};
    if (base && std::fabs(gTemp.load()) > 0.5f && checked.fetch_add(1) < 3) {
        GLuint check = 0;
        if (targetFbo(texture, width, height, check)) {
            glBindFramebuffer(GL_FRAMEBUFFER, check);
            unsigned char px[4] = {0, 0, 0, 0};
            glReadPixels(width / 2, height / 2, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px);
            adjustLog("base readback %dx%d center=%d,%d,%d,%d", width, height, px[0], px[1], px[2], px[3]);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(1, &check);
        }
    }
    if (n < 3 || n % 300 == 0)
        adjustLog("adjust #%d %dx%d sat=%.2f light=%.2f tone=%.2f temp=%.2f", n, width, height, double(sat),
                  double(light), double(tone), double(temp));

    saved.restore();
}

// ---- JNI: PopAdjustNative.java ----------------------------------------------------------------

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_pop_PopAdjustNative_nativeSetValues(JNIEnv *, jclass, jint sat, jint light, jint tone,
                                                          jint temp, jboolean active) {
    gSat.store(std::clamp(float(sat) / 100.0f, -1.0f, 1.0f));
    gLight.store(std::clamp(float(light) / 100.0f, -1.0f, 1.0f));
    gTone.store(std::clamp(float(tone) / 100.0f, -1.0f, 1.0f));
    gTemp.store(std::clamp(float(temp) / 100.0f, -1.0f, 1.0f));
    gActive.store(active);
}

/**
 * Called from Java on the Meishe GL thread right after FilterIpuAdapter.drawFrame wrote the frame
 * into its output texture (that hook is known to run: PopGlow logs from the same method).
 */
extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_pop_PopAdjustNative_nativeApplyTexture(JNIEnv *, jclass, jint texture, jint width,
                                                             jint height) {
    popAdjustTexture(unsigned(texture), width, height);
}

/** POP 基础: the camera's own composite (gl.o.p0) samples the final preview texture. */
extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_pop_PopAdjustNative_nativeApplyBaseTexture(JNIEnv *, jclass, jint texture, jint width,
                                                                 jint height, jint internalFormat) {
    popAdjustBaseTexture(unsigned(texture), width, height, internalFormat);
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_pop_PopAdjustNative_nativeSetPreviewOn(JNIEnv *, jclass, jboolean on) {
    gPreviewOn.store(on);
}

// ---- POP SDR capture: let addCommonPipelines add BasicTone nodes --------------------------
//
// The stock decision only puts aps_algo_basic_tone in the capture list for POP when Ultra HDR is
// on. PopSdrStyle turns Ultra HDR off, so the SDR still drops BasicTone (together with the HDR
// convert/transform nodes) and the four KEY_MASTER_MODE_* values have no consumer. PopPaletteCapture
// adds aps_algo_basic_tone to the capture meta when the panel is non-neutral; libAlgoInterface's
// ApsCapDecisionRearNormal24624/FrontNormal24624::addCommonPipelines still gates the BasicTone nodes
// on paramsHolder->ultra_hdr_enable. NOP that one conditional branch per camera, the same gate
// Muse's patched libAlgoInterface opens (0x24B0DA0 / 0x24BE164 there), so the node is created from
// the capture meta list. Offsets are for 7.006.424 (libAlgoInterface.so sha256 4c05e556...); the
// instruction word is verified first and a mismatch logs SKIP instead of writing.

namespace {

bool patchPopSdrWord(uintptr_t site, uint32_t expected, uint32_t replacement, const char *label) {
    auto *word = reinterpret_cast<uint32_t *>(site);
    char line[192];
    if (*word != expected) {
        std::snprintf(line, sizeof line, "%s SKIP at %p: got 0x%08x != 0x%08x",
                      label, word, *word, expected);
        adjustLog("%s", line);
        return false;
    }
    long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) pageSize = 4096;
    uintptr_t page = site & ~static_cast<uintptr_t>(pageSize - 1);
    if (mprotect(reinterpret_cast<void *>(page), static_cast<size_t>(pageSize),
                 PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        std::snprintf(line, sizeof line, "%s mprotect FAILED at %p", label, word);
        adjustLog("%s", line);
        return false;
    }
    *word = replacement;
    __builtin___clear_cache(reinterpret_cast<char *>(site), reinterpret_cast<char *>(site + 4));
    mprotect(reinterpret_cast<void *>(page), static_cast<size_t>(pageSize), PROT_READ | PROT_EXEC);
    std::snprintf(line, sizeof line, "%s PATCHED at %p: 0x%08x -> 0x%08x",
                  label, word, expected, *word);
    adjustLog("%s", line);
    return true;
}

}  // namespace

void installPopSdrBasicTonePatch(void *handle) {
    if (!handle || !isLafaModel()) return;
    static bool done = false;
    if (done) return;
    done = true;
    struct Site {
        const char *symbol;
        uintptr_t offset;
        uint32_t expected;
        const char *label;
    };
    static const Site sites[] = {
        {"_ZN29ApsCapDecisionRearNormal2462418addCommonPipelinesEPN7android8pipeline13ProcPipelineCEPNS0_15AlgoProcessDataERi",
         0x270, 0x36000080, "pop sdr basic_tone rear"},
        {"_ZN30ApsCapDecisionFrontNormal2462418addCommonPipelinesEPN7android8pipeline13ProcPipelineCEPNS0_15AlgoProcessDataERi",
         0x14e4, 0x360002f7, "pop sdr basic_tone front"},
    };
    for (const Site &site : sites) {
        void *base = dlsym(handle, site.symbol);
        if (!base) {
            char line[160];
            std::snprintf(line, sizeof line, "%s SYMBOL MISSING: %s", site.label, site.symbol);
            adjustLog("%s", line);
            continue;
        }
        patchPopSdrWord(reinterpret_cast<uintptr_t>(base) + site.offset, site.expected,
                        0xd503201f, site.label);
    }
}
