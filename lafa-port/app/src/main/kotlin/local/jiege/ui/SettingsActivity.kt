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
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.icons.CouiIcons
import com.itos.coui.layout.Scaffold
import com.itos.coui.menu.ProvideCouiMenuBackdrop
import com.itos.coui.menu.rememberCouiWindowBackdrop
import com.itos.coui.scroll.rememberCouiOverscrollEffect
import com.itos.coui.theme.CouiPresets
import com.itos.coui.theme.CouiTheme
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import com.itos.coui.topappbar.LargeTopAppBar
import local.jiege.settings.ModuleSettings

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val store = SettingsStore(this)
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            CouiTheme(
                darkTheme = dark,
                colorScheme = if (dark) OmniDarkColorScheme else OmniLightColorScheme,
            ) {
                ProvideCouiMenuBackdrop(isolateContent = false) { windowSource ->
                    ProvideCouiChoiceMenuHost {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxSize().then(windowSource)) {
                                SettingsScreen(store)
                            }
                            CouiChoiceMenuOverlay(backdrop = rememberCouiWindowBackdrop())
                        }
                    }
                }
            }
        }
    }
}

/** Hasselblad orange, the accent the reference Opus app uses. */
private val HasselbladOrange = Color(0xFFF26B21)
private val OmniLightColorScheme = CouiPresets.Light.copy(
    accent = HasselbladOrange,
    onAccent = Color.White,
    accentOnSurface = Color(0xFFE05A10),
    checkboxAccent = HasselbladOrange,
    menuCheckboxAccent = Color(0xFFE05A10),
)
private val OmniDarkColorScheme = CouiPresets.Dark.copy(
    accent = HasselbladOrange,
    onAccent = Color.White,
    accentOnSurface = Color(0xFFFF7A2F),
    checkboxAccent = HasselbladOrange,
    menuCheckboxAccent = Color(0xFFFF7A2F),
)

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
    CouiSettingSwitch(
        store = store,
        key = key,
        title = title,
        summary = summary,
        enabled = enabled,
        onChange = onChange,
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
    CouiSwitchRow(
        title = title,
        summary = if (state.pending) "正在应用…" else summary,
        checked = state.checked,
        enabled = !state.pending,
        loading = state.pending,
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
internal fun ZoneOptions(visible: Boolean, content: @Composable () -> Unit) {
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
    CouiSettingPercent(store = store, key = key, title = title, enabled = enabled, summary = summary)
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
    CouiSettingRange(
        store = store,
        key = key,
        title = title,
        min = min,
        max = max,
        step = step,
        note = note,
        inverted = inverted,
        enabled = enabled,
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
    CouiSettingRange(
        store = store,
        key = key,
        title = title,
        min = min,
        max = max,
        step = step,
        note = note,
        scaled = scaled,
        unlimited = true,
        enabled = enabled,
    )
}

internal object LafaSupport {
    val isLafa: Boolean = android.os.Build.MODEL == "RMX5200" || android.os.Build.DEVICE == "RE6030L1"
}

private val TAB_TITLES = arrayOf("状态", "拍摄", "杂项")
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

private val MAIN_TABS = listOf(
    OmniTabItem("状态", StatusTabOutlined, StatusTabFilled),
    OmniTabItem("拍摄", CameraIcon, CameraIcon),
    OmniTabItem("杂项", MoreIcon, MoreIcon),
)

@Composable
private fun SettingsScreen(store: SettingsStore) {
    val dark = CouiTheme.isDark
    val scheme = CouiTheme.colorScheme
    val density = LocalDensity.current
    var tab by rememberSaveable { mutableIntStateOf(TAB_HOME) }
    var page by rememberSaveable { mutableIntStateOf(PAGE_NONE) }
    val listStates = List(MAIN_TABS.size) { index -> key(index) { rememberLazyListState() } }
    val behaviors = List(MAIN_TABS.size) { index ->
        key(index) {
            CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior {
                listStates[index].canScrollForward || listStates[index].canScrollBackward
            }
        }
    }
    val pageListState = rememberLazyListState()
    val pageBehavior = CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior {
        pageListState.canScrollForward || pageListState.canScrollBackward
    }
    val mainTab = page == PAGE_NONE
    val listState = if (mainTab) listStates[tab] else pageListState
    val scrollBehavior = if (mainTab) behaviors[tab] else pageBehavior
    val bodyBackdrop = rememberCouiBackdrop()
    val floatingRenderer = remember {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            runCatching { CouiFloatingRenderer.standalone() }.getOrNull()
        } else {
            null
        }
    }
    val imeModifier = if (LocalWindowInfo.current.isWindowFocused) Modifier.imePadding() else Modifier
    // M4.8: the POP switch reflects the module's receipt / flag / enable marker, never just the
    // saved preference. Read when the 拍摄 tab is shown or resumed; while a request is in flight
    // the store's pending flag suppresses the read, and the switch is disabled.
    var popState by remember { mutableStateOf<PopState?>(null) }
    val popPending = store.popPending()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(resumed, tab, page, popPending) {
        if (!resumed || tab != TAB_SHOOT || page != PAGE_NONE || popPending) return@LaunchedEffect
        store.refreshPopState { state -> popState = state }
    }
    fun select(index: Int) {
        tab = index
        page = PAGE_NONE
    }
    BackHandler(enabled = !mainTab) { page = PAGE_NONE }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .then(imeModifier)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = scheme.background,
        topBar = {
            LargeTopAppBar(
                title = { UiAppBarTitle(PAGE_TITLES[page] ?: TAB_TITLES[tab]) },
                navigationIcon = {
                    if (!mainTab) {
                        CouiTopIconAction(onClick = { page = PAGE_NONE }, contentDescription = "返回") {
                            UiIcon(imageVector = CouiIcons.Filled.Back, modifier = Modifier.size(20.dp))
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
                dark = dark,
            )
        },
        bottomBar = {
            if (mainTab) {
                OmniFloatingBar(
                    items = MAIN_TABS,
                    selectedIndex = tab,
                    onSelect = { index -> if (index != tab) select(index) },
                    backdrop = bodyBackdrop,
                    renderer = floatingRenderer,
                )
            }
        },
    ) { innerPadding ->
        val overscroll = rememberCouiOverscrollEffect()
        val contentPadding = remember(scrollBehavior.state, innerPadding, density) {
            scrollBehavior.state.contentPadding(innerPadding, density)
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .couiBackdrop(bodyBackdrop)
                .background(scheme.background),
        ) {
            when (page) {
                PAGE_PRESETS -> ModelPresetScreen(contentPadding, overscroll, pageListState, store)
                PAGE_SOFT_LIGHT -> SoftLightScreen(contentPadding, overscroll, pageListState, store)
                PAGE_LOG -> LogScreen(contentPadding, overscroll, pageListState)
                PAGE_XPAN_CLEAN -> XpanCleanScreen(contentPadding, overscroll, pageListState, store)
                else -> when (tab) {
                    TAB_HOME -> HomeTab(contentPadding, overscroll, listState, onOpenLog = { page = PAGE_LOG })
                    TAB_SHOOT -> ShootTab(
                        contentPadding = contentPadding,
                        overscrollEffect = overscroll,
                        listState = listState,
                        store = store,
                        popState = popState,
                        onPopChanged = { popState = it },
                        onOpenSoftLight = { page = PAGE_SOFT_LIGHT },
                        onOpenXpanClean = { page = PAGE_XPAN_CLEAN },
                    )
                    else -> MiscTab(
                        contentPadding = contentPadding,
                        overscrollEffect = overscroll,
                        listState = listState,
                        store = store,
                        onOpenPresets = { page = PAGE_PRESETS },
                    )
                }
            }
        }
    }
}

/**
 * M4.8: the POP switch keeps one fixed description; its position is the actual state (flag +
 * receipt + enable marker, not the saved preference). Progress and failures go to a Toast so the
 * row's own text never changes (Zeku, 2026-12-19).
 */
internal const val POP_SUMMARY = "开启OPPO Reno系列同款的POP模式"

/**
 * M1.1b: the master switch only changes settings; the module must re-select the mounted config.
 * Wait until the preference is on disk, then run the module's single writer. The camera has
 * already been stopped by SettingsStore.save() by the time the preference is visible here.
 */
internal fun applyMasterModule(context: Context, on: Boolean) {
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
                    grep -q 'name="master_mode_unlock" value="${'$'}want"' "${'$'}p1" && break
                  else
                    grep -q 'name="master_mode_unlock" value="${'$'}want"' "${'$'}p2" && break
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
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(appContext, "无法应用大师配置", Toast.LENGTH_SHORT).show()
            }
        }
    }.start()
}
