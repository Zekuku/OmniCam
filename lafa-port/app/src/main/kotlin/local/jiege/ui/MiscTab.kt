package local.jiege.ui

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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import local.jiege.settings.ModuleSettings

/** The 杂项 tab: viewfinder controls, shutter sound, per-mode memory, and watermark items. */
@Composable
internal fun MiscTab(
    contentPadding: PaddingValues,
    overscrollEffect: OverscrollEffect,
    listState: LazyListState,
    store: SettingsStore,
    onOpenPresets: () -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        overscrollEffect = overscrollEffect,
    ) {
        miscItems(store, onOpenPresets)
    }
}

private fun LazyListScope.miscItems(store: SettingsStore, onOpenPresets: () -> Unit) {
    item(key = "viewfinder_controls") {
        // Index = ModuleSettings.FILTER_PANEL_NONE / _SWIPE_UP / _LONG_PRESS.
        var trigger by remember { mutableIntStateOf(store.getInt(ModuleSettings.FILTER_PANEL_TRIGGER)) }
        UiGroup(title = "取景与操控") {
            SettingSwitch(
                store = store,
                key = ModuleSettings.VIEWFINDER_HDR,
                title = "取景框亮度优化",
                summary = "提升取景画面 HDR 高光亮度",
            )
            CouiMenuRow(
                title = "拉起快速切换滤镜面板",
                items = listOf("无", "上滑", "长按"),
                selectedIndex = trigger,
                onSelect = {
                    trigger = it
                    store.setInt(ModuleSettings.FILTER_PANEL_TRIGGER, it)
                },
            )
        }
    }
    item(key = "shutter") {
        // The menu order follows the SHUTTER_SOUND_* values.
        var sound by remember { mutableIntStateOf(store.getInt(ModuleSettings.SHUTTER_SOUND)) }
        var always by remember { mutableStateOf(store.get(ModuleSettings.SHUTTER_ALWAYS)) }
        var customVolume by remember { mutableStateOf(store.get(ModuleSettings.SHUTTER_VOLUME_CUSTOM)) }
        val preview = rememberShutterPreview()
        UiGroup(title = "快门声") {
            CouiMenuRow(
                title = "快门音效",
                items = listOf("现代", "复古", "XPAN", "GR"),
                selectedIndex = sound,
                summary = "点选可试听，重新打开相机后生效",
                onSelect = {
                    sound = it
                    store.setInt(ModuleSettings.SHUTTER_SOUND, it)
                    preview.play(it)
                },
            )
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
                key = ModuleSettings.SHUTTER_KEEP_MEDIA,
                title = "不打断媒体音",
                summary = "使用耳机时，快门声在耳机里和音乐一起播放",
            )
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
        UiGroup(title = "按模式记忆") {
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
    item(key = "model") {
        modelSpoofItems(store, onOpenPresets)
    }
}
