package local.jiege.ui

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import local.jiege.settings.ModuleSettings

private val LEVELS = listOf(
    Triple(ModuleSettings.SOFT_LIGHT_WEAK_HDF, "弱", "HDF"),
    Triple(ModuleSettings.SOFT_LIGHT_MEDIUM_BLACK_MIST, "中", "1/4 黑柔"),
    Triple(ModuleSettings.SOFT_LIGHT_STRONG_WHITE_MIST, "强", "白柔"),
)

private val XPAN_CLEAN = listOf(
    ModuleSettings.XPAN_CLEAN_SMALL_MASK to "关闭小取景框的遮罩",
    ModuleSettings.XPAN_CLEAN_LARGE_MASK to "关闭大取景框的遮罩",
    ModuleSettings.XPAN_CLEAN_ANIMATION to "关闭显影动画",
)

/** 拍摄 tab section: the entry to the physical soft light page. */
internal fun LazyListScope.softLightItems(store: SettingsStore, onOpen: () -> Unit) {
    item(key = "experimental") {
        val replaced = LEVELS.filter { store.get(it.first) }.joinToString("，") { "${it.second}挡为${it.third}" }
        UiGroup(title = "实验性功能") {
            CouiNavRow(
                title = "物理柔光",
                summary = replaced.ifEmpty { "未启用" },
                onClick = onOpen,
            )
        }
    }
}

/** The XPAN card's entry to the viewfinder clean page; the summary lists the enabled parts. */
@Composable
internal fun XpanCleanEntry(store: SettingsStore, onOpen: () -> Unit) {
    val cleaned = XPAN_CLEAN.filter { store.get(it.first) }.joinToString("，") { it.second.removePrefix("关闭") }
    CouiNavRow(
        title = "XPAN取景净化",
        summary = if (cleaned.isEmpty()) "未启用" else "已关闭$cleaned",
        onClick = onOpen,
    )
}

/** The physical soft light page: each stock soft light level can be replaced on its own. */
@Composable
internal fun SoftLightScreen(
    contentPadding: PaddingValues,
    overscrollEffect: OverscrollEffect,
    listState: LazyListState,
    store: SettingsStore,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        overscrollEffect = overscrollEffect,
    ) {
        item(key = "levels") {
            UiGroup {
                for ((key, level, filter) in LEVELS) {
                    SettingSwitch(store = store, key = key, title = "${level}挡换成${filter}模拟")
                }
            }
        }
        // lafa's HDRTransform has no odtFusionPro to switch off ("fusion: ... hooked=0" in the
        // native log), and its capture already follows the preview, so the switch would do nothing.
        if (!LafaSupport.isLafa) {
            item(key = "fusion") {
                UiGroup {
                    SettingSwitch(
                        store = store,
                        key = ModuleSettings.SOFT_LIGHT_NO_LOCAL_CONTRAST,
                        title = "关闭对比度增强",
                        summary = "获得更贴近物理的效果，但丢失部分通透度",
                    )
                }
            }
        }
    }
}

/** XPAN取景净化: the small (framed) and large (full screen) viewfinder masks and the developing animation. */
@Composable
internal fun XpanCleanScreen(
    contentPadding: PaddingValues,
    overscrollEffect: OverscrollEffect,
    listState: LazyListState,
    store: SettingsStore,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        overscrollEffect = overscrollEffect,
    ) {
        item(key = "parts") {
            UiGroup {
                for ((key, title) in XPAN_CLEAN) {
                    SettingSwitch(store = store, key = key, title = title)
                }
            }
        }
    }
}
