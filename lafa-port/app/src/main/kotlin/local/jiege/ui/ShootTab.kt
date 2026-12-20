package local.jiege.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import local.jiege.settings.ModuleSettings

/** The 拍摄 tab: photo mode, 哈苏超清, 大师模式, XPAN, POP and video. */
@Composable
internal fun ShootTab(
    contentPadding: PaddingValues,
    overscrollEffect: OverscrollEffect,
    listState: LazyListState,
    store: SettingsStore,
    popState: PopState?,
    onPopChanged: (PopState) -> Unit,
    onOpenSoftLight: () -> Unit,
    onOpenXpanClean: () -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        overscrollEffect = overscrollEffect,
    ) {
        shootItems(store, popState, onPopChanged, onOpenSoftLight, onOpenXpanClean)
    }
}

private fun LazyListScope.shootItems(
    store: SettingsStore,
    popState: PopState?,
    onPopChanged: (PopState) -> Unit,
    onOpenSoftLight: () -> Unit,
    onOpenXpanClean: () -> Unit,
) {
    item(key = "photo") {
        PhotoSection(store)
    }
    item(key = "highpixel") {
        var hpColor by remember { mutableStateOf(store.getInt(ModuleSettings.HP_LIVE_COLOR_MODE)) }
        val hpOn = store.moduleFlagState(ModuleSettings.HASSELBLAD_HP).checked
        UiGroup(title = "哈苏超清") {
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
                    summary = "默认实况封面为12MP，开启后为放大的50MP",
                )
                CouiMenuRow(
                    title = "实况色彩标准",
                    items = listOf("BT.2020+HLG(需转码）", "BT.709 + SDR（快速，不转码）"),
                    selectedIndex = hpColor,
                    summary = "仅作用于哈苏超清模式",
                    onSelect = {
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
                    summary = "为哈苏超清模式添加42mm和130mm两个焦段",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HIGH_PIXEL_EFFECTS,
                    title = "哈苏超清滤镜与调色盘",
                    summary = "使用拍照模式的滤镜、调色盘和柔光",
                )
            }
        }
    }
    item(key = "mastermode") {
        val context = LocalContext.current
        val xpanOn = store.moduleFlagState(ModuleSettings.XPAN_MODE).checked
        UiGroup(title = "大师模式") {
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
        UiGroup(title = "XPAN") {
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
                    summary = "为XPAN模式添加42mm和130mm两个焦段",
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
        val context = LocalContext.current.applicationContext
        // While a request is in flight the switch shows the requested position and is disabled;
        // the row's title and summary stay fixed.
        var requested by remember { mutableStateOf<Boolean?>(null) }
        val pending = store.popPending()
        val state = popState
        val popOn = state?.on == true
        UiGroup(title = "POP") {
            // M4.8: one dedicated path — toggle-pop.sh on/off, wait for the receipt, only then
            // save pop_mode. Pending disables the switch; a failure keeps the previous state.
            CouiSwitchRow(
                title = "POP模式",
                summary = POP_SUMMARY,
                checked = if (pending) requested ?: popOn else popOn,
                enabled = !pending,
                loading = pending,
                onCheckedChange = { want ->
                    requested = want
                    Toast.makeText(context, "正在应用…", Toast.LENGTH_SHORT).show()
                    store.changePopMode(want) { result ->
                        onPopChanged(result.state)
                        val message = when {
                            result.ok && result.requestedOn -> "POP 已开启，请重开相机"
                            result.ok -> "POP 已关闭，POP 入口已移除"
                            !result.state.readable -> "POP 开关失败：无法读取状态，请确认已给模块 App 授权 Root"
                            !result.state.module -> "POP 开关失败：模块不可用或已停用，请确认 lafa_look 已启用"
                            result.state.detail.isNotEmpty() ->
                                "POP 开关失败：${result.state.detail}，已保持原状态"
                            else -> "POP 开关失败：无法完成，请检查 Root 授权与模块状态"
                        }
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                },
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
        UiGroup(title = "视频") {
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
    softLightItems(store, onOpenSoftLight)
}
