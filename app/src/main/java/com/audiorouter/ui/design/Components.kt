package com.audiorouter.ui.design

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.audiorouter.R
import com.audiorouter.ui.theme.CallGreen
import com.audiorouter.ui.theme.CallGreenBrush
import com.audiorouter.ui.theme.LocalDarkTheme
import com.audiorouter.ui.theme.LocalEffects
import com.audiorouter.ui.theme.heroColors
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Room the floating tab bar takes at the bottom: lists add it to their bottom padding. */
val LocalBottomBarSpace = staticCompositionLocalOf { 0.dp }

/**
 * One screen of the app on its living background. [frosted] glass in [content] blurs the
 * background, and the scrolling content of a [ScreenScaffold].
 */
@Composable
fun Page(mood: AuroraMood, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val haze = rememberHazeState()
    CompositionLocalProvider(LocalHazeState provides haze) {
        Box(modifier.fillMaxSize()) {
            AuroraBackground(mood, Modifier.blurSource(zIndex = 0f))
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                content()
            }
        }
    }
}

/**
 * Bars floating over the content of a [Page]: the content scrolls under them, seen through
 * their frosted glass. [content] gets the space the bars take, to pad its lists with.
 */
@Composable
fun ScreenScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = topBar,
        bottomBar = bottomBar,
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .blurSource(zIndex = 1f),
        ) { content(padding) }
    }
}

/**
 * The bar at the top of a screen: back arrow, title and actions on clear glass. With [solid]
 * (content scrolled under it) it frosts over.
 */
@Composable
fun GlassTopBar(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    solid: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    /** Off: the title is hidden (the page shows it big), fading in when this turns on. */
    titleVisible: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val frost by animateFloatAsState(if (solid) 1f else 0f, Springs.effect(), label = "frost")
    val titleAlpha by animateFloatAsState(if (titleVisible) 1f else 0f, Springs.effect(), label = "title")
    Box(modifier.fillMaxWidth()) {
        if (frost > 0.01f) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = frost }
                    .frosted(androidx.compose.ui.graphics.RectangleShape, edge = false),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .heightIn(min = 64.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                GlassIconButton(R.drawable.ic_arrow_back, "Back", onClick = onBack)
            } else {
                Spacer(Modifier.width(8.dp))
            }
            if (leading != null) {
                Spacer(Modifier.width(8.dp))
                leading()
            }
            androidx.compose.foundation.layout.Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
                    .graphicsLayer {
                        alpha = titleAlpha
                        translationY = (1f - titleAlpha) * 8.dp.toPx()
                    },
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            actions()
        }
    }
}

/** A round glass button with an icon. */
@Composable
fun GlassIconButton(
    @DrawableRes icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    level: GlassLevel = GlassLevel.Clear,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(size)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .springClick(
                enabled = enabled,
                pressed = 0.9f,
                onClickLabel = contentDescription,
                surface = Modifier.glass(CircleShape, level, shadow = false),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = contentDescription, tint = tint, modifier = Modifier.size(size * 0.48f))
    }
}

/**
 * The main action of a screen: a pill in the palette's gradient, with a soft coloured glow.
 * [brush] overrides the gradient (green for calling, red for ending). Not [enabled] it rests as
 * a quiet grey pill, and lights up when it can be used.
 */
@Composable
fun HeroButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    brush: Brush? = null,
    glow: Color? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
    /** Working on it: a small spinner in place of the icon. */
    loading: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val hero = remember(colors.primary, colors.tertiary, colors.primaryContainer) { colors.heroColors() }
    val fill = brush ?: Brush.linearGradient(hero)
    val glowColor = glow ?: hero.first()
    val dark = LocalDarkTheme.current
    // Working on it still looks like the action it is: only "can't yet" goes grey.
    val lit by animateFloatAsState(if (enabled || loading) 1f else 0f, Springs.gentle(), label = "lit")
    val ink = lerp(colors.onSurface.copy(alpha = 0.42f), Color.White, lit)
    Row(
        modifier
            .defaultMinSize(minHeight = 52.dp)
            .springClick(
                enabled = enabled,
                pressed = 0.95f,
                haptic = true,
                surface = Modifier
                    .dropShadow(CircleShape, Shadow(radius = 18.dp, color = glowColor, offset = DpOffset(0.dp, 6.dp), alpha = (if (dark) 0.35f else 0.32f) * lit))
                    .clip(CircleShape)
                    .background(colors.onSurface.copy(alpha = 0.09f * (1f - lit)))
                    .background(fill, alpha = lit)
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f * lit), Color.White.copy(alpha = 0.05f * lit))), CircleShape),
                onClick = onClick,
            )
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides ink) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(18.dp), color = ink, strokeWidth = 2.dp)
            } else if (icon != null) {
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** A quieter action: a glass pill with the label in the palette's colour. */
@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
) {
    Row(
        modifier
            .defaultMinSize(minHeight = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .springClick(
                enabled = enabled,
                pressed = 0.95f,
                surface = Modifier.glass(CircleShape, GlassLevel.Card, shadow = false),
                onClick = onClick,
            )
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1)
    }
}

/** The round green call button, glowing softly. */
@Composable
fun CallButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 46.dp,
    contentDescription: String? = "Call",
) {
    Box(
        modifier
            .size(size)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .springClick(
                enabled = enabled,
                pressed = 0.88f,
                haptic = true,
                onClickLabel = contentDescription,
                surface = Modifier
                    .dropShadow(CircleShape, Shadow(radius = 14.dp, color = CallGreen, offset = DpOffset(0.dp, 5.dp), alpha = if (enabled) 0.4f else 0f))
                    .clip(CircleShape)
                    .background(CallGreenBrush)
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.Transparent)), CircleShape),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_call), contentDescription = contentDescription, tint = Color.White, modifier = Modifier.size(size * 0.44f))
    }
}

/** A tab of [FloatingTabBar]. */
data class TabItem(val label: String, @DrawableRes val icon: Int, val badge: Int = 0)

/**
 * The tabs, floating on frosted glass above the bottom edge. The chosen tab grows into a
 * coloured pill with its name; the others are icons.
 */
@Composable
fun FloatingTabBar(items: List<TabItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val dark = LocalDarkTheme.current
    Box(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .dropShadow(CircleShape, Shadow(radius = 24.dp, color = Color(0xFF0B1030), offset = DpOffset(0.dp, 10.dp), alpha = if (dark) 0.5f else 0.16f))
                .frosted(CircleShape, GlassLevel.Bar)
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, item ->
                TabPill(item, index == selected) { onSelect(index) }
            }
        }
    }
}

@Composable
private fun TabPill(item: TabItem, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val pill by animateColorAsState(
        if (selected) (if (dark) colors.primaryContainer else colors.primary) else Color.Transparent,
        Springs.effect(),
        label = "pill",
    )
    val content by animateColorAsState(
        if (selected) (if (dark) colors.onPrimaryContainer else colors.onPrimary) else colors.onSurfaceVariant,
        Springs.effect(),
        label = "tabContent",
    )
    Row(
        Modifier
            .height(48.dp)
            .springClick(pressed = 0.92f, role = Role.Tab, surface = Modifier.clip(CircleShape).background(pill), onClick = onClick)
            .semantics {
                this.selected = selected
                contentDescription = item.label
            }
            .padding(start = 14.dp, end = if (selected) 18.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Icon(painterResource(item.icon), contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
            if (item.badge > 0) {
                CountBadge(
                    item.badge,
                    Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer {
                            translationX = 10.dp.toPx()
                            translationY = -9.dp.toPx()
                        },
                    ring = if (selected) pill else glassFill(GlassLevel.Solid),
                )
            }
        }
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn(Springs.effect()) + expandHorizontally(Springs.spatial()),
            exit = fadeOut(Springs.effect()) + shrinkHorizontally(Springs.spatial()),
        ) {
            Text(
                item.label,
                style = MaterialTheme.typography.labelLarge,
                color = content,
                maxLines = 1,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/**
 * A pop-up menu on nearly solid glass with a lit edge. (Pop-ups are windows of their own, so
 * nothing behind them can be blurred: the glass is the frosted look without the blur.)
 */
@Composable
fun GlassMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        shape = RoundedCornerShape(22.dp),
        containerColor = glassFill(GlassLevel.Solid),
        tonalElevation = 0.dp,
        shadowElevation = 8.dp, // (A pop-up has room for no more: a bigger shadow ends in a hard edge.)
        border = BorderStroke(1.dp, glassEdge()),
        content = content,
    )
}

/** A row of a [GlassMenu]: an icon on a soft tile and a label. */
@Composable
fun GlassMenuItem(text: String, onClick: () -> Unit, @DrawableRes icon: Int? = null, color: Color = Color.Unspecified) {
    DropdownMenuItem(
        text = {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (color.isSpecified) color else MaterialTheme.colorScheme.onSurface,
            )
        },
        onClick = onClick,
        leadingIcon = icon?.let {
            {
                Icon(
                    painterResource(it),
                    contentDescription = null,
                    tint = if (color.isSpecified) color else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
    )
}

/**
 * A round switch (mute, share location): glass when off; filled when on, by default with the
 * inverse surface (dark on light glass, light on dark), the icon popping as it changes.
 */
@Composable
fun GlassToggle(
    @DrawableRes icon: Int,
    description: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    enabled: Boolean = true,
    @DrawableRes checkedIcon: Int = icon,
    checkedFill: Color = MaterialTheme.colorScheme.inverseSurface,
    checkedTint: Color = MaterialTheme.colorScheme.inverseOnSurface,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val fill by animateColorAsState(if (checked) checkedFill else glassFill(GlassLevel.Card), Springs.effect(), label = "toggle")
    val tint by animateColorAsState(if (checked) checkedTint else colors.onSurface, Springs.effect(), label = "toggleIcon")
    Box(
        modifier
            .size(size)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .pressScale(interaction, 0.9f)
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, glassEdge(), CircleShape)
            .toggleable(
                value = checked,
                interactionSource = interaction,
                indication = ripple(),
                enabled = enabled,
                role = Role.Switch,
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                onChange(it)
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = if (checked) checkedIcon else icon,
            transitionSpec = {
                (scaleIn(Springs.bouncy(), initialScale = 0.6f) + fadeIn(Springs.effect()))
                    .togetherWith(scaleOut(Springs.effect(), targetScale = 0.6f) + fadeOut(Springs.effect()))
            },
            label = "toggleGlyph",
        ) { glyph ->
            Icon(painterResource(glyph), contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.44f))
        }
    }
}

/**
 * A few choices side by side in a glass track; the chosen one sits on a gradient pill that
 * slides over when you pick another.
 */
@Composable
fun GlassSegmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val pill = remember(colors.primary, colors.tertiary, colors.primaryContainer) { Brush.linearGradient(colors.heroColors()) }
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clip(CircleShape)
            .background(glassFill(GlassLevel.Clear))
            .border(1.dp, glassEdge(), CircleShape)
            .padding(4.dp),
    ) {
        val segment = maxWidth / options.size.coerceAtLeast(1)
        val offset by animateDpAsState(segment * selected.coerceAtLeast(0), Springs.spatial(), label = "segment")
        if (selected in options.indices) {
            Box(
                Modifier
                    .offset { IntOffset(offset.roundToPx(), 0) }
                    .width(segment)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(pill)
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent)), CircleShape),
            )
        }
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                val chosen = i == selected
                val text by animateColorAsState(if (chosen) Color.White else colors.onSurfaceVariant, Springs.effect(), label = "segmentText")
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .selectable(selected = chosen, enabled = enabled, role = Role.RadioButton) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge, color = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * A slider on a soft glass track, filled in the palette's gradient from [origin] (the middle
 * for a −/+ setting) to the value, with a white thumb that swells while you drag. Only a
 * sideways drag moves it, so a list still scrolls over it; a tap jumps to that spot.
 */
@Composable
fun GlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    description: String,
    modifier: Modifier = Modifier,
    origin: Float = range.start,
    step: Float = 0f,
    valueText: String? = null,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDarkTheme.current
    val hero = remember(colors.primary, colors.tertiary, colors.primaryContainer) { colors.heroColors() }
    val latest by rememberUpdatedState(onValueChange)
    val span = (range.endInclusive - range.start).takeIf { it > 0f } ?: 1f
    val pad = with(LocalDensity.current) { 14.dp.toPx() }
    var width by remember { mutableIntStateOf(0) }
    var rawX by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    fun quantize(v: Float): Float {
        val stepped = if (step > 0f) range.start + ((v - range.start) / step).roundToInt() * step else v
        return stepped.coerceIn(range.start, range.endInclusive)
    }
    fun valueAt(x: Float): Float = quantize(range.start + ((x - pad) / (width - 2 * pad).coerceAtLeast(1f)).coerceIn(0f, 1f) * span)
    val drag = rememberDraggableState { delta ->
        rawX += delta
        latest(valueAt(rawX))
    }
    // Follows a drag at once; glides when the value changes from elsewhere (reset, a profile).
    val shown by animateFloatAsState(value, if (dragging) snap() else Springs.spatial(), label = "slider")
    val grow by animateFloatAsState(if (dragging) 1.28f else 1f, Springs.bouncy(), label = "thumb")
    Box(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .onSizeChanged { width = it.width }
            .pointerInput(enabled, range, step) {
                if (enabled) detectTapGestures { latest(valueAt(it.x)) }
            }
            .draggable(
                state = drag,
                orientation = Orientation.Horizontal,
                enabled = enabled,
                onDragStarted = { at ->
                    rawX = at.x
                    dragging = true
                    latest(valueAt(at.x))
                },
                onDragStopped = { dragging = false },
            )
            .semantics(mergeDescendants = true) {
                contentDescription = description
                if (valueText != null) stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(value, range, if (step > 0f) ((span / step).roundToInt() - 1).coerceAtLeast(0) else 0)
                if (enabled) {
                    setProgress { target ->
                        latest(quantize(target))
                        true
                    }
                } else {
                    disabled()
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val y = size.height / 2f
            val trackH = 6.dp.toPx()
            val left = pad
            val right = size.width - pad
            fun xOf(v: Float) = left + ((v - range.start) / span).coerceIn(0f, 1f) * (right - left)
            val corner = CornerRadius(trackH / 2f)
            drawRoundRect(
                colors.onSurface.copy(alpha = if (dark) 0.16f else 0.09f),
                topLeft = Offset(left, y - trackH / 2f),
                size = Size(right - left, trackH),
                cornerRadius = corner,
            )
            val a = xOf(origin)
            val b = xOf(shown)
            if (abs(b - a) > 0.5f) {
                drawRoundRect(
                    Brush.horizontalGradient(hero, startX = left, endX = right),
                    topLeft = Offset(min(a, b), y - trackH / 2f),
                    size = Size(abs(b - a), trackH),
                    cornerRadius = corner,
                )
            }
            if (origin > range.start) drawCircle(colors.onSurfaceVariant.copy(alpha = 0.55f), radius = 2.5.dp.toPx(), center = Offset(a, y))
            val r = 11.dp.toPx() * grow
            val c = Offset(b, y)
            drawCircle(hero.first().copy(alpha = 0.22f * ((grow - 1f) / 0.28f).coerceIn(0f, 1f)), radius = r + 8.dp.toPx(), center = c)
            drawCircle(Color.Black.copy(alpha = 0.16f), radius = r + 0.5.dp.toPx(), center = c + Offset(0f, 1.5.dp.toPx()))
            drawCircle(Color.White, radius = r, center = c)
            drawCircle(hero.first(), radius = r - 1.25.dp.toPx(), center = c, style = Stroke(2.5.dp.toPx()))
        }
    }
}

/** The mark of a one-of-several choice: an empty ring, or a gradient disc whose tick pops in. */
@Composable
fun ChoiceMark(selected: Boolean, modifier: Modifier = Modifier, size: Dp = 26.dp) {
    val colors = MaterialTheme.colorScheme
    val hero = remember(colors.primary, colors.tertiary, colors.primaryContainer) { colors.heroColors() }
    val fill by animateFloatAsState(if (selected) 1f else 0f, Springs.bouncy(), label = "choice")
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .matchParentSize()
                .border(2.dp, colors.outline.copy(alpha = 0.7f * (1f - fill.coerceIn(0f, 1f))), CircleShape),
        )
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer {
                    scaleX = fill
                    scaleY = fill
                    alpha = fill.coerceIn(0f, 1f)
                }
                .clip(CircleShape)
                .background(Brush.linearGradient(hero)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.62f))
        }
    }
}

/** A small red count ("3", "99+"), with a [ring] to lift it off whatever it sits on. */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier, ring: Color = Color.Unspecified) {
    val scale by animateFloatAsState(if (count > 0) 1f else 0f, Springs.bouncy(), label = "badge")
    Box(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .then(if (ring.isSpecified) Modifier.border(2.dp, ring, CircleShape) else Modifier)
            .padding(if (ring.isSpecified) 2.dp else 0.dp)
            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.error)
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onError,
        )
    }
}

/**
 * Rings spreading out from behind [content], like sound: an incoming or outgoing call, someone
 * talking. Still (one soft ring) when ambient motion is off.
 */
@Composable
fun PulseRings(
    color: Color,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    rings: Int = 3,
    periodMs: Int = 2400,
    reach: Float = 0.55f,
    content: @Composable BoxScope.() -> Unit,
) {
    val ambient = LocalEffects.current.ambient && active
    Box(modifier, contentAlignment = Alignment.Center) {
        if (ambient) {
            val transition = rememberInfiniteTransition(label = "pulse")
            val t by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(periodMs, easing = LinearEasing), RepeatMode.Restart), label = "t")
            Canvas(Modifier.matchParentSize()) {
                val base = size.minDimension / 2f
                repeat(rings) { i ->
                    val p = (t + i / rings.toFloat()) % 1f
                    val radius = base * (1f + p * reach * 2f) / (1f + reach * 2f) * (1f + reach)
                    drawCircle(color.copy(alpha = (1f - p) * 0.35f), radius = radius, style = Stroke(width = (2.5f - p * 1.5f).dp.toPx()))
                }
            }
        }
        content()
    }
}

/** A coloured dot with a soft halo: online, riding, live. */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 10.dp, pulse: Boolean = false) {
    val ambient = LocalEffects.current.ambient && pulse
    val halo = if (ambient) {
        val transition = rememberInfiniteTransition(label = "dot")
        transition.animateFloat(0.35f, 0f, infiniteRepeatable(tween(1600), RepeatMode.Restart), label = "halo").value
    } else {
        0f
    }
    Canvas(modifier.size(size * 2.2f)) {
        val r = size.toPx() / 2f
        if (halo > 0f) drawCircle(color.copy(alpha = halo), radius = r * (1f + (0.35f - halo) / 0.35f * 1.2f))
        drawCircle(color, radius = r, center = Offset(this.size.width / 2f, this.size.height / 2f))
    }
}

/** A soft pill with a dot and a word: "Riding", "Online", "Live". */
@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier, pulse: Boolean = false) {
    Row(
        modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            .padding(start = 4.dp, end = 10.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(color, size = 7.dp, pulse = pulse)
        Text(text, style = MaterialTheme.typography.labelMedium, color = lerp(color, MaterialTheme.colorScheme.onSurface, 0.25f))
    }
}

/** Fills the space under a list so the floating tab bar never covers its last row. */
@Composable
fun BottomBarSpacer() {
    Spacer(Modifier.height(LocalBottomBarSpace.current))
}

/** Lays [content] on [glass] with the usual inner padding: a quick card. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(16.dp),
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.pressScale(interaction, 0.98f) else Modifier)
            .glass(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = ripple(), onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(padding),
        content = content,
    )
}
