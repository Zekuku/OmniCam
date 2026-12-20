/*
 * COUI building blocks, ported from the reference OmniCam Opus 3.4.0 app so the
 * module settings UI uses the same component library and metrics.
 */

package local.jiege.ui

import android.graphics.BlendMode as AndroidBlendMode
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.itos.coui.backdrop.CouiBackdrop
import com.itos.coui.effect.CouiFloatingMaterial
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.CouiFloatingShadow
import com.itos.coui.effect.CouiFloatingSurface
import com.itos.coui.effect.LocalCouiContourGlowEnabled
import com.itos.coui.effect.SpotlightPreset
import com.itos.coui.effect.couiFloatingSurface
import com.itos.coui.effect.couiNavigationFeedback
import com.itos.coui.effect.rememberCouiSpotlight
import com.itos.coui.motion.couiPressMotion
import com.itos.coui.motion.couiTouchMotion
import com.itos.coui.motion.rememberCouiPressMotion
import com.itos.coui.motion.rememberCouiTouchMotion
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.theme.CouiTheme

@Composable
internal fun OmniFloatingBar(
    items: List<OmniTabItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdrop: CouiBackdrop,
    modifier: Modifier = Modifier,
    renderer: CouiFloatingRenderer? = null,
) {
    val dark = CouiTheme.isDark
    val density = LocalDensity.current
    val bottomMargin = if (WindowInsets.tappableElement.getBottom(density) > 0) 0.dp else 8.dp
    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.tappableElement.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp + bottomMargin),
        contentAlignment = Alignment.Center,
    ) {
        if (Build.VERSION.SDK_INT >= 34) {
            val fallbackRenderer = remember(renderer) {
                if (renderer == null) runCatching { CouiFloatingRenderer.standalone() }.getOrNull() else null
            }
            val activeRenderer = renderer ?: fallbackRenderer
            if (activeRenderer != null) {
                OmniFloatingCapsuleApi34(
                    items = items,
                    selectedIndex = selectedIndex,
                    onSelect = onSelect,
                    backdrop = backdrop,
                    renderer = activeRenderer,
                    dark = dark,
                )
                return@Box
            }
        }
        OmniFloatingCapsuleFallback(
            items = items,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            dark = dark,
        )
    }
}

/**
 * The capsule keeps only the width its tabs need (24dp side padding + 70dp per tab + 8dp gaps),
 * capped at the reference width so a 5-tab bar still fills as before.
 */
private fun omniCapsuleWidth(itemCount: Int): Dp =
    (24.dp + 70.dp * itemCount + 8.dp * (itemCount - 1).coerceAtLeast(0)).coerceAtMost(392.dp)

private fun omniNavigationReleaseTarget(
    preview: Int,
    pending: Int?,
    down: Int?,
    up: Int?,
    cancelled: Boolean,
): Int? {
    if (cancelled) return null
    if (up != null && up != down && up != preview) return up
    if (pending != null && pending == preview) return pending
    if (up != null && up == down && up != preview) return up
    return null
}

@RequiresApi(34)
@Composable
private fun OmniFloatingCapsuleApi34(
    items: List<OmniTabItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    backdrop: CouiBackdrop,
    renderer: CouiFloatingRenderer,
    dark: Boolean,
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val scheme = CouiTheme.colorSchemeFor(dark)
    val selectedColor = scheme.accentOnSurface
    val unselectedColor = if (dark) Color(0x8CFFFFFF) else Color(0x8C000000)
    val lightColor = Color.White
    val contour = LocalCouiContourGlowEnabled.current
    val themeTint = CouiTheme.materialTintFor(dark)
    val material = remember(dark, themeTint, density) {
        val ext = with(density) { 4.dp.roundToPx() }
        CouiFloatingMaterial(
            firstColor = if (dark) Color(0x80666666) else Color(0xA3666666),
            firstBlendMode = if (dark) AndroidBlendMode.OVERLAY else AndroidBlendMode.COLOR_DODGE,
            secondColor = if (dark) Color(0xB3262626) else Color(0x80F0F0F0),
            edgeAlpha = if (dark) 0.8f else 0.25f,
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
            dark -> Color(0x78000000)
            else -> Color(0x28000000)
        }
        CouiFloatingShadow(
            elevation = pixelSize(if (contour) 24f else 350f),
            color = projectionColor,
            lightY = pixelSize(if (contour) -320f else -160f),
            lightZ = if (contour) 0f else pixelSize(10000f),
            lightRadius = pixelSize(if (contour) 1600f else 2000f),
            causticColor = lightColor.copy(alpha = 0x42 / 255f),
            layout = Rect(0f, 0f, 0f, pixelOffset(4.9f)),
            sdf = pixelOffset(10.4f),
            smoothCorner = true,
        )
    }

    val motion = rememberCouiTouchMotion(true)
    val press = rememberCouiPressMotion()
    val contentLayer: GraphicsLayer = rememberGraphicsLayer()
    val (lightInput, drawLight) = rememberCouiSpotlight(
        interactive = true,
        preset = SpotlightPreset.OpaqueSmall2,
        dark = dark,
        color = lightColor,
    )
    var barSizePx by remember { mutableStateOf(Rect.Zero) }
    var rowCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val itemCoords = remember(items.size) { arrayOfNulls<LayoutCoordinates>(items.size) }
    var previewSelection by remember { mutableIntStateOf(selectedIndex) }
    val currentSelection by rememberUpdatedState(selectedIndex)
    val onSelectLatest by rememberUpdatedState(onSelect)
    LaunchedEffect(selectedIndex) { previewSelection = selectedIndex }

    BoxWithConstraints(modifier = Modifier.width(omniCapsuleWidth(items.size))) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .onGloballyPositioned { coords ->
                    barSizePx = Rect(0f, 0f, coords.size.width.toFloat(), coords.size.height.toFloat())
                }
                .couiFloatingSurface(
                    backdrop = backdrop,
                    renderer = renderer,
                    material = material,
                    shadow = shadow,
                    shape = CouiCapsuleShape,
                    contentLayer = contentLayer,
                    contourGlowEnabled = contour,
                    beforeContent = { path ->
                        if (drawLight != null) {
                            clipPath(path) { drawLight(this) }
                        }
                    },
                    surface = {
                        CouiFloatingSurface(
                            bounds = barSizePx.translate(Offset(motion.translationX.value, motion.translationY.value)),
                            scaleX = motion.scaleX.value + press.scale.value - 1f,
                            scaleY = motion.scaleY.value + press.scale.value - 1f,
                            cornerWeight = 1f,
                        )
                    },
                )
                .graphicsLayer {
                    translationX = motion.translationX.value
                    translationY = motion.translationY.value
                    scaleX = motion.scaleX.value + press.scale.value - 1f
                    scaleY = motion.scaleY.value + press.scale.value - 1f
                }
                .couiTouchMotion(motion, true)
                .couiPressMotion(press, enabled = true)
                .then(lightInput)
                .drawWithContent {
                    contentLayer.record { this@drawWithContent.drawContent() }
                }
                .clip(CouiCapsuleShape),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .selectableGroup()
                    .onGloballyPositioned { rowCoords = it }
                    .pointerInput(items.size) {
                        var active: PointerId? = null
                        var pending: Int? = null
                        var downItem: Int? = null
                        fun hit(position: Offset): Int? {
                            val root = rowCoords?.takeIf { it.isAttached } ?: return null
                            for (i in itemCoords.indices) {
                                val node = itemCoords[i]?.takeIf { it.isAttached } ?: continue
                                if (root.localBoundingBoxOf(node, false).contains(position)) return i
                            }
                            return null
                        }
                        fun finish(cancelled: Boolean, position: Offset?) {
                            val target = omniNavigationReleaseTarget(
                                preview = previewSelection,
                                pending = pending,
                                down = downItem,
                                up = position?.let(::hit),
                                cancelled = cancelled,
                            )
                            if (target != null && target != currentSelection) {
                                previewSelection = target
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                onSelectLatest(target)
                            } else {
                                previewSelection = currentSelection
                            }
                            active = null
                            pending = null
                            downItem = null
                        }
                        try {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    val touchCancelled = event.changes.any { it.previousPressed } && event.changes.all {
                                        !it.pressed && (!it.previousPressed ||
                                            (it.isConsumed && it.uptimeMillis == it.previousUptimeMillis &&
                                                it.position == it.previousPosition))
                                    }
                                    if (touchCancelled) {
                                        finish(true, null)
                                        continue
                                    }
                                    val tracked = event.changes.firstOrNull { it.id == active }
                                    val pointer = tracked?.takeIf { it.pressed }
                                        ?: event.changes.firstOrNull { it.pressed }
                                        ?: tracked ?: continue
                                    if (active == null) {
                                        downItem = hit(pointer.position)
                                    } else if (pointer.pressed && pointer.position != pointer.previousPosition) {
                                        hit(pointer.position)?.let { index ->
                                            if (previewSelection != index) {
                                                previewSelection = index
                                                pending = index
                                            }
                                        }
                                    }
                                    active = pointer.id
                                    if (!pointer.pressed) finish(false, pointer.position)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } finally {
                            previewSelection = currentSelection
                        }
                    }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEachIndexed { index, item ->
                    val isSelected = previewSelection == index
                    val tint = if (isSelected) selectedColor else unselectedColor
                    val interactionSource = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .onGloballyPositioned { node -> itemCoords[index] = node }
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                selected = isSelected
                                onClick {
                                    if (index != currentSelection) onSelectLatest(index)
                                    true
                                }
                            }
                            .onKeyEvent {
                                if (it.type == KeyEventType.KeyUp && (it.key == Key.Enter || it.key == Key.Spacebar)) {
                                    if (index != currentSelection) onSelectLatest(index)
                                    true
                                } else false
                            }
                            .focusable(interactionSource = interactionSource),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .couiNavigationFeedback(dark, interactionSource)
                                .padding(top = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Top,
                        ) {
                            UiIcon(
                                imageVector = if (isSelected) item.selectedIcon else item.icon,
                                modifier = Modifier.size(22.dp),
                                tint = tint,
                            )
                            Spacer(Modifier.height(2.dp))
                            UiCaptionText(
                                text = item.title,
                                color = tint,
                                fontSizeSp = 10f,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OmniFloatingCapsuleFallback(
    items: List<OmniTabItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    dark: Boolean,
) {
    val scheme = CouiTheme.colorSchemeFor(dark)
    val selectedColor = scheme.accentOnSurface
    val unselectedColor = scheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .width(omniCapsuleWidth(items.size))
            .height(56.dp)
            .clip(CouiCapsuleShape)
            .background(if (dark) Color(0xE6262626) else Color(0xEBFFFFFF))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEachIndexed { index, item ->
            val isSelected = selectedIndex == index
            val tint = if (isSelected) selectedColor else unselectedColor
            Column(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(CouiCapsuleShape)
                    .clickable(role = Role.Tab) { onSelect(index) }
                    .padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top,
            ) {
                UiIcon(
                    imageVector = if (isSelected) item.selectedIcon else item.icon,
                    modifier = Modifier.size(22.dp),
                    tint = tint,
                )
                Spacer(Modifier.height(2.dp))
                UiCaptionText(
                    text = item.title,
                    color = tint,
                    fontSizeSp = 10f,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}
