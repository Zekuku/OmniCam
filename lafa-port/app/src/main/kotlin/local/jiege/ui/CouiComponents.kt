/*
 * COUI building blocks, ported from the reference OmniCam Opus 3.4.0 app so the
 * module settings UI uses the same component library and metrics.
 */

package local.jiege.ui

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.effect.couiButtonFeedback
import com.itos.coui.icons.CouiIcons
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Divider
import com.itos.coui.layout.Footer
import com.itos.coui.layout.Item
import com.itos.coui.radiobutton.RadioButton
import com.itos.coui.shape.CouiCapsuleShape
import com.itos.coui.shape.CouiShape
import com.itos.coui.slider.Slider
import com.itos.coui.switch.Switch
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import com.itos.coui.theme.LocalCouiContentColor
import com.itos.coui.theme.LocalCouiTextStyle
import com.itos.coui.topappbar.TopAppBarButton
import kotlin.math.roundToInt
import local.jiege.settings.ModuleSettings

internal data class OmniTabItem(
    val title: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
)


@Composable
internal fun UiAppBarTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    val color = LocalCouiContentColor.current.takeOrElse { CouiTheme.colorScheme.onSurface }
    BasicText(
        text = text,
        modifier = modifier,
        style = LocalCouiTextStyle.current.copy(color = color),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Colour-by-luminance swatch matrix shown inside [CouiInfoDialog]. */


@Composable
internal fun UiText(
    text: String,
    kind: CouiTextKind,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val resolved = color.takeOrElse {
        LocalCouiContentColor.current.takeOrElse { CouiTheme.colorScheme.onSurface }
    }
    Text(
        modifier = modifier,
        text = text,
        kind = kind,
        color = resolved,
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = overflow,
    )
}


@Composable
internal fun UiCaptionText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = CouiTheme.colorScheme.onSurfaceVariant,
    fontSizeSp: Float = 10f,
    fontWeight: FontWeight = FontWeight.Medium,
    textAlign: TextAlign = TextAlign.Center,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = LocalCouiTextStyle.current.copy(
            color = color,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp + 2f).sp,
            fontWeight = fontWeight,
            textAlign = textAlign,
        ),
        maxLines = maxLines,
        overflow = overflow,
    )
}


@Composable
internal fun UiIcon(
    imageVector: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    contentDescription: String? = null,
) {
    val resolved = tint.takeOrElse {
        LocalCouiContentColor.current.takeOrElse { CouiTheme.colorScheme.onSurface }
    }
    Image(
        painter = rememberVectorPainter(imageVector),
        contentDescription = contentDescription,
        modifier = modifier,
        colorFilter = if (resolved == Color.Unspecified) null else ColorFilter.tint(resolved),
    )
}


internal val UiCardShape = CouiShape(24.dp, 2.5f)


@Composable
internal fun UiGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    footer: String? = null,
    headerActions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    val topSpacing = if (title.isNullOrEmpty()) CouiPageDefaults.groupSpacing else CouiPageDefaults.categoryTopSpacing
    Column(modifier.fillMaxWidth().padding(top = topSpacing)) {
        if (!title.isNullOrEmpty()) UiGroupTitle(title, headerActions)
        Column(
            Modifier.padding(horizontal = CouiPageDefaults.horizontalMargin).fillMaxWidth()
                .clip(UiCardShape).background(colors.card),
            content = content,
        )
        if (!footer.isNullOrEmpty()) Footer(text = footer, color = colors.summary)
    }
}


@Composable
private fun UiGroupTitle(title: String, headerActions: @Composable RowScope.() -> Unit = {}) {
    val colors = CouiPageDefaults.themeColors()
    Row(
        Modifier.padding(horizontal = 32.dp, vertical = 8.dp).heightIn(min = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            kind = CouiTextKind.GroupTitle,
            color = colors.summary,
            modifier = Modifier.weight(1f).semantics { heading() },
            textAlign = TextAlign.Start,
        )
        headerActions()
    }
}

/**
 * A UiGroup whose rows are separate lazy items: the card is drawn row by row (the first rounds its top, the last its bottom).
 * A group of many rows (the imported LUTs) as one clipped Column is one layer taller than the GPU's texture limit (8192 px on
 * the PMA110), and the rows past that limit stop taking touches.
 */

internal fun androidx.compose.foundation.lazy.LazyListScope.uiGroupRows(
    key: String,
    title: String? = null,
    footer: String? = null,
    count: Int,
    row: @Composable ColumnScope.(Int) -> Unit,
) {
    item(key = "${key}_head") {
        val topSpacing = if (title.isNullOrEmpty()) CouiPageDefaults.groupSpacing else CouiPageDefaults.categoryTopSpacing
        Column(Modifier.fillMaxWidth().padding(top = topSpacing)) {
            if (!title.isNullOrEmpty()) UiGroupTitle(title)
        }
    }
    for (index in 0 until count) {
        item(key = "${key}_row_$index") {
            val colors = CouiPageDefaults.themeColors()
            val shape = remember(index == 0, index == count - 1) { UiCardSegmentShape(index == 0, index == count - 1) }
            Column(
                Modifier.padding(horizontal = CouiPageDefaults.horizontalMargin).fillMaxWidth()
                    .clip(shape).background(colors.card),
            ) {
                row(index)
                if (index < count - 1) UiDivider()
            }
        }
    }
    if (!footer.isNullOrEmpty()) {
        item(key = "${key}_foot") { Footer(text = footer, color = CouiPageDefaults.themeColors().summary) }
    }
}

/** UiCardShape cut to one row of a card: the corners of the rows in between are square. */

private class UiCardSegmentShape(private val roundTop: Boolean, private val roundBottom: Boolean) : androidx.compose.ui.graphics.Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: androidx.compose.ui.unit.Density,
    ): androidx.compose.ui.graphics.Outline {
        if (roundTop && roundBottom) return UiCardShape.createOutline(size, layoutDirection, density)
        val bounds = Rect(Offset.Zero, size)
        if (!roundTop && !roundBottom) return androidx.compose.ui.graphics.Outline.Rectangle(bounds)
        // The full card shape on a box taller than the row, moved so that only the wanted pair of corners falls inside it.
        val extra = 4f * UiCardShape.radius.value * density.density
        val tall = (UiCardShape.createOutline(Size(size.width, size.height + extra), layoutDirection, density)
            as androidx.compose.ui.graphics.Outline.Generic).path
        if (!roundTop) tall.translate(Offset(0f, -extra))
        val row = Path().apply { addRect(bounds) }
        val cut = Path.combine(androidx.compose.ui.graphics.PathOperation.Intersect, tall, row)
        return androidx.compose.ui.graphics.Outline.Generic(cut)
    }
}


@Composable
internal fun UiDivider(modifier: Modifier = Modifier) {
    Divider(modifier = modifier)
}

/** Row metrics of the system settings lists: a single-line row is 52dp tall. */

internal val UiRowPadding = PaddingValues(horizontal = CouiPageDefaults.rowPadding, vertical = 12.dp)
internal val UiRowMinHeight = 52.dp


@Composable
internal fun UiInfoRow(
    title: String,
    summary: String? = null,
    value: String? = null,
    valueColor: Color = CouiTheme.colorScheme.onSurfaceVariant,
    summaryColor: Color = CouiTheme.colorScheme.onSurfaceVariant,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    Item(
        icon = icon?.let { vec -> { UiIcon(vec, modifier = Modifier.size(22.dp)) } },
        title = { UiText(title, CouiTextKind.ItemTitle) },
        summary = summary?.let { s ->
            { UiText(s, CouiTextKind.ItemSummary, color = summaryColor) }
        },
        trailing = {
            if (value != null) {
                Spacer(Modifier.width(8.dp))
                UiText(value, CouiTextKind.ItemValue, color = valueColor)
            }
        },
        onClick = onClick,
        modifier = Modifier.heightIn(min = UiRowMinHeight),
        contentPadding = UiRowPadding,
    )
}


@Composable
internal fun CouiSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    val scheme = CouiTheme.colorScheme
    val titleColor = if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.35f)
    val summaryColor = if (enabled) scheme.onSurfaceVariant else scheme.onSurfaceVariant.copy(alpha = 0.45f)
    Item(
        enabled = enabled && !loading,
        onClick = if (enabled && !loading) { { onCheckedChange(!checked) } } else null,
        title = { UiText(title, CouiTextKind.ItemTitle, color = titleColor) },
        summary = summary?.let { s ->
            { UiText(s, CouiTextKind.ItemSummary, color = summaryColor) }
        },
        trailing = {
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = checked,
                onCheckedChange = if (enabled && !loading) onCheckedChange else null,
                enabled = enabled,
                loading = loading,
                loadingDescription = if (loading) "加载中" else null,
            )
        },
    )
}


@Composable
internal fun CouiSettingSwitch(
    store: SettingsStore,
    key: String,
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit = {},
) {
    var checked by remember(key) { mutableStateOf(store.get(key)) }
    CouiSwitchRow(
        title = title,
        summary = summary,
        checked = checked,
        enabled = enabled,
        onCheckedChange = { next ->
            checked = next
            store.set(key, next)
            onChange(next)
        },
    )
}


@Composable
internal fun CouiRadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
    trailingExtra: (@Composable RowScope.() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = CouiTheme.colorScheme
    val titleColor = if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.35f)
    val summaryColor = if (enabled) scheme.onSurfaceVariant else scheme.onSurfaceVariant.copy(alpha = 0.45f)
    Item(
        modifier = modifier,
        enabled = enabled,
        onClick = if (enabled) onClick else null,
        title = { UiText(title, CouiTextKind.ItemTitle, color = titleColor) },
        summary = summary?.let { s ->
            { UiText(s, CouiTextKind.ItemSummary, color = summaryColor) }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                trailingExtra?.invoke(this)
                RadioButton(selected = selected, enabled = enabled)
            }
        },
    )
}


@Composable
internal fun CouiNavRow(
    title: String,
    summary: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val scheme = CouiTheme.colorScheme
    val dark = CouiTheme.isDark
    val titleColor = if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.35f)
    val summaryColor = if (enabled) scheme.onSurfaceVariant else scheme.onSurfaceVariant.copy(alpha = 0.45f)
    Item(
        enabled = enabled,
        onClick = if (enabled) onClick else null,
        title = { UiText(title, CouiTextKind.ItemTitle, color = titleColor) },
        summary = summary?.let { s ->
            { UiText(s, CouiTextKind.ItemSummary, color = summaryColor) }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (value != null) {
                    UiText(
                        text = value,
                        kind = CouiTextKind.ItemValue,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 188.dp),
                    )
                }
                UiIcon(
                    imageVector = CouiIcons.Filled.Next,
                    tint = Color(
                        if (dark) {
                            if (enabled) 0x4DFFFFFF else 0x26FFFFFF
                        } else {
                            if (enabled) 0x42000000 else 0x21000000
                        },
                    ),
                    modifier = Modifier.size(width = 12.dp, height = 24.dp),
                )
            }
        },
        modifier = Modifier.heightIn(min = UiRowMinHeight),
        contentPadding = UiRowPadding,
    )
}


@Composable
internal fun CouiSliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    steps: Int = 0,
    showTickMarks: Boolean = false,
    summary: String? = null,
    enabled: Boolean = true,
    resetLabel: String? = null,
    onReset: (() -> Unit)? = null,
    onInfoClick: (() -> Unit)? = null,
) {
    val scheme = CouiTheme.colorScheme
    val titleColor = if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.35f)
    val summaryColor = if (enabled) scheme.onSurfaceVariant else scheme.onSurfaceVariant.copy(alpha = 0.45f)
    Item(
        enabled = enabled,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    UiText(
                        text = title,
                        kind = CouiTextKind.ItemTitle,
                        color = titleColor,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (resetLabel != null && onReset != null) {
                        val dark = CouiTheme.isDark
                        val resetSource = remember { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .clip(CouiCapsuleShape)
                                .background(scheme.accent.copy(alpha = if (dark) 0.22f else 0.12f))
                                .clickable(
                                    interactionSource = resetSource,
                                    indication = null,
                                    enabled = enabled,
                                    role = Role.Button,
                                    onClick = onReset,
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            UiCaptionText(
                                text = resetLabel,
                                color = scheme.accentOnSurface,
                                fontSizeSp = 11f,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    UiText(valueLabel, CouiTextKind.ItemValue, color = if (enabled) scheme.accentOnSurface else summaryColor)
                }
            }
        },
        summary = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (!summary.isNullOrEmpty()) {
                    UiText(summary, CouiTextKind.ItemSummary, color = summaryColor)
                }
                Spacer(Modifier.height(8.dp))
                Slider(
                    value = value.coerceIn(valueRange.start, valueRange.endInclusive),
                    onValueChange = onValueChange,
                    onValueChangeFinished = onValueChangeFinished,
                    valueRange = valueRange,
                    steps = steps,
                    showTickMarks = showTickMarks,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    )
}

/** The label of the capsule that puts a slider back to its default. COUI has no such control of its own. */
private const val RESTORE_LABEL = "恢复"


@Composable
internal fun CouiSettingPercent(
    store: SettingsStore,
    key: String,
    title: String,
    enabled: Boolean = true,
    summary: String? = null,
    resettable: Boolean = false,
) {
    var rawValue by remember(key) {
        mutableFloatStateOf(store.getInt(key).coerceIn(0, 100) / 100f)
    }
    var dirty by remember(key) { mutableStateOf(false) }
    val intValue = (rawValue * 100f).roundToInt().coerceIn(0, 100)
    val latestInt by rememberUpdatedState(intValue)
    val latestDirty by rememberUpdatedState(dirty)
    DisposableEffect(store, key) {
        onDispose {
            if (latestDirty) store.setInt(key, latestInt)
        }
    }
    val default = remember(key) { ModuleSettings.defaultInt(key) }
    val restorable = resettable && intValue != default
    CouiSliderRow(
        title = title,
        valueLabel = "$intValue%",
        value = rawValue,
        valueRange = 0f..1f,
        enabled = enabled,
        summary = summary,
        resetLabel = if (restorable) RESTORE_LABEL else null,
        onReset = if (restorable) {
            {
                dirty = false
                rawValue = default / 100f
                store.setInt(key, default)
            }
        } else null,
        onValueChange = {
            rawValue = it.coerceIn(0f, 1f)
            dirty = true
        },
        onValueChangeFinished = {
            dirty = false
            store.setInt(key, latestInt)
        },
    )
}


@Composable
internal fun CouiTopIconAction(
    onClick: () -> Unit,
    contentDescription: String,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val descModifier = Modifier.semantics { this.contentDescription = contentDescription }
    if (Build.VERSION.SDK_INT >= 34) {
        TopAppBarButton(
            modifier = descModifier,
            onClick = onClick,
            enabled = enabled,
            content = content,
        )
    } else {
        val scheme = CouiTheme.colorScheme
        val source = remember { MutableInteractionSource() }
        val dark = CouiTheme.isDark
        Box(
            modifier = descModifier
                .size(40.dp)
                .clip(CircleShape)
                .background(scheme.container.copy(alpha = 0.85f))
                .couiButtonFeedback(dark, source, enabled)
                .clickable(
                    interactionSource = source,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, content = content)
        }
    }
}


@Composable
internal fun CouiCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    containerColor: Color = Color.Unspecified,
    leadingIcon: ImageVector? = null,
    height: Dp = 40.dp,
) {
    val scheme = CouiTheme.colorScheme
    val dark = CouiTheme.isDark
    val source = remember { MutableInteractionSource() }
    val bgColor = when {
        primary -> scheme.accent
        containerColor != Color.Unspecified -> containerColor
        dark -> Color(0x24FFFFFF)
        else -> Color(0x14000000)
    }
    val textColor = when {
        primary -> scheme.onAccent
        else -> scheme.onSurface
    }
    Box(
        modifier = modifier
            .height(height)
            .clip(CouiCapsuleShape)
            .background(if (enabled) bgColor else bgColor.copy(alpha = 0.45f))
            .alpha(if (enabled) 1f else 0.55f)
            .couiButtonFeedback(dark, source, enabled)
            .clickable(
                interactionSource = source,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (leadingIcon != null) {
                UiIcon(
                    imageVector = leadingIcon,
                    tint = textColor,
                    modifier = Modifier.size(16.dp),
                )
            }
            UiCaptionText(
                text = text,
                color = textColor,
                fontSizeSp = 13.5f,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * A slider bound to one integer setting with an explicit range and step; saved when the drag ends.
 * [inverted] flips the displayed scale so that dragging right always means "looser": the stored
 * value keeps its native meaning (a threshold where smaller = looser), while the slider shows
 * "min + max - value". [scaled] shows the value as x0.1 (the gain is stored in tenths).
 * [unlimited] shows "不限制" at the far-right position (value == max).
 */
@Composable
internal fun CouiSettingRange(
    store: SettingsStore,
    key: String,
    title: String,
    min: Int,
    max: Int,
    step: Int = 1,
    note: String? = null,
    inverted: Boolean = false,
    scaled: Boolean = false,
    unlimited: Boolean = false,
    enabled: Boolean = true,
) {
    var value by remember(key) { mutableStateOf(store.getInt(key).coerceIn(min, max)) }
    var dirty by remember(key) { mutableStateOf(false) }
    val latest by rememberUpdatedState(value)
    val latestDirty by rememberUpdatedState(dirty)
    DisposableEffect(store, key) {
        onDispose {
            if (latestDirty) store.setInt(key, latest)
        }
    }
    fun label(v: Int): String = when {
        unlimited && v >= max -> "不限制"
        scaled -> String.format(java.util.Locale.ROOT, "%.1f", v / 10f)
        else -> v.toString()
    }
    val displayed = if (inverted) min + max - value else value
    val stepCount = if (step > 1) (max - min) / step - 1 else 0
    val snapped = stepCount in 0..60
    CouiSliderRow(
        title = title,
        valueLabel = label(value),
        value = displayed.toFloat(),
        valueRange = min.toFloat()..max.toFloat(),
        steps = if (snapped) stepCount else 0,
        showTickMarks = snapped && stepCount in 1..12,
        summary = note,
        enabled = enabled,
        onValueChange = { raw ->
            val position = (Math.round(raw / step) * step).coerceIn(min, max)
            value = if (inverted) min + max - position else position
            dirty = true
        },
        onValueChangeFinished = {
            dirty = false
            store.setInt(key, value)
        },
    )
}
