package local.jiege.ui

import android.os.Build
import android.widget.Toast
import java.util.Locale
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.theme.CouiColor
import com.itos.coui.theme.CouiTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.jiege.settings.DiagnosticsContract
import local.jiege.settings.ModuleSettings

private const val CAMERA_PACKAGE = "com.oplus.camera"
private val DIAGNOSTIC_PLACEHOLDERS = listOf("LSPosed", "KSU 模块", "相机注入", "相册注入")

/**
 * The 状态 tab: the status banner, the live diagnostics and the version/device facts, laid out
 * exactly like the reference OmniCam Opus app. The distribution-only 校验/授权 slot is left out.
 */
@Composable
internal fun HomeTab(
    contentPadding: PaddingValues,
    overscrollEffect: OverscrollEffect,
    listState: LazyListState,
    onOpenLog: () -> Unit,
) {
    val context = LocalContext.current
    val state = rememberInjectionState()
    val moduleVersion = rememberVersionName(context.packageName)
    // "Hydrogen 1.3.0-M48-pop-switch" -> "1.3.0-M48-pop-switch": the brand is already on the banner.
    val moduleVersionShort = moduleVersion.substringAfter(' ', moduleVersion)
    val cameraVersion = rememberVersionName(CAMERA_PACKAGE)
    val galleryVersion = rememberVersionName(DiagnosticsContract.GALLERY_PACKAGE)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        overscrollEffect = overscrollEffect,
    ) {
        item(key = "status_banner") {
            StatusBannerCard(
                version = moduleVersion,
                state = state,
                onOpenEasterEgg = {},
                modifier = Modifier
                    .padding(horizontal = CouiPageDefaults.horizontalMargin)
                    .padding(top = 12.dp)
                    .fillMaxWidth(),
            )
        }
        item(key = "diagnostics") {
            val checks = state.value?.checks
            val red = if (CouiTheme.isDark) CouiColor.Night.RED else CouiColor.Day.RED
            UiGroup(title = "运行诊断") {
                if (checks == null) {
                    DIAGNOSTIC_PLACEHOLDERS.forEachIndexed { idx, title ->
                        UiInfoRow(
                            title = title,
                            summary = "正在读取运行状态",
                            value = "检查中",
                        )
                        if (idx < DIAGNOSTIC_PLACEHOLDERS.lastIndex) UiDivider()
                    }
                } else {
                    checks.forEachIndexed { idx, check ->
                        UiInfoRow(
                            title = check.title,
                            summary = check.detail,
                            summaryColor = if (check.ok) CouiTheme.colorScheme.onSurfaceVariant else red,
                            value = if (check.ok) "正常" else "异常",
                            valueColor = if (check.ok) CouiTheme.colorScheme.onSurfaceVariant else red,
                        )
                        if (idx < checks.lastIndex) UiDivider()
                    }
                }
                UiDivider()
                CouiNavRow(
                    title = "日志与调试",
                    summary = "系统日志、诊断包导出与帧转储",
                    onClick = onOpenLog,
                )
            }
        }
        item(key = "device_info") {
            UiGroup(title = "版本与设备") {
                UiInfoRow(icon = InfoModuleIcon, title = "模块版本", value = moduleVersionShort)
                UiDivider()
                UiInfoRow(icon = CameraIcon, title = "相机版本", value = cameraVersion)
                UiDivider()
                UiInfoRow(icon = GalleryIcon, title = "相册版本", value = galleryVersion)
                UiDivider()
                UiInfoRow(icon = PhoneIcon, title = "设备型号", value = "${Build.MANUFACTURER} ${Build.MODEL}")
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun rememberVersionName(packageName: String): String {
    val context = LocalContext.current
    return remember(packageName) {
        try {
            context.packageManager.getPackageInfo(packageName, 0).versionName ?: "未知"
        } catch (_: Exception) {
            "未安装"
        }
    }
}

/** The injection state, read again whenever the app comes back to the front and after a restart. */
internal class InjectionHolder {
    var value by mutableStateOf<InjectionState?>(null)
    var revision by mutableIntStateOf(0)
}

private val injectionHolder = InjectionHolder()

@Composable
internal fun rememberInjectionState(): InjectionHolder {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(resumed, injectionHolder.revision) {
        if (resumed) injectionHolder.value = withContext(Dispatchers.IO) { InjectionState.read(context.applicationContext) }
    }
    return injectionHolder
}

/** The log page: the module's always-on collector, plus the export. */
@Composable
internal fun LogScreen(
    contentPadding: PaddingValues,
    overscrollEffect: OverscrollEffect,
    listState: LazyListState,
) {
    val context = LocalContext.current
    val store = remember(context) { SettingsStore(context) }
    val scope = rememberCoroutineScope()
    val scheme = CouiTheme.colorScheme
    val red = if (CouiTheme.isDark) CouiColor.Night.RED else CouiColor.Day.RED
    var status by remember { mutableStateOf<LogStatus?>(null) }
    var busy by remember { mutableStateOf(false) }
    var collectorBusy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { status = withContext(Dispatchers.IO) { LogStatus.read() } }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)!!.use { LogExport.write(context.applicationContext, it) }
                }
            }
            busy = false
            Toast.makeText(context, if (result.isSuccess) "日志已导出" else "导出失败：" + result.exceptionOrNull()?.message, Toast.LENGTH_SHORT).show()
        }
    }
    var logOn by remember { mutableStateOf(store.get(ModuleSettings.LOG_CAPTURE)) }
    val captureMismatch = status?.captureEnabled?.let { it != logOn } == true
    val canChangeCollector = status?.captureEnabled != null && !collectorBusy
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) {
        CouiConfirmDialog(
            title = "清除日志？",
            message = "删除已采集的全部日志与挂载快照，删完立即重新开始采集。此操作不可恢复。",
            confirmText = "清除",
            destructive = true,
            onConfirm = {
                confirmClear = false
                collectorBusy = true
                scope.launch {
                    val (updatedStatus, ok) = withContext(Dispatchers.IO) { LogStatus.clear() }
                    status = updatedStatus
                    collectorBusy = false
                    Toast.makeText(context, if (ok) "已清除" else "清除失败，请检查 Root 授权和模块状态", Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = { confirmClear = false },
        )
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        overscrollEffect = overscrollEffect,
    ) {
        item(key = "capture_dumps") {
            UiGroup(title = "日志采集") {
                CouiSwitchRow(
                    title = "App 日志与转储总开关",
                    summary = when {
                        collectorBusy -> "正在应用…"
                        captureMismatch -> "模块实际采集状态见下方，相机转储仍按此开关设置"
                        else -> "关闭后停止采集日志与相机转储"
                    },
                    checked = logOn,
                    enabled = canChangeCollector,
                    loading = collectorBusy,
                    onCheckedChange = { requested ->
                        collectorBusy = true
                        scope.launch {
                            val (updatedStatus, ok) = withContext(Dispatchers.IO) { LogStatus.setCapture(store, requested) }
                            status = updatedStatus
                            collectorBusy = false
                            if (ok) logOn = requested
                            else Toast.makeText(context, "无法更改日志采集，请检查 Root 授权和模块状态", Toast.LENGTH_LONG).show()
                        }
                    },
                )
                SettingSwitch(store = store, key = ModuleSettings.DUMP_RAW, title = "RAW 转储",
                    summary = "HybridRaw 输入的逐帧 RAW，保留原始打包格式", enabled = logOn && !collectorBusy)
                SettingSwitch(store = store, key = ModuleSettings.DUMP_CCM, title = "ccmVec 转储",
                    summary = "原厂白平衡与 CCM 之后、gamma 之前的线性 RGB", enabled = logOn && !collectorBusy)
                SettingSwitch(store = store, key = ModuleSettings.DUMP_HDRT, title = "HDRTransform 转储",
                    summary = "大师主图和快图的 HDR 输入、SDR 输出", enabled = logOn && !collectorBusy)
            }
        }
        item(key = "log") {
            UiGroup(title = "诊断日志") {
                UiInfoRow(
                    title = "模块实际采集状态",
                    summary = status?.summary ?: "检查中…",
                    summaryColor = if (status?.recording == true) scheme.onSurfaceVariant else red,
                )
                UiDivider()
                CouiNavRow(
                    title = if (busy) "打包中…" else "导出日志",
                    summary = "生成一个 zip，发给作者就能定位问题",
                    onClick = { if (!busy) export.launch(LogExport.fileName()) },
                )
                UiDivider()
                CouiNavRow(
                    title = "现在抓一份快照",
                    summary = "把当前挂载状态写进日志（切换 look 后会自动抓）",
                    enabled = canChangeCollector,
                    onClick = {
                        collectorBusy = true
                        scope.launch {
                            val (updatedStatus, ok) = withContext(Dispatchers.IO) { LogStatus.snapshot() }
                            status = updatedStatus
                            collectorBusy = false
                            Toast.makeText(context, if (ok) "已记录" else "快照失败，请检查 Root 授权和模块状态", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
                UiDivider()
                CouiNavRow(
                    title = "清除日志",
                    summary = "删除已采集的全部日志（不可恢复）",
                    enabled = canChangeCollector,
                    onClick = { confirmClear = true },
                )
            }
        }
    }
}

/** Whether the module's collector is running and how much it has written (module/lafa_look/bin/logs.sh). */
internal data class LogStatus(val recording: Boolean, val captureEnabled: Boolean?, val summary: String) {
    companion object {
        /** Blocks; call off the main thread. */
        @Synchronized
        fun read(): LogStatus {
            val (out, problem) = readModuleReport("logs.sh", 15, action = "status")
            if (problem != null) return LogStatus(false, null, problem)
            val lines = out.lineSequence().iterator()
            val recording = when (if (lines.hasNext()) lines.next().trim() else null) {
                "recording" -> true
                "stopped" -> false
                else -> return LogStatus(false, null, "检查脚本没有返回有效的采集状态")
            }
            val capture = when (if (lines.hasNext()) lines.next().trim() else null) {
                "capture=enabled" -> true
                "capture=disabled" -> false
                else -> return LogStatus(recording, null, "请更新 OmniCam.zip 模块后管理日志采集")
            }
            val bytes = readModuleLogs("du -sk $MODULE_LOG_DIR 2>/dev/null | cut -f1", 10)?.trim()?.toIntOrNull() ?: 0
            val size = if (bytes >= 1024) String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0) else "$bytes KB"
            val turns = readModuleLogs("grep -c '^=====' $MODULE_LOG_DIR/mounts.log 2>/dev/null", 10, file = "mounts.log")
                ?.trim()?.toIntOrNull() ?: 0
            val tone = if (recording) "正在采集" else "已停止"
            return LogStatus(recording, capture, "$tone · 已占 $size · $turns 份挂载快照")
        }

        @Synchronized
        fun snapshot(): Pair<LogStatus, Boolean> = collectorAction("snapshot", 20)

        /** Save the app switch only after the module confirms the requested state. */
        @Synchronized
        fun setCapture(store: SettingsStore, on: Boolean): Pair<LogStatus, Boolean> {
            val cmd = if (on) "enable" else "disable"
            val (status, commandOk) = collectorAction(cmd, 20)
            val applied = commandOk && status.captureEnabled == on && status.recording == on
            if (applied) store.set(ModuleSettings.LOG_CAPTURE, on)
            return status to applied
        }

        @Synchronized
        fun clear(): Pair<LogStatus, Boolean> = collectorAction("clear", 25)

        private fun collectorAction(command: String, timeoutSeconds: Long): Pair<LogStatus, Boolean> {
            val ok = rootCommand("sh /data/adb/modules/lafa_look/bin/logs.sh $command", timeoutSeconds) != null
            return read() to ok
        }
    }
}
