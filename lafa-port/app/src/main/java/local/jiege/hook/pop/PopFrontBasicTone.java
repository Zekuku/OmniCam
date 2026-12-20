package local.jiege.hook.pop;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.util.concurrent.atomic.AtomicBoolean;
import local.jiege.hook.common.Log;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * POP front BasicTone whitelist (M5 item 4 follow-up).
 *
 * <p>The POP adjust panel copies its four values into the capture meta and
 * {@link PopPaletteCapture} adds {@code aps_algo_basic_tone} to that meta when a slider is
 * non-neutral. The front sensor reads the APS whitelist from the decrypted
 * {@code oplus_camera_algo_switch_config}: {@code aps_capture_configs[mode=common]} entity
 * {@code id=1} has {@code aps_algo_basic_tone=0} (rear entity id=0 has 1), so APS drops
 * BasicTone and the slider values never reach the still. Hook the decrypted JSON returned by
 * {@code UpdateHelper.getValidConfigData} and set only that field to 1 while {@link PopGate} is
 * on.
 *
 * <p>Scope: this class only edits the runtime JSON. It does not touch preview decisions, other
 * algorithms, entity id=0, front_main, module files or the encrypted config on disk. Ordinary
 * front capture shares the same {@code common}/{@code id=1} entity, so while POP is enabled that
 * entity also reports BasicTone as supported; verify normal front capture separately.
 *
 * <p>Installed by ModuleEntry after {@link local.jiege.hook.mastermode.MasterModeUnlock}'s hook and
 * gated on {@link PopGate#enabled()} at call time; turning POP off (or the {@code no_pop} marker)
 * disables it without uninstalling the hook.
 */
public final class PopFrontBasicTone {
    private static final String TAG = "PopFrontTone";
    private static final String UPDATE_HELPER =
        "com.oplus.ocs.camera.consumer.apsAdapter.update.UpdateHelper";
    private static final String CAPTURE_CONFIGS = "aps_capture_configs";
    private static final String MODE = "common";
    private static final String ALGO = "aps_algo_basic_tone";
    private static final int FRONT_ENTITY = 1;

    private static final AtomicBoolean logged = new AtomicBoolean();
    private static final AtomicBoolean errorLogged = new AtomicBoolean();

    private PopFrontBasicTone() {}

    public static void installCamera(ClassLoader classLoader) {
        try {
            Class<?> helper = XposedHelpers.findClass(UPDATE_HELPER, classLoader);
            XposedHelpers.findAndHookMethod(helper, "getValidConfigData", Context.class, String.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.hasThrowable() || !PopGate.enabled()) return;
                            Object result = param.getResult();
                            if (!(result instanceof String)) return;
                            String json = stripBom((String) result);
                            if (json.isEmpty() || !json.contains("\"" + CAPTURE_CONFIGS + "\"")) {
                                return;
                            }
                            String patched = patch(json);
                            if (patched != null) param.setResult(patched);
                        } catch (Throwable error) {
                            if (errorLogged.compareAndSet(false, true)) {
                                Log.e(TAG, "patch config", error);
                            }
                        }
                    }
                });
            Log.i(TAG, "installed (POP gate): common entity id=" + FRONT_ENTITY + " "
                + ALGO + "=1");
        } catch (Throwable error) {
            Log.e(TAG, "install failed", error);
        }
    }

    /** Returns the rewritten JSON when this switch changed, or null to leave the result alone. */
    private static String patch(String json) throws Exception {
        String text = stripBom(stripComments(json));
        if (text.startsWith("[")) {
            JSONArray data = new JSONArray(text);
            return patchList(data) ? data.toString() : null;
        }
        if (!text.startsWith("{")) return null;
        JSONObject root = new JSONObject(text);
        boolean changed = patchObject(root);
        JSONArray fileData = root.optJSONArray("file_data");
        if (fileData != null) changed |= patchList(fileData);
        return changed ? root.toString() : null;
    }

    private static boolean patchList(JSONArray data) throws Exception {
        boolean changed = false;
        for (int i = 0; i < data.length(); i++) {
            JSONObject item = data.optJSONObject(i);
            if (item == null) continue;
            changed |= patchObject(item);
            JSONArray nested = item.optJSONArray("file_data");
            if (nested != null) changed |= patchList(nested);
        }
        return changed;
    }

    private static boolean patchObject(JSONObject root) throws Exception {
        JSONArray sections = root.optJSONArray(CAPTURE_CONFIGS);
        if (sections == null) return false;
        boolean changed = false;
        for (int i = 0; i < sections.length(); i++) {
            JSONObject section = sections.optJSONObject(i);
            if (section == null || !MODE.equals(section.optString("mode"))) continue;
            JSONArray entities = section.optJSONArray("entity");
            if (entities == null) continue;
            for (int j = 0; j < entities.length(); j++) {
                JSONObject entity = entities.optJSONObject(j);
                if (entity == null || entity.optInt("id", -1) != FRONT_ENTITY) continue;
                Object before = entity.opt(ALGO);
                if (before instanceof Number && ((Number) before).intValue() == 1) continue;
                entity.put(ALGO, 1);
                changed = true;
                if (logged.compareAndSet(false, true)) {
                    Log.i(TAG, "patched " + MODE + " entity id=" + FRONT_ENTITY + " "
                        + ALGO + ": " + before + " -> 1");
                }
            }
        }
        return changed;
    }

    /** Remove // comments (outside strings); org.json does not accept them. */
    private static String stripComments(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                while (i < text.length() && text.charAt(i) != '\n') i++;
                out.append('\n');
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String stripBom(String text) {
        int start = 0;
        while (start < text.length() && (text.charAt(start) == '\uFEFF'
            || Character.isWhitespace(text.charAt(start)))) {
            start++;
        }
        return start == 0 ? text : text.substring(start);
    }
}
