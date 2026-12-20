package local.jiege.hook.pop;

import java.io.File;

import local.jiege.hook.common.Log;

/**
 * Round 58's "replay the combined table to the viewfinder" entry point, kept but not installing (M2.4).
 *
 * <p>Round 58 measured that a slider drag never reaches the shader and replayed the upload by hand
 * on the per-frame draw. Both of its anchors are gone on camera 7.006.424:
 *
 * <ul>
 *   <li>{@code com.oplus.camera.common.gl.o} is a two-method decoy there; the renderer moved to
 *       {@code com.oplus.camera.common.gl.q}, so the old {@code findClass} found the wrong class
 *       and the {@code "v"} call could never have been right;</li>
 *   <li>{@code y0()V} on the real renderer is {@code loadTextureFromDisk} (it decodes
 *       {@code R$raw.hlg_to_srgb_v8_1} into a texture), not a per-frame entry, so the "every frame"
 *       hook fired at most once per process and could not have been the trigger.</li>
 * </ul>
 *
 * <p>The upload itself is <b>not settled</b>: 7.006.424's renderer has two methods with the
 * {@code (float[], int, boolean)} shape that differ only in which texture pair they write, and
 * neither is referenced anywhere in the 38 static dex files, so nothing static says which one the
 * mode-entry path uses. {@link PopGlAnchors} therefore resolves the class but has no unique upload
 * symbol, and this class installs nothing: no per-frame hook, no guessed method, no silent no-op.
 * The 80 ms throttle went with the hook - there is nothing left to throttle.
 *
 * <p>Marker {@code files/jiege/pop_adjust_preview_off} still turns it off for A/B. The install line
 * in {@code ModuleEntry} stays commented out; re-opening this in M4.2 is a separate decision from
 * having the symbols right. <b>M4.2 must bring the 80 ms throttle back with the hook</b>: the last
 * value of a drag has to win, and a drag ticks faster than the upload should run.
 *
 * <p>Log tag {@code PopAdjustPreview}: one line, either the marker or the exact reason it did not
 * install.
 */
public final class PopAdjustPreview {
    private static final String TAG = "PopAdjustPreview";
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_preview_off");

    private PopAdjustPreview() {}

    public static void installCamera(ClassLoader classLoader) {
        if (OFF.exists()) {
            Log.i(TAG, "off (marker), stock viewfinder");
            return;
        }
        PopGlAnchors.install(classLoader);
        if (!PopGlAnchors.ready()) {
            Log.i(TAG, "not installed: " + PopGlAnchors.reason());
            return;
        }
        Log.i(TAG, "not installed: no confirmed trigger on 7.006.424 (the user of "
            + PopGlAnchors.uploadMethod().getName() + " is not in the static dex; M4.2 decision)");
    }
}
