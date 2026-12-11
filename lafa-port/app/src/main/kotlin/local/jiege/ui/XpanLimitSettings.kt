package local.jiege.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import local.jiege.settings.ModuleSettings
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Slider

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
    var value by remember { mutableStateOf(store.getInt(key).coerceIn(min, max)) }
    val shown = String.format(java.util.Locale.ROOT, "%.1f", value / 10f)
    BasicComponent(
        title = title,
        summary = if (note == null) shown else "$shown · $note",
        bottomAction = {
            Slider(
                value = value.toFloat(),
                onValueChange = { value = Math.round(it).coerceIn(min, max) },
                onValueChangeFinished = { store.setInt(key, value) },
                enabled = enabled,
                valueRange = min.toFloat()..max.toFloat(),
                modifier = Modifier.padding(top = 8.dp),
            )
        },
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
