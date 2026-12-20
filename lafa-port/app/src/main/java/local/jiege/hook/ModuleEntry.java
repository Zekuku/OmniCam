package local.jiege.hook;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import local.jiege.hook.common.CameraLogMirror;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;
import local.jiege.hook.capture.CaptureDumps;
import local.jiege.hook.filterpanel.LegacyFilterPanel;
import local.jiege.hook.filters.FilterGroupInjector;
import local.jiege.hook.gr.GrLmtRedirect;
import local.jiege.hook.gr.GrPort;
import local.jiege.hook.gr.GrStylePanelGuard;
import local.jiege.hook.gallery.AddressNavigation;
import local.jiege.hook.gallery.BatchWatermark;
import local.jiege.hook.gallery.WatermarkSeriesUnlock;
import local.jiege.hook.guard.UnmountedGuard;
import local.jiege.hook.highpixel.HasselbladHighPixel;
import local.jiege.hook.mastermode.MasterHdrDomain;
import local.jiege.hook.mastermode.MasterProXdr;
import local.jiege.hook.mastermode.MasterModeUnlock;
import local.jiege.hook.mastermode.MasterCapModeProbe;
import local.jiege.hook.mastermode.MasterPaletteProbe;
import local.jiege.hook.mastermode.MasterEffectMenuProbe;
import local.jiege.hook.mastermode.MasterCapModeForce;
import local.jiege.hook.mastermode.MasterCapModeAlias;
import local.jiege.hook.mastermode.MasterCapModeConfig;
import local.jiege.hook.mastermode.RawReviewOrientation;
import local.jiege.hook.mastermode.RawThumbnailOrientation;
import local.jiege.hook.highpixel.HighPixelDiagnostics;
import local.jiege.hook.highpixel.HighPixelLiveColor;
import local.jiege.hook.highpixel.HighPixelLiveSize;
import local.jiege.hook.highpixel.QbcTelePoint;
import local.jiege.hook.highpixel.HighPixelEffects;
import local.jiege.hook.livephoto.LiveChromaCopy;
import local.jiege.hook.livephoto.LiveClipSize;
import local.jiege.hook.livephoto.LiveColorEncode;
import local.jiege.hook.livephoto.LivePhotoColor;
import local.jiege.hook.livephoto.LivePhotoEis;
import local.jiege.hook.livephoto.HighResPreviewProbe;
import local.jiege.hook.livephoto.LivePhoto4kProbe;
import local.jiege.hook.livephoto.LivePhotoFov;
import local.jiege.hook.livephoto.PopLiveRatio;
import local.jiege.hook.livephoto.LiveVideoGamut;
import local.jiege.hook.livephoto.LiveVideoShaderProbe;
import local.jiege.hook.livephoto.LiveVideoTriggerProbe;
import local.jiege.hook.livephoto.NormalLivePreviewProbe;
import local.jiege.hook.mastermode.MasterGrain;
import local.jiege.hook.masterlut.MasterContrast;
import local.jiege.hook.masterlut.MasterLutSlots;
import local.jiege.hook.modestate.ModeStateSplit;
import local.jiege.hook.natural.NaturalMode;
import local.jiege.hook.gallery.GalleryFilterPort;
import local.jiege.hook.gallery.GalleryPalettePort;
import local.jiege.hook.palette.PaletteCaptureMeta;
import local.jiege.hook.pop.PopAdjustCapture;
import local.jiege.hook.pop.PopAdjustNative;
import local.jiege.hook.pop.PopAdjustPreview;
import local.jiege.hook.pop.PopBaseFilter;
import local.jiege.hook.pop.PopBaseProbe;
import local.jiege.hook.pop.PopAdjustProbe;
import local.jiege.hook.pop.PopBeautyProbe;
import local.jiege.hook.pop.PopColorTag;
import local.jiege.hook.pop.PopFishEye;
import local.jiege.hook.pop.PopGate;
import local.jiege.hook.pop.PopPaletteCapture;
import local.jiege.hook.pop.PopPort;
import local.jiege.hook.pop.PopSdkConfig;
import local.jiege.hook.pop.PopSoftFocusCapture;
import local.jiege.hook.pop.PopSdrStyle;
import local.jiege.hook.seamless.SeamlessBlurGuard;
import local.jiege.hook.preview.ViewfinderHdr;
import local.jiege.hook.shutter.ShutterSound;
import local.jiege.hook.softlight.SoftLight;
import local.jiege.hook.tilt.TiltShiftCapture;
import local.jiege.hook.unlock25mp.Unlock25mp;
import local.jiege.hook.watermark.ModelSpoof;
import local.jiege.hook.watermark.VideoWatermarkGuard;
import local.jiege.hook.watermark.WatermarkSettingSummary;
import local.jiege.hook.watermark.XpanWatermarkIsolation;
import local.jiege.hook.wide.Wide21mm;
import local.jiege.hook.wide.Wide21Probe;
import local.jiege.hook.wide.Wide21Rebase;
import local.jiege.hook.wide.Wide21HiRes;
import local.jiege.hook.wide.Wide21Stop;
import local.jiege.hook.wide.Wide21Wheel;
import local.jiege.hook.xpan.XpanLivePhoto;
import local.jiege.hook.xpan.XpanPort;
import local.jiege.hook.xpan.XpanViewfinderClean;
import local.jiege.hook.video.VideoFilterHighSpec;
import local.jiege.hook.x10.X10FilterPort;

/**
 * LSPosed entry (assets/xposed_init). The native part is libjiege_native.so, declared in
 * assets/native_init.
 *
 * Obfuscated camera and gallery code is reached through Symbols (fingerprints in
 * assets/symbols.json), resolved once per app build before any feature installs.
 *
 * Features:
 *   filters       filter catalogs, normal and master scope managed apart; group injection
 *   filterpanel   long press on the master card / palette entry opens the stock filter strip
 *   gr            Ricoh GR port (camera + gallery watermark)
 *   pop           POP (retro camera) port and POP high pixel
 *   x10           X10 filters and palette
 *   gallery       gallery photo details: the address opens a map app; hasselblad / LUMO / GR watermarks for every photo;
 *                 batch watermark add / undo from the multi-select menu
 *   highpixel     哈苏超清 (high pixel mode) filters and its palette entry
 *   guard         camera / gallery without the module's /odm files: features off, GR / POP not reopened
 *   tilt          tilt-shift capture algorithm in the saved photo
 *   seamless      guard for the seamless-UI blur bitmap (front POP thumbnail crash)
 *   shutter       shutter sound in silent / vibrate mode, own shutter volume
 *   modestate     flash and live photo state per mode
 *   livephoto     live photo clip at the still's field of view, app-side EIS off (shaky video)
 *   video         normal filters at 4K / 60fps in normal video
 *   launch        quick launch key opens a chosen mode
 *   natural       natural photo mode: AI detail enhancement and LCE off, extra softening (tuning json, tone transfer)
 */
public final class ModuleEntry implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    private static final String CAMERA = "com.oplus.camera";
    private static final String GALLERY = "com.coloros.gallery3d";
    /** System framework (system_server) scope. */
    private static final String SYSTEM = "android";
    /** lafa port: realme GT8 Pro (RMX5200 / RE6030L1). /data/adb is root-only, so use the build. */
    private static boolean isLafa() {
        return "RMX5200".equals(android.os.Build.MODEL) || "RE6030L1".equals(android.os.Build.DEVICE);
    }

    /** Round 61+: temporary A/B markers that skip one hook group at a time (lag hunt). */
    private static boolean skip(String marker) {
        return new java.io.File("/data/user/0/com.oplus.camera/files/jiege/" + marker).exists();
    }

    private static native void enablePopLightFlowCapture();

    /**
     * POP master switch (module settings "POP"). One shared gate for every POP hook and for
     * NaturalMode's support probe (see {@link PopGate}): off, or an unreadable settings mirror,
     * means the POP hooks are not installed at all, so the camera cannot put the retroCamera row
     * back after the module dropped POP's config layers (frozen viewfinder). The files/jiege/no_pop
     * A/B marker is handled inside the gate.
     */
    private static boolean popHooks() {
        return PopGate.enabled();
    }

    @Override public void initZygote(StartupParam param) {
        Symbols.setModulePath(param.modulePath);
    }

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam param) {
        ClassLoader classLoader = param.classLoader;
        if (SYSTEM.equals(param.packageName)) {
            BatchWatermark.installSystem(classLoader);
        } else if (GALLERY.equals(param.packageName)) {
            Symbols.install("gallery", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
            AddressNavigation.installGallery(classLoader);
            if (isLafa()) {
                // ROM's own palette SDK + editor; module only answers the feature switch and keeps
                // the look-filter list.
                GalleryPalettePort.installGallery(classLoader);
                GalleryFilterPort.installGallery(classLoader);
                // Ricoh GR is native here: unlock the hasselblad and LUMO series only.
                WatermarkSeriesUnlock.installGallery(classLoader, false);
                BatchWatermark.installGallery(classLoader);
                return;
            }
            if (!UnmountedGuard.filesMounted()) {
                UnmountedGuard.installGallery();
                return;
            }
            GalleryPalettePort.installGallery(classLoader);
            GalleryFilterPort.installGallery(classLoader);
            GrPort.installGallery(classLoader);
            WatermarkSeriesUnlock.installGallery(classLoader, true);
            BatchWatermark.installGallery(classLoader);
        } else if (CAMERA.equals(param.packageName)) {
            // Device-encrypted storage also works before the first unlock after reboot.
            if (new java.io.File("/data/user_de/0/com.oplus.camera/omnicam_restored").exists()
                    || new java.io.File("/data/user/0/com.oplus.camera/files/jiege/module_off").exists()) {
                Log.i("ModuleEntry", "camera patches paused");
                return;
            }
            // Without the module's /odm files the native hooks would feed the stock libraries the
            // ported POP settings and LUTs, so the guard decides first.
            if (isLafa()) {
                // native_entry.cpp selects the RMX5200-specific native callbacks here.
                // 21mm: the marker must exist before libAlgoProcess decrypts the APS config.
                Wide21mm.prepareMarker();
                try {
                    if (!skip("no_native")) {
                        System.loadLibrary("jiege_native");
                        Log.i("ModuleEntry", "jiege_native loaded");
                    } else {
                        Log.i("ModuleEntry", "jiege_native skipped (no_native marker)");
                    }
                } catch (Throwable error) {
                    Log.e("ModuleEntry", "jiege_native load failed", error);
                }
                Symbols.install("camera", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
                // 调色盘强开链已退役：普通相机用系统原生调色盘，模块只保留哈苏超清成片节点。
                // 这个预览表替换不是调色盘开关的一环（修 common/highPixel/xpan 进模式偏暖），保留。
                local.jiege.hook.palette.NeutralPhotoPreview.install(classLoader);
                RawReviewOrientation.installCamera(classLoader);
                RawThumbnailOrientation.install(classLoader);
                // 21mm: add the stop and move the SAT main/ultra-wide handoff from 1.0 to 0.875.
                // The native APS half follows the files/jiege/wide21 marker this class syncs.
                Wide21mm.installCamera(classLoader);
                // Read-only probe (marker files/jiege/wide21b): where does the 1x 24mm crop come
                // from - the app's zoom request or the HAL/translator? Changes nothing.
                if (!skip("no_probe")) Wide21Probe.installCamera(classLoader);
                // 21/24/28/35 rebase, app half (marker files/jiege/wide21r): the wide focal-length
                // list becomes 1(21) / 1.1429(24) / 1.3333(28) / 1.6667(35). The HAL half is the
                // scaled [EquivalentFocalLengthIn35mmSAT] table bound over /odm by rebase.sh.
                if (!skip("no_rebase")) Wide21Rebase.installCamera(classLoader);
                // Experiment (marker files/jiege/wide21sat): open the camera at 0.875 so the 1x
                // shortcut itself becomes the 21 mm stop. Needs the HAL handoff at 0.875 too.
                Wide21Stop.installCamera(classLoader);
                if (!skip("no_hires")) Wide21HiRes.installCamera(classLoader);
                // Read-only probe (marker files/jiege/wide21w): where the five shortcut focal
                // lengths of the wheel come from. Changes nothing.
                if (!skip("no_wheel")) Wide21Wheel.installCamera(classLoader);
                ViewfinderHdr.installCamera();
                ShutterSound.installCamera(classLoader);
                ModeStateSplit.installCamera(classLoader);
                // 理光 GR 预览读自己的 LMT 副本（第 82 轮 · C 步）。只重定向预览：成片走 native
                // BasicTone，仍读 /odm；目录没 stage 时这个类自己跳过，理光退回原厂路径。
                GrLmtRedirect.installCamera(classLoader);
                // GR 自己的风格面板（gr_style_layout）：E2 先看全局效果 UI tag，开了会建大师面板（第 90 轮）。
                GrStylePanelGuard.installCamera(classLoader);
                // Live photos: the clip covers the still's field of view and the app-side EIS bit
                // is dropped (setting; the default keeps both stock). Applies to every mode; the
                // presenter rebuilds its bitmask when the camera resumes.
                if (!skip("no_live")) LivePhotoEis.installCamera(classLoader);
                if (!skip("no_live")) LivePhotoFov.installCamera(classLoader);
                // POP live clips follow the still ratio (1:1 / 16:9) without touching PopTrace.
                if (!skip("no_live")) PopLiveRatio.installCamera(classLoader);
                // Watermark folds its white band into the live clip canvas (normal 1944x1296,
                // high pixel 4608x3072 > preview). With the viewfinder extension on, force the
                // un-watermarked canvas so the clip keeps the still's framing and the high pixel
                // copy has the preview's size (see LiveClipSize).
                if (!skip("no_live")) LiveClipSize.installCamera(classLoader);
                if (!skip("no_live")) LiveChromaCopy.installCamera(classLoader);
                // The live clip is HLG (the encoder's raw temp file is bt2020/arib-std-b67), but
                // the app labels the final MP4 BT.601/sRGB. Keep the HLG label so the gallery
                // tone-maps it (ProXDR) instead of showing the HLG signal as washed-out SDR.
                if (!skip("no_live")) LivePhotoColor.installCamera(classLoader);
                // Post-capture: re-encode the 50MP live clip to a true BT.2020/HLG clip (round 54).
                if (!skip("no_live")) LiveColorEncode.installCamera(classLoader);
                // Probe (marker live_preview_4k): answer the live-photo preview size config key so
                // the normal photo mode itself asks for 4096x3072. See the class comment.
                if (!skip("no_live")) NormalLivePreviewProbe.installCamera(classLoader);
                // Probe (marker live_4k_probe): add a 4K/8K video stream to the photo session and
                // see whether the HAL accepts the combination. Nothing consumes it.
                if (!skip("no_live")) LivePhoto4kProbe.installCamera(classLoader);
                // Probe (marker hi_res_preview): ask the session for the 3840x2160 preview surface
                // the Find X9 Ultra uses as its live clip source.
                if (!skip("no_live")) HighResPreviewProbe.installCamera(classLoader);
                // Probe (marker live_shader_probe): dump every GLSL source the live-photo video
                // pipeline compiles, so its tone curve can be changed at the right shader.
                if (!skip("no_live")) LiveVideoShaderProbe.installCamera(classLoader);
                // Fix (marker live_video_gamut): the video shader gets BT.709 primaries while the
                // encoder is told BT.2020; convert the pixels in the shader and keep the HDR tag.
                if (!skip("no_live")) LiveVideoGamut.installCamera(classLoader);
                // Probe (marker live_trigger_probe) — TEMPORARILY OFF (round 53): Zeku reports
                // viewfinder stutter that started after this window's builds; this probe is the only
                // camera-side change, so it is uninstalled until the stutter is proven unrelated.
                // Re-enable by restoring the call below.
                // LiveVideoTriggerProbe.installCamera(classLoader);
                if (!skip("no_ui")) ModelSpoof.installCamera(classLoader);
                // lafa has tiltShift / highPixel / video modes natively, and the same stock gaps apply:
                // the preview decision config has no aps_algo_tilt_shift node, and the video feature
                // graph still lists feature_filter_index against the size/fps keys. Both hooks only
                // act in their own mode, and the video one stays off until its setting is enabled.
                if (!skip("no_ui")) TiltShiftCapture.installCamera(classLoader);
                if (!skip("no_ui")) SeamlessBlurGuard.installCamera(classLoader);
                if (!skip("no_ui")) VideoFilterHighSpec.installCamera(classLoader);
                if (!skip("no_ui")) VideoWatermarkGuard.installCamera(classLoader);
                // lafa port: the stock filter strip, opened from the right-hand enter button. Every
                // hook of it is guarded on its own, so a member that stops matching costs the strip,
                // not the camera. Trigger and enable state live in the settings app
                // (ModuleSettings.FILTER_PANEL_TRIGGER, default: swipe up on the button).
                if (!skip("no_ui")) LegacyFilterPanel.installCamera(classLoader);
                // Soft light replacement: on this ROM the stock soft light is a filter type
                // (portrait.softlight.*) of the normal photo pipeline, so it works without 大师模式.
                if (!skip("no_ui")) SoftLight.installCamera(classLoader);
                // Natural photo mode: the edited tuning json is served through the libc path remap
                // (native_entry.cpp installs it for this model). The soften slider needs the
                // HDRTransform eps site, which this ROM's library does not have, so it is not used.
                if (!skip("no_natural")) NaturalMode.installCamera(classLoader);
                // POP master switch (module settings "POP"): off = no POP hook at all, so the
                // camera does not recreate the retroCamera row after its configs are dropped.
                if (popHooks()) {
                    if (!skip("no_native") && !skip("no_pop_rest")) {
                        Log.guard("PopPort", "LightFlow capture", ModuleEntry::enablePopLightFlowCapture);
                    }
                    Log.guard("PopPort", "POP acquisition gate", () ->
                        local.jiege.hook.unlock25mp.PopAcquisitionGate.install(classLoader));
                    // POP cover colour: the quick JPEG is written with a Display P3 profile over SDR
                    // pixels, so the gallery shows the cover more saturated than the viewfinder.
                    if (!skip("no_pop_rest")) PopColorTag.installCamera(classLoader);
                    // POP UI assets: guide images + capsule/title animations staged under files/pop_port.
                    // The lafa branch installs hooks one by one (it never calls PopPort.installCamera).
                    if (!skip("no_pop_rest")) PopPort.installResources(classLoader);
                    if (!skip("no_pop_rest")) Log.guard("PopPort", "shutter geometry", () -> PopPort.installShutterGeometry(classLoader));
                    // SDK vendor-tag gate (retro.camera.support) for FilterProcessUnitSDK: enables the
                    // RETRO_FILTER_SOFT comma split and the retro LightFlow/Polaroid preview params.
                    if (!skip("no_pop_rest")) Log.guard("PopPort", "SDK vendor tags", () -> PopSdkConfig.installCamera(classLoader));
                    // POP fish-eye gate: answer CameraConfig.d(com.oplus.camera.retro.fisheye.enable).
                    if (!skip("no_pop_rest")) Log.guard("PopPort", "fish-eye config gate",
                            () -> PopFishEye.installCamera(classLoader));
                    if (!skip("no_pop_rest")) Log.guard("PopPort", "Polaroid preview paper texture",
                            () -> PopPolaroidPreview.install(classLoader));
                    // Soft focus needs the capture filter node as well as the preview node.
                    if (!skip("no_pop_rest")) Log.guard("PopPort", "soft focus capture", () -> PopSoftFocusCapture.installCamera(classLoader));
                    // POP capture style: Ultra HDR by default, SDR when the module switch asks for it.
                    Log.guard("PopPort", "POP capture style", () -> PopSdrStyle.installCamera(classLoader));
                    // POP high pixel: in good light let POP borrow photo mode's 25M output decision.
                    // The setting (pop_high_pixel) is read per capture; face captures are upscaled too
                    // and drop the 12.5M-sized face retouch node for that capture (Muse's guard).
                    Log.guard("PopPort", "POP high pixel", () -> PopPort.installHighPixel(classLoader));
                    // POP retro beauty (round 74, phase 0): read-only probe. Marker
                    // files/jiege/pop_beauty_probe; it logs what the mode answers for the beauty keys,
                    // whether the beauty model accepts "retroCamera", and when the panel is opened.
                    // It changes nothing; the crash A/B lives in PopHighPixel (pop_beauty_keep_retouch).
                    if (!skip("no_popbeauty")) Log.guard("PopBeauty", "beauty probe", () -> PopBeautyProbe.installCamera(classLoader));
                    // POP adjust panel (round 58): read-only probe for the four dead sliders
                    // (light / temperature / tone / saturation). Marker files/jiege/pop_adjust_probe;
                    // it logs the panel callback, the combined LUT, the preview upload and the HAL keys,
                    // and changes nothing. The lafa branch installs hooks one by one, so it goes here.
                    if (!skip("no_popadjust")) Log.guard("PopAdjust", "adjust probe", () -> PopAdjustProbe.installCamera(classLoader));
                    // POP adjust panel: replay the combined basic-tone table to the viewfinder, which the
                    // stock code only does on mode entry (see the class comment for the measurement).
                    // Round 66: the four sliders are drawn by our own GL pass now, so the vendor-table
                    // replay is off (it only carried luminance and would double-count 光感). Restore the
                    // line below to bring it back for A/B.
                    // if (!skip("no_popadjust")) Log.guard("PopAdjust", "viewfinder table", () -> PopAdjustPreview.installCamera(classLoader));
                    // POP adjust panel, still path (round 63): write the four KEY_MASTER_MODE_* values
                    // into the capture request so the engine's BasicTone node applies them (Muse's route).
                    if (!skip("no_popadjust")) Log.guard("PopAdjust", "capture keys", () -> PopAdjustCapture.installCamera(classLoader));
                    // POP colour temperature (M4.3): the CWCM tables are staged by the
                    // lafa_look module (payload/pop_cwcm + bin/pop.sh) into the camera's private
                    // dir; the native libc remap serves them for retroCamera only.
                    // POP still BasicTone (M4.3/424): keep the vendor palette grant at its default
                    // (FALSE), copy the four KEY_MASTER_MODE_* values into the capture meta and add
                    // aps_algo_basic_tone for non-neutral retroCamera captures; markers
                    // no_palette_capture / pop_adjust_capture_off turn it off without a rebuild.
                    if (!skip("no_popadjust")) Log.guard("PopPaletteCapture", "palette still", () -> PopPaletteCapture.installCamera(classLoader));
                    // POP adjust panel, viewfinder: our own GL pass is the fallback when the module
                    // has not staged the Reno SC32 tables; once pop_sc32_reno/SC32Lut0 exists, the
                    // vendor CombineLut preview LUT consumes those tables and PopAdjustNative turns
                    // the GL pass off to avoid applying the same four values twice.
                    if (!skip("no_popadjust")) Log.guard("PopAdjust", "native pass", () -> PopAdjustNative.installCamera(classLoader));
                    // POP 基础 look (round 70): read-only GL trace, marker files/jiege/pop_base_probe.
                    if (!skip("no_popadjust")) Log.guard("PopBase", "GL trace", () -> PopBaseProbe.installCamera(classLoader));
                    // POP 基础 look (round 71 continuation): give 基础 an identity filter table so the
                    // Meishe chain runs and the four-slider pass has a texture. On by default (M4.2);
                    // marker files/jiege/pop_adjust_gl_off turns injection and drawing off together.
                    if (!skip("no_popadjust")) Log.guard("PopBase", "neutral filter", () -> PopBaseFilter.installCamera(classLoader));
                }
                // 25MP uses the normal photo request flag. The APS still decides the output size.
                if (!skip("no_hp")) Unlock25mp.installCamera(classLoader);
                // 哈苏超清（marker hasselblad_hp）：往 vendor tag 配置追加 OP Camera PRO 那组 tag。
                if (!skip("no_hp")) HasselbladHighPixel.installCamera(classLoader);
                // 大师模式（marker master_mode）：给专业模式（mode id 4）加
                // com.oplus.feature.master.mode.version = 2.0，让它的标题/影调切成大师。
                if (!skip("no_hp")) MasterModeUnlock.installCamera(classLoader);
                // POP 前置 BasicTone 白名单：装在 MasterModeUnlock 的 getValidConfigData hook 之后，
                // 仅在 POP 门开启时把运行时解密 JSON 的 common 前摄 entity id=1 开关置 1。
                if (popHooks() && !skip("no_pop_rest")) {
                    Log.guard("PopPort", "front basic tone",
                        () -> local.jiege.hook.pop.PopFrontBasicTone.installCamera(classLoader));
                }
                local.jiege.hook.mastermode.VideoOpenGate.installCamera(classLoader);
                // 片门全开时隐藏视频格式菜单的 HDR / LOG（marker video_hide_og_hdr，默认关）。
                local.jiege.hook.mastermode.VideoHideOgHdr.installCamera(classLoader);
                // 实验（marker video_open_gate_60）：给片门全开 4096×3072 补一条 60fps 的
                // AE 目标帧率区间。只动 fps 区间，不动尺寸/传感器模式/EIS。
                local.jiege.hook.mastermode.VideoOpenGate60.installCamera(classLoader);
                // 只读探针（marker video_fps_probe）：录像的 AE 目标帧率区间怎么定下来的。
                // 只碰 SDK 类，不碰相机 App 的类初始化。
                local.jiege.hook.mastermode.VideoFpsProbe.installCamera(classLoader);
                // 片门全开的帧率菜单（marker video_open_gate_fps）：4096×3072 底层只给 30fps，
                // 菜单里就不该再出现 60/120。
                local.jiege.hook.mastermode.VideoOpenGateFps.installCamera(classLoader);
                // 只读探针（marker video_hdr_probe）：片门全开 + HDR 偏艳。打 HDR/色彩配置键、
                // 预览显示 dataspace、HDR 变换 LUT 的特性门、录像 Parameter 全量键值和请求色彩键。
                local.jiege.hook.mastermode.VideoHdrProbe.installCamera(classLoader);
                // 只读探针（marker video_decision_probe）：专业视频 HDR 决策的五个输入 + 决策号。
                local.jiege.hook.mastermode.VideoDecisionProbe.installCamera(classLoader);
                // 大师预览的 LUT 编码域（marker master_hdr_force）：照片模式在 3D LUT 之前会用
                // 1024 点 1D 曲线把 SDR 像素换成 HLG 码值，大师模式没有这一步，所以原厂 64³
                // 大师表被当成 SDR 表喂进去、取景器偏亮。这里把那条曲线借给大师模式。
                Log.guard("MasterHdrDomain", "preview lut domain", () -> MasterHdrDomain.installCamera(classLoader));
                // 大师成片的 Ultra HDR（ProXDR 增益图，marker master_proxdr_try）：
                // 照片模式的拍摄算法里有 fb_hdr_convert + hdr_transform 两个节点，专业模式没有。
                Log.guard("MasterProXdr", "capture hdr nodes", () -> MasterProXdr.installCamera(classLoader));
                // 只读探针（marker master_capmode_probe）：大师最后报给 APS 的 capMode 是
                // "professional"(7) 还是 "master"(33)，以及四个 isSupportMasterModeV* 的实际值。
                Log.guard("MasterCapMode", "cap mode probe", () -> MasterCapModeProbe.installCamera(classLoader));
                // 实验（marker master_capmode_master）：让大师报成 APS 的 master(33)，走混合 RAW 链。
                Log.guard("MasterCapForce", "master cap mode", () -> MasterCapModeForce.installCamera(classLoader));
                // 实验（marker master_capmode_alias）：lafa 没有 "master" 配置节，查表时回退到 professional。
                Log.guard("MasterCapAlias", "mode alias", () -> MasterCapModeAlias.installCamera(classLoader));
                // 实验（marker master_capmode_config）：把 professional 配置复制一份成 master。
                Log.guard("MasterCapConfig", "master config section", () -> MasterCapModeConfig.installCamera(classLoader));
                // 大师效果注入探针（marker master_effect.txt）：在拍照请求前把饱和度/对比度送进
                // 调色盘（FilterPresenter.m3），验证 com.oplus.master.saturation/contrast 是否被成片管线接收。
                Log.guard("MasterEffect", "palette write", () -> MasterPaletteProbe.installCamera(classLoader));
                // 大师效果菜单探针（marker master_effect_menu）：进大师模式后直接调原厂
                // onEnterEffectStyleUI（kf.n.o2），看原厂 master_effect_layout 能不能建起来。
                Log.guard("MasterEffect", "effect menu probe",
                    () -> MasterEffectMenuProbe.installCamera(classLoader));
                // 大师模式效果栏的颗粒（属于大师模式，不是大师滤镜）。
                Log.guard("MasterGrain", "grain controls",
                    () -> MasterGrain.installCamera(classLoader));
                // 哈苏超清 + 实况：静止图锁 1200 万，避开 50MP 那条会黑的路线。
                if (!skip("no_hp")) HighPixelLiveSize.installCamera(classLoader);
                if (!skip("no_hp")) QbcTelePoint.install(classLoader);
                // 哈苏超清 4K 实况的色域标签（marker hp_livecolor_bt709）：把 BT.2020 改成 BT.709。
                if (!skip("no_hp")) HighPixelLiveColor.installCamera(classLoader);
                // 哈苏超清每次拍照的请求参数（marker hp_request_log），排查黑封面用。
                Log.guard("HighPixelRequest", "capture diagnostics",
                    () -> HighPixelDiagnostics.install(classLoader));
                // 哈苏超清滤镜与调色盘（开关 high_pixel_effects，默认关；第 182 轮接入本机）：
                // 本机原厂这个模式建的时候不带滤镜/调色盘/柔光，模块设置里两个开关在参考机分支才装，
                // GT8 Pro 一直提前返回，所以是死开关。这里按 Muse 的同一套 hook 装进本机分支；
                // 后端还差 feature payload 里 high_pixel_mode 的 filter 特性（tools/feat_add_highpixel_effects.py）。
                if (!skip("no_hp")) HighPixelEffects.installCamera(classLoader);
                // 调色盘成片：哈苏超清不走 BaseMode.pi，成片算法表由 ApsProcessor.createMetaItemInfo 交给 APS，
                // 所以注入点必须在这一层（X10FilterPort 里那份只在非 lafa 分支装，本机从来没生效）。
                Log.guard("PaletteCapture", "capture meta", () -> PaletteCaptureMeta.installCamera(classLoader));
                // XPAN 入口默认关。仅在设置开启且相机能读到完整的原生配置时打开，
                // 让模式库和相机工厂使用同一个可用性判断。
                XpanPort.installCamera(classLoader);
                XpanLivePhoto.installCamera(classLoader);
                XpanWatermarkIsolation.installCamera(classLoader);
                // XPan 取景净化：关掉大小取景框的遮罩和显影动画（实验性，默认关）。lafa 的相机会
                // 走 E2 的 XPAN 取景器，XpanMaskViewDrawer / CoverDrawable 与 Muse 同一套类。
                XpanViewfinderClean.installCamera(classLoader);
                // 设置页「水印」行的状态文字跟随相册水印开关（pref_watermark_capture_switch_key）。
                WatermarkSettingSummary.installCamera(classLoader);
                return;
            }
            if (!UnmountedGuard.filesMounted()) {
                Symbols.install("camera", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
                UnmountedGuard.installCamera(classLoader);
                return;
            }
            // LSPosed calls native_init when this library is loaded; it must be registered before
            // the camera loads libAlgoInterface / libBasicTone*, so it goes before the features.
            System.loadLibrary("jiege_native");
            Log.guard("CaptureDumps", "dump switches", CaptureDumps::installCamera);
            Symbols.install("camera", classLoader, param.appInfo.sourceDir, param.appInfo.dataDir);
            PopPort.installCamera(classLoader, CAMERA.equals(param.processName));
            FilterGroupInjector.installCamera(classLoader);
            X10FilterPort.installCamera(classLoader);
            HighPixelEffects.installCamera(classLoader);
            TiltShiftCapture.installCamera(classLoader);
            SeamlessBlurGuard.installCamera(classLoader);
            Log.guard("CameraLog", "camera log mirror", () -> CameraLogMirror.install(classLoader));
            MasterGrain.installCamera(classLoader);
            LegacyFilterPanel.installCamera(classLoader);
            GrPort.installCamera(classLoader);
            ViewfinderHdr.installCamera();
            ShutterSound.installCamera(classLoader);
            ModeStateSplit.installCamera(classLoader);
            VideoFilterHighSpec.installCamera(classLoader);
            NaturalMode.installCamera(classLoader);
            Unlock25mp.installCamera(classLoader);
            ModelSpoof.installCamera(classLoader);
            XpanWatermarkIsolation.installCamera(classLoader);
            XpanLivePhoto.installCamera(classLoader);
            XpanViewfinderClean.installCamera(classLoader);
            VideoWatermarkGuard.installCamera(classLoader);
            SoftLight.installCamera(classLoader);
            MasterLutSlots.installCamera(classLoader);
            MasterContrast.installCamera(classLoader);
        }
    }
}
