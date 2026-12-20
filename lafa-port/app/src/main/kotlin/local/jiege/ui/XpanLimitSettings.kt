package local.jiege.ui

import androidx.compose.runtime.Composable
import local.jiege.settings.ModuleSettings

/**
 * A slider bound to one integer setting displayed with one decimal (value / 10); saved when the drag
 * ends. Used by the XPAN 光比 slider, whose setting stores tenths (15 = 1.5).
 */
@Composable
internal fun SettingRangeTenths(
    store: SettingsStore,
    key: String,
    title: String,
    min: Int,
    max: Int,
    note: String? = null,
    enabled: Boolean = true,
) {
    CouiSettingRange(
        store = store,
        key = key,
        title = title,
        min = min,
        max = max,
        step = 1,
        note = note,
        scaled = true,
        enabled = enabled,
    )
}

/** XPAN true-50MP thresholds; only composed while 「放宽真 50MP」 is on. */
@Composable
internal fun XpanLimitSliders(store: SettingsStore) {
    SettingRange(
        store = store,
        key = ModuleSettings.XPAN_LIMIT_ISO,
        title = "ISO",
        min = 400,
        max = 12800,
        step = 50,
    )
    // These two thresholds are "the scene must be brighter than X", so their stored value is
    // looser the smaller it is. Show them inverted (inverted = true) so every slider on this page
    // follows the same rule: right = 更宽松。存储仍是 native 用的门槛值（min+max-显示值）。
    SettingRange(
        store = store,
        key = ModuleSettings.XPAN_LIMIT_LUX,
        title = "亮度",
        min = 100,
        max = 1200,
        step = 10,
        inverted = true,
    )
    SettingRange(
        store = store,
        key = ModuleSettings.XPAN_LIMIT_NIGHT,
        title = "夜景亮度",
        min = 100,
        max = 1200,
        step = 10,
        inverted = true,
    )
    SettingRangeTenths(
        store = store,
        key = ModuleSettings.XPAN_LIMIT_DRC,
        title = "反差",
        min = 5,
        max = 80,
    )
}
