// 21mm probe (native half): where does the 1x 24 mm crop come from?
//
// The Java probe (hook/wide/Wide21Probe.java) shows the camera asking for
// CONTROL_ZOOM_RATIO 1.0 and the full 4096x3072 crop, and the HAL reporting the same values back,
// yet the saved photo is still labelled 24 mm / digital zoom 1.1429. The APS crop helpers exported
// by libAlgoProcess.so are the next layer: if APCropUtils computes the crop that actually gets
// applied, it will show up here as a rect smaller than the full frame.
//
// Read only: logs the inputs and outputs of the exported crop helpers while the marker
// files/jiege/wide21e exists. Nothing is modified.
#include <android/log.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <unistd.h>

#include "native_hooks.h"

namespace {

constexpr char kTag[] = "Wide21Native";
constexpr char kMarker[] = "/data/user/0/com.oplus.camera/files/jiege/wide21e";
constexpr int kLimit = 120;

std::atomic<int> logged{0};

bool on() { return access(kMarker, F_OK) == 0; }

void dumpRect(const char *what, const void *rect) {
    if (!rect) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "%s null", what);
        return;
    }
    int i32[4];
    float f32[4];
    std::memcpy(i32, rect, sizeof i32);
    std::memcpy(f32, rect, sizeof f32);
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "%s i=[%d,%d,%d,%d] f=[%.2f,%.2f,%.2f,%.2f]",
                        what, i32[0], i32[1], i32[2], i32[3],
                        f32[0], f32[1], f32[2], f32[3]);
}

// ---- APSCropUtils::getCropRegion(AlgoProcessData*, APSRECT&, int, bool) ----
using GetCrop = void (*)(void *, void *, int, bool);
GetCrop origGetCrop;
void getCropHook(void *data, void *rect, int stage, bool flag) {
    bool log = on() && logged.fetch_add(1) < kLimit;
    if (log) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "getCropRegion in stage=%d flag=%d", stage, flag);
        dumpRect("getCropRegion before", rect);
    }
    if (origGetCrop) origGetCrop(data, rect, stage, flag);
    if (log) dumpRect("getCropRegion after", rect);
}

// ---- APSCropUtils::getInputCropRegion(AlgoProcessData*, APSRECT&, APSRECT&, int) ----
using GetInputCrop2 = void (*)(void *, void *, void *, int);
GetInputCrop2 origGetInputCrop2;
void getInputCrop2Hook(void *data, void *src, void *dst, int mode) {
    bool log = on() && logged.fetch_add(1) < kLimit;
    if (log) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "getInputCropRegion(2) in mode=%d", mode);
        dumpRect("  src before", src);
        dumpRect("  dst before", dst);
    }
    if (origGetInputCrop2) origGetInputCrop2(data, src, dst, mode);
    if (log) {
        dumpRect("  src after", src);
        dumpRect("  dst after", dst);
    }
}

// ---- APSCropUtils::getInputCropRegion(AlgoProcessData*, APSRECT&, PictureSize&, int) ----
using GetInputCropSize = void (*)(void *, void *, void *, int);
GetInputCropSize origGetInputCropSize;
void getInputCropSizeHook(void *data, void *rect, void *size, int mode) {
    bool log = on() && logged.fetch_add(1) < kLimit;
    if (log) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "getInputCropRegion(size) in mode=%d", mode);
        dumpRect("  rect before", rect);
        dumpRect("  size before", size);
    }
    if (origGetInputCropSize) origGetInputCropSize(data, rect, size, mode);
    if (log) {
        dumpRect("  rect after", rect);
        dumpRect("  size after", size);
    }
}

// ---- APSCropUtils::adjustFrameRatio(AlgoProcessData*, APSRECT&) ----
using AdjustRatio = void (*)(void *, void *);
AdjustRatio origAdjustRatio;
void adjustRatioHook(void *data, void *rect) {
    bool log = on() && logged.fetch_add(1) < kLimit;
    if (log) dumpRect("adjustFrameRatio before", rect);
    if (origAdjustRatio) origAdjustRatio(data, rect);
    if (log) dumpRect("adjustFrameRatio after", rect);
}

// ---- android::setCropStage(AlgoProcessData*, int) ----
using SetStage = void (*)(void *, int);
SetStage origSetStage;
void setStageHook(void *data, int stage) {
    if (on() && logged.fetch_add(1) < kLimit) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "setCropStage %d", stage);
    }
    if (origSetStage) origSetStage(data, stage);
}

// ---- android::doYuvCrop(void**, RectangleCoordinate const&) ----
using DoCrop2 = void (*)(void **, const void *);
DoCrop2 origDoCrop2;
void doCrop2Hook(void **planes, const void *coord) {
    bool log = on() && logged.fetch_add(1) < kLimit;
    if (log) dumpRect("doYuvCrop(planes) coord", coord);
    if (origDoCrop2) origDoCrop2(planes, coord);
}

// ---- android::doYuvCrop(ApsBufferPlanes const&, ApsBufferPlanes&, RectangleCoordinate const&) ----
using DoCrop3 = void (*)(const void *, void *, const void *);
DoCrop3 origDoCrop3;
void doCrop3Hook(const void *src, void *dst, const void *coord) {
    bool log = on() && logged.fetch_add(1) < kLimit;
    if (log) dumpRect("doYuvCrop(planes,planes) coord", coord);
    if (origDoCrop3) origDoCrop3(src, dst, coord);
}

}  // namespace

void installWide21Probe(HookFunction hook, void *handle) {
    hookExport(hook, handle,
               "_ZN12APSCropUtils13getCropRegionEPN7android15AlgoProcessDataER7APSRECTib",
               reinterpret_cast<void *>(getCropHook), reinterpret_cast<void **>(&origGetCrop), kTag);
    hookExport(hook, handle,
               "_ZN12APSCropUtils18getInputCropRegionEPN7android15AlgoProcessDataER7APSRECTS4_i",
               reinterpret_cast<void *>(getInputCrop2Hook),
               reinterpret_cast<void **>(&origGetInputCrop2), kTag);
    hookExport(hook, handle,
               "_ZN12APSCropUtils18getInputCropRegionEPN7android15AlgoProcessDataER7APSRECTRNS0_11PictureSizeEi",
               reinterpret_cast<void *>(getInputCropSizeHook),
               reinterpret_cast<void **>(&origGetInputCropSize), kTag);
    hookExport(hook, handle,
               "_ZN12APSCropUtils16adjustFrameRatioEPN7android15AlgoProcessDataER7APSRECT",
               reinterpret_cast<void *>(adjustRatioHook),
               reinterpret_cast<void **>(&origAdjustRatio), kTag);
    hookExport(hook, handle, "_ZN7android12setCropStageEPNS_15AlgoProcessDataEi",
               reinterpret_cast<void *>(setStageHook), reinterpret_cast<void **>(&origSetStage), kTag);
    hookExport(hook, handle, "_ZN7android9doYuvCropEPPvRKNS_19RectangleCoordinateE",
               reinterpret_cast<void *>(doCrop2Hook), reinterpret_cast<void **>(&origDoCrop2), kTag);
    hookExport(hook, handle,
               "_ZN7android9doYuvCropERK15ApsBufferPlanesRS0_RKNS_19RectangleCoordinateE",
               reinterpret_cast<void *>(doCrop3Hook), reinterpret_cast<void **>(&origDoCrop3), kTag);
    __android_log_print(ANDROID_LOG_INFO, kTag, "crop probe installed");
}
