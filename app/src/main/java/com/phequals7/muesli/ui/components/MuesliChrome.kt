package com.phequals7.muesli.ui.components

import android.provider.Settings
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phequals7.muesli.theme.MuesliCorners
import com.phequals7.muesli.theme.MuesliTheme
import com.phequals7.muesli.theme.MuesliTypography

/**
 * Shared opaque neutral card surface ported from muesli-ios `MuesliSurface`.
 * Content cards stay opaque (`backgroundRaised` + `0.5.dp` `surfaceBorder`) so text
 * contrast never depends on content scrolling behind them.
 *
 * Note: This lives in `ui.components` and supersedes the legacy
 * `ui.dashboard.voicenotes.MuesliSurfaceCard` (to be migrated in Wave 1B).
 */
@Composable
fun MuesliSurfaceCard(
  modifier: Modifier = Modifier,
  cornerRadius: Dp = MuesliCorners.large,
  borderColor: Color = MuesliTheme.colors.surfaceBorder,
  containerColor: Color = MuesliTheme.colors.backgroundRaised,
  borderWidth: Dp = 0.5.dp,
  content: @Composable ColumnScope.() -> Unit,
) {
  val shape = RoundedCornerShape(cornerRadius)
  Column(
    modifier =
      modifier
        .clip(shape)
        .background(containerColor, shape)
        .border(borderWidth, borderColor, shape),
    content = content,
  )
}

/**
 * Soft spring press feedback matching iOS `MuesliPressFeedbackModifier`.
 * Respects reduced motion: when `Settings.Global.ANIMATOR_DURATION_SCALE == 0f`,
 * it dims opacity to 0.7 instead of scaling.
 *
 * If [interactionSource] is supplied, press state is driven by it (recommended when
 * paired with `clickable(interactionSource = ...)`). When null, pointer events are
 * observed directly without consuming them so chaining `.muesliPressable().clickable {}`
 * works out of the box.
 */
fun Modifier.muesliPressable(
  scale: Float = 0.97f,
  interactionSource: MutableInteractionSource? = null,
): Modifier = composed {
  val context = LocalContext.current
  val reduceMotion =
    remember(context) {
      runCatching {
          Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
          ) == 0f
        }
        .getOrDefault(false)
    }

  val isPressed: Boolean
  val pointerModifier: Modifier
  if (interactionSource != null) {
    val pressedState by interactionSource.collectIsPressedAsState()
    isPressed = pressedState
    pointerModifier = Modifier
  } else {
    var pressedByPointer by remember { mutableStateOf(false) }
    isPressed = pressedByPointer
    pointerModifier =
      Modifier.pointerInput(Unit) {
        awaitEachGesture {
          awaitFirstDown(requireUnconsumed = false)
          pressedByPointer = true
          waitForUpOrCancellation()
          pressedByPointer = false
        }
      }
  }

  val animatedScale by
    animateFloatAsState(
      targetValue = if (reduceMotion || !isPressed) 1f else scale,
      animationSpec =
        spring(
          dampingRatio = 0.62f,
          stiffness = Spring.StiffnessMedium,
        ),
      label = "muesli-press-scale",
    )

  val animatedAlpha by
    animateFloatAsState(
      targetValue = if (reduceMotion && isPressed) 0.7f else 1f,
      animationSpec = tween(durationMillis = 120),
      label = "muesli-press-alpha",
    )

  this.then(pointerModifier).graphicsLayer {
    scaleX = animatedScale
    scaleY = animatedScale
    alpha = animatedAlpha
  }
}

/**
 * Primary action button mirroring iOS `MuesliPrimaryButtonStyle`:
 * 48dp minimum height, 12dp corner radius, `onAccent` foreground, spring press feedback,
 * and quiet neutral disabled styling.
 */
@Composable
fun MuesliPrimaryButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  containerColor: Color = MuesliTheme.colors.accent,
  contentColor: Color = MuesliTheme.colors.onAccent,
  contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
  content: @Composable RowScope.() -> Unit,
) {
  val colors = MuesliTheme.colors
  val shape = RoundedCornerShape(MuesliCorners.medium)
  val interactionSource = remember { MutableInteractionSource() }
  val resolvedContainer = if (enabled) containerColor else colors.surfacePrimary
  val resolvedContent = if (enabled) contentColor else colors.textSecondary

  Row(
    modifier =
      modifier
        .defaultMinSize(minHeight = 48.dp)
        .muesliPressable(scale = 0.97f, interactionSource = if (enabled) interactionSource else null)
        .clip(shape)
        .background(resolvedContainer, shape)
        .clickable(
          interactionSource = interactionSource,
          indication = null,
          enabled = enabled,
          role = Role.Button,
          onClick = onClick,
        )
        .padding(contentPadding),
    horizontalArrangement = Arrangement.Center,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    CompositionLocalProvider(LocalContentColor provides resolvedContent) {
      ProvideTextStyle(MuesliTypography.headline) {
        content()
      }
    }
  }
}

/**
 * Circular floating glass-style icon button mirroring iOS `muesliGlassButton`:
 * 44dp default touch target, translucent raised surface with optional accent tint,
 * `0.5.dp` border, and spring press feedback.
 */
@Composable
fun MuesliGlassIconButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  size: Dp = 44.dp,
  tint: Color? = null,
  enabled: Boolean = true,
  contentDescription: String? = null,
  content: @Composable BoxScope.() -> Unit,
) {
  val colors = MuesliTheme.colors
  val interactionSource = remember { MutableInteractionSource() }
  val baseBackground = colors.backgroundRaised.copy(alpha = 0.84f)
  val tintOverlay = tint?.copy(alpha = 0.10f)

  Box(
    modifier =
      modifier
        .size(size)
        .muesliPressable(scale = 0.95f, interactionSource = if (enabled) interactionSource else null)
        .clip(CircleShape)
        .background(baseBackground, CircleShape)
        .then(
          if (tintOverlay != null) {
            Modifier.background(tintOverlay, CircleShape)
          } else {
            Modifier
          }
        )
        .border(0.5.dp, colors.surfaceBorder, CircleShape)
        .then(
          if (contentDescription != null) {
            Modifier.semantics { this.contentDescription = contentDescription }
          } else {
            Modifier
          }
        )
        .clickable(
          interactionSource = interactionSource,
          indication = null,
          enabled = enabled,
          role = Role.Button,
          onClick = onClick,
        ),
    contentAlignment = Alignment.Center,
  ) {
    CompositionLocalProvider(
      LocalContentColor provides if (enabled) colors.textPrimary else colors.textTertiary,
    ) {
      content()
    }
  }
}
