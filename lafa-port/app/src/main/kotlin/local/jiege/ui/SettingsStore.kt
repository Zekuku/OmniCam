package local.jiege.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import java.util.concurrent.Executors
import local.jiege.settings.ModuleSettings

/**
 * Module settings as the hooks read them. LSPosed (xposedsharedprefs) makes a world-readable
 * file available to the hooked camera; without an active LSPosed it falls back to private mode,
 * where the UI still works but the hooks see defaults.
 *
 * Many settings are read when the camera starts (configs, mode lists, staged files), so every change
 * stops the camera in the background; it opens with the new settings next time.
 */
class SettingsStore(context: Context) {
    internal data class ModuleFlagState(val checked: Boolean, val pending: Boolean)

    private val preferences: SharedPreferences = open(context)

    fun get(key: String): Boolean = preferences.getBoolean(key, ModuleSettings.defaultValue(key))

    fun set(key: String, value: Boolean) {
        if (get(key) == value) return
        save(preferences.edit().putBoolean(key, value))
    }

    // Compose observes the request through pendingFlags and reads the saved value after it finishes.
    internal fun moduleFlagState(key: String): ModuleFlagState =
        ModuleFlagState(checked = get(key), pending = pendingFlags[key] == true)

    // Called on the main thread. The operation survives leaving the settings page.
    internal fun changeModuleFlag(
        key: String,
        flag: String,
        receipt: String,
        enabled: Boolean,
        onFinished: (Boolean) -> Unit,
    ) {
        if (pendingFlags[key] == true || get(key) == enabled) return
        pendingFlags[key] = true
        flagExecutor.execute {
            val applied = applyModuleFlag(flag, receipt, enabled)
            mainHandler.post {
                if (applied) set(key, enabled)
                pendingFlags.remove(key)
                onFinished(applied)
            }
        }
    }

    fun getInt(key: String): Int = preferences.getInt(key, ModuleSettings.defaultInt(key))

    fun setInt(key: String, value: Int) {
        if (getInt(key) == value) return
        save(preferences.edit().putInt(key, value))
    }

    fun getString(key: String): String = preferences.getString(key, ModuleSettings.defaultString(key)) ?: ModuleSettings.defaultString(key)

    fun setString(key: String, value: String) {
        if (getString(key) == value) return
        save(preferences.edit().putString(key, value))
    }

    private fun save(editor: SharedPreferences.Editor) {
        editor.apply()
        AppRestart.stopCameraAfterSettingsSaved(preferences)
    }

    private companion object {
        private val pendingFlags = mutableStateMapOf<String, Boolean>()
        private val flagExecutor = Executors.newSingleThreadExecutor()
        private val mainHandler = Handler(Looper.getMainLooper())

        private fun applyModuleFlag(flag: String, receipt: String, enabled: Boolean): Boolean {
            val wanted = if (enabled) "on" else "off"
            return rootCommand(
                """
                cd /data/adb/modules/lafa_look || exit 1
                test -f module.prop && test ! -f disable && test ! -f remove &&
                    test ! -f config/daemon_stop || exit 1
                path=config/$flag
                previous=off
                test ! -f "${'$'}path" || previous=on
                set_flag() {
                    if [ "${'$'}1" = on ]; then
                        touch "${'$'}path"
                    else
                        rm -f "${'$'}path"
                    fi
                }
                read_state() {
                    applied=
                    read -r applied stamp 2>/dev/null < config/$receipt || true
                }
                wait_for_state() {
                    i=0
                    while [ "${'$'}i" -lt 50 ]; do
                        read_state
                        [ "${'$'}applied" != "${'$'}1" ] || return 0
                        [ "${'$'}applied" != "failed-${'$'}1" ] || return 1
                        sleep 0.2
                        i=${'$'}((i+1))
                    done
                    return 2
                }
                # After a rollback, the daemon may still be reporting the previous attempt at
                # the requested state. Leave the restored flag in place until it sees the rollback.
                read_state
                if [ "${'$'}previous" != $wanted ]; then
                    case "${'$'}applied" in
                        $wanted|failed-$wanted)
                            wait_for_state "${'$'}previous"
                            [ "${'$'}?" -ne 2 ] || exit 1
                            ;;
                    esac
                fi
                set_flag $wanted || exit 1
                wait_for_state $wanted && exit 0
                # Restore the previous request if the daemon could not apply the new one.
                set_flag "${'$'}previous"
                exit 1
                """.trimIndent(),
                timeoutSeconds = 25,
            ) != null
        }

        @SuppressLint("WorldReadableFiles")
        @Suppress("DEPRECATION")
        fun open(context: Context): SharedPreferences = try {
            context.getSharedPreferences(ModuleSettings.FILE, Context.MODE_WORLD_READABLE)
        } catch (_: SecurityException) {
            context.getSharedPreferences(ModuleSettings.FILE, Context.MODE_PRIVATE)
        }
    }
}
