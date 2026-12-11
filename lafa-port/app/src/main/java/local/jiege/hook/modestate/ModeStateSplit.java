package local.jiege.hook.modestate;

import android.os.SystemClock;
import android.text.TextUtils;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Reflection;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * Keeps the flash state and the live photo state per mode, instead of one value shared by all
 * photo modes.
 *
 * The camera switches modes through ModeSwitch.switch(fromMode, toMode, caller) (the mode switcher
 * stage 1, and CameraEntry at launch). Stock already uses it to keep POP's live photo state apart
 * (swapRetroLivePhotoStateIfNeeded: DATA_KEY_LIVE_PHOTO <-> pref_live_photo_retro_camera_mode_key).
 * Before it runs, the shared value is saved under a per-mode key of the mode being left, and the
 * entered mode's saved value, if it has one, is put back. A mode entered for the first time keeps
 * the current value.
 *
 * Shared keys: flash pref_camera_flashmode_key (per camera id; its holder is the class whose
 * static initialiser defines it), live photo pref_live_photo_key (one of the keys the mode switch
 * itself reads). Per-mode keys are created with the same factories (DataKeys.cameraPrefs /
 * DataKeys.prefs), so they are stored in the same preference files. Both settings are Strings
 * ("on"/"off"/"auto"/"torch"). Live photo leaves POP to the stock swap.
 *
 * The keys are read on the first mode switch, not at install: touching the key holders while the
 * camera process is still starting runs their static initialisers too early and hangs the launch.
 */
public final class ModeStateSplit {
    private static final String TAG = "ModeStateSplit";
    private static final String RETRO_CAMERA = "retroCamera";
    /** A flash reset may restore the setting once for the most recent mode switch. */
    private static final long RESET_REAPPLY_MS = 15000;
    private static final String RESET_PENDING = "flashResetPending";
    private static final String RESET_VALUE = "flashResetValue";
    private static final Object FLASH_LOCK = new Object();
    private static FlashRestore pendingFlash;

    private ModeStateSplit() {}

    private static final class FlashRestore {
        final Object key;
        final long at = SystemClock.elapsedRealtime();

        FlashRestore(Object key) {
            this.key = key;
        }
    }

    /** One shared camera setting kept per mode. */
    private static final class State {
        final String name;
        final String setting;
        final String preference;
        Object sharedKey;
        final String factory;
        final String prefix;
        final boolean stockRetroSwap;
        final Map<String, Object> modeKeys = new HashMap<>();

        State(String name, String setting, String preference, String factory, String prefix, boolean stockRetroSwap) {
            this.name = name;
            this.setting = setting;
            this.preference = preference;
            this.factory = factory;
            this.prefix = prefix;
            this.stockRetroSwap = stockRetroSwap;
        }
    }

    public static void installCamera(ClassLoader classLoader) {
        try {
            install(classLoader);
        } catch (Throwable error) {
            Log.e(TAG, "mode state split unavailable", error);
        }
    }

    private static void install(final ClassLoader classLoader) {
        final Symbols symbols = Symbols.get();
        // DataKeys.cameraPrefs: per-camera-id file, like the flash key itself.
        final State flash = new State("flash", ModuleSettings.FLASH_PER_MODE, "pref_camera_flashmode_key",
            "DataKeys.cameraPrefs", "pref_camera_flashmode_key_jiege_", false);
        final State live = new State("live", ModuleSettings.LIVE_PHOTO_PER_MODE, "pref_live_photo_key",
            "DataKeys.prefs", "pref_live_photo_key_jiege_", true);
        symbols.method("DataKeys.cameraPrefs");
        symbols.method("DataKeys.prefs");

        XposedBridge.hookMethod(symbols.method("ModeSwitch.switch"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                // 无校验强解包抛 ClassCastException 会让 Xposed 取消原方法：模式切换整条失效。
                if (param.args.length < 2 || !(param.args[0] instanceof String) || !(param.args[1] instanceof String)) return;
                String from = (String) param.args[0];
                String to = (String) param.args[1];
                // Root module swaps the 6 master LMT slots by mode (master preview vs GR), and
                // this is its only signal: record the mode being entered, even for a no-op switch.
                LiveMode.write(to);
                // The camera loads lmt/LMTLut0..5 during the switch, so the module must have the
                // right six files in place before the switch goes on. Note: this used to block
                // for up to 700ms, which made the camera throw "Unable to parse composition"
                // while entering a mode (Lottie animation load racing with the blocked thread),
                // so the wait is disabled and the root module is asked to swap fast instead.
                // LiveMode.awaitApplied(to, 700);
                if (TextUtils.isEmpty(to) || to.equals(from)) return;
                synchronized (FLASH_LOCK) {
                    pendingFlash = null;
                    if (TextUtils.isEmpty(from)) return;
                    if (swap(symbols, classLoader, flash, from, to)) {
                        pendingFlash = new FlashRestore(flash.sharedKey);
                    }
                }
                swap(symbols, classLoader, live, from, to);
            }
        });
        // The camera resets flash to the mode default when it reopens the capture session during a
        // switch (Flash.resetDefaults), which runs after the hook above and would drop the restored
        // value. Put it back once the reset returns; torch/last-status resets stay as the camera does
        // them.
        try {
            XposedBridge.hookMethod(symbols.method("Flash.resetDefaults"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    synchronized (FLASH_LOCK) {
                        FlashRestore restore = pendingFlash;
                        if (restore == null || SystemClock.elapsedRealtime() - restore.at > RESET_REAPPLY_MS) return;
                        if (!Settings.get(ModuleSettings.FLASH_PER_MODE)) return;
                        try {
                            // A user change since the mode switch is the value to preserve.
                            Object value = DataStore.get(symbols, classLoader, restore.key, "");
                            if ("".equals(value)) return;
                            param.setObjectExtra(RESET_PENDING, restore);
                            param.setObjectExtra(RESET_VALUE, value);
                        } catch (Throwable error) {
                            Log.e(TAG, "flash before reset", error);
                        }
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    FlashRestore restore = (FlashRestore) param.getObjectExtra(RESET_PENDING);
                    if (restore == null || param.hasThrowable()) return;
                    synchronized (FLASH_LOCK) {
                        // A reset that started in a previous mode cannot consume the new mode's restore.
                        if (pendingFlash != restore) return;
                        pendingFlash = null;
                        if (!Settings.get(ModuleSettings.FLASH_PER_MODE)) return;
                        Object value = param.getObjectExtra(RESET_VALUE);
                        try {
                            DataStore.put(symbols, classLoader, restore.key, value);
                            Log.i(TAG, "flash re-applied after camera default reset: " + value);
                        } catch (Throwable error) {
                            Log.e(TAG, "flash re-apply failed", error);
                        }
                    }
                }
            });
        } catch (Throwable error) {
            Log.e(TAG, "flash default reset hook unavailable", error);
        }
        Log.i(TAG, "installed");
        // Launch restores the mode without a ModeSwitch.switch call, so keep the mode file fresh
        // by polling what the camera itself keeps in DataManager.
        LiveMode.startWatcher(classLoader);
    }

    private static boolean swap(Symbols symbols, ClassLoader loader, State state, String from, String to) {
        if (!Settings.get(state.setting)) return false;
        if (state.stockRetroSwap && (RETRO_CAMERA.equals(from) || RETRO_CAMERA.equals(to))) return false;
        try {
            if (state.sharedKey == null) state.sharedKey = sharedKey(symbols, state);
            // DataManager.getOr dereferences its default; "" marks a missing value.
            Object current = DataStore.get(symbols, loader, state.sharedKey, "");
            if (!"".equals(current)) DataStore.put(symbols, loader, modeKey(symbols, state, from), current);
            Object saved = DataStore.get(symbols, loader, modeKey(symbols, state, to), "");
            boolean restore = !"".equals(saved);
            if (restore) DataStore.put(symbols, loader, state.sharedKey, saved);
            Log.i(TAG, state.name + " " + from + "=" + current + " -> " + to + "="
                + (restore ? saved : current + " (first visit)"));
            return restore || !"".equals(current);
        } catch (Throwable error) {
            Log.e(TAG, state.name + " swap failed " + from + " -> " + to, error);
            return false;
        }
    }

    /** Flash: from its defining holder. Live photo: the mode switch's own key of that name. */
    private static Object sharedKey(Symbols symbols, State state) throws Throwable {
        if ("flash".equals(state.name)) return DataStore.key(symbols, "Keys.flash", state.preference);
        for (Field field : symbols.<Field>all("ModeSwitch.keys")) {
            Object key = field.get(null);
            if (key != null && Reflection.hasStringField(key, state.preference)) return key;
        }
        throw new IllegalStateException("DataKey not found: " + state.preference);
    }

    private static Object modeKey(Symbols symbols, State state, String mode) throws Throwable {
        synchronized (state.modeKeys) {
            Object key = state.modeKeys.get(mode);
            if (key == null) {
                key = symbols.call(state.factory, null, String.class, state.prefix + mode);
                state.modeKeys.put(mode, key);
            }
            return key;
        }
    }
}
