package local.jiege.hook.shutter;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.SoundPool;
import android.os.Build;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;
import local.jiege.settings.ShutterAudio;

/**
 * Gives the camera a shutter sound the phone can actually play, and keeps it audible in silent
 * and vibrate mode.
 *
 * <p><b>Why the camera has no shutter sound at all (round 92):</b> the lafa APK ships
 * {@code raw/camera_shutter_empty} as one millisecond of digital silence and the photo mode loads
 * that sample as its shutter. The API asks for the real shutter (sound type 0) but never loads it,
 * so the camera "plays" silence in every ringer mode. The real sounds are in the same APK
 * ({@code camera_shutter_v1} is 0.3 s, about -17 dB peak). The substitute has its own load
 * callback so a capture during decoding can still play once the sample is ready.
 *
 * <p><b>The camera's own gate:</b> its sound player keeps the ringer mode in an int field and only
 * plays when it is RINGER_MODE_NORMAL. In silent / vibrate mode, when the settings ask for it, that
 * field is reported as NORMAL and the play/stop/volume calls go to a shadow pool on STREAM_ALARM
 * (STREAM_SYSTEM_ENFORCED is capped at -24 dB on this device's speaker). The shadow pool loads the
 * same sounds; a play whose shadow sample is still loading waits for it under a stand-in stream ID
 * (up to PENDING_MS), which later stop / volume calls follow.
 *
 * <p>With the own shutter volume on, the volume is scaled by the configured percentage: through the
 * play hook for the camera's own pool, directly for the shadow pool.
 */
public final class ShutterSound {
    private static final String TAG = "ShutterSound";
    private static final long PENDING_MS = 1000;
    private static final AudioAttributes MEDIA_ATTRIBUTES = new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build();

    private static final Object lock = new Object();
    private static volatile SoundPool shadowPool;
    private static boolean shadowUsesMedia;
    /** Reload the camera's samples when switching between alarm and headphone media. */
    private static final Map<Integer, SampleLoader> sources = new HashMap<>();
    /** camera pool sample ID -> shadow pool sample ID */
    private static final Map<Integer, Integer> samples = new HashMap<>();
    /** stream IDs that were played on the shadow pool */
    private static final Set<Integer> shadowStreams = new HashSet<>();
    /** shadow sample IDs that finished loading */
    private static final Set<Integer> loadedSamples = new HashSet<>();
    /** plays waiting for their shadow sample, by stand-in stream ID */
    private static final Map<Integer, PendingPlay> pendingPlays = new HashMap<>();
    /** stand-in stream ID -> shadow stream it became */
    private static final Map<Integer, Integer> standIns = new HashMap<>();
    private static int nextStandIn = -1;
    private static final ShutterSample normalShutter = new ShutterSample(AudioManager.STREAM_SYSTEM);
    private static final ShutterSample mutedShutter = new ShutterSample(AudioManager.STREAM_ALARM);
    private static final ShutterSample headphoneShutter = new ShutterSample(MEDIA_ATTRIBUTES);
    private static volatile boolean redirecting;
    private static volatile boolean cameraSilenced;
    /** The real shutter sound: the lafa APK ships camera_shutter_empty (1 ms of silence) and the
     *  camera plays that sample for the shutter, so nothing is audible without this substitute. */
    private static volatile int shutterResource;
    private static volatile Method playerInstance;
    private static Object cameraSoundKey;

    private ShutterSound() {}

    public static void installCamera(ClassLoader classLoader) {
        try {
            install(classLoader);
        } catch (Throwable error) {
            Log.e(TAG, "shutter sound hooks unavailable", error);
        }
    }

    private static void install(ClassLoader classLoader) throws NoSuchMethodException {
        final Symbols symbols = Symbols.get();
        final Method refresh = symbols.method("SoundPlayer.refresh");
        playerInstance = symbols.method("SoundPlayer.instance");
        final Class<?> playerClass = symbols.cls("SoundPlayer");
        final Field ringerField = symbols.has("SoundPlayer.ringerMode")
            ? symbols.field("SoundPlayer.ringerMode") : null;
        hookShutter(playerClass);

        // SoundPlayer.silence() silences the ringer on purpose (CameraManager message 15) until
        // SoundPlayer.unsilence() restores it; sounds stay off in that window, as in the stock camera.
        XposedBridge.hookMethod(symbols.method("SoundPlayer.silence"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                synchronized (lock) {
                    cameraSilenced = true;
                    normalShutter.cancelPending();
                    mutedShutter.cancelPending();
                    headphoneShutter.cancelPending();
                }
            }
        });
        XposedBridge.hookMethod(symbols.method("SoundPlayer.unsilence"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                cameraSilenced = false;
            }
        });

        // SoundPlayer.refresh(int) refreshes volume and ringer mode.
        XposedBridge.hookMethod(refresh, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                int ringerMode = currentRingerMode(null);
                if (ringerMode < 0) return;
                updatePlayerState(param.thisObject, ringerField, ringerMode);
            }
        });

        // The ringer field is only rewritten by refresh(), which the camera calls on ringer changes,
        // so a settings change would wait for the next ringer toggle. When the camera comes to the
        // front, write the field to what the settings now decide.
        XposedBridge.hookMethod(XposedHelpers.findClass("com.oplus.camera.Camera", classLoader).getMethod("onResume"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                Method getter = playerInstance;
                Object player = getter == null ? null : getter.invoke(null);
                Context context = (Context) param.thisObject;
                int ringerMode = currentRingerMode(context);
                if (ringerMode < 0) return;
                if (player != null) updatePlayerState(player, ringerField, ringerMode);
                synchronized (lock) {
                    if (canPlayShutter(context, ringerMode)) {
                        boolean media = useHeadphoneMedia(context);
                        shutterFor(ringerMode, media).prepare(context, shutterResource(context));
                        if (media && !sources.isEmpty()) shadowPool(true);
                    }
                }
            }
        });

        XposedHelpers.findAndHookMethod(SoundPool.class, "load", Context.class, Integer.TYPE, Integer.TYPE, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                int selected = ShutterSoundChoice.load((SoundPool) param.thisObject, (Context) param.args[0],
                    (Integer) param.args[1], (Integer) param.args[2]);
                if (selected > 0) param.setResult(selected);
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!isCameraPool(param.thisObject) || !(param.getResult() instanceof Integer)) return;
                Context context = (Context) param.args[0];
                int resource = (Integer) param.args[1];
                int priority = (Integer) param.args[2];
                mirrorSample((Integer) param.getResult(), pool -> pool.load(context, resource, priority));
            }
        });

        // Sounds the camera's APK ships empty are loaded from a file instead (GrShutterSound).
        XposedHelpers.findAndHookMethod(SoundPool.class, "load", String.class, Integer.TYPE, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!isCameraPool(param.thisObject) || !(param.getResult() instanceof Integer)) return;
                String path = (String) param.args[0];
                int priority = (Integer) param.args[1];
                mirrorSample((Integer) param.getResult(), pool -> pool.load(path, priority));
            }
        });

        XposedHelpers.findAndHookMethod(SoundPool.class, "play", Integer.TYPE, Float.TYPE, Float.TYPE, Integer.TYPE,
            Integer.TYPE, Float.TYPE, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isCameraPool(param.thisObject)) return;
                    Context context = currentApplication();
                    int ringerMode = currentRingerMode(context);
                    if (redirecting && ringerMode >= 0 && !shouldPlay(ringerMode)) {
                        // The setting turned off after the camera last refreshed its ringer mode.
                        synchronized (lock) {
                            shadowStreams.clear();
                            redirecting = false;
                        }
                        if (ringerMode != AudioManager.RINGER_MODE_NORMAL) {
                            param.setResult(0);
                            return;
                        }
                    }
                    boolean media = (ringerMode == AudioManager.RINGER_MODE_NORMAL || redirecting)
                        && useHeadphoneMedia(context);
                    if (!redirecting && !media) {
                        float gain = volumeGain();
                        param.args[1] = gain * (Float) param.args[1];
                        param.args[2] = gain * (Float) param.args[2];
                        return;
                    }
                    synchronized (lock) {
                        if (cameraSilenced) {
                            param.setResult(0);
                            return;
                        }
                        shadowPool(media);
                        Integer shadowSample = samples.get((Integer) param.args[0]);
                        if (shadowSample == null || shadowSample <= 0) return;
                        // The camera's volume follows the (muted) system stream; on the shadow pool
                        // the loudness is the alarm volume times the own shutter volume only.
                        float gain = volumeGain();
                        PendingPlay play = new PendingPlay(shadowSample, gain, (Integer) param.args[3], (Integer) param.args[4], (Float) param.args[5]);
                        if (!loadedSamples.contains(shadowSample)) {
                            int standIn = queueShadowPlay(play);
                            Log.i(TAG, "play sample=" + param.args[0] + " waits for the shadow load, stream=" + standIn);
                            param.setResult(standIn);
                            return;
                        }
                        int stream = play.start();
                        if (stream != 0) shadowStreams.add(stream);
                        Log.i(TAG, "play sample=" + param.args[0] + " shadowSample=" + shadowSample + " cameraVolume=" + param.args[1] + " gain=" + gain + " stream=" + stream);
                        param.setResult(stream);
                    }
                }
            });

        XC_MethodHook streamControl = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!isCameraPool(param.thisObject)) return;
                synchronized (lock) {
                    int stream = (Integer) param.args[0];
                    if (shadowPool != null && pendingPlays.containsKey(stream)) {
                        // Not playing yet: a stop cancels it, the rest waits with it.
                        if ("stop".equals(param.method.getName())) {
                            pendingPlays.remove(stream);
                            shadowStreams.remove(stream);
                        }
                        param.setResult(null);
                        return;
                    }
                    Integer real = standIns.get(stream);
                    if (real != null) stream = real;
                    if (shadowPool == null || !shadowStreams.contains(stream)) {
                        if ("setVolume".equals(param.method.getName())) {
                            float gain = volumeGain();
                            param.args[1] = gain * (Float) param.args[1];
                            param.args[2] = gain * (Float) param.args[2];
                        }
                        return;
                    }
                    Object[] arguments = param.args.clone();
                    arguments[0] = stream;
                    if ("setVolume".equals(param.method.getName())) {
                        float gain = volumeGain();
                        arguments[1] = gain;
                        arguments[2] = gain;
                    }
                    Class<?>[] types = ((java.lang.reflect.Method) param.method).getParameterTypes();
                    XposedHelpers.callMethod(shadowPool, param.method.getName(), types, arguments);
                    if ("stop".equals(param.method.getName())) {
                        shadowStreams.remove(stream);
                        standIns.values().remove(stream);
                    }
                    param.setResult(null);
                }
            }
        };
        XposedHelpers.findAndHookMethod(SoundPool.class, "stop", Integer.TYPE, streamControl);
        XposedHelpers.findAndHookMethod(SoundPool.class, "pause", Integer.TYPE, streamControl);
        XposedHelpers.findAndHookMethod(SoundPool.class, "resume", Integer.TYPE, streamControl);
        XposedHelpers.findAndHookMethod(SoundPool.class, "setVolume", Integer.TYPE, Float.TYPE, Float.TYPE, streamControl);
        XposedHelpers.findAndHookMethod(SoundPool.class, "setLoop", Integer.TYPE, Integer.TYPE, streamControl);
        XposedHelpers.findAndHookMethod(SoundPool.class, "setRate", Integer.TYPE, Float.TYPE, streamControl);

        // The camera releases its pool when it pauses; release the shadow with it.
        XposedHelpers.findAndHookMethod(SoundPool.class, "release", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!isCameraPool(param.thisObject)) return;
                synchronized (lock) {
                    releaseShadowPool();
                    sources.clear();
                    normalShutter.release();
                    mutedShutter.release();
                    headphoneShutter.release();
                }
            }
        });
        Log.i(TAG, "installed");
    }

    /**
     * The camera asks for the real shutter (sound type 0) but never loads it on this build: the only
     * shutter sample it has is camera_shutter_empty, one millisecond of silence. Intercept that one
     * request and let the camera's own SoundPool play the real shutter instead of the silent sample.
     */
    private static void hookShutter(final Class<?> playerClass) {
        try {
            for (final Method method : playerClass.getDeclaredMethods()) {
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 4 || params[0] != Integer.TYPE || params[1] != Long.TYPE
                        || params[2] != Float.TYPE || params[3] != Boolean.TYPE) continue;
                // setResult(null) only makes sense on a void method; on a boolean/int overload the
                // caller would unbox null and crash.
                if (method.getReturnType() != Void.TYPE) continue;
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if ((Integer) param.args[0] != 0) return;
                            if ((Boolean) param.args[3]) return;
                            if (playShutter()) param.setResult(null);
                        } catch (Throwable error) {
                            Log.e(TAG, "shutter playback failed", error);
                        }
                    }
                });
            }
        } catch (Throwable error) {
            Log.e(TAG, "shutter hook unavailable", error);
        }
    }

    /** Plays now or queues one capture until the substitute sample finishes loading. */
    private static boolean playShutter() {
        Context context = currentApplication();
        if (context == null) return false;
        synchronized (lock) {
            int ringerMode = currentRingerMode(context);
            if (!canPlayShutter(context, ringerMode)) return false;
            return shutterFor(ringerMode, useHeadphoneMedia(context)).play(context, shutterResource(context));
        }
    }

    private static boolean canPlayShutter(Context context, int ringerMode) {
        return !cameraSilenced && ringerMode >= 0 && (ringerMode == AudioManager.RINGER_MODE_NORMAL
            || shouldPlay(ringerMode)) && cameraSoundOn(context);
    }

    private static ShutterSample shutterFor(int ringerMode, boolean media) {
        if (media) return headphoneShutter;
        return ringerMode == AudioManager.RINGER_MODE_NORMAL ? normalShutter : mutedShutter;
    }

    private static int shutterResource(Context context) {
        int cached = shutterResource;
        if (cached != 0) return cached;
        int resource = 0;
        try {
            resource = ShutterAudio.modernResource(context);
            shutterResource = resource;
        } catch (Throwable error) {
            Log.e(TAG, "shutter resource lookup failed", error);
        }
        return resource;
    }

    private static Context currentApplication() {
        try {
            return (Context) XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.ActivityThread", null), "currentApplication");
        } catch (Throwable error) {
            return null;
        }
    }

    /** Reads the same DataManager key and resource default as the stock sound player. */
    private static boolean cameraSoundOn(Context context) {
        try {
            Symbols symbols = Symbols.get();
            if (cameraSoundKey == null) {
                cameraSoundKey = DataStore.key(symbols, "Keys.shutterSound", "pref_camera_sound_key");
            }
            Object value = DataStore.get(symbols, context.getClassLoader(), cameraSoundKey, "");
            if (!"".equals(value)) return "on".equals(value);
            int defaultValue = context.getResources().getIdentifier(
                "camera_sound_default_value", "string", context.getPackageName());
            return defaultValue != 0 && "on".equals(context.getString(defaultValue));
        } catch (Throwable error) {
            Log.e(TAG, "camera sound setting unavailable", error);
            return false;
        }
    }

    private static boolean shouldPlay(int ringerMode) {
        if (ringerMode == AudioManager.RINGER_MODE_NORMAL || !Settings.get(ModuleSettings.SHUTTER_ALWAYS)) return false;
        if (ringerMode == AudioManager.RINGER_MODE_SILENT) return Settings.get(ModuleSettings.SHUTTER_IN_SILENT);
        if (ringerMode == AudioManager.RINGER_MODE_VIBRATE) return Settings.get(ModuleSettings.SHUTTER_IN_VIBRATE);
        return false;
    }

    /** Check Android's selected media outputs so a connected headset with speaker routing is excluded. */
    private static boolean useHeadphoneMedia(Context context) {
        if (context == null || !Settings.get(ModuleSettings.SHUTTER_KEEP_MEDIA)) return false;
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) return false;
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                var outputs = audio.getAudioDevicesForAttributes(MEDIA_ATTRIBUTES);
                return !outputs.isEmpty() && outputs.stream().allMatch(ShutterSound::isHeadphone);
            } catch (RuntimeException error) {
                return false;
            }
        }
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (isHeadphone(device)) return true;
        }
        return false;
    }

    private static boolean isHeadphone(AudioDeviceInfo device) {
        switch (device.getType()) {
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case AudioDeviceInfo.TYPE_HEARING_AID:
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
                return true;
            default:
                return false;
        }
    }

    private static boolean shadowPlaybackAllowed() {
        if (cameraSilenced) return false;
        Context context = currentApplication();
        int ringerMode = currentRingerMode(context);
        boolean media = useHeadphoneMedia(context);
        if (shadowUsesMedia) {
            return media && (ringerMode == AudioManager.RINGER_MODE_NORMAL || shouldPlay(ringerMode));
        }
        return !media && (ringerMode < 0 || shouldPlay(ringerMode));
    }

    private static int currentRingerMode(Context context) {
        Context app = context;
        if (app == null) {
            app = (android.app.Application) XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.ActivityThread", null), "currentApplication");
        }
        if (app == null) return -1;
        AudioManager audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        return audio == null ? -1 : audio.getRingerMode();
    }

    private static void updatePlayerState(Object player, Field ringerField, int ringerMode) throws IllegalAccessException {
        synchronized (lock) {
            if (cameraSilenced) return;
            boolean redirect = ringerField != null && shouldPlay(ringerMode);
            if (!redirect) shadowStreams.clear();
            redirecting = redirect;
            if (ringerField != null) {
                ringerField.setInt(player, redirect ? AudioManager.RINGER_MODE_NORMAL : ringerMode);
            }
        }
    }

    /** Scale for shadow-pool volumes: the own shutter volume, or 1 when it is off. */
    private static float volumeGain() {
        if (!Settings.get(ModuleSettings.SHUTTER_VOLUME_CUSTOM)) return 1f;
        return Math.max(0, Math.min(100, Settings.getInt(ModuleSettings.SHUTTER_VOLUME))) / 100f;
    }

    /** The camera's sound pools are the SoundPool fields of the player singleton. */
    private static boolean isCameraPool(Object pool) {
        Method instanceGetter = playerInstance;
        if (instanceGetter == null || pool == null || pool == shadowPool) return false;
        try {
            Object instance = instanceGetter.invoke(null);
            if (instance == null) return false;
            for (Field field : Symbols.get().<Field>all("SoundPlayer.pools")) {
                if (field.get(instance) == pool) return true;
            }
            return false;
        } catch (Throwable error) {
            return false;
        }
    }

    private interface SampleLoader {
        int load(SoundPool pool);
    }

    private static void mirrorSample(int sample, SampleLoader loader) {
        if (sample <= 0) return;
        synchronized (lock) {
            sources.put(sample, loader);
            if (shadowPool == null) shadowPool(false);
            else samples.put(sample, loader.load(shadowPool));
        }
    }

    // Creation, sample maps and release all run under lock.
    private static void shadowPool(boolean media) {
        if (shadowPool != null && shadowUsesMedia != media) releaseShadowPool();
        if (shadowPool != null) return;
        // Keep lafa's alarm stream for the silent/vibrate speaker path.
        AudioAttributes attributes = media ? MEDIA_ATTRIBUTES : legacyAttributes(AudioManager.STREAM_ALARM);
        shadowPool = new SoundPool.Builder().setMaxStreams(10).setAudioAttributes(attributes).build();
        shadowUsesMedia = media;
        shadowPool.setOnLoadCompleteListener(ShutterSound::shadowLoaded);
        for (Map.Entry<Integer, SampleLoader> entry : sources.entrySet()) {
            samples.put(entry.getKey(), entry.getValue().load(shadowPool));
        }
    }

    private static void releaseShadowPool() {
        if (shadowPool != null) shadowPool.release();
        shadowPool = null;
        samples.clear();
        shadowStreams.clear();
        loadedSamples.clear();
        pendingPlays.clear();
        standIns.clear();
    }

    private static AudioAttributes legacyAttributes(int streamType) {
        return new AudioAttributes.Builder().setLegacyStreamType(streamType).build();
    }

    // Called under lock. Discard requests whose sample never reported completion.
    private static int queueShadowPlay(PendingPlay play) {
        for (Iterator<Map.Entry<Integer, PendingPlay>> it = pendingPlays.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, PendingPlay> entry = it.next();
            if (play.time - entry.getValue().time <= PENDING_MS) continue;
            shadowStreams.remove(entry.getKey());
            it.remove();
        }
        int standIn = nextStandIn--;
        pendingPlays.put(standIn, play);
        shadowStreams.add(standIn);
        return standIn;
    }

    /** Starts the plays that waited for this sample, unless they waited too long. */
    private static void shadowLoaded(SoundPool pool, int sample, int status) {
        synchronized (lock) {
            if (pool != shadowPool) return;
            if (status == 0) {
                loadedSamples.add(sample);
            } else {
                samples.values().removeIf(value -> value == sample);
            }
            for (Iterator<Map.Entry<Integer, PendingPlay>> it = pendingPlays.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<Integer, PendingPlay> entry = it.next();
                PendingPlay play = entry.getValue();
                if (play.sample != sample) continue;
                it.remove();
                shadowStreams.remove(entry.getKey());
                if (status != 0 || SystemClock.uptimeMillis() - play.time > PENDING_MS
                        || !shadowPlaybackAllowed()) continue;
                int stream = play.start();
                if (stream == 0) continue;
                shadowStreams.add(stream);
                standIns.put(entry.getKey(), stream);
                Log.i(TAG, "played after the shadow load: stream " + entry.getKey() + " -> " + stream);
            }
        }
    }

    /** The substitute shutter owns its load listener, independently of the camera's SoundPool. */
    private static final class ShutterSample {
        private final AudioAttributes attributes;
        private final ArrayDeque<Long> captures = new ArrayDeque<>();
        private SoundPool pool;
        private int sample;
        private long loadingSince;
        private boolean ready;

        ShutterSample(int streamType) {
            this(legacyAttributes(streamType));
        }

        ShutterSample(AudioAttributes attributes) {
            this.attributes = attributes;
        }

        // All access, including the asynchronous callback, runs under ShutterSound.lock.
        void prepare(Context context, int resource) {
            if (resource == 0) return;
            long now = SystemClock.uptimeMillis();
            if (sample != 0) {
                if (ready || now - loadingSince <= PENDING_MS) return;
                // No completion arrived. Start a fresh pool so a late old callback cannot win.
                release();
            }
            if (pool == null) {
                pool = new SoundPool.Builder()
                    .setMaxStreams(10)
                    .setAudioAttributes(attributes)
                    .build();
                pool.setOnLoadCompleteListener(this::onLoad);
            }
            loadingSince = now;
            sample = pool.load(context, resource, 1);
        }

        boolean play(Context context, int resource) {
            prepare(context, resource);
            if (sample == 0) return false;
            if (ready) return playReady();
            captures.addLast(SystemClock.uptimeMillis());
            return true;
        }

        private boolean playReady() {
            float gain = volumeGain();
            return pool.play(sample, gain, gain, 1, 0, 1f) != 0;
        }

        private void onLoad(SoundPool loadedPool, int loadedSample, int status) {
            synchronized (lock) {
                if (pool != loadedPool || sample != loadedSample) return;
                if (status != 0) {
                    pool.unload(sample);
                    sample = 0;
                    cancelPending();
                    return;
                }
                ready = true;
                if (captures.isEmpty()) return;
                Context context = currentApplication();
                if (context != null) {
                    int ringerMode = currentRingerMode(context);
                    if (canPlayShutter(context, ringerMode)
                            && shutterFor(ringerMode, useHeadphoneMedia(context)) == this) {
                        long now = SystemClock.uptimeMillis();
                        for (long capture : captures) {
                            if (now - capture <= PENDING_MS) playReady();
                        }
                    }
                }
                cancelPending();
            }
        }

        void cancelPending() {
            captures.clear();
        }

        void release() {
            if (pool != null) pool.release();
            pool = null;
            sample = 0;
            ready = false;
            cancelPending();
        }
    }

    /** A camera play on the shadow pool. */
    private static final class PendingPlay {
        final int sample;
        final float gain;
        final int priority;
        final int loop;
        final float rate;
        final long time = SystemClock.uptimeMillis();

        PendingPlay(int sample, float gain, int priority, int loop, float rate) {
            this.sample = sample;
            this.gain = gain;
            this.priority = priority;
            this.loop = loop;
            this.rate = rate;
        }

        int start() {
            return shadowPool.play(sample, gain, gain, priority, loop, rate);
        }
    }
}
