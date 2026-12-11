package local.jiege.hook.pop;

import local.jiege.hook.common.Log;

/**
 * POP port: the retro camera (POP) mode. Its settings, LUTs and Polaroid assets are staged by the
 * KSU module; the native half (pop_path_remap.cpp) redirects ODM reads to them.
 */
public final class PopPort {
    private static final String TAG = "PopPort";

    private PopPort() {}

    /**
     * UI assets only (guide images, capsule/title animations). The lafa branch of ModuleEntry
     * installs its hooks one by one and never calls {@link #installCamera}, so it calls this.
     */
    public static void installResources(ClassLoader classLoader) {
        try {
            PopResources.install(classLoader);
        } catch (Throwable error) {
            Log.e(TAG, "POP resource hooks unavailable", error);
        }
    }

    /** POP high pixel: in good light POP uses photo mode's 25M output decision (module setting). */
    public static void installHighPixel(ClassLoader classLoader) {
        PopHighPixel.install(classLoader);
    }

    /** @param mainProcess resources are only needed in the camera's main process */
    public static void installCamera(ClassLoader classLoader, boolean mainProcess) {
        if (mainProcess) {
            try {
                PopResources.install(classLoader);
            } catch (Throwable error) {
                Log.e(TAG, "POP resource hooks unavailable", error);
            }
        }
        try {
            PopShutterGeometry.install(classLoader);
        } catch (Throwable error) {
            Log.e(TAG, "POP shutter geometry fix unavailable", error);
        }
        try {
            PopFaceRetouchGuard.install(classLoader);
        } catch (Throwable error) {
            Log.e(TAG, "POP face retouch guard unavailable", error);
        }
        try {
            PopHighPixel.install(classLoader);
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel hook unavailable", error);
        }
        try {
            PopSdrStyle.installCamera(classLoader);
        } catch (Throwable error) {
            Log.e(TAG, "POP SDR style hook unavailable", error);
        }
    }
}
