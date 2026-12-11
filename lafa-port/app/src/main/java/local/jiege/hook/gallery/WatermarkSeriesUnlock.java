package local.jiege.hook.gallery;

import android.content.Context;
import android.content.res.Resources;
import android.os.Build;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Gallery photo editor: the hasselblad and LUMO master watermarks for every photo.
 *
 * The editor builds its watermark tabs from the photo's WatermarkInfo: hasselblad needs the device
 * block marked as a hasselblad photo and LUMO as a LUMO photo, and every tab is selectable only
 * for photos with a device name, a supported format and an OPPO / OnePlus / realme EXIF make
 * (WatermarkMasterVM, "[isPhotoSupportWatermark]"). Each WatermarkInfo is built with a device
 * block carrying both marks (the phone's market name when the photo has none) and the selectable
 * check answers true. A photo without EXIF make and model (a screenshot) gets the phone's maker and
 * market name in its WatermarkContent, which the watermark text reads.
 *
 * The gallery also asks its configuration whether a series exists at all; "hasselblad device",
 * "hasselblad watermark" and "LUMO watermark" are false on this phone and are answered true here.
 * On this build the hasselblad switch must stay false: its true branch demands that the photo
 * itself carry the hasselblad mark, while the false branch only asks the realme brand.
 *
 * Two things are still missing on this phone and are supplied behind the editor's back:
 *   - the master style list skips a series whose WatermarkInfo slot is empty, so the VM's empty
 *     slots are filled with a marked stand-in while the list is built;
 *   - the built list drops the hasselblad and LUMO entries again before it reaches the tab strip,
 *     so they are appended to the result; the three series are then moved to the order the tab
 *     strip shows (HASSELBLAD, 理光 GR, LUMO, then 个性画框 / 文字水印 / 隐私水印).
 *
 * The Ricoh GR series is native on this phone (its own flag is already true), so it is left alone
 * and its block is never injected: only a photo that carries gr.effect.info keeps the GR tab.
 */
public final class WatermarkSeriesUnlock {
    private static final String TAG = "WatermarkSeriesUnlock";
    private static final String GR_INFO = "com.oplus.gallery.foundation.codec.extend.GRInfo";
    /** Series tabs appended when the list drops them; one id and one label resource each. */
    private static final String[][] APPENDED = {
        {"picture3d_editor_id_watermark_master_hasselblad", "picture_editor_text_watermark_master_hasselblad"},
        {"picture3d_editor_id_watermark_master_lumo", "picture3d_editor_personalise_lumo_image"},
        {"picture3d_editor_id_watermark_master_realme_gr", "picture_edtior_text_watermark_ricoh_GR"},
    };

    /** VM slots whose value this hook replaced for one build, and what to put back. */
    private static final Map<Object, List<Object[]>> SWAPPED = Collections.synchronizedMap(new WeakHashMap<>());

    private WatermarkSeriesUnlock() {}

    /**
     * @param ricohSeries whether the Ricoh GR series is being ported, as on the reference device.
     *                    False keeps the phone's own GR watermark (only GR photos carry it) and adds
     *                    the hasselblad and LUMO tabs this build drops.
     */
    public static void installGallery(ClassLoader classLoader, boolean ricohSeries) {
        Symbols symbols = Symbols.get();
        Log.guard(TAG, "watermark series gates", () -> hookSeriesGates(symbols, ricohSeries));
        Log.guard(TAG, "watermark info marks", () -> hookWatermarkInfo(symbols, classLoader, ricohSeries));
        Log.guard(TAG, "watermark model text", () -> hookWatermarkContent(symbols));
        Log.guard(TAG, "watermark tabs selectable", () ->
            XposedBridge.hookMethod(symbols.method("MasterVM.photoSupports"), XC_MethodReplacement.returnConstant(Boolean.TRUE)));
        Log.guard(TAG, "watermark style list", () -> hookStyleList(symbols, ricohSeries));
        Log.guard(TAG, "camera watermark page", () -> CameraWatermark.install(classLoader, symbols));
        Log.i(TAG, "installed, ricoh series " + (ricohSeries ? "ported" : "native"));
    }

    /**
     * The master style list is built once per editing session. Photos without camera watermark data
     * leave the VM's WatermarkInfo slots empty, and a real one may predate the marks installed here,
     * so the slots are swapped for a marked stand-in while the list is built and put back after.
     * The two series tabs this build builds and then drops are appended to the result.
     */
    private static void hookStyleList(Symbols symbols, final boolean ricohSeries) {
        Method method = symbols.method("MasterVM.seriesList");
        Class<?> vmClass = method.getDeclaringClass();
        final Class<?> infoClass = symbols.cls("WatermarkInfo");
        List<Field> slots = new ArrayList<>();
        for (Class<?> c = vmClass; c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != infoClass) continue;
                f.setAccessible(true);
                slots.add(f);
            }
        }
        if (slots.isEmpty()) throw new IllegalStateException("no WatermarkInfo slot on " + vmClass.getName());
        final List<Field> fields = slots;
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    Object vm = param.args[0];
                    Object standIn = null;
                    List<Object[]> swapped = new ArrayList<>();
                    for (Field field : fields) {
                        Object value = field.get(vm);
                        if (value == null) {
                            if (standIn == null) standIn = syntheticInfo(infoClass);
                            if (standIn == null) break;
                            field.set(vm, standIn);
                            swapped.add(new Object[] {vm, field, null});
                        } else {
                            markDevice(value, swapped);
                        }
                    }
                    if (!swapped.isEmpty()) SWAPPED.put(vm, swapped);
                } catch (Throwable error) {
                    Log.e(TAG, "style list before failed", error);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                try {
                    restore(param.args[0]);
                    Object result = param.getResult();
                    if (ricohSeries || !(result instanceof List)) return;
                    List<Object> tabs = (List<Object>) result;
                    appendMissing(tabs);
                    reorderSeries(tabs);
                } catch (Throwable error) {
                    Log.e(TAG, "style list after failed", error);
                }
            }

            private void restore(Object vm) {
                List<Object[]> swapped = SWAPPED.remove(vm);
                if (swapped == null) return;
                for (Object[] entry : swapped) {
                    try {
                        ((Field) entry[1]).set(entry[0], entry[2]);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        Log.i(TAG, "style list hooked");
    }

    /**
     * The list builder creates the hasselblad and LUMO tabs and then drops them; they are put back
     * here. The item is an obfuscated holder of (id, label resource, tag, extra, type); 12 is the
     * value the builder itself uses for these entries and the label is the resource it names them
     * with in the stock list.
     */
    private static void appendMissing(List<Object> list) {
        if (list.isEmpty()) return;
        try {
            Context context = (Context) XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.AndroidAppHelper", null), "currentApplication");
            if (context == null) return;
            Resources resources = context.getResources();
            String pkg = context.getPackageName();
            Constructor<?> constructor = seriesItemConstructor(list.get(0).getClass());
            for (String[] series : APPENDED) {
                int id = resources.getIdentifier(series[0], "id", pkg);
                int label = resources.getIdentifier(series[1], "string", pkg);
                if (id == 0 || label == 0) {
                    Log.i(TAG, "series resources missing: " + series[0] + " " + id + "/" + label);
                    continue;
                }
                if (contains(list, id)) continue;
                Object item = constructor.newInstance(id, label, null, null, 12);
                XposedHelpers.callMethod(item, "setSelectable", true);
                list.add(item);
                Log.i(TAG, "series tab added: " + series[0]);
            }
        } catch (Throwable error) {
            Log.e(TAG, "series tab append failed", error);
        }
    }

    /** The stock item takes an optional extra object whose type varies by gallery version. */
    private static Constructor<?> seriesItemConstructor(Class<?> itemClass) throws NoSuchMethodException {
        Constructor<?> match = null;
        for (Constructor<?> candidate : itemClass.getDeclaredConstructors()) {
            Class<?>[] types = candidate.getParameterTypes();
            if (types.length != 5 || types[0] != int.class || types[1] != int.class
                    || types[2] != String.class || types[3].isPrimitive() || types[4] != int.class) continue;
            if (match != null) throw new NoSuchMethodException("multiple series item constructors on " + itemClass.getName());
            match = candidate;
        }
        if (match == null) throw new NoSuchMethodException("no series item constructor on " + itemClass.getName());
        match.setAccessible(true);
        return match;
    }

    private static boolean contains(List<Object> list, int id) {
        for (Object item : list) if (idOf(item) == id) return true;
        return false;
    }

    /**
     * The tab strip follows the list order. The editor asks for HASSELBLAD, 理光 GR, LUMO first and
     * then the stock tails (个性画框 / 文字水印 / 隐私水印). The builder walks the id array in its
     * resource order and this class appends the dropped series at the end, so the three series are
     * moved to the front here; the strip's own "无" entry, when the list has one, stays ahead of
     * them exactly as it was.
     */
    private static void reorderSeries(List<Object> list) {
        try {
            Context context = (Context) XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.AndroidAppHelper", null), "currentApplication");
            if (context == null) return;
            Resources resources = context.getResources();
            String pkg = context.getPackageName();
            int none = resources.getIdentifier("picture3d_editor_id_watermark_master_none", "id", pkg);
            int hasselblad = resources.getIdentifier("picture3d_editor_id_watermark_master_hasselblad", "id", pkg);
            int gr = resources.getIdentifier("picture3d_editor_id_watermark_master_realme_gr", "id", pkg);
            int lumo = resources.getIdentifier("picture3d_editor_id_watermark_master_lumo", "id", pkg);
            if (hasselblad == 0 || gr == 0 || lumo == 0) {
                Log.i(TAG, "series order skipped: " + none + "/" + hasselblad + "/" + gr + "/" + lumo);
                return;
            }
            List<Object> head = new ArrayList<>();
            Object noneItem = removeId(list, none);
            if (noneItem != null) head.add(noneItem);
            for (int id : new int[] {hasselblad, gr, lumo}) {
                Object item = removeId(list, id);
                if (item != null) head.add(item);
            }
            if (head.isEmpty()) return;
            list.addAll(0, head);
            StringBuilder order = new StringBuilder();
            for (Object item : list) {
                if (order.length() > 0) order.append(',');
                order.append(Integer.toHexString(idOf(item)));
            }
            Log.i(TAG, "series order " + order);
        } catch (Throwable error) {
            Log.e(TAG, "series order failed", error);
        }
    }

    /** Removes the first item carrying the id, returning it; null when the list has none. */
    private static Object removeId(List<Object> list, int id) {
        if (id == 0) return null;
        for (java.util.Iterator<Object> it = list.iterator(); it.hasNext(); ) {
            Object item = it.next();
            if (idOf(item) != id) continue;
            it.remove();
            return item;
        }
        return null;
    }

    /** The stock item keeps the id used by the strip in its first field. */
    private static int idOf(Object item) {
        try {
            Field field = item.getClass().getDeclaredFields()[0];
            field.setAccessible(true);
            return field.getInt(item);
        } catch (Throwable error) {
            return 0;
        }
    }

    /** Marks the device block of an existing WatermarkInfo in place; false when it has none. */
    private static boolean markDevice(Object info, List<Object[]> swapped) {
        try {
            for (Field field : info.getClass().getDeclaredFields()) {
                Device device = Device.of(field.getType());
                if (device == null) continue;
                field.setAccessible(true);
                Object current = field.get(info);
                field.set(info, device.marked(current));
                swapped.add(new Object[] {info, field, current});
                return true;
            }
        } catch (Throwable error) {
            Log.e(TAG, "mark device failed", error);
        }
        return false;
    }

    /** A WatermarkInfo with every block null except a device block marked hasselblad and LUMO. */
    private static Object syntheticInfo(Class<?> infoClass) {
        try {
            Constructor<?> widest = null;
            for (Constructor<?> candidate : infoClass.getDeclaredConstructors()) {
                if (candidate.getParameterTypes().length == 0) continue;
                if (widest == null || candidate.getParameterTypes().length > widest.getParameterTypes().length) widest = candidate;
            }
            if (widest == null) return null;
            Class<?>[] types = widest.getParameterTypes();
            Object[] args = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                Class<?> type = types[i];
                if (!type.isPrimitive()) continue;
                if (type == boolean.class) args[i] = Boolean.FALSE;
                else if (type == int.class) args[i] = Integer.valueOf(0);
                else if (type == long.class) args[i] = Long.valueOf(0L);
                else if (type == float.class) args[i] = Float.valueOf(0f);
                else if (type == double.class) args[i] = Double.valueOf(0d);
                else if (type == char.class) args[i] = Character.valueOf((char) 0);
                else if (type == byte.class) args[i] = Byte.valueOf((byte) 0);
                else if (type == short.class) args[i] = Short.valueOf((short) 0);
            }
            for (int i = 0; i < types.length; i++) {
                Device device = Device.of(types[i]);
                if (device == null) continue;
                args[i] = device.marked(args[i]);
                break;
            }
            widest.setAccessible(true);
            return widest.newInstance(args);
        } catch (Throwable error) {
            Log.e(TAG, "synthetic watermark info failed", error);
            return null;
        }
    }

    /** The configuration switches the gallery reads to decide which watermark series it offers. */
    private static void hookSeriesGates(Symbols symbols, boolean ricohSeries) {
        final Set<String> forced = new HashSet<>();
        // Deliberately NOT forced: feature_is_support_hassel_watermark. On this gallery build the
        // true branch demands the photo itself carry the hasselblad mark, while the false branch
        // only asks the realme brand — which is what "unlock for every photo" needs.
        forced.add("feature_is_support_hassel_device");
        forced.add("feature_is_support_lumo_watermark");
        forced.add("is_realme_brand");
        if (ricohSeries) forced.add("feature_is_camera_gr_supported");
        // The gallery asks its configuration through several overloads of one helper, so every
        // static boolean getter that takes a key String is answered here.
        final Class<?> config = symbols.method("Config.getBoolean").getDeclaringClass();
        int hooked = 0;
        for (Method candidate : config.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isStatic(candidate.getModifiers())) continue;
            if (candidate.getReturnType() != boolean.class) continue;
            boolean takesKey = false;
            for (Class<?> parameter : candidate.getParameterTypes()) if (parameter == String.class) takesKey = true;
            if (!takesKey) continue;
            candidate.setAccessible(true);
            XposedBridge.hookMethod(candidate, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    for (Object argument : param.args) {
                        if (!(argument instanceof String)) continue;
                        // The camera page builds its HASSELBLAD group behind this key; only that
                        // page answers it true (the album editor must keep the stock answer: its
                        // true branch demands a photo that carries the hasselblad mark).
                        if (!forced.contains(argument)) {
                            if (!"feature_is_support_hassel_watermark".equals(argument)) continue;
                            if (!CameraWatermark.inCameraSession()) continue;
                        }
                        param.setResult(Boolean.TRUE);
                        return;
                    }
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("no boolean config getter in " + config.getName());
    }

    private static void hookWatermarkInfo(Symbols symbols, ClassLoader classLoader, boolean ricohSeries) throws Throwable {
        Class<?> realmeInfo = symbols.cls("RealmeWatermarkInfo");
        // The GR block is supplied on both branches now: the Ricoh series is offered for every
        // photo, and a photo without gr.effect.info would otherwise have no GR tab at all.
        Class<?> grInfo = XposedHelpers.findClass(GR_INFO, classLoader);
        Constructor<?> realmeWithGr = constructor(realmeInfo, grInfo);
        int hooked = 0;
        for (Constructor<?> constructor : symbols.cls("WatermarkInfo").getDeclaredConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            int realmeIndex = indexOf(types, realmeInfo);
            if (types.length == 0 || realmeIndex < 0) continue;
            Device device = Device.of(types[0]);
            if (device == null) continue;
            XposedBridge.hookMethod(constructor, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    param.args[0] = device.marked(param.args[0]);
                    param.args[realmeIndex] = withGr(param.args[realmeIndex], realmeInfo, realmeWithGr, grInfo);
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("no WatermarkInfo constructor with device and realme blocks");
    }

    /** WatermarkContent(make, deviceName, location, time, shooting info, location array, address). */
    private static void hookWatermarkContent(Symbols symbols) {
        int hooked = 0;
        for (Constructor<?> constructor : symbols.cls("WatermarkContent").getDeclaredConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            if (types.length != 7 || types[0] != String.class || types[1] != String.class) continue;
            XposedBridge.hookMethod(constructor, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (blank(param.args[0])) param.args[0] = Build.MANUFACTURER;
                    if (blank(param.args[1])) param.args[1] = marketName();
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("no WatermarkContent constructor");
    }

    private static boolean blank(Object text) {
        return !(text instanceof String) || ((String) text).trim().isEmpty();
    }

    private static Object withGr(Object realme, Class<?> realmeInfo, Constructor<?> realmeWithGr, Class<?> grInfo) throws Throwable {
        Object[] parts = new Object[realmeWithGr.getParameterTypes().length];
        if (realme != null) {
            for (int i = 0; i < parts.length; i++) parts[i] = fieldOfType(realmeInfo, realmeWithGr.getParameterTypes()[i]).get(realme);
        }
        int grIndex = parts.length - 1;
        if (parts[grIndex] != null) return realme;
        parts[grIndex] = grInfo.getDeclaredConstructor().newInstance();
        return realmeWithGr.newInstance(parts);
    }

    /** The constructor that takes every field (the GR block last). */
    private static Constructor<?> constructor(Class<?> cls, Class<?> last) {
        for (Constructor<?> constructor : cls.getDeclaredConstructors()) {
            Class<?>[] types = constructor.getParameterTypes();
            if (types.length > 0 && types[types.length - 1] == last && types.length == instanceFields(cls)) {
                constructor.setAccessible(true);
                return constructor;
            }
        }
        throw new IllegalStateException("no full constructor in " + cls.getName());
    }

    private static int instanceFields(Class<?> cls) {
        int count = 0;
        for (Field field : cls.getDeclaredFields()) if (!Modifier.isStatic(field.getModifiers())) count++;
        return count;
    }

    private static Field fieldOfType(Class<?> cls, Class<?> type) {
        for (Field field : cls.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && field.getType() == type) {
                field.setAccessible(true);
                return field;
            }
        }
        throw new IllegalStateException("no " + type.getName() + " field in " + cls.getName());
    }

    private static int indexOf(Class<?>[] types, Class<?> type) {
        for (int i = 0; i < types.length; i++) if (types[i] == type) return i;
        return -1;
    }

    /** The device block (WatermarkDevice): name, sub-watermark type, hasselblad photo, LUMO photo. */
    private static final class Device {
        final Constructor<?> constructor;
        final Field name;
        final Field subType;

        private Device(Constructor<?> constructor, Field name, Field subType) {
            this.constructor = constructor;
            this.name = name;
            this.subType = subType;
        }

        static Device of(Class<?> cls) {
            try {
                Constructor<?> constructor = cls.getDeclaredConstructor(String.class, int.class, boolean.class, boolean.class);
                constructor.setAccessible(true);
                return new Device(constructor, fieldOfType(cls, String.class), fieldOfType(cls, int.class));
            } catch (Throwable error) {
                return null;
            }
        }

        Object marked(Object device) throws Throwable {
            String deviceName = device != null ? (String) name.get(device) : null;
            if (blank(deviceName)) deviceName = marketName();
            int type = device != null ? subType.getInt(device) : 0;
            return constructor.newInstance(deviceName, type, true, true);
        }
    }

    private static String marketName() {
        try {
            Object name = XposedHelpers.callStaticMethod(Class.forName("android.os.SystemProperties"), "get", "ro.vendor.oplus.market.name", "");
            if (name instanceof String && !((String) name).isEmpty()) return (String) name;
        } catch (Throwable ignored) {
        }
        return Build.MODEL;
    }
}

