package local.jiege.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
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

    /** True while a POP request is waiting for toggle-pop.sh (Compose observes pendingFlags). */
    internal fun popPending(): Boolean = pendingFlags[ModuleSettings.POP_MODE] == true

    /** Reads flag / enable marker / receipt in one root call; blocks, call off the main thread. */
    internal fun readPopState(): PopState {
        val output = rootCommand(popReadCommand(), 10) ?: return PopState.unknown()
        return parsePopState(output)
    }

    /**
     * Refreshes the POP switch from the module's actual state on the POP executor — the same single
     * thread that runs [changePopMode], so a refresh can never race a user request. It only writes
     * the saved preference after the module's flag / receipt / enable marker agree, and never
     * creates the POP flag or stops the camera. A missing enable marker on an already applied POP
     * is completed by the locked toggle-pop.sh `on` entry (which fast-paths to arming only), never
     * by writing /data/adb/pop/enable here.
     */
    internal fun refreshPopState(onFinished: (PopState) -> Unit) {
        popExecutor.execute {
            val state = readAndReconcilePop()
            mainHandler.post { onFinished(state) }
        }
    }

    private fun readAndReconcilePop(): PopState {
        var state = readPopState()
        if (!state.readable || !state.module) return state
        if (pendingFlags[ModuleSettings.POP_MODE] == true) return state
        if (state.flag && state.applied == "on" && !state.armed) {
            // Complete an interrupted toggle on: toggle-pop.sh holds the module lock and, when the
            // flag + receipt already say on, only arms the marker (no migration, no camera stop).
            val output = rootCommand(popToggleCommand(true), POP_TIMEOUT_SECONDS, mountNamespace = true)
            if (output != null) state = parsePopState(output)
            if (!state.flag || state.applied != "on" || !state.armed) return state
        }
        if (pendingFlags[ModuleSettings.POP_MODE] == true) return state
        val saved = get(ModuleSettings.POP_MODE)
        if (state.flag && state.applied == "on" && state.armed && !saved) {
            commitPopPreference(true)
        } else if (!state.flag && state.applied == "off" && !state.armed && saved) {
            commitPopPreference(false)
        }
        return state
    }

    /**
     * The POP switch's only writer: run toggle-pop.sh on|off, require the receipt (flag, enable
     * marker, pop_applied) to match, and only then save the preference. Runs on its own executor
     * so a slow migration never blocks the other flags' receipt waits.
     */
    internal fun changePopMode(enabled: Boolean, onFinished: (PopResult) -> Unit) {
        if (pendingFlags[ModuleSettings.POP_MODE] == true) return
        pendingFlags[ModuleSettings.POP_MODE] = true
        popExecutor.execute {
            var state = PopState.unknown()
            var ok = false
            try {
                val before = readPopState()
                if (before.readable && !before.module) {
                    state = before
                } else if (before.readable && popMatches(before, enabled)) {
                    state = before
                    ok = true
                } else {
                    val output = rootCommand(
                        popToggleCommand(enabled),
                        POP_TIMEOUT_SECONDS,
                        mountNamespace = true,
                    )
                    if (output != null) state = parsePopState(output)
                    ok = popMatches(state, enabled)
                    if (!ok) {
                        // Timeout or a killed su: the receipt is the authority, not the exit code.
                        val after = readPopState()
                        if (after.readable) state = after
                        ok = popMatches(state, enabled)
                    }
                }
            } catch (error: Throwable) {
                Log.e("OmniCam", "changePopMode failed on=$enabled", error)
                state = readPopState()
                ok = false
            }
            val result = PopResult(ok = ok, requestedOn = enabled, state = state)
            // commit() is deliberately on the executor, not the main thread, and before the pending
            // flag clears so a refresh cannot observe the old preference in between.
            if (ok) commitPopPreference(enabled)
            mainHandler.post {
                pendingFlags.remove(ModuleSettings.POP_MODE)
                onFinished(result)
            }
        }
    }

    private fun commitPopPreference(on: Boolean) {
        if (get(ModuleSettings.POP_MODE) == on) return
        if (!preferences.edit().putBoolean(ModuleSettings.POP_MODE, on).commit()) {
            Log.e("OmniCam", "POP preference commit failed (on=$on)")
        }
    }

    private companion object {
        private val pendingFlags = mutableStateMapOf<String, Boolean>()
        private val flagExecutor = Executors.newSingleThreadExecutor()
        private val popExecutor = Executors.newSingleThreadExecutor()
        private val mainHandler = Handler(Looper.getMainLooper())
        private const val POP_TIMEOUT_SECONDS = 180L

        private fun popSnapshotScript(): String = listOf(
            "m=/data/adb/modules/lafa_look",
            "if [ -f \"${'$'}m/module.prop\" ] && [ ! -f \"${'$'}m/disable\" ] && [ ! -f \"${'$'}m/remove\" ] && [ ! -f \"${'$'}m/config/daemon_stop\" ]; then echo POPMOD=1; else echo POPMOD=0; fi",
            "if [ -f \"${'$'}m/config/pop\" ]; then echo POPFLAG=1; else echo POPFLAG=0; fi",
            "if [ -f /data/adb/pop/enable ]; then echo POPARM=1; else echo POPARM=0; fi",
            "echo \"POPAPPLIED=${'$'}(head -n 1 \"${'$'}m/config/pop_applied\" 2>/dev/null)\"",
            "echo \"POPDETAIL=${'$'}(head -n 1 \"${'$'}m/config/pop_detail\" 2>/dev/null)\"",
        ).joinToString("\n")

        private fun popReadCommand(): String = popSnapshotScript() + "\nexit 0"

        private fun popToggleCommand(on: Boolean): String =
            "sh /data/adb/modules/lafa_look/bin/toggle-pop.sh " + (if (on) "on" else "off") +
                " >/dev/null 2>&1\n" +
                "echo \"POPRC=${'$'}?\"\n" +
                popSnapshotScript() +
                "\nexit 0"

        private fun parsePopState(output: String): PopState {
            var module = false
            var flag = false
            var armed = false
            var applied = ""
            var detail = ""
            var saw = false
            for (raw in output.lineSequence()) {
                val line = raw.trim()
                when {
                    line.startsWith("POPMOD=") -> { module = line.endsWith("=1"); saw = true }
                    line.startsWith("POPFLAG=") -> { flag = line.endsWith("=1"); saw = true }
                    line.startsWith("POPARM=") -> { armed = line.endsWith("=1"); saw = true }
                    line.startsWith("POPAPPLIED=") -> { applied = line.substringAfter('=').trim(); saw = true }
                    line.startsWith("POPDETAIL=") -> { detail = line.substringAfter('=').trim(); saw = true }
                }
            }
            return PopState(saw, module, flag, armed, applied, detail)
        }

        private fun popMatches(state: PopState, enabled: Boolean): Boolean {
            if (!state.readable || !state.module) return false
            return if (enabled) {
                state.flag && state.applied == "on" && state.armed
            } else {
                !state.flag && state.applied == "off" && !state.armed
            }
        }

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

/** Root-side POP facts read in one su call; the switch reads these, not the saved preference. */
internal data class PopState(
    val readable: Boolean,
    val module: Boolean,
    val flag: Boolean,
    val armed: Boolean,
    val applied: String,
    val detail: String,
) {
    /** The user-visible on state: the desired flag exists and the last receipt is not a failed on. */
    val on: Boolean get() = readable && module && flag && applied != "failed-on"
    val failed: Boolean get() = applied == "failed-on" || applied == "failed-off"

    companion object {
        fun unknown() = PopState(false, false, false, false, "", "")
    }
}

/** Outcome of one toggle-pop.sh request; the preference is only written when ok. */
internal data class PopResult(val ok: Boolean, val requestedOn: Boolean, val state: PopState)
