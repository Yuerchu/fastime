package cn.yuxiaoqiu.yuerchu.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.yuxiaoqiu.yuerchu.ui.theme.YuerchuSpace
import cn.yuxiaoqiu.yuerchu.ui.theme.YuerchuTheme

enum class YuerchuButtonVariant { Primary, Secondary, Ghost, Danger }
enum class YuerchuBadgeTone { Info, Accent, Success, Warning, Danger }

@Composable
fun YuerchuCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(YuerchuSpace.s4),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = YuerchuTheme.colors
    val shapes = YuerchuTheme.shapes
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shapes.panel,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border),
        shadowElevation = 0.dp,
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/** Recessed tray using `--surface-inset` so it stays darker than its parent in both light & dark modes. */
@Composable
fun YuerchuInsetTray(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(YuerchuSpace.s3),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = YuerchuTheme.colors
    val shapes = YuerchuTheme.shapes
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.concentric(shapes.panelRadius, YuerchuSpace.s2))
            .background(colors.surfaceInset)
            .padding(contentPadding),
        content = content,
    )
}

@Composable
fun YuerchuSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = YuerchuTheme.typography.label,
        color = YuerchuTheme.colors.textSecondary,
        modifier = modifier.padding(horizontal = YuerchuSpace.s1, vertical = YuerchuSpace.s2),
    )
}

@Composable
fun YuerchuDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(YuerchuTheme.colors.border),
    )
}

@Composable
fun YuerchuBadge(
    text: String,
    modifier: Modifier = Modifier,
    tone: YuerchuBadgeTone = YuerchuBadgeTone.Info,
) {
    val c = YuerchuTheme.colors
    val (bg, fg) = when (tone) {
        YuerchuBadgeTone.Info -> c.infoBg to c.infoFg
        YuerchuBadgeTone.Accent -> c.accentSubtle to c.accentStrong
        YuerchuBadgeTone.Success -> c.successBg to c.successFg
        YuerchuBadgeTone.Warning -> c.warningBg to c.warningFg
        YuerchuBadgeTone.Danger -> c.dangerBg to c.dangerFg
    }
    Box(
        modifier = modifier
            .clip(YuerchuTheme.shapes.pill)
            .background(bg)
            .padding(horizontal = YuerchuSpace.s2, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = YuerchuTheme.typography.caption,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun YuerchuButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: YuerchuButtonVariant = YuerchuButtonVariant.Primary,
    enabled: Boolean = true,
) {
    val c = YuerchuTheme.colors
    val motion = YuerchuTheme.motion
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) motion.pressScale else 1f,
        animationSpec = tween(motion.durInstantMs),
        label = "btnScale",
    )
    val (bg, fg, borderColor) = when (variant) {
        YuerchuButtonVariant.Primary -> Triple(
            if (pressed) c.inkHover else c.ink,
            c.inkFg,
            Color.Transparent,
        )
        YuerchuButtonVariant.Secondary -> Triple(
            if (pressed) c.surfaceMuted else c.surface,
            c.text,
            c.borderStrong,
        )
        YuerchuButtonVariant.Ghost -> Triple(
            if (pressed) c.surfaceMuted else Color.Transparent,
            c.text,
            Color.Transparent,
        )
        YuerchuButtonVariant.Danger -> Triple(
            if (pressed) c.danger else c.dangerBg,
            if (pressed) c.inkFg else c.dangerFg,
            Color.Transparent,
        )
    }
    val alpha = if (enabled) 1f else 0.45f
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
            }
            .defaultMinSize(minHeight = 40.dp)
            .clip(YuerchuTheme.shapes.control)
            .background(bg)
            .then(
                if (borderColor != Color.Transparent) {
                    Modifier.border(1.dp, borderColor, YuerchuTheme.shapes.control)
                } else {
                    Modifier
                },
            )
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = YuerchuSpace.s4, vertical = YuerchuSpace.s2),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = YuerchuTheme.typography.bodyMedium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun YuerchuSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Boolean = false,
) {
    val c = YuerchuTheme.colors
    val motion = YuerchuTheme.motion
    val trackColor by animateColorAsState(
        targetValue = when {
            checked && accent -> c.accentSolid
            checked -> c.controlOn
            else -> c.controlTrack
        },
        animationSpec = tween(motion.durFastMs),
        label = "swTrack",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) (if (accent) c.accentFg else c.controlOnFg) else c.controlOff,
        animationSpec = tween(motion.durFastMs),
        label = "swThumb",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 3.dp,
        animationSpec = tween(motion.durFastMs),
        label = "swOffset",
    )
    Box(
        modifier = modifier
            .size(width = 44.dp, height = 26.dp)
            .clip(YuerchuTheme.shapes.pill)
            .background(trackColor.copy(alpha = if (enabled) 1f else 0.45f))
            .clickable(
                enabled = enabled,
                role = Role.Switch,
                onClick = { onCheckedChange(!checked) },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(20.dp)
                .clip(CircleShape)
                .background(thumbColor),
        )
    }
}

/**
 * Segmented control following DESIGN.md §4.3 #1: active segment is a raised
 * `--surface` pill sitting in a `--surface-muted` trough (never heavy solid Ink).
 */
@Composable
fun <T> YuerchuSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = YuerchuTheme.colors
    val shapes = YuerchuTheme.shapes
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.control)
            .background(c.surfaceMuted)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for ((value, label) in options) {
            val active = value == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 36.dp)
                    .then(
                        if (active) {
                            Modifier
                                .shadow(1.dp, shapes.item, clip = false)
                                .clip(shapes.item)
                                .background(c.surface)
                        } else {
                            Modifier.clip(shapes.item)
                        },
                    )
                    .clickable(role = Role.Tab, onClick = { onSelect(value) })
                    .padding(horizontal = YuerchuSpace.s2, vertical = YuerchuSpace.s2),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = if (active) YuerchuTheme.typography.smallMedium else YuerchuTheme.typography.small,
                    color = if (active) c.text else c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun YuerchuListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = YuerchuTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(YuerchuTheme.shapes.item)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = YuerchuSpace.s1, vertical = YuerchuSpace.s3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = YuerchuTheme.typography.bodyMedium, color = c.text)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(text = subtitle, style = YuerchuTheme.typography.small, color = c.textSecondary)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(YuerchuSpace.s3))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YuerchuSpace.s2),
                content = trailing,
            )
        }
    }
}
