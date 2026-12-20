package local.jiege.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.MediaStore
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import local.jiege.settings.DiagnosticsContract
import local.jiege.settings.ModuleSettings

/** The camera's injection state (DiagnosticsContract); null when the camera is not hooked or not reachable. */
internal object CameraReport {
    /**
     * Also stores the camera's master list when it came along. Blocks, and starts the camera
     * process when it is not running; call off the main thread.
     */
    fun fetch(context: Context): Bundle? = fetchState(context, DiagnosticsContract.CAMERA_AUTHORITY)
}

/** The gallery's injection state; null when the gallery is not hooked. Blocks and starts the gallery process. */
internal object GalleryReport {
    fun fetch(context: Context): Bundle? = fetchState(context, DiagnosticsContract.GALLERY_AUTHORITY)
}

/** Whether the module's LSPosed shared preferences are visible to the hooked apps. */
@Suppress("DEPRECATION")
private fun lsposedActive(context: Context): Boolean = try {
    val preferences = context.getSharedPreferences(ModuleSettings.FILE, Context.MODE_WORLD_READABLE)
    val field = preferences.javaClass.getDeclaredField("mFile").apply { isAccessible = true }
    (field.get(preferences) as java.io.File).parentFile?.isDirectory ?: false
} catch (_: Exception) {
    false
}

private fun fetchState(context: Context, authority: String): Bundle? = try {
    context.contentResolver.call(Uri.parse("content://$authority"), DiagnosticsContract.METHOD_STATE, null, null)
        ?.takeIf { it.containsKey(DiagnosticsContract.KEY_PID) }
} catch (_: Exception) {
    null
}

/** One line of the injection check: passed, or the problem and what to do. */
internal data class Check(val title: String, val ok: Boolean, val detail: String)

internal enum class Health { OK, PENDING, FAILED }

/** Checks the module through root, using the same privileges as the report script. */
internal fun readModuleReport(script: String, timeoutSeconds: Long, action: String = ""): Pair<String, String?> {
    val response = rootCommand(
        """
        module=/data/adb/modules/lafa_look
        if [ ! -f "${'$'}module/module.prop" ]; then
            echo missing
        elif [ -f "${'$'}module/disable" ] || [ -f "${'$'}module/remove" ]; then
            echo inactive
        elif [ ! -f "${'$'}module/bin/$script" ]; then
            echo legacy
        elif report=$(/system/bin/sh "${'$'}module/bin/$script" $action 2>/dev/null); then
            printf 'ok\n%s\n' "${'$'}report"
        else
            echo failed
        fi
        """.trimIndent(),
        timeoutSeconds,
    )
    val problem = when (response?.lineSequence()?.firstOrNull()?.trim()) {
        "ok" -> return response.substringAfter('\n', "") to null
        "missing" -> "没装 OmniCam.zip 模块"
        "inactive" -> "OmniCam.zip 模块已在 KernelSU 中停用或等待卸载"
        "legacy" -> "模块缺少检查脚本，请检查 ZIP 版本"
        "failed" -> "模块检查脚本运行失败"
        else -> "无法读取模块状态，请检查 Root 授权或稍后重试"
    }
    return "" to problem
}

/**
 * The module's /odm mounts, one line per feature, as the module's own script reports them
 * (module/lafa_look/bin/status.sh).
 *
 * Why not stat the paths here: `su` from this app lands in a private mount namespace (HANDOFF 8.9),
 * so a stale view would be reported as "not mounted". The script reads through /proc/1/root - the
 * namespace service.sh mounts in - and compares md5 against the payload, so it answers both
 * "mounted?" and "mounted with the right contents?". Needs root; without it the card says so.
 */
internal object MountReport {
    /** Script key to the title on the card; keys not listed here are ignored. */
    private val titles = linkedMapOf(
        "mod" to "模块挂载",
        "daemon" to "模块守护进程",
        "look" to "滤镜表 look",
        "master" to "大师色彩表",
        "sc" to "饱和度 SC 表",
        "luts" to "滤镜 LUT 目录",
        "config" to "相机配置表",
        "pop" to "POP 模式",
        "wide21" to "21mm 换镜头点",
    )

    /** Blocks for a second or two; call off the main thread. */
    fun fetch(): List<Check> {
        val (output, problem) = readModuleReport("status.sh", 25)
        if (problem != null) return listOf(Check("模块挂载", false, problem))
        val checks = output.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@mapNotNull null
            val title = titles[parts[0]] ?: return@mapNotNull null
            Check(title, parts[1] == "ok", parts[2].trim())
        }.toList()
        return checks.ifEmpty { listOf(Check("模块挂载", false, "检查脚本没有输出（模块版本太旧？）")) }
    }
}

internal class InjectionState(val checks: List<Check>, val health: Health) {
    val summary: String
        get() = when (health) {
            Health.OK -> "注入正常"
            Health.PENDING -> checks.first { !it.ok }.detail
            Health.FAILED -> checks.first { !it.ok }.title + "异常"
        }

    companion object {
        /** Reads the state; does file and package manager I/O, call off the main thread. */
        fun read(context: Context): InjectionState {
            val checks = ArrayList<Check>()
            val lsposed = lsposedActive(context)
            checks += Check("LSPosed", lsposed, if (lsposed) "模块已激活" else "模块未激活，在 LSPosed 中启用并勾选相机、相册、系统框架")
            checks += MountReport.fetch()
            val updated = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
            // A process still running hooks from the previous module APK only needs a restart.
            var stale = 0
            for ((label, report) in listOf("相机" to CameraReport.fetch(context), "相册" to GalleryReport.fetch(context))) {
                when {
                    report == null ->
                        checks += Check("${label}注入", false, if (lsposed) "${label}未被注入，在 LSPosed 中勾选${label}后点“重启$label”" else "${label}未被注入")
                    report.getString(DiagnosticsContract.KEY_MODULE_APK) != context.applicationInfo.sourceDir ||
                        report.getLong(DiagnosticsContract.KEY_START) < updated -> {
                        stale++
                        checks += Check("${label}注入", false, "${label}仍在使用旧版本，点“重启$label”")
                    }
                    !report.getBoolean(DiagnosticsContract.KEY_FILES_MOUNTED, true) ->
                        checks += Check("${label}注入", false, "${label}进程里看不到模块文件，功能已停用。打开 KernelSU 管理器 → 超级用户 → 右上角菜单勾选“显示系统应用” → $label → 选“自定义” → 关闭“卸载模块”，再点“重启$label”")
                    else -> {
                        val missing = report.getInt(DiagnosticsContract.KEY_SYMBOLS_MISSING)
                        val errors = report.getInt(DiagnosticsContract.KEY_ERRORS)
                        if (errors > 0) {
                            checks += Check("${label}注入", false, "$errors 条错误，请导出日志")
                        }
                        if (missing > 0) {
                            val expectedOnLafa = LafaSupport.isLafa && label == "相机"
                            val detail = if (expectedOnLafa) "$missing 个符号未适配本机（对应功能未启用）"
                                else "$missing 个符号未匹配，${label}版本可能不受支持"
                            checks += Check("${label}符号", expectedOnLafa, detail)
                        }
                        if (errors == 0 && missing == 0) {
                            checks += Check("${label}注入", true, "已注入，" + report.getInt(DiagnosticsContract.KEY_SYMBOLS_RESOLVED) + " 个符号")
                        }
                    }
                }
            }
            val problems = checks.count { !it.ok }
            val health = when {
                problems == 0 -> Health.OK
                problems == stale -> Health.PENDING
                else -> Health.FAILED
            }
            return InjectionState(checks, health)
        }
    }
}

/** Stops an app's process and opens it again. */
internal object AppRestart {
    private val settingsWorker = Executors.newSingleThreadExecutor()
    private val settingsRevision = AtomicLong()

    /** Wait for preferences on disk before the next camera process can read them. */
    fun stopCameraAfterSettingsSaved(preferences: SharedPreferences) {
        val revision = settingsRevision.incrementAndGet()
        settingsWorker.execute {
            if (revision != settingsRevision.get()) return@execute
            // A synchronous commit on this instance waits for its earlier apply() writes.
            if (!preferences.edit().commit()) {
                Log.w("OmniCam", "Could not save settings before stopping the camera")
                return@execute
            }
            if (revision == settingsRevision.get()) rootCommand("am force-stop com.oplus.camera")
        }
    }

    /**
     * Returns null on success, else what the user has to do. Needs root (Android 14 lets an app
     * stop only its own processes); without it the app's info page opens for 强行停止.
     * Blocks; call off the main thread.
     */
    fun restart(context: Context, packageName: String, label: String): String? {
        if (rootCommand("am force-stop $packageName") == null) {
            context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "没有 Root 授权，请在应用信息页点“强行停止”后重开$label；或在 KernelSU 中给本应用授权 Root"
        }
        val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return "${label}已结束，找不到${label}入口"
        Thread.sleep(300)
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return null
    }
}

/**
 * Runs a command as root; the output, or null when root is unavailable or the command failed.
 * [mountNamespace] adds `su -M` (the global mount namespace) — needed by module scripts that mount;
 * plain reads and flag writes keep the caller's namespace.
 */
internal fun rootCommand(command: String, timeoutSeconds: Long = 8, mountNamespace: Boolean = false): String? {
    val args = if (mountNamespace) listOf("su", "-M", "-c", command) else listOf("su", "-c", command)
    return commandOutput(args, timeoutSeconds)
}

internal const val MODULE_LOG_DIR = "/data/adb/lafa_logs"

private fun shellPath(path: String): String = "'" + path.replace("'", "'\\''") + "'"

private fun privateLogPath(path: String, type: String, mode: String): String {
    val quoted = shellPath(path)
    return "[ $type $quoted ] && [ ! -L $quoted ] && " +
        "[ \"\$(stat -c '%u:%a' $quoted 2>/dev/null)\" = '0:$mode' ]"
}

internal fun readModuleLogs(command: String, timeoutSeconds: Long, file: String? = null): String? {
    val directoryCheck = privateLogPath(MODULE_LOG_DIR, "-d", "700")
    val fileCheck = if (file == null) "" else "${privateLogPath("$MODULE_LOG_DIR/$file", "-f", "600")} && "
    return rootCommand("$directoryCheck && $fileCheck$command", timeoutSeconds)
}

private fun commandOutput(command: List<String>, timeoutSeconds: Long): String? {
    val process = try {
        ProcessBuilder(command).redirectErrorStream(true).start()
    } catch (_: Exception) {
        return null
    }
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
    val output = FutureTask { process.inputStream.bufferedReader().use { it.readText() } }
    try {
        Thread(output, "omnicam-command-output").apply {
            isDaemon = true
            start()
        }
        val waitNanos = (deadline - System.nanoTime()).coerceAtLeast(0)
        if (!process.waitFor(waitNanos, TimeUnit.NANOSECONDS) || process.exitValue() != 0) return null
        return output.get((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return null
    } catch (_: Exception) {
        return null
    } finally {
        output.cancel(true)
        if (process.isAlive) process.destroyForcibly()
    }
}

/** The exported log: state, module log, camera logs, crashes, mount snapshots and photo metadata. */
internal object LogExport {
    private const val MAX_LOG_BYTES = 4 * 1024 * 1024

    fun fileName(): String = "OmniCam-Hydrogen-日志-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".zip"

    /** Writes the zip; blocks for up to ~40 s when root logs are collected. */
    fun write(context: Context, output: OutputStream) {
        ZipOutputStream(output).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }

            put("00-怎么读.txt", howToRead())

            // ---- what the user and the state look like ----
            put("01-概要.txt", summary(context))
            put("02-设置.txt", settings(context))

            // ---- module side: injection state, its log, mounts ----
            val report = CameraReport.fetch(context)
            put("10-相机注入状态.txt", if (report == null) "相机未被注入或无法连接\n" else
                report.keySet().filter { it != DiagnosticsContract.KEY_LOG }
                    .sorted().joinToString("\n") { "$it = ${report.get(it)}" } +
                    "\n\n" + report.getString(DiagnosticsContract.KEY_LOG).orEmpty() + "\n")

            // ---- the collector's own files (this is the part that used to be missing) ----
            for ((file, title) in listOf(
                "env.txt" to "20-环境快照.txt",
                "mounts.log" to "21-挂载快照.txt",
                "camservice.log" to "22-相机服务事件.txt",
                "photos.log" to "23-照片清单.txt",
                "dmesg.log" to "24-内核日志.txt",
                "cam.log" to "30-相机日志.txt",
                "cam.log.1" to "31-相机日志-上一份.txt",
                "crash.log" to "32-Java崩溃.txt",
                "events.log" to "33-系统事件.txt",
            )) {
                readLogFile(file)?.takeIf { it.isNotBlank() }?.let { put(title, it) }
            }

            // ---- native crashes: the tombstones that name the camera ----
            val tombstoneDir = "$MODULE_LOG_DIR/tombstones"
            val tombstoneName = Regex("tombstone_[0-9]+")
            val tombstoneCheck = privateLogPath(tombstoneDir, "-d", "700")
            val tombstones = readModuleLogs("$tombstoneCheck && ls -td ${shellPath(tombstoneDir)}/tombstone_* 2>/dev/null", 8)
            val paths = tombstones?.lineSequence()?.filter { path ->
                path.startsWith("$tombstoneDir/") && tombstoneName.matches(path.removePrefix("$tombstoneDir/"))
            }?.take(5).orEmpty()
            for (path in paths) {
                val name = path.substringAfterLast('/')
                readModuleLogs("$tombstoneCheck && head -c 200000 ${shellPath(path)}", 12, file = "tombstones/$name")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { put("40-崩溃-$name.txt", it) }
            }

            // ---- photos: size and EXIF of the newest shots ----
            put("50-照片详情.txt", photoDetails(context))

            // ---- LSPosed and the app's own log ----
            // LSPosed 日志两份（modules + verbose），各 1 MB 上下。全拿走会让包变大且大多是框架噪音，
            // 只留最近一份的尾部 1500 行 —— 够看"哪个钩子装失败"。
            val lspd = rootCommand(
                "f=\$(ls -t /data/adb/lspd/log/modules_*.log 2>/dev/null | head -1); " +
                    "[ -n \"\$f\" ] && { echo \"== \$f\"; tail -n 1500 \"\$f\"; }", 15)
            if (lspd != null) put("60-LSPosed.txt", lspd)
            put("61-应用日志.txt", ownLogcat())

            // ---- last resort: the filtered system buffer, in case the collector never ran ----
            val logcat = rootCommand(
                "logcat -d -b main,system -v threadtime -t 30000 2>/dev/null | grep -iE '" +
                    "oplus\\.camera|BasicTone|CombineLut|Meishe|IPU_|APS_|jiege|PopPort' | tail -8000", 20)
            if (logcat != null && logcat.isNotBlank()) put("70-相机日志-现场抓取.txt", logcat)
        }
    }

    /** Reads one of the collector's files through root (the app cannot read /data/adb itself). */
    private fun readLogFile(name: String): String? {
        val path = "$MODULE_LOG_DIR/$name"
        return readModuleLogs("tail -c $MAX_LOG_BYTES ${shellPath(path)}", 20, file = name)
    }

    /**
     * Newest photos: name, bytes, pixel size and the EXIF fields worth knowing about.
     *
     * Both obvious routes fail on this build and are recorded here so nobody retries them:
     *   - `File("/sdcard/DCIM/Camera").listFiles()` → empty (no storage permission declared);
     *   - `MediaStore` query → also empty (Android 17 scopes it hard for an app with no media grant).
     * So: root lists the directory and copies the newest files into the app's own cache, then the
     * normal `ExifInterface` path reads real pixel sizes and EXIF. Root does the copying, the app
     * does the parsing — no shell-side JPEG math (toybox awk proved unreliable for that).
     */
    private fun photoDetails(context: Context): String = buildString {
        appendLine("最近 8 张照片（DCIM/Camera）。root 取文件、本应用解析 EXIF。")
        appendLine()
        val list = rootCommand("ls -t /sdcard/DCIM/Camera/*.jpg /sdcard/DCIM/Camera/*.jpeg 2>/dev/null | head -8", 12)
        val paths = list?.lineSequence()?.filter { it.isNotBlank() }?.toList().orEmpty()
        if (paths.isEmpty()) {
            appendLine("（没有找到照片）")
            return@buildString
        }
        val stage = try {
            Files.createTempDirectory(context.cacheDir.toPath(), "photo_probe-").toFile()
        } catch (_: IOException) {
            null
        }
        try {
            for (path in paths) {
                val source = shellPath(path)
                val name = path.substringAfterLast('/')
                val size = rootCommand("stat -c %s $source", 6)?.trim() ?: "?"
                val stamp = rootCommand("stat -c %y $source", 6)?.trim()?.substringBefore('.') ?: "?"
                appendLine("$name  ${size} B  $stamp")

                val target = try {
                    stage?.let { File.createTempFile("photo-", ".jpg", it) }
                } catch (_: IOException) {
                    null
                }
                if (target == null) {
                    appendLine("    （无法暂存照片，读不到 EXIF）")
                    continue
                }
                try {
                    // Write into an app-owned file so root need not change its mode or ownership.
                    if (rootCommand("cat $source > ${shellPath(target.absolutePath)}", 15) == null) {
                        appendLine("    （root 复制失败，读不到 EXIF）")
                        continue
                    }
                    val info = runCatching { ExifSummary.of(target) }.getOrNull()
                    appendLine("    " + (info ?: "（读不出 EXIF）"))
                } finally {
                    target.delete()
                }
            }
        } finally {
            stage?.delete()
        }
    }

    /** What each file is for, so a bug report can be read without guessing. */
    private fun howToRead(): String = """
        OmniCam Hydrogen 日志包 —— 每个文件看什么

        先看这两个，八成问题能定位：
          01-概要.txt        机型/系统/相机版本/注入状态 8 行。先确认"是不是环境问题"。
          21-挂载快照.txt    带时间戳的挂载体检。看"出问题那一刻"哪一项是 bad。

        功能不对（滤镜没生效、POP 冻结、大师预览发白、饱和度滑杆没反应）：
          21-挂载快照.txt    对应那行是 ok 还是 bad；bad 会直接写原因（没挂上 / 挂的是旧版本 / 内容不对）
          30-相机日志.txt    相机实际走的链路。搜关键词：BasicTone、CombineLut、Meishe、IPU_、APS_
          10-相机注入状态.txt 相机进程里装了哪些钩子、有多少符号没匹配、有没有报错

        相机崩了 / 闪退 / 卡死：
          40-崩溃-*.txt      native 崩溃（相机 HAL 崩在这里，含完整调用栈）
          32-Java崩溃.txt    Java 层崩溃
          22-相机服务事件.txt 谁在什么时候打开/关闭相机；崩溃前往往能看到异常序列
          24-内核日志.txt    相机驱动/ISP 层报错

        成片不对（黑图、尺寸不对、颜色怪）：
          50-照片详情.txt    最新 8 张的文件名/字节数/尺寸。先看尺寸和文件大小对不对
          23-照片清单.txt    照片文件的时间线
          30-相机日志.txt    搜 CaptureRequest / capture_defer / APS_

        其它：
          02-设置.txt        模块所有开关的实际值
          03-大师滤镜配置.txt 大师滤镜列表
          60-LSPosed.txt     LSPosed 框架日志（钩子装载失败时看这里）
          61-应用日志.txt    本应用自己的日志
          20-环境快照.txt    版本/机型/系统/当前 look/开关
          70-相机日志-现场抓取.txt  现场从系统缓冲区抓的一份（采集器没跑时的兜底）

        日志采集默认常开，数据在 /data/adb/lafa_logs/。采集文件超出 4 MiB 时，导出保留该文件最近的 4 MiB。
        想关掉：su -c 'touch /data/adb/modules/lafa_look/config/logs_off' 然后重启。
    """.trimIndent() + "\n"

    private fun summary(context: Context): String = buildString {
        val state = InjectionState.read(context)
        appendLine("导出时间  " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date()))
        appendLine("模块版本  " + version(context, context.packageName))
        appendLine("相机版本  " + version(context, "com.oplus.camera"))
        appendLine("相册版本  " + version(context, "com.coloros.gallery3d"))
        appendLine("设备      ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("系统      Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("构建      ${Build.DISPLAY}")
        appendLine("指纹      ${Build.FINGERPRINT}")
        val moduleLogs = readModuleLogs("true", 8) != null
        appendLine("模块日志  " + if (moduleLogs) "收集目录可读取" else "已跳过：请检查 Root 授权及 OmniCam.zip 模块版本")
        appendLine()
        appendLine("注入状态  " + state.summary)
        for (check in state.checks) appendLine((if (check.ok) "  [正常] " else "  [异常] ") + check.title + "：" + check.detail)
    }

    private fun version(context: Context, packageName: String): String = try {
        val info = context.packageManager.getPackageInfo(packageName, 0)
        "${info.versionName} (${info.longVersionCode})"
    } catch (_: Exception) {
        "未安装"
    }

    /** All module settings; the licence itself stays out. */
    @Suppress("DEPRECATION")
    private fun settings(context: Context): String {
        val preferences = try {
            context.getSharedPreferences(ModuleSettings.FILE, Context.MODE_WORLD_READABLE)
        } catch (_: SecurityException) {
            context.getSharedPreferences(ModuleSettings.FILE, Context.MODE_PRIVATE)
        }
        return preferences.all.toSortedMap().entries.joinToString("\n") { (key, value) ->
            "$key = $value"
        } + "\n"
    }

    private fun ownLogcat(): String = commandOutput(
        listOf("logcat", "-d", "-t", "3000", "--pid", Process.myPid().toString()),
        timeoutSeconds = 5,
    ) ?: "应用日志读取失败或超时\n"
}
