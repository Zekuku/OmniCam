// POP 流光胶片's 「灼影」 light leak.
//
// The lafa ROM's meicam (libmsnativefilter.so, 1.5.0-GR.2) has no LightFlow effect — the SDK's
// "LightFlow Enable" parameter is rejected ("Invalid boolean paramId: LightFlow Enable"), while the
// Muse build (2.0.0.35) carries CNvFilterLightFlow. The look is therefore composited here: the
// stock light-leak texture /odm/etc/camera/filters_res/overlay_p4_3_weak.png (a black frame with
// warm bands along the left and right edges) is added on top of the filtered frame.
//
// It runs inside the same two Meishe entry points the soft light replacement uses, so the leak is
// part of the filtered image on every path: preview through MsRenderHDRTexture (the texture the
// camera also feeds to the live-photo encoder), stills through MsRenderHdrHostBuffer (P010).
// The add is a plain sum in the encoded domain, clipped by the 8-bit preview target and by the
// 10-bit code clamp on capture.
//
// Gate: PopGlow.java sets the preview flag from FilterIpuAdapter.drawFrame (filter name + mode) and
// the capture flag from MeisheFilterSdk.drawFrame (mLutPath); nothing outside the glow filter's POP
// frames is touched.

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/hardware_buffer.h>
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <map>
#include <mutex>
#include <thread>
#include <vector>

#include "native_hooks.h"

namespace {

constexpr const char *TAG = "MusePopGlow";

std::atomic<bool> gPreviewOn{false};
std::atomic<bool> gCaptureOn{false};
std::atomic<float> gStrength{0.55f};
std::atomic<float> gZoom{1.0f};
std::atomic<bool> gMirror{false};
std::atomic<int> gRotate{0};  // quarter turns applied to the texture lookup (preview buffer is landscape)

std::mutex gOverlayLock;
std::vector<uint8_t> gOverlay;  // RGBA8, row 0 = top
int gOverlayW = 0, gOverlayH = 0;
std::atomic<int> gOverlayVersion{0};

bool hasOverlay() {
    std::lock_guard<std::mutex> lock(gOverlayLock);
    return gOverlayW > 0 && gOverlayH > 0 && !gOverlay.empty();
}

// Bilinear sample of the leak texture at normalised (u, v), v from the top.
void sampleOverlay(float u, float v, float out[3]) {
    std::lock_guard<std::mutex> lock(gOverlayLock);
    if (gOverlayW <= 0 || gOverlayH <= 0) {
        out[0] = out[1] = out[2] = 0.0f;
        return;
    }
    float x = std::clamp(u, 0.0f, 1.0f) * (gOverlayW - 1);
    float y = std::clamp(v, 0.0f, 1.0f) * (gOverlayH - 1);
    int x0 = int(x), y0 = int(y);
    int x1 = std::min(x0 + 1, gOverlayW - 1), y1 = std::min(y0 + 1, gOverlayH - 1);
    float ax = x - x0, ay = y - y0;
    for (int c = 0; c < 3; c++) {
        auto at = [&](int px, int py) {
            return gOverlay[(size_t(py) * gOverlayW + px) * 4 + c] / 255.0f;
        };
        out[c] = (at(x0, y0) * (1 - ax) + at(x1, y0) * ax) * (1 - ay) +
                 (at(x0, y1) * (1 - ax) + at(x1, y1) * ax) * ay;
    }
}

// ---- preview: additive composite in Meishe's GL context ---------------------------------------

const char *kFullscreenVertex = R"(#version 300 es
out vec2 vUv;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vUv = vec2(p.x, 1.0 - p.y);
    // The triangle spans (0,0)-(2,2) in this space, so the quad is covered, not half of it.
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}
)";

const char *kOverlayFragment = R"(#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uOverlay;
uniform float uStrength;
uniform float uZoom;
uniform float uMirror;
uniform float uRotate;
out vec4 fragColor;
void main() {
    vec2 uv = vUv;
    if (uRotate > 0.5 && uRotate < 1.5) uv = vec2(vUv.y, 1.0 - vUv.x);
    else if (uRotate > 1.5) uv = vec2(1.0 - vUv.y, vUv.x);
    uv = (uv - 0.5) * uZoom + 0.5;
    if (uMirror > 0.5) uv.x = 1.0 - uv.x;
    float inside = step(0.0, uv.x) * step(uv.x, 1.0) * step(0.0, uv.y) * step(uv.y, 1.0);
    vec3 leak = texture(uOverlay, clamp(uv, 0.0, 1.0)).rgb;
    fragColor = vec4(leak * uStrength * inside, 0.0);
}
)";

GLuint compile(GLenum type, const char *source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512];
        glGetShaderInfoLog(shader, sizeof log, nullptr, log);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "shader: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

struct GlState {
    GLuint program = 0, vao = 0, texture = 0;
    int textureVersion = -1;
    int width = 0, height = 0;
};

std::map<EGLContext, GlState> gGlStates;

// GL state Meishe may rely on after the call.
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

bool prepare(GlState &s) {
    if (!s.program) {
        GLuint vs = compile(GL_VERTEX_SHADER, kFullscreenVertex);
        GLuint fs = compile(GL_FRAGMENT_SHADER, kOverlayFragment);
        if (!vs || !fs) {
            if (vs) glDeleteShader(vs);
            if (fs) glDeleteShader(fs);
            return false;
        }
        s.program = glCreateProgram();
        glAttachShader(s.program, vs);
        glAttachShader(s.program, fs);
        glLinkProgram(s.program);
        glDeleteShader(vs);
        glDeleteShader(fs);
        GLint ok = 0;
        glGetProgramiv(s.program, GL_LINK_STATUS, &ok);
        if (!ok) {
            char log[512];
            glGetProgramInfoLog(s.program, sizeof log, nullptr, log);
            __android_log_print(ANDROID_LOG_ERROR, TAG, "program: %s", log);
            glDeleteProgram(s.program);
            s.program = 0;
            return false;
        }
        glGenVertexArrays(1, &s.vao);
    }
    int version = gOverlayVersion.load();
    if (s.textureVersion != version) {
        std::lock_guard<std::mutex> lock(gOverlayLock);
        if (gOverlayW <= 0 || gOverlayH <= 0) return false;
        if (!s.texture) glGenTextures(1, &s.texture);
        glBindTexture(GL_TEXTURE_2D, s.texture);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, gOverlayW, gOverlayH, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                     gOverlay.data());
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        s.textureVersion = version;
        s.width = gOverlayW;
        s.height = gOverlayH;
    }
    return s.program && s.vao && s.texture;
}

void drawOverlayTexture(GLuint target, int width, int height) {
    if (width <= 0 || height <= 0) return;
    EGLContext ctx = eglGetCurrentContext();
    if (ctx == EGL_NO_CONTEXT) return;
    SavedGl saved;
    saved.save();
    GlState &s = gGlStates[ctx];
    if (!prepare(s)) {
        saved.restore();
        return;
    }
    GLuint fbo = 0;
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
    GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    if (status != GL_FRAMEBUFFER_COMPLETE) {
        static std::atomic<int> failed{0};
        if (failed.fetch_add(1) < 5)
            __android_log_print(ANDROID_LOG_WARN, TAG, "overlay fbo incomplete 0x%x tex=%u %dx%d", status,
                                target, width, height);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glDeleteFramebuffers(1, &fbo);
        saved.restore();
        return;
    }
    glViewport(0, 0, width, height);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_CULL_FACE);
    glEnable(GL_BLEND);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFunc(GL_ONE, GL_ONE);
    glBindSampler(0, 0);
    glUseProgram(s.program);
    glUniform1i(glGetUniformLocation(s.program, "uOverlay"), 0);
    glUniform1f(glGetUniformLocation(s.program, "uStrength"), gStrength.load());
    glUniform1f(glGetUniformLocation(s.program, "uZoom"), gZoom.load());
    glUniform1f(glGetUniformLocation(s.program, "uMirror"), gMirror.load() ? 1.0f : 0.0f);
    glUniform1f(glGetUniformLocation(s.program, "uRotate"), float(gRotate.load()));
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, s.texture);
    glBindVertexArray(s.vao);
    glDrawArrays(GL_TRIANGLES, 0, 3);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDeleteFramebuffers(1, &fbo);
    saved.restore();
}

// ---- still: the same add on the host P010 buffer ----------------------------------------------

struct P010 {
    uint8_t *y = nullptr, *uv = nullptr;
    int strideY = 0, strideUV = 0, w = 0, h = 0;
    int matrix = 2, range = 1;
    float kr = 0.2627f, kb = 0.0593f;
    float yScale = 876.0f, cScale = 896.0f;
    bool msb = false;  // 10 significant bits at the top of each 16-bit word

    uint16_t get(const uint16_t *p) const { return msb ? uint16_t(*p >> 6) : uint16_t(*p & 0x3ff); }
    void put(uint16_t *p, uint16_t code) const { *p = msb ? uint16_t(code << 6) : code; }

    uint16_t *row(int r) const { return reinterpret_cast<uint16_t *>(y + size_t(r) * strideY); }
    uint16_t *u(int x, int r) const { return reinterpret_cast<uint16_t *>(uv + size_t(r) * strideUV + size_t(x) * 4); }
    uint16_t *v(int x, int r) const { return reinterpret_cast<uint16_t *>(uv + size_t(r) * strideUV + size_t(x) * 4 + 2); }
};

bool readP010(const void *info, P010 &img) {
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
    // P010 keeps its 10 bits at the top of the word; the captured host buffer of this ROM may keep
    // them at the bottom (soft_light.cpp probes the same thing).
    for (int r = 0; r < img.h && !img.msb; r += 97) {
        const uint16_t *row = img.row(r);
        for (int x = 0; x < img.w; x += 13)
            if (row[x] > 1023u) { img.msb = true; break; }
    }
    return true;
}

inline uint16_t clampCode(float v) { return uint16_t(std::lround(std::clamp(v, 0.0f, 1023.0f))); }

void addOverlayP010(P010 &img) {
    const float strength = gStrength.load();
    const float zoom = gZoom.load();
    const bool mirror = gMirror.load();
    const int w = img.w, h = img.h;
    const float kg = 1.0f - img.kr - img.kb;
    int threads = std::clamp(int(std::thread::hardware_concurrency()), 1, 8);
    std::vector<std::thread> pool;
    for (int t = 0; t < threads; t++) {
        pool.emplace_back([&, t] {
            for (int y = t * 2; y < h; y += threads * 2) {
                uint16_t *rowY = img.row(y);
                uint16_t *rowU = img.u(0, y / 2);
                uint16_t *rowV = img.v(0, y / 2);
                for (int x = 0; x < w; x += 2) {
                    float d[2][2][3];
                    float avg[3] = {0, 0, 0};
                    for (int j = 0; j < 2; j++) {
                        for (int i = 0; i < 2; i++) {
                            float u = (x + i + 0.5f) / w;
                            float v = (y + j + 0.5f) / h;
                            if (mirror) u = 1.0f - u;
                            u = (u - 0.5f) * zoom + 0.5f;
                            v = (v - 0.5f) * zoom + 0.5f;
                            float rgb[3] = {0, 0, 0};
                            if (u >= 0.0f && u <= 1.0f && v >= 0.0f && v <= 1.0f)
                                sampleOverlay(u, v, rgb);
                            for (int c = 0; c < 3; c++) {
                                d[j][i][c] = rgb[c] * strength;
                                avg[c] += rgb[c] * strength * 0.25f;
                            }
                            float dy = (img.kr * d[j][i][0] + kg * d[j][i][1] + img.kb * d[j][i][2]) * img.yScale;
                            int px = x + i;
                            img.put(&rowY[px], clampCode(float(img.get(&rowY[px])) + dy));
                        }
                    }
                    float dy = (img.kr * avg[0] + kg * avg[1] + img.kb * avg[2]);
                    float cb = (avg[2] - dy) / (2 * (1 - img.kb));
                    float cr = (avg[0] - dy) / (2 * (1 - img.kr));
                    int cx = x / 2;
                    // U and V are interleaved 16-bit samples: pair cx sits at index 2*cx (+1 for V).
                    img.put(&rowU[2 * cx], clampCode(float(img.get(&rowU[2 * cx])) + cb * img.cScale));
                    img.put(&rowV[2 * cx], clampCode(float(img.get(&rowV[2 * cx])) + cr * img.cScale));
                }
            }
        });
    }
    for (auto &t : pool) t.join();
}

}  // namespace

void popGlowTexture(unsigned texture, int width, int height) {
    // The preview is at most 1920x1440; a still render is 3072x4096. Size tells them apart, so the
    // still keeps its own (sticky) flag while the preview follows the selected filter every frame.
    bool still = int64_t(width) * height > 4000000;
    bool active = still ? gCaptureOn.load() : gPreviewOn.load();
    if (still) {
        static std::atomic<int> stills{0};
        if (stills.fetch_add(1) < 6)
            __android_log_print(ANDROID_LOG_INFO, TAG, "still render %dx%d active=%d", width, height, int(active));
    } else {
        static std::atomic<int> frames{0};
        int n = frames.fetch_add(1);
        if (n < 3 || n % 600 == 0)
            __android_log_print(ANDROID_LOG_INFO, TAG, "preview render %dx%d active=%d", width, height, int(active));
    }
    if (!active || !hasOverlay()) return;
    drawOverlayTexture(texture, width, height);
}

void popGlowHardwareBuffer(void *buffer) {
    if (!buffer) return;
    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(static_cast<AHardwareBuffer *>(buffer), &desc);
    if (!gCaptureOn.load() || !hasOverlay()) return;
    using LockPlanes = int (*)(AHardwareBuffer *, uint64_t, int32_t, const ARect *, AHardwareBuffer_Planes *);
    static auto lockPlanes = reinterpret_cast<LockPlanes>(dlsym(RTLD_DEFAULT, "AHardwareBuffer_lockPlanes"));
    AHardwareBuffer_Planes planes{};
    if (!lockPlanes ||
        lockPlanes(static_cast<AHardwareBuffer *>(buffer),
                   AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, nullptr,
                   &planes) != 0 ||
        planes.planeCount < 3) {
        return;
    }
    // Same descriptor as the host path: Y plus interleaved UV, both 16 bit.
    uint8_t info[0x50] = {};
    *reinterpret_cast<uint8_t **>(info + 0x00) = static_cast<uint8_t *>(planes.planes[0].data);
    *reinterpret_cast<uint8_t **>(info + 0x08) = static_cast<uint8_t *>(planes.planes[1].data);
    *reinterpret_cast<int *>(info + 0x20) = int(planes.planes[0].rowStride);
    *reinterpret_cast<int *>(info + 0x24) = int(planes.planes[1].rowStride);
    *reinterpret_cast<int *>(info + 0x30) = int(desc.width);
    *reinterpret_cast<int *>(info + 0x34) = int(desc.height);
    *reinterpret_cast<int *>(info + 0x44) = 2;  // BT.2020, as the camera's filtered buffers are
    *reinterpret_cast<int *>(info + 0x48) = 1;
    P010 img;
    if (readP010(info, img)) addOverlayP010(img);
    using Unlock = int (*)(AHardwareBuffer *, void *);
    static auto unlock = reinterpret_cast<Unlock>(dlsym(RTLD_DEFAULT, "AHardwareBuffer_unlock"));
    if (unlock) unlock(static_cast<AHardwareBuffer *>(buffer), nullptr);
}

void popGlowHostBuffer(const void *info) {
    static std::atomic<int> seen{0};
    if (seen.fetch_add(1) < 3)
        __android_log_print(ANDROID_LOG_INFO, TAG, "host buffer active=%d", int(gCaptureOn.load()));
    if (!gCaptureOn.load() || !hasOverlay()) return;
    P010 img;
    if (!readP010(info, img)) return;
    addOverlayP010(img);
    static std::atomic<int> logged{0};
    if (logged.fetch_add(1) < 3)
        __android_log_print(ANDROID_LOG_INFO, TAG, "still overlay %dx%d strength %.2f", img.w, img.h,
                            double(gStrength.load()));
}

// ---- JNI: PopGlow.java ------------------------------------------------------------------------

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_PopGlow_nativeDrawOverlay(JNIEnv *, jclass, jint texture, jint width, jint height) {
    if (!hasOverlay() || width <= 0 || height <= 0) return;
    drawOverlayTexture(GLuint(texture), width, height);
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_PopGlow_nativeSetOverlay(JNIEnv *env, jclass, jintArray argb, jint width, jint height) {
    if (!argb || width <= 0 || height <= 0) return;
    jsize count = env->GetArrayLength(argb);
    if (count < width * height) return;
    std::vector<jint> pixels((size_t(count)));
    env->GetIntArrayRegion(argb, 0, count, pixels.data());
    std::lock_guard<std::mutex> lock(gOverlayLock);
    gOverlayW = width;
    gOverlayH = height;
    gOverlay.resize(size_t(width) * height * 4);
    for (size_t i = 0; i < size_t(width) * height; i++) {
        jint argbValue = pixels[i];
        gOverlay[i * 4 + 0] = uint8_t((argbValue >> 16) & 0xff);
        gOverlay[i * 4 + 1] = uint8_t((argbValue >> 8) & 0xff);
        gOverlay[i * 4 + 2] = uint8_t(argbValue & 0xff);
        gOverlay[i * 4 + 3] = uint8_t((argbValue >> 24) & 0xff);
    }
    gOverlayVersion.fetch_add(1);
    __android_log_print(ANDROID_LOG_INFO, TAG, "overlay %dx%d loaded", int(width), int(height));
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_PopGlow_nativeSetActive(JNIEnv *, jclass, jboolean preview, jboolean capture) {
    gPreviewOn.store(preview);
    gCaptureOn.store(capture);
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_PopGlow_nativeSetParams(JNIEnv *, jclass, jfloat strength, jfloat zoom, jboolean mirror,
                                                     jint rotate) {
    gStrength.store(std::clamp(float(strength), 0.0f, 4.0f));
    gZoom.store(std::clamp(float(zoom), 0.5f, 4.0f));
    gMirror.store(mirror);
    gRotate.store(rotate & 3);
}
