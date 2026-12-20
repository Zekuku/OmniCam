package local.jiege.hook.natural;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.Map;
import local.jiege.hook.common.Log;

/**
 * Temporary trace of the POP (retroCamera) film-filter frame chain — see docs/HANDOFF.md §8.9
 * (eleventh round). Marker: files/jiege/pop_trace. Everything here only logs; nothing is changed.
 *
 * <p>The chain that must work for a filtered viewfinder:
 * <pre>
 *   bo.h1.s (drawNormalPreview)
 *     → zf.u.effectProcess      → zf.u.g → TexturePreview.process (hg.b) → AbstractFilterSdk.drawFrame
 *     → zf.u.getOutputTexture   → the texture handed to the GL root
 * </pre>
 * The engine itself only exists after zf.u.C() → zf.g.run → zf.k.accept → TexturePreview.createEngine,
 * and its textures only exist after zf.u.I(flags, size) → zf.h.run → setSize/newTextures.
 */
final class PopTrace {
    private static final String TAG = "PopTrace";
    private static File marker;
    private static File readMarker;
    private static File openMarker;
    private static File noLutMarker;
    private static File goodLutMarker;
    private static File cycleMarker;
    private static File liveMarker;
    private static volatile Object processor;
    private static volatile Object preview;

    private PopTrace() {}

    static void install(ClassLoader classLoader, File traceMarker) {
        marker = traceMarker;
        readMarker = new File(traceMarker.getParentFile(), "pop_read");
        openMarker = new File(traceMarker.getParentFile(), "pop_open");
        noLutMarker = new File(traceMarker.getParentFile(), "pop_probe_nolut");
        goodLutMarker = new File(traceMarker.getParentFile(), "pop_probe_lut");
        cycleMarker = new File(traceMarker.getParentFile(), "pop_probe_cycle");
        liveMarker = new File(traceMarker.getParentFile(), "pop_live");
        wmMarker = new File(traceMarker.getParentFile(), "pop_wm");
        vendorFrame = new File(traceMarker.getParentFile(), "pop_vendor_frame");
        Log.guard(TAG, "meishe vendor", () -> hookMeishe(classLoader));
        Log.guard(TAG, "ipu process unit", () -> hookProcessUnit(classLoader));
        Log.guard(TAG, "livephoto", () -> hookLivePhoto(classLoader));
        Log.guard(TAG, "livephoto deep", () -> hookLivePhotoDeep(classLoader));
        Log.guard(TAG, "processor", () -> hookProcessor(classLoader));
        Log.guard(TAG, "filter preview", () -> hookPreview(classLoader));
        Log.guard(TAG, "filter sdk", () -> hookSdk(classLoader));
        Log.guard(TAG, "preview ui", () -> hookPreviewUi(classLoader));
        Log.guard(TAG, "view tree", () -> hookFilterChange(classLoader));
    }

    // ---------------------------------------------------------------- zf.u (EffectProcessImpl)

    private static void hookProcessor(ClassLoader classLoader) throws Throwable {
        // 7.006.424 renamed EffectProcessImpl: zf.u -> cg.p (same interface, all 41 fields and
        // 132 method names carried over; see artifacts/pop-port/round8-m4b/m47/classmap.md).
        Class<?> impl = XposedHelpers.findClass("cg.p", classLoader);
        XposedBridge.hookAllConstructors(impl, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                processor = param.thisObject;
            }
        });
        // Texture allocation path: createEngine(flags) and setSize(size) both post zf.h to the GL
        // thread, which is the only place that sizes + uploads the filter textures.
        safeHook(impl, "I", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "alloc " + join(param.args) + " glRoot=" + kind(field(param.thisObject, "s"))
                    + " " + previews(param.thisObject);
            }
        });
        safeHook(impl, "setSize", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "setSize " + join(param.args) + " " + previews(param.thisObject);
            }
        });
        safeHook(impl, "createEngine", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "createEngine flags=" + join(param.args) + " " + flags(param.thisObject);
            }
        });
        safeHook(impl, "destroyEngine", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "destroyEngine flags=" + join(param.args) + " " + flags(param.thisObject);
            }
        });
        safeHook(impl, "j", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "queueCreateEngines (j)";
            }
        });
        safeHook(impl, "effectProcess", new After(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "effectProcess -> " + param.getResult() + " " + flags(param.thisObject)
                    + " " + request(param.thisObject);
            }
        });
        safeHook(impl, "getOutputTexture", new After(1000) {
            @Override protected String describe(MethodHookParam param) {
                Object out = param.getResult();
                Object in = previewField("f");
                return "getOutputTexture(" + join(param.args) + ") -> " + tex(out) + " " + previews(param.thisObject)
                    + " | in " + tex(in) + " " + sample(in) + " -> out " + sample(out);
            }
        });
        // Capture side: the still is rendered from the effect texture, so a black texture here is the
        // same failure as a black viewfinder. Marker files/jiege/pop_read enables the GL read-back.
        safeHook(impl, "captureEffectPreview", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "captureEffectPreview " + join(param.args) + " -> " + tex(param.getResult())
                    + " " + sample(param.getResult());
            }
        });
        safeHook(impl, "captureOriginPreview", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "captureOriginPreview " + join(param.args) + " -> " + tex(param.getResult())
                    + " " + sample(param.getResult());
            }
        });
        safeHook(impl, "capturePreviewTexture", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "capturePreviewTexture " + join(param.args) + " -> " + tex(param.getResult())
                    + " " + sample(param.getResult());
            }
        });
    }

    private static void safeHook(Class<?> type, String name, XC_MethodHook hook) {
        try {
            XposedBridge.hookAllMethods(type, name, hook);
        } catch (Throwable error) {
            Log.e(TAG, "hook " + type.getSimpleName() + "." + name + " failed", error);
        }
    }

    // ---------------------------------------------------------------- hg.b (FilterTexturePreview)

    private static void hookPreview(ClassLoader classLoader) throws Throwable {
        Class<?> type = XposedHelpers.findClass("hg.b", classLoader);
        XposedBridge.hookAllConstructors(type, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                preview = param.thisObject;
                Log.i(TAG, "preview created @" + hex(param.thisObject) + " " + state(param.thisObject));
            }
        });
        safeHook(type, "canProcess", new After(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "canProcess -> " + param.getResult() + " " + state(param.thisObject);
            }
        });
        safeHook(type, "process", new After(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "process -> " + param.getResult() + " " + frame(param.args[0])
                    + " " + state(param.thisObject);
            }
        });
        safeHook(type, "newTextures", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "newTextures " + state(param.thisObject);
            }
        });
        // preInit: the only place that calls AbstractFilterSdk.init on this preview.
        safeHook(type, "d", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "preInit " + state(param.thisObject);
            }
        });
        // g() hands the renderer the job that inserts preInit into the draw queue.
        safeHook(type, "g", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "draw job requested -> " + kind(param.getResult());
            }
        });
        safeHook(type, "setSize", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "preview setSize " + join(param.args);
            }
        });
    }

    // ------------------------------------------------------- AbstractFilterSdk (Ipu / Anc engine)

    private static void hookSdk(ClassLoader classLoader) {
        // AbstractFilterSdk declares init / drawFrame / drawFrameWithVignette abstract, so Xposed
        // refuses to hook them ("Cannot hook abstract methods") and the base-class hooks never
        // fired. 7.006.424 has exactly two concrete engines; hook both of them and let kind()
        // name the one a frame actually went through.
        sdkEngine(classLoader, "com.oplus.camera.filter.ipu.IpuFilterSdk", true);
        sdkEngine(classLoader, "com.oplus.camera.filter.anc.AncFilterSdk", false);
    }

    private static void sdkEngine(ClassLoader classLoader, String name, boolean detail) {
        Class<?> type;
        try {
            type = XposedHelpers.findClass(name, classLoader);
        } catch (Throwable missing) {
            Log.e(TAG, "filter sdk " + name + " unavailable", missing);
            return;
        }
        safeHook(type, "init", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "sdk " + kind(param.thisObject) + " init " + join(param.args) + " inited="
                    + call(param.thisObject, "isInited");
            }
        });
        safeHook(type, "setInputTexture", new After(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "sdk " + kind(param.thisObject) + " input=" + join(param.args);
            }
        });
        safeHook(type, "setOutputTexture", new After(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "sdk " + kind(param.thisObject) + " output=" + join(param.args);
            }
        });
        safeHook(type, "drawFrame", new Before(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "ipu drawFrame " + (detail ? ipuState(param.thisObject) : sdkState(param.thisObject));
            }
        });
        safeHook(type, "drawFrameWithVignette", new Before(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "ipu drawFrameWithVignette "
                    + (detail ? ipuState(param.thisObject) : sdkState(param.thisObject));
            }
        });
    }

    private static void hookPreviewUi(ClassLoader classLoader) throws Throwable {
        // tq.b1 is still a 7.006.120 name and is not mapped yet; keep it optional so the renderer
        // hooks below still install (a missing class used to abort this whole group).
        try {
            Class<?> type = XposedHelpers.findClass("tq.b1", classLoader);
            safeHook(type, "Ph", new After(1000) {
                @Override protected String describe(MethodHookParam param) {
                    return "CameraPreviewUI.Ph -> " + param.getResult();
                }
            });
        } catch (Throwable missing) {
            Log.optional(TAG, "preview ui tq.b1", missing);
        }
        // co.l (PreviewRenderer) job queue: E0 tries to run a job inline, D0 queues it.
        Class<?> renderer = XposedHelpers.findClass("co.l", classLoader);
        safeHook(renderer, "E0", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "renderer run-job " + kind(param.args[0]) + " -> " + param.getResult();
            }
        });
        safeHook(renderer, "D0", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "renderer queue-job " + kind(param.args[0]);
            }
        });
    }

    /** After the filter type changes, dump the view tree once: is anything covering the GL view? */
    private static void hookFilterChange(ClassLoader classLoader) throws Throwable {
        Class<?> type = XposedHelpers.findClass("hg.b", classLoader);
        safeHook(type, "onFilterTypeChanged", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!marker.exists()) return;
                Log.i(TAG, "filter type -> " + join(param.args));
                final Activity activity = NaturalMode.popActivity();
                if (activity == null) {
                    Log.i(TAG, "view tree skipped: no activity");
                    return;
                }
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    () -> dumpViews(activity), 1200);
            }
        });
    }

    /**
     * The IPU process unit is the last app-side link: it receives the parameter object that
     * FilterIpuAdapter built and hands the textures to meicam. The app never calls
     * FilterProcessParameter.setFilterOpen, so filter_open reaches meicam as false even when a
     * filter name is set — force it while files/jiege/pop_open exists, which is also the experiment.
     */
    private static void hookProcessUnit(ClassLoader classLoader) throws Throwable {
        Class<?> unit = XposedHelpers.findClass(
            "com.oplus.ocs.camera.ipuapi.process.filter.FilterProcessUnit", classLoader);
        safeHook(unit, "processImage", new XC_MethodHook() {
            private long lastAt;

            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (marker == null || !marker.exists()) return;
                Object parameter = param.args.length > 0 ? param.args[0] : null;
                if (parameter == null) return;
                String name = String.valueOf(call(parameter, "getFilterName"));
                boolean open = Boolean.TRUE.equals(call(parameter, "getFilterOpen"));
                if (openMarker != null && openMarker.exists()
                    && name != null && !name.isEmpty() && !"default".equals(name)) {
                    try {
                        XposedHelpers.callMethod(parameter, "setFilterOpen", true);
                    } catch (Throwable error) {
                        Log.e(TAG, "setFilterOpen failed", error);
                    }
                }
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastAt < 1000) return;
                lastAt = now;
                Log.i(TAG, "ipu processImage name=" + name + " open=" + open
                    + " type=" + call(parameter, "getProcessType")
                    + " " + call(parameter, "getWidth") + "x" + call(parameter, "getHeight")
                    + " in=" + call(parameter, "getInTexture") + " out=" + call(parameter, "getOutTexture")
                    + " fmt=" + call(parameter, "getTextureFormat") + "/"
                    + call(parameter, "getTextureDataSpace")
                    + " target=" + call(parameter, "getTextureTarget")
                    + " intensity=" + call(parameter, "getIntensity")
                    + " soft=" + call(parameter, "getSoftLightType")
                    + " mode=" + call(parameter, "getCaptureMode")
                    + " config=" + (param.args.length > 1 ? param.args[1] : null));
            }
        });
    }

    /**
     * The vendor half: MeisheFilterSdk decides whether to draw at all (isMeisheReady) and hands the
     * textures to the meicam render core (MeisheRender.render*). Logging both sides says whether a
     * black output texture comes from an early return or from the render itself.
     */
    private static void hookMeishe(ClassLoader classLoader) throws Throwable {
        Class<?> sdk = XposedHelpers.findClass(
            "com.oplus.ocs.camera.ipusdk.processunit.filter.vendorsdk.meicam.MeisheFilterSdk", classLoader);
        safeHook(sdk, "isMeisheReady", new After(3000) {
            @Override protected String describe(MethodHookParam param) {
                return "meishe ready -> " + param.getResult();
            }
        });
        safeHook(sdk, "drawFrame", new Before(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "meishe drawFrame " + meisheState(param.thisObject);
            }
        });
        safeHook(sdk, "drawFrameWithVignette", new Before(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "meishe drawFrameWithVignette " + meisheState(param.thisObject);
            }
        });
        Class<?> render = XposedHelpers.findClass("com.meicam.effect.oppo.MeisheRender", classLoader);
        // Isolation experiment, driven by live markers so one user round can try several variants:
        //   pop_probe_nolut  → no LUT at all (meicam should just copy input to output)
        //   pop_probe_lut    → replace the retro LUT list with one known-good LUT, no grain
        safeHook(render, "renderVideoEffectWithHdr", new Before(0) {
            private String last;

            @Override protected String describe(MethodHookParam param) {
                if (param.args.length == 0) return "meishe hdr probe: no param";
                String text = applyProbe(param.args[0]);
                if (text.equals(last)) return null;
                last = text;
                return "meishe hdr probe " + text;
            }
        });
        safeHook(render, "renderVideoEffectWithSMsEffectParam", new Before(0) {
            private String last;

            @Override protected String describe(MethodHookParam param) {
                if (param.args.length == 0) return "meishe sdr probe: no param";
                Object parameter = null;
                for (Object arg : param.args) {
                    if (arg != null && arg.getClass().getName().endsWith("SMsEffectParam")) parameter = arg;
                }
                if (parameter == null) return "meishe sdr probe: no param";
                String text = applyProbe(parameter);
                if (text.equals(last)) return null;
                last = text;
                return "meishe sdr probe " + text;
            }
        });
        safeHook(render, "renderVideoEffectWithHdr", new Before(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "meishe render(param) " + join(param.args) + " " + effectParam(param.args);
            }
        });
        safeHook(render, "renderVideoEffectWithHdr", new Before(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "meishe render(hdr) in=" + textureInfo(param.args.length > 1 ? param.args[1] : null)
                    + " out=" + textureInfo(param.args.length > 2 ? param.args[2] : null)
                    + " " + effectParam(param.args);
            }
        });
        safeHook(render, "renderVideoEffect", new Before(1000) {
            @Override protected String describe(MethodHookParam param) {
                return "meishe renderVideoEffect " + join(param.args);
            }
        });
        // The boolean the native render hands back is the ground truth: false = nothing was drawn.
        Class<?> utils = XposedHelpers.findClass("com.meicam.effect.sdk.MsEffectSdkContextUtils", classLoader);
        safeHook(utils, "RenderEffectWithHdrTexture", new After(0) {
            @Override protected String describe(MethodHookParam param) {
                return "meicam RenderEffectWithHdrTexture -> " + param.getResult();
            }
        });
        safeHook(utils, "RenderEffectWithTexture", new After(0) {
            @Override protected String describe(MethodHookParam param) {
                return "meicam RenderEffectWithTexture -> " + param.getResult() + " " + join(param.args);
            }
        });
        // meicam keeps its own EGL drawer: log the context it creates and the one current here.
        Class<?> drawer = XposedHelpers.findClass("com.meicam.effect.librenderbase.GLDrawer", classLoader);
        safeHook(drawer, "createEglContext", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "meicam createEglContext -> " + param.getResult()
                    + " current=" + android.opengl.EGL14.eglGetCurrentContext();
            }
        });
        safeHook(render, "addPrefixAndJoin", new After() {
            @Override protected String describe(MethodHookParam param) {
                return "meicam lut path " + join(param.args) + " -> " + param.getResult();
            }
        });
    }

    /**
     * Rotates through the isolation variants by itself (120 frames ≈ 4 s each) so one user action
     * plus a short wait covers every case; markers still override.
     */
    private static int probePhase;
    private static int probeTicks;

    private static String applyProbe(Object parameter) {
        if (cycleMarker == null || !cycleMarker.exists()) return "off";
        probeTicks++;
        if (probeTicks % 120 == 0) {
            probePhase = (probePhase + 1) % 3;
            Log.i(TAG, "meishe probe phase -> " + probeName());
        }
        try {
            if (probePhase == 1 || (noLutMarker != null && noLutMarker.exists())) {
                XposedHelpers.setBooleanField(parameter, "lutEnable", false);
                XposedHelpers.setBooleanField(parameter, "grainEnable", false);
                return "noLut";
            }
            if (probePhase == 2 || (goodLutMarker != null && goodLutMarker.exists())) {
                XposedHelpers.setObjectField(parameter, "lutFilePath", "polaroid_sdr.mslut");
                XposedHelpers.setBooleanField(parameter, "lutEnable", true);
                XposedHelpers.setBooleanField(parameter, "grainEnable", false);
                return "goodLut";
            }
        } catch (Throwable error) {
            return "probe failed: " + error;
        }
        return "off";
    }

    private static String probeName() {
        return probePhase == 0 ? "off" : probePhase == 1 ? "noLut" : "goodLut";
    }

    /**
     * Livephoto video side: Oh.d4 is the video processor that muxes the short clip. Counting the
     * frames it receives per capture says whether the clip is lost before it (no frames arrive) or
     * after (frames arrive but the muxer fails, "videoFrameCount is 0").
     */
    private static int liveFrames;
    private static int pipelineFrames;
    private static long liveStartedAt;

    private static void hookLivePhoto(ClassLoader classLoader) throws Throwable {
        // Encoder side: q8 prepares the video codec from a MediaFormat, so its width/height decide
        // the clip size. Log it next to the pipeline's own idea of the size (mh.b0 / oh.n3).
        // 7.006.424: mh.b0 -> qh.y (the clip encoder; q8/w8/v8 and the X0/Y0 sizes kept their names).
        Class<?> encoder = XposedHelpers.findClass("qh.y", classLoader);
        // Experiment (marker files/jiege/pop_live): the clip codec is prepared with a size that does
        // not match the preview for some filters (Inst: 1920x1680 vs preview 1920x1440), and then no
        // frame ever reaches the muxer. Force the codec to the preview size of this session.
        safeHook(encoder, "q8", new Before(0) {
            @Override protected String describe(MethodHookParam param) {
                if (liveMarker == null || !liveMarker.exists()) return null;
                Object size = field(param.thisObject, "X0");
                if (size == null) return "video codec: no preview size";
                int width, height;
                try {
                    width = (Integer) XposedHelpers.callMethod(size, "getWidth");
                    height = (Integer) XposedHelpers.callMethod(size, "getHeight");
                } catch (Throwable error) {
                    return "video codec: size " + error;
                }
                if (width <= 0 || height <= 0) return "video codec: empty size";
                for (Object arg : param.args) {
                    if (arg instanceof android.media.MediaFormat) {
                        android.media.MediaFormat format = (android.media.MediaFormat) arg;
                        format.setInteger("width", width);
                        format.setInteger("height", height);
                    }
                }
                return "video codec forced to " + width + "x" + height;
            }
        });
        safeHook(encoder, "q8", new Before(0) {
            @Override protected String describe(MethodHookParam param) {
                String size = "?";
                for (Object arg : param.args) {
                    if (arg instanceof android.media.MediaFormat) {
                        android.media.MediaFormat format = (android.media.MediaFormat) arg;
                        try {
                            size = format.getInteger("width") + "x" + format.getInteger("height")
                                + " " + format;
                        } catch (Throwable ignored) {
                            size = "no-size";
                        }
                    }
                }
                return "video codec " + size;
            }
        });
        // Frames that reach the video renderer, per capture.
        // 7.006.424: oh.n3 -> sh.j3 (video pipeline).
        Class<?> pipeline = XposedHelpers.findClass("sh.j3", classLoader);
        safeHook(pipeline, "E", new After(0) {
            @Override protected String describe(MethodHookParam param) {
                pipelineFrames++;
                return null;
            }
        });
        safeHook(pipeline, "K", new Before(0) {
            @Override protected String describe(MethodHookParam param) {
                return "video pipeline surface size " + join(param.args);
            }
        });

        // 7.006.424: oh.d4 -> sh.e4 (video processor); W7/d8/h8 kept their names, the per-frame
        // counter n0(Ljh/c;)V became Y(Lnh/c;)V.
        Class<?> processor = XposedHelpers.findClass("sh.e4", classLoader);
        safeHook(processor, "W7", new After(0) {
            @Override protected String describe(MethodHookParam param) {
                liveFrames = 0;
                pipelineFrames = 0;
                liveStartedAt = android.os.SystemClock.elapsedRealtime();
                return "live start " + kind(param.args[0]);
            }
        });
        safeHook(processor, "Y", new After(0) {
            @Override protected String describe(MethodHookParam param) {
                liveFrames++;
                return null;
            }
        });
        safeHook(processor, "d8", new After(0) {
            @Override protected String describe(MethodHookParam param) {
                long ms = liveStartedAt == 0 ? -1 : android.os.SystemClock.elapsedRealtime() - liveStartedAt;
                return "live stop encoder=" + liveFrames + " pipeline=" + pipelineFrames
                    + " in " + ms + " ms";
            }
        });
        safeHook(processor, "e8", new After(0) {
            @Override protected String describe(MethodHookParam param) {
                return null;
            }
        });
    }

    // --------------------------------------------- livephoto: encoder -> muxer (video track only)

    private static int videoOut;
    private static int subVideoOut;
    private static int drawFrames;
    private static int renderFrames;
    private static int videoDataFrames;
    private static int readDataRuns;
    private static final ThreadLocal<Boolean> popSize = new ThreadLocal<>();
    private static File wmMarker;
    /** Experiment: let the camera's own PLD watermark build the frame (Muse's path). */
    private static File vendorFrame;
    private static final String PLD_DIR =
        "/data/user/0/com.oplus.camera/files/pop_port/pld_watermark/pld";

    /**
     * Where the livephoto clip is lost. The chain is
     * <pre>
     *   oh.n3 (VideoEffectPipeline) draws into the encoder surface
     *     -> mh.b0$b.onOutputBufferAvailable (codec frame out)
     *     -> oh.e2.m(MediaFormatEventMessage) / oh.d4$b.f() (muxer start)
     *     -> oh.d4.c8 (videoFrameCount++)
     * </pre>
     * Every link is counted here so one Inst shot and one CCD shot say which one is missing.
     */
    private static void hookLivePhotoDeep(ClassLoader classLoader) throws Throwable {
        // POP: the live clip must use the same aspect as the still (3:4), not the 3:2 one the
        // camera derives from the watermarked-photo path. The whole chain hangs off one Size:
        //   oh.y1.Q0 (set in oh.y1.w1) -> oh.e2's e2.j -> mh.b0$c.d -> mh.b0.q8 MediaFormat
        //   -> VideoEffectPipeline.init outputWidth/Height
        // so rewriting Q0 before oh.e2 is constructed fixes encoder and renderer together (editing
        // only the MediaFormat is what produced the all-zero-frame experiment in round 17).
        // 7.006.424: oh.e2 -> sh.w1 (live session). Same 38 fields; the presenter is sh.r1 and the
        // clip target size lives in S0 (the old Q0, see classmap.md §二-4).
        Class<?> e2Class = XposedHelpers.findClass("sh.w1", classLoader);
        XposedBridge.hookAllConstructors(e2Class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    Object presenter = null;
                    for (Object arg : param.args) {
                        if (arg == null) continue;
                        try {
                            XposedHelpers.findField(arg.getClass(), "S0");
                            presenter = arg;
                        } catch (Throwable ignored) {
                            // not the presenter
                        }
                    }
                    if (presenter == null) return;
                    if (vendorFrame != null && vendorFrame.exists()) return;
                    Object mode = call(presenter, "getCameraMode");
                    Object size = field(presenter, "S0");
                    if (!"retroCamera".equals(mode) || !(size instanceof android.util.Size)) return;
                    android.util.Size current = (android.util.Size) size;
                    int shortSide = Math.min(current.getWidth(), current.getHeight());
                    int longSide = Math.max(current.getWidth(), current.getHeight());
                    int targetLong = Math.round(shortSide * 4f / 3f);
                    boolean portrait = current.getHeight() > current.getWidth();
                    android.util.Size fixed = portrait
                        ? new android.util.Size(shortSide, targetLong)
                        : new android.util.Size(targetLong, shortSide);
                    if (fixed.equals(current)) return;
                    XposedHelpers.setObjectField(presenter, "S0", fixed);
                    Log.i(TAG, "POP livephoto video size " + current + " -> " + fixed + " (4:3)");
                } catch (Throwable error) {
                    Log.e(TAG, "POP livephoto video size fix failed", error);
                }
            }
        });

        // POP: no normal camera watermark baked into the live clip. mh.b0.<init> already compares
        // the mode name ("retroCamera") before computing the flag through pl.b.r(), so clearing U0
        // after construction only affects POP.
        Class<?> encoderClass = XposedHelpers.findClass("qh.y", classLoader);
        XposedBridge.hookAllConstructors(encoderClass, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                String mode = null;
                for (Object arg : param.args) {
                    if (arg instanceof String) mode = (String) arg;
                }
                if (!"retroCamera".equals(mode)) return;
                if (vendorFrame != null && vendorFrame.exists()) {
                    Log.i(TAG, "POP: vendor frame experiment, keeping the watermark flag");
                    return;
                }
                try {
                    XposedHelpers.setBooleanField(param.thisObject, "U0", false);
                    Log.i(TAG, "POP: watermark flag cleared on the livephoto video encoder");
                } catch (Throwable error) {
                    Log.e(TAG, "POP: clear watermark flag failed", error);
                }
            }
        });

        // The livephoto clip must keep the still's 4:3 canvas: oh.y1.H1 expands it through
        // WatermarkProcessUnit.calculateFinalSize() with the watermark JSON, which POP never draws.
        // 7.006.424: oh.y1 -> sh.r1 (live presenter).
        Class<?> livephotoClass = XposedHelpers.findClass("sh.r1", classLoader);
        Class<?> watermarkUnit = XposedHelpers.findClass(
            "com.oplus.ocs.camera.ipuapi.process.watermark.WatermarkProcessUnit", classLoader);
        // 424 renamed H1 -> J1 and added a boolean parameter.
        XposedBridge.hookAllMethods(livephotoClass, "J1", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                popSize.set("retroCamera".equals(String.valueOf(call(param.thisObject, "getCameraMode"))));
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                boolean pop = Boolean.TRUE.equals(popSize.get());
                popSize.remove();
                if (!pop) return;
                Object result = param.getResult();
                if (!(result instanceof Object[])) return;
                // Experiment (POP + real filter): with the base filter the clip encoder gets
                // COLOR_FormatYUV420Flexible (buffer input, the vendor queue path) and records;
                // with a real LUT it gets COLOR_FormatSurface, where sendBufferToCodec runs out of
                // buffer indices ("index is null") and no frame reaches the muxer. Force the
                // flexible-buffer format on every POP capture so both paths record the same way.
                StringBuilder sb = new StringBuilder();
                for (Object format : (Object[]) result) {
                    if (format instanceof android.media.MediaFormat) {
                        android.media.MediaFormat media = (android.media.MediaFormat) format;
                        media.setInteger("color-format", 0x7f420888);
                        sb.append(' ').append(media.getInteger("width")).append('x')
                            .append(media.getInteger("height"));
                    }
                }
                Log.i(TAG, "POP livephoto codec sizes (yuv buffer forced):" + sb);
            }
        });
        XposedBridge.hookAllMethods(watermarkUnit, "calculateFinalSize", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (vendorFrame != null && vendorFrame.exists()) return;
                if (!Boolean.TRUE.equals(popSize.get())) return;
                param.setResult(param.args[0]);
            }
        });

        // The vendor's dispatch gate (oh.e2.m) drops the format message of the 8:7 / portrait codec
        // set, and for the Polaroid filter the main video message never even reaches it. Feed the
        // capture handle straight from the codec callback instead.
        // 7.006.424: mh.b0$b -> qh.y$b; onOutputFormatChanged kept its name.
        Class<?> codecCallback = XposedHelpers.findClass("qh.y$b", classLoader);
        XposedBridge.hookAllMethods(codecCallback, "onOutputFormatChanged", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                try {
                    dispatchCodecFormat(param);
                } catch (Throwable error) {
                    Log.e(TAG, "codec format dispatch failed", error);
                }
            }
        });
        Class<?> bus = XposedHelpers.findClass("sh.w1", classLoader);
        // 424 shifted the method numbers by one: the vendor dispatch gate m() is now l().
        XposedBridge.hookAllMethods(bus, "l", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                try {
                    redispatchFormat(param);
                } catch (Throwable error) {
                    Log.e(TAG, "format re-dispatch failed", error);
                }
            }
        });

        // Watermark chain probes (marker gated): where does the Polaroid frame stop?
        Log.optionalGuard(TAG, "watermark chain", () -> {
            Class<?> model = XposedHelpers.findClass("ql.h", classLoader);
            safeHook(model, "G", new After(0) {
                @Override protected String describe(MethodHookParam param) {
                    return "wm G(mode=" + param.args[0] + ", filter=" + param.args[1] + ") -> "
                        + param.getResult();
                }
            });
            safeHook(model, "F", new After(0) {
                @Override protected String describe(MethodHookParam param) {
                    return "wm F(build bitmap) -> " + kind(param.getResult());
                }
            });
            Class<?> reader = XposedHelpers.findClass(
                "com.oplus.ocs.ipu.watermark.masterwatermark.MasterWatermarkJsonReader", classLoader);
            safeHook(reader, "getTargetDir", new After(0) {
                @Override protected String describe(MethodHookParam param) {
                    return "wm getTargetDir(" + kind(param.args[0]) + ") -> " + param.getResult();
                }
            });
            for (String name : new String[] {"readJson", "read", "parseJson", "loadJson"}) {
                safeHook(reader, name, new After(0) {
                    @Override protected String describe(MethodHookParam param) {
                        return "wm reader " + param.method.getName() + " -> " + kind(param.getResult());
                    }
                });
            }
            // Is the standard capture step even reached for POP? It is the only caller of
            // ql.h.l (addCaptureWatermarkParam) in a normal shot.
            Class<?> step = XposedHelpers.findClass("com.oplus.camera.module.processor.captureprocessor.CaptureProcessor$k", classLoader);
            safeHook(step, "o", new Before(0) {
                @Override protected String describe(MethodHookParam param) {
                    return "wm CaptureProcessor$k.o entered (map=" + kind(param.args[0]) + ")";
                }
            });
            safeHook(step, "o", new After(0) {
                @Override protected String describe(MethodHookParam param) {
                    return "wm CaptureProcessor$k.o -> " + kind(param.getResult());
                }
            });

            // Where does watermark_style_id come from? Dump the qt/g (watermark yuv info) that
            // addCaptureWatermarkParam works on, plus the watermark type helper it calls.
            XposedBridge.hookAllMethods(model, "l", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (marker == null || !marker.exists()) return;
                    Object holder = param.args.length > 8 ? param.args[8] : null;
                    Object yuv = field(holder, "s");
                    if (yuv == null) return;
                    StringBuilder sb = new StringBuilder("wm yuv[");
                    for (String name : new String[] {"A", "B", "e", "X", "Y", "E0", "G0", "H0",
                        "L0", "Q", "d", "y"}) {
                        Object value = field(yuv, name);
                        if (value == null) continue;
                        String text = String.valueOf(value);
                        if (text.length() > 40) text = text.substring(0, 40) + "…";
                        sb.append(name).append('=').append(text).append(' ');
                    }
                    Log.i(TAG, sb.append(']').toString());
                }
            });
            safeHook(model, "x", new After(0) {
                @Override protected String describe(MethodHookParam param) {
                    return "wm type x(" + join(param.args) + ") -> " + param.getResult();
                }
            });

            // What does addCaptureWatermarkParam hand to APS? Normal vs POP differ here.
            XposedBridge.hookAllMethods(model, "l", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (marker == null || !marker.exists()) return;
                    Object result = param.getResult();
                    if (!(result instanceof android.os.Bundle)) return;
                    android.os.Bundle bundle = (android.os.Bundle) result;
                    StringBuilder sb = new StringBuilder("wm bundle[");
                    for (String key : bundle.keySet()) {
                        Object value = bundle.get(key);
                        String text = value instanceof android.util.Size ? value.toString()
                            : value instanceof Object[] ? "array" + ((Object[]) value).length
                            : String.valueOf(value);
                        if (text != null && text.length() > 40) text = text.substring(0, 40) + "…";
                        sb.append(key).append('=').append(text).append(' ');
                    }
                    Log.i(TAG, sb.append(']').toString());
                }
            });

            // One line per call, no dedupe: does POP even reach addCaptureWatermarkParam, and which
            // tag field carries the mode name?
            XposedBridge.hookAllMethods(model, "l", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (marker == null || !marker.exists()) return;
                    Object tag = param.args.length > 2 ? param.args[2] : null;
                    StringBuilder sb = new StringBuilder("wm addCaptureWatermarkParam# tag[");
                    for (String name : new String[] {"q", "b", "C", "M", "Q", "X", "Y", "Z", "d",
                        "m", "v", "w", "G", "H0", "Q0", "T0", "U0", "V0", "W0", "X1", "y1"}) {
                        Object value = field(tag, name);
                        if (value instanceof String && ((String) value).length() < 24) {
                            sb.append(name).append('=').append(value).append(' ');
                        }
                    }
                    Log.i(TAG, sb.append(']').toString());
                }
            });


        });   // Log.guard("watermark chain")
    }         // hookLivePhotoDeep

    // ------------------------------------------------------- livephoto format re-dispatch (fix)

    /** Re-delivers the MediaFormatEventMessages that oh.e2.m drops because of its orientation gate. */
    private static void redispatchFormat(XC_MethodHook.MethodHookParam param) {
        Object message = param.args.length > 0 ? param.args[0] : null;
        if (message == null) return;
        Object encoder = field(param.thisObject, "o");
        Object processor = field(param.thisObject, "p");
        Object audio = field(field(param.thisObject, "e"), "q");
        Object subscribers = field(param.thisObject, "i");
        if (encoder == null || processor == null || !(subscribers instanceof java.util.Set)) return;
        int first = intField(message, "d");
        for (int orientation : new int[] {first, 0, 1}) {
            Object video;
            Object subVideo;
            try {
                video = XposedHelpers.callMethod(encoder, "w8", orientation, false);
                subVideo = XposedHelpers.callMethod(encoder, "w8", orientation, true);
            } catch (Throwable error) {
                continue;
            }
            if (video == null || subVideo == null) continue;
            StringBuilder sb = new StringBuilder();
            for (Object member : (java.util.Set<?>) subscribers) {
                Object reported = XposedHelpers.callMethod(encoder, "v8",
                    Integer.valueOf(member.hashCode()));
                if (reported instanceof Integer && ((Integer) reported) == orientation) continue;
                XposedHelpers.callMethod(processor, "h8", member, audio, video, subVideo);
                sb.append(" #").append(Integer.toHexString(member.hashCode()))
                    .append("(reported=").append(reported).append(" msg=").append(first).append(')');
            }
            if (sb.length() > 0) {
                Log.i(TAG, "livephoto re-dispatch" + sb + " audio=" + safeFormat(audio)
                    + " video=" + safeFormat(video) + " sub=" + safeFormat(subVideo));
                return;
            }
        }
    }

    /** Feeds oh.d4.h8 straight from mh.b0$b.onOutputFormatChanged, bypassing the unreliable bus. */
    private static void dispatchCodecFormat(XC_MethodHook.MethodHookParam param) {
        Object callback = param.thisObject;
        Object encoder = field(callback, "g");
        Object bus = field(encoder, "P");
        if (bus == null) return;
        Object processor = field(bus, "p");
        Object subscribers = field(bus, "i");
        if (processor == null || !(subscribers instanceof java.util.Set)) return;
        Object audio = field(field(bus, "e"), "q");
        int orientation = intField(callback, "e");
        Object video;
        Object subVideo;
        try {
            video = XposedHelpers.callMethod(encoder, "w8", orientation, false);
            subVideo = XposedHelpers.callMethod(encoder, "w8", orientation, true);
        } catch (Throwable error) {
            return;
        }
        if (video == null || subVideo == null) {
            Log.i(TAG, "codec dispatch skip orientation=" + orientation
                + " video=" + safeFormat(video) + " sub=" + safeFormat(subVideo));
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (Object member : (java.util.Set<?>) subscribers) {
            Object reported = XposedHelpers.callMethod(encoder, "v8",
                Integer.valueOf(member.hashCode()));
            if (reported instanceof Integer && ((Integer) reported) == orientation) continue;
            XposedHelpers.callMethod(processor, "h8", member, audio, video, subVideo);
            sb.append(" #").append(Integer.toHexString(member.hashCode()))
                .append("(reported=").append(reported).append(" orientation=").append(orientation)
                .append(')');
        }
        if (sb.length() > 0) {
            Log.i(TAG, "livephoto codec dispatch" + sb + " audio=" + safeFormat(audio)
                + " video=" + safeFormat(video) + " sub=" + safeFormat(subVideo));
        }
    }

    private static String safeFormat(Object format) {
        try {
            return fmt(format);
        } catch (Throwable error) {
            return "?" + (format == null ? "null" : format.getClass().getSimpleName());
        }
    }

    /** The camera mode currently selected, read from the app's own data store. */
    private static String currentMode() {
        try {
            local.jiege.hook.common.Symbols symbols = local.jiege.hook.common.Symbols.get();
            Object key = local.jiege.hook.common.DataStore.key(symbols, "Keys.cameraMode",
                "pref_camera_mode_key");
            Object mode = local.jiege.hook.common.DataStore.get(symbols,
                PopTrace.class.getClassLoader(), key, "common");
            return mode instanceof String ? (String) mode : null;
        } catch (Throwable error) {
            return null;
        }
    }

    private static String mediaFormat(Object format) {
        if (!(format instanceof android.media.MediaFormat)) return "format=-";
        android.media.MediaFormat value = (android.media.MediaFormat) format;
        try {
            return value.getInteger("width") + "x" + value.getInteger("height")
                + " " + value.getString("mime");
        } catch (Throwable error) {
            return "format?" + error;
        }
    }

    private static String fmt(Object format) {
        return format == null ? "null" : mediaFormat(format);
    }

    private static long longField(Object target, String name) {
        if (target == null) return -1;
        try {
            return XposedHelpers.getLongField(target, name);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** SMsGPUTextureInfo: textureId / width / height / fmt / colorPrimaries / colorTransfer. */
    private static String textureInfo(Object info) {
        if (info == null) return "null";
        return "{" + n(info, "textureId") + " " + n(info, "width") + "x" + n(info, "height")
            + " fmt=" + n(info, "fmt") + " prim=" + n(info, "colorPrimaries")
            + " xfer=" + n(info, "colorTransfer") + "}";
    }

    private static String meisheState(Object sdk) {
        return "lut=" + field(sdk, "mLutPath")
            + " lutDir=" + staticField("com.meicam.effect.oppo.MeisheRender", "mLutDir")
            + " in=" + n(sdk, "mInSideTexture") + " out=" + n(sdk, "mOutSideTexture")
            + " " + n(sdk, "mWidth") + "x" + n(sdk, "mHeight")
            + " fmt=" + n(sdk, "mTextureFormat") + "/" + n(sdk, "mTextureDataSpace")
            + " inputInfo=" + textureInfo(field(sdk, "mInputInfo"))
            + " outputInfo=" + textureInfo(field(sdk, "mOutputInfo"));
    }

    /** SMsEffectParam (first argument that is one): lutEnable / lutFilePath / intensity / grain. */
    private static String effectParam(Object[] args) {
        if (args == null) return "param=-";
        for (Object arg : args) {
            if (arg != null && arg.getClass().getName().endsWith("SMsEffectParam")) {
                return "param[lut=" + b(arg, "lutEnable") + " " + field(arg, "lutFilePath")
                    + " second=" + field(arg, "secondLutFilePath")
                    + " intensity=" + single(arg, "intensity")
                    + " grain=" + b(arg, "grainEnable") + "/" + single(arg, "grainAmount")
                    + " vignette=" + b(arg, "vignetteEnable") + "]";
            }
        }
        return "param=-";
    }

    private static String single(Object target, String name) {
        try {
            return String.valueOf(XposedHelpers.getFloatField(target, name));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static void dumpViews(Activity activity) {
        try {
            View root = activity.getWindow().getDecorView();
            StringBuilder sb = new StringBuilder("view tree:");
            walk(root, 0, sb);
            Log.i(TAG, sb.toString());
        } catch (Throwable error) {
            Log.e(TAG, "view tree failed", error);
        }
    }

    private static void walk(View view, int depth, StringBuilder sb) {
        if (view == null || depth > 7) return;
        sb.append(" | ");
        for (int i = 0; i < depth; i++) sb.append("..");
        sb.append(view.getClass().getSimpleName());
        try {
            int id = view.getId();
            sb.append('#').append(id == View.NO_ID ? "-" : view.getResources().getResourceEntryName(id));
        } catch (Throwable ignored) {
            sb.append("#?");
        }
        sb.append(vis(view.getVisibility()));
        if (view.getAlpha() != 1f) sb.append(" a=").append(view.getAlpha());
        sb.append(' ').append(view.getWidth()).append('x').append(view.getHeight());
        sb.append('@').append(view.getLeft()).append(',').append(view.getTop());
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) walk(group.getChildAt(i), depth + 1, sb);
        }
    }

    private static String vis(int visibility) {
        return visibility == View.VISIBLE ? "" : visibility == View.INVISIBLE ? "(invis)" : "(gone)";
    }

    // ------------------------------------------------------------------------------- formatting

    private abstract static class After extends XC_MethodHook {
        private final long gap;
        private long lastAt;
        private String last;

        After() { this(0); }
        After(long gap) { this.gap = gap; }

        protected abstract String describe(XC_MethodHook.MethodHookParam param);

        @Override protected void afterHookedMethod(XC_MethodHook.MethodHookParam param) {
            log(param);
        }

        void log(XC_MethodHook.MethodHookParam param) {
            if (marker == null || !marker.exists()) return;
            long now = android.os.SystemClock.elapsedRealtime();
            if (gap > 0 && now - lastAt < gap) return;
            String text;
            try {
                text = describe(param);
            } catch (Throwable error) {
                text = "describe failed: " + error;
            }
            if (text == null) return;          // counters return null: they only tally
            if (gap == 0 && text.equals(last)) return;
            lastAt = now;
            last = text;
            Log.i(TAG, text);
        }
    }

    private abstract static class Before extends XC_MethodHook {
        private final long gap;
        private long lastAt;

        Before(long gap) { this.gap = gap; }

        protected abstract String describe(XC_MethodHook.MethodHookParam param);

        @Override protected void beforeHookedMethod(XC_MethodHook.MethodHookParam param) {
            if (marker == null || !marker.exists()) return;
            long now = android.os.SystemClock.elapsedRealtime();
            if (gap > 0 && now - lastAt < gap) return;
            lastAt = now;
            try {
                String text = describe(param);
                if (text != null) Log.i(TAG, text);
            } catch (Throwable error) {
                Log.e(TAG, "describe failed", error);
            }
        }
    }

    /** gl/b: a = width, b = height, c = GL texture id (0 until z() uploaded it), d = 1 when inited. */
    private static String tex(Object texture) {
        if (texture == null) return "null";
        return n(texture, "c") + "(" + n(texture, "a") + "x" + n(texture, "b") + ")"
            + (eq(n(texture, "d"), "0") ? "" : "!");
    }

    private static String frame(Object info) {
        if (info == null) return "frame=null";
        return "frame " + n(info, "mWidth") + "x" + n(info, "mHeight")
            + " in=" + tex(field(info, "mInTexture"))
            + " out=" + tex(field(info, "mOutTexture"))
            + " ext=" + tex(field(info, "mExtTexture"))
            + " sub=" + tex(field(info, "mSubInTexture"))
            + " faceFlag=" + n(info, "mFaceProcessFlag")
            + " drop=" + b(info, "mbNeedDropFrame");
    }

    private static String state(Object target) {
        if (target == null) return "preview=null";
        Object sdk = call(target, "f");
        return "px@" + hex(target)
            + " " + n(target, "b") + "x" + n(target, "c")
            + " inited=" + b(target, "m")
            + " in=" + tex(field(target, "f"))
            + " out=" + tex(field(target, "g"))
            + " sdk=" + kind(sdk) + "(" + call(sdk, "isInited") + ")"
            + " names[x=" + field(target, "x")
            + " z=" + field(target, "z")
            + " v=" + field(target, "v")
            + " s=" + field(target, "s") + "]"
            + " open[o=" + b(target, "o") + " p=" + b(target, "p")
            + " q=" + b(target, "q") + " r=" + b(target, "r") + " w=" + b(target, "w") + "]";
    }

    private static String sdkState(Object sdk) {
        return "fmt=" + n(sdk, "mTextureFormat") + "/" + n(sdk, "mTextureDataSpace");
    }

    /** What IpuFilterSdk hands to FilterIpuAdapter.drawFrame on every frame. */
    private static String ipuState(Object sdk) {
        return "w=" + n(sdk, "mWidth") + " h=" + n(sdk, "mHeight")
            + " in=" + n(sdk, "mInId") + " out=" + n(sdk, "mOutId")
            + " fmt=" + n(sdk, "mTextureFormat") + "/" + n(sdk, "mTextureDataSpace")
            + " filter=" + field(sdk, "mFilterType") + " retro=" + field(sdk, "mRetroFilterType")
            + " mode=" + field(sdk, "mCaptureMode");
    }

    /**
     * Reads the centre 4x4 block of a GL texture, so a black preview can be told apart from a
     * preview that is fine but never composited. Only while files/jiege/pop_read exists, and every
     * piece of GL state it touches is restored.
     */
    private static String sample(Object texture) {
        if (texture == null) return "sample=-";
        if (readMarker == null || !readMarker.exists()) return "sample=off";
        int id = intField(texture, "c");
        int w = intField(texture, "a");
        int h = intField(texture, "b");
        if (id <= 0 || w <= 0 || h <= 0) return "sample=empty";
        int[] fbo = new int[1];
        int[] previous = new int[1];
        int[] viewport = new int[4];
        java.nio.ByteBuffer pixels = java.nio.ByteBuffer.allocateDirect(4 * 4 * 4)
            .order(java.nio.ByteOrder.nativeOrder());
        try {
            android.opengl.GLES20.glGetIntegerv(android.opengl.GLES20.GL_FRAMEBUFFER_BINDING, previous, 0);
            android.opengl.GLES20.glGetIntegerv(android.opengl.GLES20.GL_VIEWPORT, viewport, 0);
            android.opengl.GLES20.glGenFramebuffers(1, fbo, 0);
            android.opengl.GLES20.glBindFramebuffer(android.opengl.GLES20.GL_FRAMEBUFFER, fbo[0]);
            android.opengl.GLES20.glFramebufferTexture2D(android.opengl.GLES20.GL_FRAMEBUFFER,
                android.opengl.GLES20.GL_COLOR_ATTACHMENT0, android.opengl.GLES20.GL_TEXTURE_2D, id, 0);
            int status = android.opengl.GLES20.glCheckFramebufferStatus(
                android.opengl.GLES20.GL_FRAMEBUFFER);
            if (status != android.opengl.GLES20.GL_FRAMEBUFFER_COMPLETE) return "sample=fbo" + status;
            android.opengl.GLES20.glReadPixels(w / 2, h / 2, 4, 4, android.opengl.GLES20.GL_RGBA,
                android.opengl.GLES20.GL_UNSIGNED_BYTE, pixels);
            int r = 0, g = 0, b = 0, a = 0;
            for (int i = 0; i < 4 * 4; i++) {
                r += pixels.get(i * 4) & 0xff;
                g += pixels.get(i * 4 + 1) & 0xff;
                b += pixels.get(i * 4 + 2) & 0xff;
                a += pixels.get(i * 4 + 3) & 0xff;
            }
            return "sample=" + (r / 16) + "/" + (g / 16) + "/" + (b / 16) + " a" + (a / 16);
        } catch (Throwable error) {
            return "sample!" + error;
        } finally {
            try {
                android.opengl.GLES20.glBindFramebuffer(android.opengl.GLES20.GL_FRAMEBUFFER, previous[0]);
                android.opengl.GLES20.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
                if (fbo[0] != 0) android.opengl.GLES20.glDeleteFramebuffers(1, fbo, 0);
            } catch (Throwable ignored) {
                // nothing else we can do on the GL thread
            }
        }
    }

    private static int intField(Object target, String name) {
        try {
            return XposedHelpers.getIntField(target, name);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static Object previewField(String name) {
        return field(preview, name);
    }

    /** Static field of a class loaded in the camera process, or "?" when it is not there. */
    private static String staticField(String className, String name) {
        try {
            Class<?> type = Class.forName(className, false, PopTrace.class.getClassLoader());
            return String.valueOf(XposedHelpers.getStaticObjectField(type, name));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /** zf.a: booleans a..j == "this effect is on and can process", keyed by the effect flags. */
    private static String flags(Object impl) {
        if (impl == null) return "flags=?";
        Object a = field(impl, "G");
        StringBuilder sb = new StringBuilder("flags[");
        for (String name : new String[] {"a", "b", "c", "d", "e", "f", "g", "h", "i", "j"}) {
            sb.append(name).append('=').append(b(a, name));
        }
        Object f = field(impl, "H");
        sb.append("] fx[b=").append(n(f, "b")).append(" c=").append(b(f, "c"));
        for (String name : new String[] {"f", "g", "h", "i", "j"}) {
            sb.append(' ').append(name).append('=').append(b(f, name));
        }
        return sb.append(']').toString();
    }

    private static String request(Object impl) {
        Object request = field(impl, "w");
        if (request == null) return "req=null";
        return "req[" + field(request, "mCapModeName")
            + " filter=" + field(request, "mCurrFilterType")
            + " retro=" + field(request, "mCurrRetroFilterType")
            + "/" + n(request, "mCurrRetroFilterIntensity")
            + " fmt=" + n(request, "mTextureFormat") + "/" + n(request, "mTextureDataSpace")
            + " effect=" + b(request, "mbOpenEffect")
            + " openRetro=" + b(request, "mbOpenRetroFilter")
            + " retroEffect=" + b(request, "mbRetroEffect")
            + " fish=" + b(request, "mbRetroFishEyeOpen")
            + " grain=" + n(request, "mGrParticleAmountIntensity")
            + " adjust=" + n(request, "mImageAdjustIntensity")
            + " vig=" + n(request, "mVignetteIntensity") + "]";
    }

    private static String previews(Object impl) {
        Object map = field(impl, "x");
        if (!(map instanceof Map)) return "previews=?";
        StringBuilder sb = new StringBuilder("previews{");
        for (Object entry : ((Map<?, ?>) map).entrySet()) {
            Map.Entry<?, ?> pair = (Map.Entry<?, ?>) entry;
            sb.append(pair.getKey()).append('=').append(kind(pair.getValue()))
                .append('@').append(hex(pair.getValue())).append(' ');
        }
        return sb.append('}').toString();
    }

    // --------------------------------------------------------------------------------- helpers

    private static String join(Object[] args) {
        if (args == null) return "()";
        StringBuilder sb = new StringBuilder();
        for (Object arg : args) {
            if (sb.length() > 0) sb.append(',');
            sb.append(arg instanceof Integer || arg instanceof Long || arg instanceof Boolean
                || arg instanceof String || arg == null ? String.valueOf(arg) : kind(arg));
        }
        return sb.toString();
    }

    private static Object field(Object target, String name) {
        if (target == null) return null;
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String b(Object target, String name) {
        if (target == null) return "?";
        try {
            return String.valueOf(XposedHelpers.getBooleanField(target, name));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static String n(Object target, String name) {
        if (target == null) return "?";
        try {
            return String.valueOf(XposedHelpers.getIntField(target, name));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static Object call(Object target, String name) {
        if (target == null) return null;
        try {
            return XposedHelpers.callMethod(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String kind(Object target) {
        return target == null ? "null" : target.getClass().getSimpleName();
    }

    private static String hex(Object target) {
        return target == null ? "-" : Integer.toHexString(System.identityHashCode(target));
    }

    private static boolean eq(String value, String other) {
        return value != null && value.equals(other);
    }
}
