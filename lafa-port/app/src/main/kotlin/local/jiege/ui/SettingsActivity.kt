package local.jiege.ui

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import local.jiege.settings.MasterLooks
import local.jiege.settings.ModuleSettings
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowUpDown
import top.yukonga.miuix.kmp.icon.basic.Sidebar
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val store = SettingsStore(this)
        setContent {
            MiuixTheme(colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                SettingsScreen(store)
            }
        }
    }
}

/** A switch bound to one module setting. */
@Composable
internal fun SettingSwitch(
    store: SettingsStore,
    key: String,
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit = {},
) {
    var checked by remember { mutableStateOf(store.get(key)) }
    SwitchPreference(
        title = title,
        summary = summary,
        checked = checked,
        enabled = enabled,
        onCheckedChange = {
            checked = it
            store.set(key, it)
            onChange(it)
        },
    )
}

/** Keeps the switch at its saved value until the module confirms the request. */
@Composable
internal fun ModuleFlagSwitch(
    store: SettingsStore,
    key: String,
    flag: String,
    receipt: String,
    title: String,
    summary: String? = null,
) {
    val context = LocalContext.current.applicationContext
    val state = store.moduleFlagState(key)
    SwitchPreference(
        title = title,
        summary = if (state.pending) "正在应用…" else summary,
        checked = state.checked,
        enabled = !state.pending,
        onCheckedChange = { requested ->
            store.changeModuleFlag(key, flag, receipt, requested) { applied ->
                if (!applied) {
                    Toast.makeText(context, "无法应用「$title」，请检查 Root 授权与模块状态", Toast.LENGTH_LONG).show()
                }
            }
        },
    )
}

/**
 * The rows below a zone's master switch. While that switch is off the whole group is hidden, so the
 * zone card only shows its own switch (Zeku, 2026-11-29). Values are kept, not reset, while hidden.
 */
@Composable
private fun ZoneOptions(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(visible = visible) {
        Column { content() }
    }
}

/** A 0-100 slider bound to one integer module setting; saved when the drag ends. */
@Composable
internal fun SettingPercent(
    store: SettingsStore,
    key: String,
    title: String,
    enabled: Boolean = true,
    summary: String? = null,
) {
    var value by remember { mutableStateOf(store.getInt(key)) }
    BasicComponent(
        title = title,
        summary = if (summary == null) "$value%" else "$value%，$summary",
        bottomAction = {
            Slider(
                value = value / 100f,
                onValueChange = { value = Math.round(it * 100) },
                onValueChangeFinished = { store.setInt(key, value) },
                enabled = enabled,
                modifier = Modifier.padding(top = 8.dp),
            )
        },
    )
}

/**
 * A slider bound to one integer setting with an explicit range and step; saved when the drag ends.
 * The value is shown in the summary, followed by the caller's note.
 *
 * [inverted] flips the displayed scale so that dragging right always means "looser": the stored
 * value keeps its native meaning (a threshold where smaller = looser, e.g. 亮度门槛), while the
 * slider and the number show "min + max - value". The XPAN 亮度/夜景亮度 thresholds use this so all
 * four XPAN sliders read the same way (right = 更宽松).
 */
@Composable
internal fun SettingRange(
    store: SettingsStore,
    key: String,
    title: String,
    min: Int,
    max: Int,
    step: Int,
    note: String? = null,
    inverted: Boolean = false,
    enabled: Boolean = true,
) {
    var value by remember { mutableStateOf(store.getInt(key).coerceIn(min, max)) }
    val displayed = if (inverted) min + max - value else value
    BasicComponent(
        title = title,
        summary = if (note == null) "$displayed" else "$displayed · $note",
        bottomAction = {
            Slider(
                value = displayed.toFloat(),
                onValueChange = {
                    val position = (Math.round(it / step) * step).coerceIn(min, max)
                    value = if (inverted) min + max - position else position
                },
                onValueChangeFinished = { store.setInt(key, value) },
                enabled = enabled,
                valueRange = min.toFloat()..max.toFloat(),
                modifier = Modifier.padding(top = 8.dp),
            )
        },
    )
}

/**
 * A slider bound to one integer setting with an "unlimited" position at the far right (value == max).
 * Used by the 哈苏超清 custom-gate thresholds: the saved value is the threshold used by native, and
 * the rightmost position maps to the old "fully open" constant. [scaled] shows the value as x0.1
 * (the gain is stored in tenths so the slider can move in 0.5 steps).
 */
@Composable
internal fun SettingRangeUnlimited(
    store: SettingsStore,
    key: String,
    title: String,
    min: Int,
    max: Int,
    step: Int,
    note: String? = null,
    scaled: Boolean = false,
    enabled: Boolean = true,
) {
    var value by remember { mutableStateOf(store.getInt(key).coerceIn(min, max)) }
    val shown = if (value >= max) "不限制"
    else if (scaled) String.format(java.util.Locale.ROOT, "%.1f", value / 10f)
    else value.toString()
    BasicComponent(
        title = title,
        summary = if (note == null) shown else "$shown · $note",
        bottomAction = {
            Slider(
                value = value.toFloat(),
                onValueChange = { value = (Math.round(it / step) * step).coerceIn(min, max) },
                onValueChangeFinished = { store.setInt(key, value) },
                enabled = enabled,
                valueRange = min.toFloat()..max.toFloat(),
                modifier = Modifier.padding(top = 8.dp),
            )
        },
    )
}

/** A slider bound to one look parameter setting (MasterLooks.Param); saved when the drag ends. */
@Composable
internal fun SettingNumber(store: SettingsStore, param: MasterLooks.Param, revision: Int = 0) {
    var value by remember(param.key, revision) { mutableStateOf(store.getInt(param.key).coerceIn(param.min, param.max)) }
    val shown = if (param.scale == 1) "$value${param.unit}"
    else String.format(java.util.Locale.ROOT, "%.2f", value / param.scale.toFloat()) + param.unit
    BasicComponent(
        title = param.title,
        summary = shown,
        bottomAction = {
            Slider(
                value = value.toFloat(),
                onValueChange = { value = Math.round(it).coerceIn(param.min, param.max) },
                onValueChangeFinished = { store.setInt(param.key, value) },
                valueRange = param.min.toFloat()..param.max.toFloat(),
                modifier = Modifier.padding(top = 8.dp),
            )
        },
    )
}

internal object LafaSupport {
    val isLafa: Boolean = MasterLooks.isLafa()
}

private val TAB_TITLES = arrayOf("主页", "拍摄", "杂项")
private const val TAB_HOME = 0
private const val TAB_SHOOT = 1
private const val TAB_MISC = 2
// Second pages, opened from an entry on a tab; the back arrow returns to the tab.
private const val PAGE_NONE = 0
private const val PAGE_PRESETS = 1
private const val PAGE_SOFT_LIGHT = 3
private const val PAGE_LOG = 4
private const val PAGE_XPAN_CLEAN = 5
private val PAGE_TITLES = mapOf(PAGE_PRESETS to "预设管理", PAGE_SOFT_LIGHT to "物理柔光", PAGE_LOG to "日志", PAGE_XPAN_CLEAN to "XPAN取景净化")

@Composable
private fun SettingsScreen(store: SettingsStore) {
    val scrollBehavior = MiuixScrollBehavior()
    val cardModifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)
    var tab by remember { mutableStateOf(TAB_HOME) }
    var page by remember { mutableStateOf(PAGE_NONE) }
    fun select(index: Int) {
        tab = index
        page = PAGE_NONE
    }
    val onSubPage = page != PAGE_NONE
    BackHandler(enabled = onSubPage) { page = PAGE_NONE }

    Scaffold(
        topBar = {
            TopAppBar(
                title = PAGE_TITLES[page] ?: TAB_TITLES[tab],
                navigationIcon = {
                    if (onSubPage) {
                        IconButton(onClick = { page = PAGE_NONE }) {
                            Icon(imageVector = BackIcon, contentDescription = "返回", tint = MiuixTheme.colorScheme.onSurface)
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == TAB_HOME, onClick = { select(TAB_HOME) }, icon = HomeIcon, label = "主页")
                NavigationBarItem(selected = tab == TAB_SHOOT, onClick = { select(TAB_SHOOT) }, icon = CameraIcon, label = "拍摄")
                NavigationBarItem(selected = tab == TAB_MISC, onClick = { select(TAB_MISC) }, icon = MiuixIcons.Basic.Sidebar, label = "杂项")
            }
        },
    ) { padding ->
        val scroll = scrollBehavior.nestedScrollConnection
        when {
            page == PAGE_PRESETS -> ModelPresetScreen(padding, scroll, store)
            page == PAGE_SOFT_LIGHT -> SoftLightScreen(padding, scroll, store)
            page == PAGE_LOG -> LogScreen(padding, scroll)
            page == PAGE_XPAN_CLEAN -> XpanCleanScreen(padding, scroll, store)
            else -> {
                // 注入状态只建一次，主页两张卡共用，避免两套 status.sh/相机探测并发跑。
                val injection = if (tab == TAB_HOME) rememberInjectionState() else null
                LazyColumn(
                    modifier = Modifier.fillMaxSize().overScrollVertical().nestedScroll(scroll),
                    contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
                ) {
                    when (tab) {
                        TAB_HOME -> homeItems(cardModifier, injection!!, onOpenLog = { page = PAGE_LOG })
                        TAB_SHOOT -> shootItems(store, cardModifier, onOpenSoftLight = { page = PAGE_SOFT_LIGHT }, onOpenXpanClean = { page = PAGE_XPAN_CLEAN })
                        else -> miscItems(store, cardModifier, onOpenPresets = { page = PAGE_PRESETS })
                    }
                }
            }
        }
    }
}

/**
 * POP (retroCamera) master switch: while /data/adb/modules/lafa_look/config/pop exists the module
 * mounts POP's four config layers. Writing or removing the flag is all the app does — the module's
 * daemon picks the change up within a second, mounts or drops POP and stops the camera. Dropping
 * POP also removes the retroCamera row from the camera's mode library; a stale row would open a
 * mode whose configs are gone and freeze the viewfinder.
 */
private fun syncPopModuleFlag(on: Boolean) {
    writeModuleFlag("/data/adb/modules/lafa_look/config/pop", on)
}

/** Create or remove one flag file under the module's config dir (root; the daemon watches it). */
private fun writeModuleFlag(path: String, on: Boolean) {
    Thread {
        try {
            val cmd = if (on) "mkdir -p /data/adb/modules/lafa_look/config && echo on > $path"
            else "rm -f $path"
            ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start().waitFor()
        } catch (_: Throwable) {
        }
    }.start()
}

/**
 * M1.1b: the master switch only changes settings; the module must re-select the mounted config.
 * Wait until the preference is on disk, then run the module's single writer. The camera has
 * already been stopped by SettingsStore.save() by the time the preference is visible here.
 */
private fun applyMasterModule(context: Context, on: Boolean) {
    val appContext = context.applicationContext
    val want = if (on) "true" else "false"
    Thread {
        try {
            val command = """
                i=0
                while [ "${'$'}i" -lt 60 ]; do
                  p1=${'$'}(ls /data/misc/apexdata/*/prefs/local.zk.camera/module_settings.xml 2>/dev/null | head -1)
                  p2=/data/user/0/local.zk.camera/shared_prefs/module_settings.xml
                  if [ -n "${'$'}p1" ]; then
                    grep -q 'name="master_mode_unlock" value="$want"' "${'$'}p1" && break
                  else
                    grep -q 'name="master_mode_unlock" value="$want"' "${'$'}p2" && break
                  fi
                  sleep 0.05
                  i=${'$'}((i+1))
                done
                /system/bin/sh /data/adb/modules/lafa_look/bin/master_x10.sh apply >/dev/null 2>&1
            """.trimIndent()
            val ok = ProcessBuilder("su", "-c", command).start().waitFor() == 0
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    appContext,
                    if (ok) "大师实验已应用，请重开相机" else "大师配置应用失败，请查看模块状态",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        } catch (_: Throwable) {
        }
    }.start()
}

/** The 拍摄 tab: settings grouped by camera mode. */
private fun LazyListScope.shootItems(store: SettingsStore, cardModifier: Modifier, onOpenSoftLight: () -> Unit, onOpenXpanClean: () -> Unit) {
    item(key = "filter_panel") {
        // Index = ModuleSettings.FILTER_PANEL_NONE / _SWIPE_UP / _LONG_PRESS.
        var trigger by remember { mutableStateOf(store.getInt(ModuleSettings.FILTER_PANEL_TRIGGER)) }
        SmallTitle(text = "滤镜")
        Card(modifier = cardModifier) {
            WindowDropdownPreference(listOf("无", "上滑", "长按"), trigger, "拉起快速切换滤镜面板") {
                trigger = it
                store.setInt(ModuleSettings.FILTER_PANEL_TRIGGER, it)
            }
        }
    }
    item(key = "photo") {
        PhotoSection(store, cardModifier)
    }
    item(key = "highpixel") {
        var hpColor by remember { mutableStateOf(store.getInt(ModuleSettings.HP_LIVE_COLOR_MODE)) }
        val hpOn = store.moduleFlagState(ModuleSettings.HASSELBLAD_HP).checked
        SmallTitle(text = "哈苏超清")
        Card(modifier = cardModifier) {
            ModuleFlagSwitch(
                store = store,
                key = ModuleSettings.HASSELBLAD_HP,
                flag = "hp",
                receipt = "hp_applied",
                title = "哈苏超清",
                summary = "开启 OPPO Find X 系列同款的哈苏超清模式",
            )
            ZoneOptions(visible = hpOn) {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HASSELBLAD_HP_50M_LIVE,
                    title = "4K 实况封面 50MP",
                    summary = "默认开启实况时封面为 12MP，开启此开关后改为 50MP",
                )
                WindowDropdownPreference(
                    items = listOf("BT.2020 + HLG（HDR，拍完转码）", "BT.709 + SDR（快速，不转码）"),
                    selectedIndex = hpColor,
                    title = "实况色彩标准",
                    summary = "仅作用于哈苏超清模式",
                    onSelectedIndexChange = {
                        hpColor = it
                        store.setInt(ModuleSettings.HP_LIVE_COLOR_MODE, it)
                    },
                )
                var gateOn by remember {
                    mutableStateOf(store.get(ModuleSettings.HASSELBLAD_HP_FORCE_HQRAW))
                }
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HASSELBLAD_HP_FORCE_HQRAW,
                    title = "放宽真50MP成片限制",
                    summary = "自定义主摄和长焦50MP采集的门槛",
                    onChange = { gateOn = it },
                )
                // 打开开关后出现五个滑块；阈值由 native 的 hp_gates 文件承载
                // （HasselbladHighPixel 在相机启动时按这几个设置写）。
                AnimatedVisibility(visible = gateOn) {
                    Column {
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_GAIN,
                            title = "增益上限",
                            min = ModuleSettings.HP_GATE_GAIN_FACTORY,
                            max = ModuleSettings.HP_GATE_GAIN_UNLIMITED,
                            scaled = true,
                            step = 5,
                        )
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_LUX_MAIN,
                            title = "主摄亮度阈值",
                            min = ModuleSettings.HP_GATE_LUX_MAIN_FACTORY,
                            max = ModuleSettings.HP_GATE_LUX_UNLIMITED,
                            step = 50,
                        )
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_ISO_MAIN,
                            title = "主摄 ISO 上限",
                            min = ModuleSettings.HP_GATE_ISO_MAIN_FACTORY,
                            max = ModuleSettings.HP_GATE_ISO_UNLIMITED,
                            step = 100,
                        )
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_LUX_TELE,
                            title = "长焦亮度阈值",
                            min = ModuleSettings.HP_GATE_LUX_TELE_FACTORY,
                            max = ModuleSettings.HP_GATE_LUX_UNLIMITED,
                            step = 50,
                        )
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_ISO_TELE,
                            title = "长焦 ISO 上限",
                            min = ModuleSettings.HP_GATE_ISO_TELE_FACTORY,
                            max = ModuleSettings.HP_GATE_ISO_UNLIMITED,
                            step = 100,
                        )
                    }
                }
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HP_ZOOM_EXTEND,
                    title = "焦段拓展",
                    summary = "为哈苏超清模式添加2x和6x两个快捷焦段",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HIGH_PIXEL_EFFECTS,
                    title = "哈苏超清滤镜与调色盘",
                    summary = "使用拍照模式的滤镜、调色盘和柔光，入口在取景框角落",
                )
            }
        }
    }
    item(key = "mastermode") {
        val context = LocalContext.current
        val xpanOn = store.moduleFlagState(ModuleSettings.XPAN_MODE).checked
        SmallTitle(text = "大师模式")
        Card(modifier = cardModifier) {
            // M1.1b：原生大师复刻实验（默认关）。只打开身份 2.0 + M1.1a 配置候选；
            // RAW/MAX/风格未开放；XPAN 开着时本阶段不启用（master+xpan 明确拒绝）。
            SettingSwitch(
                store = store,
                key = ModuleSettings.MASTER_MODE_UNLOCK,
                title = "大师模式（原生复刻实验）",
                summary = if (xpanOn) {
                    "XPAN 开着：本阶段不启用大师（master+xpan 未开放）"
                } else {
                    "测试开关：只启用大师身份 2.0 与配置候选；RAW/MAX/风格未开放"
                },
                enabled = !xpanOn,
                onChange = { on -> applyMasterModule(context, on) },
            )
        }
    }
    item(key = "xpan") {
        val xpanOn = store.moduleFlagState(ModuleSettings.XPAN_MODE).checked
        SmallTitle(text = "XPAN")
        Card(modifier = cardModifier) {
            ModuleFlagSwitch(
                store = store,
                key = ModuleSettings.XPAN_MODE,
                flag = "xpan",
                receipt = "xpan_applied",
                title = "开启XPAN模式",
                summary = "开启OPPO Find X 系列同款的XPAN模式",
            )
            ZoneOptions(visible = xpanOn) {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.ZOOM_EXTRA_STOPS,
                    title = "焦段拓展",
                    summary = "为 XPAN 模式添加 2x 和 6x 两个快捷焦段",
                )
                var relaxLimits by remember { mutableStateOf(store.get(ModuleSettings.XPAN_LIMITS_RELAX)) }
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.XPAN_LIMITS_RELAX,
                    title = "放宽真 50MP 成片限制",
                    summary = "自定义50MP采集的门槛，滑块越往右，限制条件越宽松",
                    onChange = { relaxLimits = it },
                )
                ZoneOptions(visible = relaxLimits) {
                    XpanLimitSliders(store)
                }
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.XPAN_DEVELOPING_LIVE,
                    title = "XPAN显影实况",
                    summary = "XPAN 照片存为实况，播放负片显影动画",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.XPAN_WATERMARK_ISOLATION,
                    title = "XPAN 水印隔离",
                    summary = "XPAN 水印只在 XPAN 模式出现，其他模式不受影响",
                )
                XpanCleanEntry(store, onOpenXpanClean)
            }
        }
    }
    item(key = "pop") {
        var popOn by remember { mutableStateOf(store.get(ModuleSettings.POP_MODE)) }
        SmallTitle(text = "POP")
        Card(modifier = cardModifier) {
            // POP 模式尚未完成，暂不对外发布：开关置灰、不可点击（2026-12-01，Zeku）。
            SettingSwitch(
                store = store,
                key = ModuleSettings.POP_MODE,
                title = "POP模式",
                summary = "开发中，暂不开放",
                enabled = false,
            )
            ZoneOptions(visible = popOn) {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.POP_SDR_STYLE,
                    title = "POP 使用 SDR 风格",
                    summary = "默认为 UHDR，开启后成片为 SDR，更具 CCD 风味",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.POP_HIGH_PIXEL,
                    title = "POP 高像素",
                    summary = "光线充足时，POP 成片从 12MP 提升到 25MP",
                )
            }
        }
    }
    item(key = "video") {
        SmallTitle(text = "视频")
        Card(modifier = cardModifier) {
            SettingSwitch(
                store = store,
                key = ModuleSettings.VIDEO_FILTER_HIGH_SPEC,
                title = "4K / 60fps 视频滤镜",
                summary = "普通视频在 4K、60fps 下保留滤镜，不回退到 1080p30",
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.VIDEO_OPEN_GATE,
                title = "开启OpenGate",
                summary = "在专业视频模式开启片门全开，仅支持 SDR 30fps",
            )
        }
    }
    softLightItems(store, cardModifier, onOpenSoftLight)
}

/** The 杂项 tab: shutter sound, per-mode memory, and the watermark items. */
private fun LazyListScope.miscItems(store: SettingsStore, cardModifier: Modifier, onOpenPresets: () -> Unit) {
    item(key = "shutter") {
        var always by remember { mutableStateOf(store.get(ModuleSettings.SHUTTER_ALWAYS)) }
        var customVolume by remember { mutableStateOf(store.get(ModuleSettings.SHUTTER_VOLUME_CUSTOM)) }
        SmallTitle(text = "快门声")
        Card(modifier = cardModifier) {
            SettingSwitch(
                store = store,
                key = ModuleSettings.SHUTTER_ALWAYS,
                title = "静音和震动时播放快门声",
                onChange = { always = it },
            )
            AnimatedVisibility(visible = always) {
                Column {
                    SettingSwitch(store = store, key = ModuleSettings.SHUTTER_IN_SILENT, title = "静音模式下播放")
                    SettingSwitch(store = store, key = ModuleSettings.SHUTTER_IN_VIBRATE, title = "震动模式下播放")
                }
            }
            SettingSwitch(
                store = store,
                key = ModuleSettings.SHUTTER_VOLUME_CUSTOM,
                title = "快门声独立音量",
                onChange = { customVolume = it },
            )
            AnimatedVisibility(visible = customVolume) {
                SettingPercent(store = store, key = ModuleSettings.SHUTTER_VOLUME, title = "快门声音量")
            }
        }
    }
    item(key = "modestate") {
        SmallTitle(text = "按模式记忆")
        Card(modifier = cardModifier) {
            SettingSwitch(
                store = store,
                key = ModuleSettings.FLASH_PER_MODE,
                title = "闪光灯按模式独立",
                summary = "每个模式记住自己的闪光灯设置",
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.LIVE_PHOTO_PER_MODE,
                title = "实况按模式独立",
                summary = "每个模式记住自己的实况开关",
            )
        }
    }
    modelSpoofItems(store, cardModifier, onOpenPresets)
}
