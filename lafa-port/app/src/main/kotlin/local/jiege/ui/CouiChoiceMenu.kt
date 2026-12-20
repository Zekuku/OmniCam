/*
 * COUI building blocks, ported from the reference OmniCam Opus 3.4.0 app so the
 * module settings UI uses the same component library and metrics.
 */

package local.jiege.ui

import android.graphics.BlendMode as AndroidBlendMode
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.effect.CouiFloatingMaterial
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiFloatingShadow
import com.itos.coui.effect.CouiFloatingSurface
import com.itos.coui.effect.LocalCouiContourGlowEnabled
import com.itos.coui.effect.SpotlightPreset
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.effect.couiFloatingSurface
import com.itos.coui.effect.rememberCouiSpotlight
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Item
import com.itos.coui.menu.CouiMenuDefaults
import com.itos.coui.motion.couiTouchMotion
import com.itos.coui.motion.rememberCouiTouchMotion
import com.itos.coui.radiobutton.RadioButton
import com.itos.coui.scroll.couiVerticalScroll
import com.itos.coui.scroll.rememberCouiOverscrollEffect
import com.itos.coui.shape.CouiShape
import com.itos.coui.text.CouiTextKind
import com.itos.coui.theme.CouiTheme
import kotlin.math.roundToInt

private val MenuItemHeight = 40.dp
private val MenuOuterShape = CouiShape(28.dp, 2.5f)
private val MenuHighlightShape = CouiShape(20.dp, 2.5f)
private val MenuMinWidth = 168.dp
private val MenuMaxWidth = 280.dp

internal data class CouiChoiceMenuRequest(
    val id: Any,
    val items: List<String>,
    val selectedIndex: Int,
    val anchorBounds: Rect,
    val anchorTapInRoot: Offset? = null,
    val onSelect: (Int) -> Unit,
)

@Stable
internal class CouiChoiceMenuState {
    var request by mutableStateOf<CouiChoiceMenuRequest?>(null)
        private set

    fun open(
        id: Any,
        items: List<String>,
        selectedIndex: Int,
        anchorBounds: Rect,
        anchorTapInRoot: Offset? = null,
        onSelect: (Int) -> Unit,
    ) {
        if (items.isEmpty()) return
        request = CouiChoiceMenuRequest(
            id = id,
            items = items,
            selectedIndex = selectedIndex,
            anchorBounds = anchorBounds,
            anchorTapInRoot = anchorTapInRoot,
            onSelect = onSelect,
        )
    }

    fun dismiss() {
        request = null
    }
}

private val LocalCouiChoiceMenuHost = compositionLocalOf<CouiChoiceMenuState?> { null }

@Composable
internal fun ProvideCouiChoiceMenuHost(content: @Composable () -> Unit) {
    val state = remember { CouiChoiceMenuState() }
    CompositionLocalProvider(LocalCouiChoiceMenuHost provides state, content = content)
}

@Composable
internal fun CouiChoiceMenuOverlay(backdrop: CouiBackdrop?) {
    val state = LocalCouiChoiceMenuHost.current ?: return
    val currentRequest = state.request
    var retained by remember { mutableStateOf<CouiChoiceMenuRequest?>(null) }
    if (currentRequest != null) {
        retained = currentRequest
    }
    val visible = currentRequest != null
    val scale by animateFloatAsState(
        targetValue = if (visible) 1f else 0.82f,
        animationSpec = if (visible) {
            spring(dampingRatio = 0.8f, stiffness = 360f)
        } else {
            spring(dampingRatio = 1f, stiffness = 890f)
        },
        label = "choiceMenuScale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = if (visible) 120 else 110),
        label = "choiceMenuAlpha",
    )
    LaunchedEffect(visible, alpha) {
        if (!visible && alpha <= 0.01f) {
            retained = null
        }
    }
    val req = retained ?: return

    BackHandler(enabled = visible) { state.dismiss() }

    val dark = CouiTheme.isDark
    val scheme = CouiTheme.colorScheme
    val density = LocalDensity.current
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    val viewConfig = LocalViewConfiguration.current

    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    var popupSize by remember { mutableStateOf(IntSize.Zero) }
    var pressedIndex by remember(req.id) { mutableStateOf<Int?>(null) }
    val pillTopAnim = remember(req.id) { Animatable(0.dp, Dp.VectorConverter) }
    var hadActivePress by remember(req.id) { mutableStateOf(false) }
    LaunchedEffect(req.id, pressedIndex) {
        val idx = pressedIndex
        if (idx == null) {
            hadActivePress = false
        } else {
            val targetTop = MenuItemHeight * idx
            if (!hadActivePress) {
                hadActivePress = true
                pillTopAnim.snapTo(targetTop)
            } else {
                pillTopAnim.animateTo(
                    targetValue = targetTop,
                    animationSpec = spring(dampingRatio = 1f, stiffness = 1754.6f),
                )
            }
        }
    }

    val layoutDirection = LocalLayoutDirection.current
    val rtl = layoutDirection == LayoutDirection.Rtl
    val topSafePx = WindowInsets.tappableElement.getTop(density)
    val bottomSafePx = WindowInsets.tappableElement.getBottom(density)
    val hMarginPx = with(density) { 8.dp.roundToPx() }
    val vMarginTopPx = maxOf(with(density) { 48.dp.roundToPx() }, topSafePx + with(density) { 8.dp.roundToPx() })
    val vMarginBottomPx = maxOf(with(density) { 48.dp.roundToPx() }, bottomSafePx + with(density) { 8.dp.roundToPx() })

    val anchor = req.anchorBounds
    val tap = req.anchorTapInRoot
    val maxPopupHeightDp = with(density) {
        val availPx = (rootSize.height - vMarginTopPx - vMarginBottomPx).coerceAtLeast(with(density) { 160.dp.roundToPx() })
        availPx.toDp()
    }

    fun pickPosition(candidates: IntArray, size: Int, window: Int, margin: Int): Int {
        for (c in candidates) {
            if (c >= margin && c + size <= window - margin) return c
        }
        return if (size >= window - 2 * margin) {
            ((window - size) / 2).coerceAtLeast(0)
        } else {
            candidates.last().coerceIn(margin, (window - margin - size).coerceAtLeast(margin))
        }
    }

    val aLeft = tap?.x?.roundToInt() ?: anchor.left.roundToInt()
    val aRight = tap?.x?.roundToInt() ?: anchor.right.roundToInt()
    val aTop = tap?.y?.roundToInt() ?: anchor.top.roundToInt()
    val aBottom = tap?.y?.roundToInt() ?: anchor.bottom.roundToInt()
    val aCenterX = (aLeft + aRight) / 2

    val posX = if (popupSize.width > 0 && rootSize.width > 0) {
        val w = popupSize.width
        val winW = rootSize.width
        val xCandidates = intArrayOf(
            if (rtl) aRight - w else aLeft,
            if (rtl) aLeft else aRight - w,
            if (aCenterX < winW / 2) 0 else winW - w,
        )
        pickPosition(xCandidates, w, winW, hMarginPx)
    } else {
        hMarginPx
    }
    val posY = if (popupSize.height > 0 && rootSize.height > 0) {
        val h = popupSize.height
        val winH = rootSize.height
        if (tap != null) {
            val below = aTop
            val above = below - h
            val maxTop = (winH - vMarginBottomPx - h).coerceAtLeast(vMarginTopPx)
            when {
                below >= vMarginTopPx && below + h <= winH - vMarginBottomPx -> below
                above >= vMarginTopPx && above + h <= winH - vMarginBottomPx -> above
                else -> below.coerceIn(vMarginTopPx, maxTop)
            }
        } else {
            val aCenterY = (aTop + aBottom) / 2
            val yCandidates = intArrayOf(
                aBottom,
                aTop - h,
                aTop - h / 2,
                if (aCenterY < winH / 2) 0 else winH - h,
            )
            // Enforce asymmetric safe insets when falling back without a tap point.
            val maxTop = (winH - vMarginBottomPx - h).coerceAtLeast(vMarginTopPx)
            yCandidates.firstOrNull { it >= vMarginTopPx && it + h <= winH - vMarginBottomPx }
                ?: if (h >= winH - vMarginTopPx - vMarginBottomPx) {
                    vMarginTopPx
                } else {
                    yCandidates.last().coerceIn(vMarginTopPx, maxTop)
                }
        }
    } else {
        vMarginTopPx
    }
    val pivotAnchor = tap ?: anchor.center
    val pivotX = if (popupSize.width > 0) {
        ((pivotAnchor.x - posX) / popupSize.width.toFloat()).coerceIn(0f, 1f)
    } else {
        0.5f
    }
    val pivotY = if (popupSize.height > 0) {
        ((pivotAnchor.y - posY) / popupSize.height.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val renderer = remember {
        if (Build.VERSION.SDK_INT >= 34) runCatching { CouiFloatingRenderer.standalone() }.getOrNull() else null
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { rootSize = it },
    ) {
        if (visible) {
            // Earlier sibling behind popup bounds so touches inside the menu never dismiss it.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(req.id) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = true)
                            down.consume()
                            state.dismiss()
                        }
                    },
            )
        }
        val scrollState = rememberScrollState()
        LaunchedEffect(req.id) { scrollState.scrollTo(0) }
        val isScrollableMenu by remember {
            derivedStateOf { scrollState.maxValue in 1 until Int.MAX_VALUE }
        }
        val menuOverscroll = rememberCouiOverscrollEffect(hapticFeedbackEnabled = true)
        val itemHeightPx = with(density) { MenuItemHeight.roundToPx() }
        val listContent: @Composable () -> Unit = {
            val pillAlpha by animateFloatAsState(
                targetValue = if (pressedIndex != null) 1f else 0f,
                animationSpec = tween(durationMillis = if (pressedIndex != null) 45 else 150),
                label = "choiceMenuPillAlpha",
            )
            val pillTop = pillTopAnim.value
            val menuTextStyle = CouiMenuDefaults.style(dark).itemTextStyle
            val checkPainter = painterResource(local.jiege.camera.R.drawable.coui_menu_ic_checkbox_selected_new)

            Column(
                modifier = Modifier
                    .couiVerticalScroll(
                        state = scrollState,
                        enabled = isScrollableMenu,
                        overscrollEffect = menuOverscroll,
                    )
                    .padding(vertical = 8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (!isScrollableMenu) {
                                Modifier.pointerInput(req.id, req.items.size, visible) {
                                    if (!visible) return@pointerInput
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val downIdx = (down.position.y.toInt() / itemHeightPx)
                                            .takeIf { it in req.items.indices } ?: return@awaitEachGesture
                                        pressedIndex = downIdx
                                        down.consume()
                                        var latestIdx: Int? = downIdx
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Main)
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            if (change.changedToUpIgnoreConsumed()) {
                                                pressedIndex = null
                                                if (latestIdx != null) {
                                                    change.consume()
                                                    state.dismiss()
                                                    req.onSelect(latestIdx)
                                                }
                                                break
                                            }
                                            val insideX = change.position.x in 0f..size.width.toFloat()
                                            val insideY = change.position.y in 0f..size.height.toFloat()
                                            val hovered = if (insideX && insideY) {
                                                (change.position.y.toInt() / itemHeightPx).takeIf { it in req.items.indices }
                                            } else {
                                                null
                                            }
                                            if (hovered != latestIdx && hovered != null) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            latestIdx = hovered
                                            pressedIndex = hovered
                                            change.consume()
                                        }
                                    }
                                }
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    if (pillAlpha > 0.01f) {
                        Box(
                            modifier = Modifier
                                .offset(y = pillTop)
                                .fillMaxWidth()
                                .height(MenuItemHeight)
                                .padding(horizontal = 8.dp, vertical = 1.5.dp)
                                .clip(MenuHighlightShape)
                                .background(
                                    scheme.accentOnSurface.copy(
                                        alpha = (if (dark) 0.24f else 0.16f) * pillAlpha,
                                    ),
                                ),
                        )
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        req.items.forEachIndexed { index, label ->
                            val isSelected = index == req.selectedIndex
                            val rowInteraction = if (isScrollableMenu) {
                                val src = remember(req.id, index) { MutableInteractionSource() }
                                val isRowPressed by src.collectIsPressedAsState()
                                LaunchedEffect(req.id, index, isRowPressed) {
                                    if (isRowPressed) {
                                        pressedIndex = index
                                    } else if (pressedIndex == index) {
                                        pressedIndex = null
                                    }
                                }
                                Modifier.clickable(
                                    interactionSource = src,
                                    indication = null,
                                    enabled = visible,
                                    role = Role.RadioButton,
                                ) {
                                    pressedIndex = index
                                    state.dismiss()
                                    req.onSelect(index)
                                }
                            } else {
                                Modifier
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(MenuItemHeight)
                                    .then(rowInteraction)
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                BasicText(
                                    text = label,
                                    style = menuTextStyle.copy(color = scheme.onSurface),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(12.dp))
                                Box(
                                    modifier = Modifier.size(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isSelected) {
                                        Image(
                                            painter = checkPainter,
                                            contentDescription = null,
                                            modifier = Modifier.size(24.dp),
                                            colorFilter = ColorFilter.tint(scheme.onSurface),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val containerBase = Modifier
            .offset { IntOffset(posX, posY) }
            .width(IntrinsicSize.Max)
            .widthIn(min = MenuMinWidth, max = MenuMaxWidth)
            .heightIn(max = maxPopupHeightDp)
            .onSizeChanged { popupSize = it }
            .pointerInput(req.id) {}

        if (Build.VERSION.SDK_INT >= 34 && backdrop != null && renderer != null) {
            val activeBackdrop = backdrop
            val activeRenderer = renderer
            val lightColor = Color.White
            val contour = LocalCouiContourGlowEnabled.current
            val themeTint = CouiTheme.materialTintFor(dark)
            val cornerRadiusPx = with(density) { 28.dp.toPx() }
            val material = remember(dark, themeTint, density) {
                val ext = with(density) { 4.dp.roundToPx() }
                CouiFloatingMaterial(
                    firstColor = if (dark) Color(0x80666666) else Color(0xA3666666),
                    firstBlendMode = if (dark) AndroidBlendMode.OVERLAY else AndroidBlendMode.COLOR_DODGE,
                    secondColor = if (dark) Color(0xC6202024) else Color(0xCCF5F5F7),
                    edgeAlpha = if (dark) 0.72f else 0.25f,
                    innerGlowAlpha = if (dark) 0.03f else 0.1f,
                    index = 1,
                    extension = ext,
                    lightColor = lightColor,
                    themeTint = themeTint,
                )
            }
            val shadow = remember(density, lightColor, dark, contour) {
                fun pixelOffset(dp: Float): Float = (dp * density.density).toInt().toFloat()
                fun pixelSize(dp: Float): Float {
                    val px = dp * density.density
                    return (if (px >= 0f) px + 0.5f else px - 0.5f).toInt().toFloat()
                }
                val projectionColor = when {
                    contour -> Color(0x2D000000)
                    dark -> Color(0x88000000)
                    else -> Color(0x2E000000)
                }
                CouiFloatingShadow(
                    elevation = pixelSize(if (contour) 24f else 320f),
                    color = projectionColor,
                    lightY = pixelSize(if (contour) -320f else -140f),
                    lightZ = if (contour) 0f else pixelSize(10000f),
                    lightRadius = pixelSize(if (contour) 1600f else 2000f),
                    causticColor = lightColor.copy(alpha = 0x3A / 255f),
                    layout = Rect(0f, 0f, 0f, pixelOffset(4.5f)),
                    sdf = pixelOffset(10.0f),
                    smoothCorner = true,
                )
            }
            val contentLayer: GraphicsLayer = rememberGraphicsLayer()
            val motion = rememberCouiTouchMotion(visible)
            val (lightInput, drawLight) = rememberCouiSpotlight(
                interactive = visible,
                preset = SpotlightPreset.OpaqueSmall2,
                dark = dark,
                color = lightColor,
            )
            Box(
                modifier = containerBase
                    .couiFloatingSurface(
                        backdrop = activeBackdrop,
                        renderer = activeRenderer,
                        material = material,
                        shadow = shadow,
                        shape = MenuOuterShape,
                        contentLayer = contentLayer,
                        contourGlowEnabled = contour,
                        foregroundComposition = true,
                        beforeContent = { path ->
                            if (drawLight != null) {
                                clipPath(path) { drawLight(this) }
                            }
                        },
                        surface = {
                            val w = popupSize.width.toFloat().coerceAtLeast(1f)
                            val h = popupSize.height.toFloat().coerceAtLeast(1f)
                            CouiFloatingSurface(
                                bounds = Rect(0f, 0f, w, h).translate(
                                    Offset(motion.translationX.value, motion.translationY.value),
                                ),
                                scaleX = scale * motion.scaleX.value,
                                scaleY = scale * motion.scaleY.value,
                                cornerWeight = 2.5f,
                                alpha = alpha,
                                cornerRadius = cornerRadiusPx,
                            )
                        },
                    ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            translationX = motion.translationX.value
                            translationY = motion.translationY.value
                            scaleX = scale * motion.scaleX.value
                            scaleY = scale * motion.scaleY.value
                            this.alpha = alpha
                            transformOrigin = TransformOrigin(pivotX, pivotY)
                        }
                        .couiTouchMotion(motion, visible)
                        .then(lightInput)
                        .drawWithContent {
                            contentLayer.record { this@drawWithContent.drawContent() }
                        }
                        .clip(MenuOuterShape),
                ) {
                    listContent()
                }
            }
        } else {
            val fallbackBg = if (dark) Color(0xEE222226) else Color(0xF6F6F7FA)
            Box(
                modifier = containerBase
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                        transformOrigin = TransformOrigin(pivotX, pivotY)
                    }
                    .clip(MenuOuterShape)
                    .background(fallbackBg, MenuOuterShape),
            ) {
                listContent()
            }
        }
    }
}

@Composable
internal fun CouiMenuRow(
    title: String,
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
) {
    val dark = CouiTheme.isDark
    val pageColors = CouiPageDefaults.themeColors(dark)
    val host = LocalCouiChoiceMenuHost.current
    val menuId = remember { Any() }
    val source = remember { MutableInteractionSource() }
    var rowCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var rowBounds by remember { mutableStateOf(Rect.Zero) }
    var lastTapRoot by remember { mutableStateOf<Offset?>(null) }
    val expanded = host?.request?.id === menuId
    val currentLabel = items.getOrNull(selectedIndex) ?: items.firstOrNull().orEmpty()
    val latestItems by rememberUpdatedState(items)
    val latestSelected by rememberUpdatedState(selectedIndex)
    val latestOnSelect by rememberUpdatedState(onSelect)

    Item(
        modifier = Modifier
            .onGloballyPositioned { coords ->
                rowCoords = coords
                if (coords.isAttached) rowBounds = coords.boundsInRoot()
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val down = ev.changes.firstOrNull { it.pressed && !it.previousPressed }
                        if (down != null) {
                            lastTapRoot = rowCoords?.takeIf { it.isAttached }?.localToRoot(down.position)
                        }
                    }
                }
            }
            .couiButtonFeedback(dark, source, enabled, list = true, hoverLocked = expanded)
            .clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled && items.isNotEmpty(),
                role = Role.Button,
            ) {
                host?.open(
                    id = menuId,
                    items = latestItems,
                    selectedIndex = latestSelected,
                    anchorBounds = rowBounds,
                    anchorTapInRoot = lastTapRoot,
                    onSelect = { idx -> latestOnSelect(idx) },
                )
            },
        enabled = enabled,
        dark = dark,
        onClick = null,
        title = {
            UiText(
                title,
                CouiTextKind.ItemTitle,
                color = if (enabled) pageColors.title else pageColors.disabled,
            )
        },
        summary = summary?.let { s ->
            {
                UiText(
                    s,
                    CouiTextKind.ItemSummary,
                    color = if (enabled) pageColors.summary else pageColors.disabled,
                )
            }
        },
        trailing = {
            Row(
                modifier = Modifier.padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                UiText(
                    text = currentLabel,
                    kind = CouiTextKind.ItemValue,
                    color = if (enabled) pageColors.summary else pageColors.disabled,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp),
                )
                Image(
                    painter = painterResource(com.itos.coui.R.drawable.coui_pop_up_next),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .size(width = 14.dp, height = 24.dp),
                    colorFilter = ColorFilter.tint(Color(if (dark) 0x4DFFFFFF else 0x42000000)),
                )
            }
        },
    )
}
