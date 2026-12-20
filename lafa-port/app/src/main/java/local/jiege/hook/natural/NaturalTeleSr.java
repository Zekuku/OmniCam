package local.jiege.hook.natural;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/** Suppresses the stock AI telescope request without changing its saved camera preference. */
final class NaturalTeleSr {
    private NaturalTeleSr() {}

    static void install() {
        Symbols symbols = Symbols.get();
        Method parameters = symbols.method("NaturalTeleSr.parameters");
        Field requestTag = symbols.field("NaturalTeleSr.tag");
        Field enabled = symbols.field("NaturalTeleSr.enabled");
        AtomicBoolean logged = new AtomicBoolean();
        XposedBridge.hookMethod(parameters, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws IllegalAccessException {
                if (!Settings.get(ModuleSettings.NATURAL_MODE) || !Settings.get(ModuleSettings.NATURAL_NO_TELE_SR)) return;
                if (!"common".equals(XposedHelpers.callMethod(param.thisObject, "getCurrentModeName"))) return;
                Object event = param.args[0];
                Object tag = event == null ? null : requestTag.get(event);
                if (tag == null || !enabled.getBoolean(tag)) return;
                enabled.setBoolean(tag, false);
                if (logged.compareAndSet(false, true)) Log.i("NaturalMode", "AI telescope request disabled (photo)");
            }
        });
    }
}
