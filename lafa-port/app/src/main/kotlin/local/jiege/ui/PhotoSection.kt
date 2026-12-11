package local.jiege.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import local.jiege.settings.ModuleSettings
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle

/**
 * The 照片 card: natural photo mode (a master switch that opens the two features it turns off, both on
 * by default, and the extra softening slider, 0 % = stock), the 25MP switch and, on lafa, the live
 * photo framing switch (clip covers the still's field of view and the app-side EIS is off, so the
 * video is shaky; applies when the camera reopens).
 */
@Composable
internal fun PhotoSection(store: SettingsStore, cardModifier: Modifier) {
    val context = LocalContext.current
    var natural by remember { mutableStateOf(store.get(ModuleSettings.NATURAL_MODE)) }
    var unlock25 by remember { mutableStateOf(store.get(ModuleSettings.UNLOCK_25MP)) }
    SmallTitle(text = "照片")
    Card(modifier = cardModifier) {
        SettingSwitch(
            store = store,
            key = ModuleSettings.NATURAL_MODE,
            title = "拍照模式自然化",
            onChange = { natural = it },
        )
        AnimatedVisibility(visible = natural) {
            Column {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.NATURAL_NO_AI_DETAIL,
                    title = "关闭 AI 细节增强",
                    summary = if (LafaSupport.isLafa) "零掉 EnhanceNet 的融合权重，文字和纹理不再被网络重绘"
                    else "文字和纹理不再被网络重绘，同时关闭头发锐化",
                )
                // lafa's conf_tuning_params.json has no lceStrength/usmStrength keys (the values
                // live elsewhere in this ROM), so the switch would do nothing.
                if (!LafaSupport.isLafa) {
                    SettingSwitch(
                        store = store,
                        key = ModuleSettings.NATURAL_NO_LCE,
                        title = "关闭局部对比度增强（LCE）",
                    )
                }
                // lafa: the soften step needs the HDRTransform guided-filter eps site, which this
                // ROM's library does not provide (see HANDOFF §8.7), so the slider would do nothing.
                if (!LafaSupport.isLafa) {
                    SettingPercent(
                        store = store,
                        key = ModuleSettings.NATURAL_SOFTEN,
                        title = "进一步柔化",
                        summary = "不作用于大师模式和理光模式",
                    )
                }
            }
        }
        SettingSwitch(
            store = store,
            key = ModuleSettings.UNLOCK_25MP,
            title = "放宽 25MP 成片限制",
            summary = "只在相机设置打开「超清优先」时生效，改完重启相机生效",
            onChange = { unlock25 = it },
        )
        AnimatedVisibility(visible = unlock25) {
            Column {
                SettingRange(
                    store = store,
                    key = ModuleSettings.UNLOCK_25MP_ISO,
                    title = "ISO 阈值",
                    min = 2000,
                    max = 12800,
                    step = 100,
                    note = "数值越大，限制条件越宽松",
                )
                SettingRange(
                    store = store,
                    key = ModuleSettings.UNLOCK_25MP_SHUTTER,
                    title = "快门上限",
                    min = 67,
                    max = 1000,
                    step = 10,
                    note = "毫秒，数值越大，限制条件越宽松",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.UNLOCK_25MP_FORCE,
                    title = "去除25MP运动和HDR场景检测",
                    summary = "在运动和HDR场景也强制出25MP成片",
                )
            }
        }
        // The hook is installed in the lafa camera branch only (CameraConfig.d(String,ZZ)).
        if (LafaSupport.isLafa) {
            SettingSwitch(
                store = store,
                key = ModuleSettings.WIDE_21MM_STOP,
                title = "开启主摄满画幅",
                summary = "为大多数模式开启主摄 21mm 快捷焦段，同时将哈苏超清与 XPAN 模式的 24mm 改为 21mm",
                // The HAL half (SAT switch ratio 0.875) is a bind mount only the module can make,
                // and wide21.sh runs at boot, so the switch takes effect on the next reboot.
                onChange = { on ->
                    if (on) Toast.makeText(context, "重启手机后生效", Toast.LENGTH_LONG).show()
                },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.TELE_65_STOP,
                title = "开启长焦满画幅",
                summary = "为大多数模式开启长焦 65mm 快捷焦段，同时将哈苏超清与 XPAN 模式的 72mm 改为 65mm",
            )
            ModuleFlagSwitch(
                store = store,
                key = ModuleSettings.PALETTE,
                flag = "palette_on",
                receipt = "palette_applied",
                title = "调色盘",
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.LIVEPHOTO_EIS_OFF,
                title = "拓展实况视野",
                summary = "关闭实况 EIS，去除实况 1.11x 裁切",
            )
        }
    }
}
