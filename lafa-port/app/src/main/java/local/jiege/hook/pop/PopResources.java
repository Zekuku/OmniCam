package local.jiege.hook.pop;

import android.net.Uri;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * POP port: POP's Polaroid watermark (PLD) and its UI animations/guide images are not in this
 * camera APK. service.sh stages them under files/pop_port; these hooks point the camera there.
 *
 * <p>The PLD frame is optional (config/pop_frame, off by default) but the UI assets are wanted on
 * every POP install, so a missing pld.json only skips the frame hooks.
 */
final class PopResources {
    private static final String TAG = "PopPort";
    private static final String PLD_DIR = "/data/user/0/com.oplus.camera/files/pop_port/pld_watermark";
    private static final String APK_RESOURCES_DIR = "/data/user/0/com.oplus.camera/files/pop_port/apk_resources";

    private PopResources() {}

    static void install(ClassLoader classLoader) {
        Symbols symbols = Symbols.get();

        // ---- Polaroid frame (PLD): only when pop.sh staged it (config/pop_frame). --------------
        File pld = new File(PLD_DIR, "pld");
        File pldJson = new File(pld, "pld.json");
        if (pldJson.isFile()) {
            try {
                XposedHelpers.setStaticObjectField(XposedHelpers.findClass(
                    "com.oplus.ocs.ipu.watermark.masterwatermark.MasterWatermarkJsonReader$AiMasterWatermarkResPath",
                    classLoader), "RETRO_LIMIT_RES_PATH", pld.getAbsolutePath());
                symbols.set("PldPath.dir", null, PLD_DIR);
            } catch (Throwable error) {
                // lafa's symbol set may not carry PldPath.dir; RETRO_LIMIT_RES_PATH is what the Java
                // reader uses, so keep the UI hook alive even if this part fails.
                Log.i(TAG, "POP PLD frame hook skipped: " + error);
            }
        } else {
            Log.i(TAG, "POP PLD frame resources missing, frame stays off: " + pldJson);
        }

        installApkResources(symbols);
    }

    /**
     * ApkResources.uri(directory, name) resolves APK resource files: retro animations (json) call it
     * with a null directory, retro guide images (webp) with APS_CFG_PATH + "apk_resources/img/".
     * Answering with a file:// under files/pop_port makes both work without touching /odm
     * (read-only on this ROM).
     */
    private static void installApkResources(Symbols symbols) {
        final Set<String> missed = Collections.synchronizedSet(new HashSet<String>());
        try {
            XposedBridge.hookMethod(symbols.method("ApkResources.uri"), new XC_MethodHook() {
                private volatile boolean loggedRequest;

                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    String directory = (String) param.args[0];
                    String name = (String) param.args[1];
                    if (name == null) return;
                    boolean animation = name.endsWith(".json")
                        && (name.startsWith("filter_retro_")
                            || name.equals("retro_mode_title_selected_anim.json"));
                    boolean guide = name.startsWith("retro_") && name.endsWith(".webp");
                    if (!animation && !guide) return;
                    if (directory != null && (!guide || !directory.endsWith("/apk_resources/img/"))) return;
                    if (!loggedRequest) {
                        loggedRequest = true;
                        Log.i(TAG, "POP ui asset request: directory=" + directory + ", name=" + name);
                    }
                    File file = new File(new File(APK_RESOURCES_DIR, animation ? "json" : "img"), name);
                    if (file.isFile()) {
                        param.setResult(Uri.fromFile(file));
                    } else if (missed.add(name)) {
                        Log.i(TAG, "POP ui asset missing: " + file);
                    }
                }
            });
            Log.i(TAG, "POP apk resources hook installed: " + APK_RESOURCES_DIR);
        } catch (Throwable error) {
            Log.e(TAG, "POP apk resources hook unavailable", error);
        }
    }
}
