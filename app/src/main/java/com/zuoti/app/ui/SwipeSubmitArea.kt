package com.zuoti.app.ui

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class PracticeSwipe { SUBMIT, FINISH }

private class SwipeSubmitMotion(private val threshold: Float, downTime: Long) {
    private var lastTime = downTime
    private var lastDistance = 0f
    private var velocity = 0f
    private var hasVelocity = false
    private var armedDistance: Float? = null

    fun progressAt(distance: Float, time: Long): Float {
        // Measure speed in threshold lengths per second so the flick feels similar across densities.
        val travel = distance / threshold
        val seconds = ((time - lastTime).coerceAtLeast(1L) / 1000f)
        val sample = (travel - lastDistance) / seconds
        val previousVelocity = velocity
        velocity = if (hasVelocity) velocity + (sample - velocity) * seconds / (seconds + 0.016f) else sample
        val acceleration = if (hasVelocity) (velocity - previousVelocity) / seconds else 0f
        hasVelocity = true
        lastTime = time
        lastDistance = travel

        // Project a short flick 80 ms forward. Cap acceleration's contribution to reject noisy samples.
        val speedLead = (velocity - 2.5f).coerceAtLeast(0f) * 0.08f
        val accelerationLead = (0.5f * acceleration * 0.08f * 0.08f).coerceIn(0f, speedLead / 2f)
        val fastFlick = sample > 0f && travel >= 0.25f && travel + speedLead + accelerationLead >= 1f
        val armedAt = armedDistance
        if (armedAt != null && travel < armedAt) {
            armedDistance = null
        } else if (armedAt == null && (travel >= 1f || fastFlick)) {
            // Preserve readiness through finger-up, even when its velocity sample is zero.
            armedDistance = travel.coerceAtMost(1f)
        }
        return travel.coerceAtLeast(0f) / (armedDistance ?: 1f)
    }
}

@Composable
internal fun SwipeSubmitArea(
    pageForSwipe: () -> Pair<Int, PracticeSwipe>?,
    onCapture: (Int) -> Unit,
    onRelease: (Int, PracticeSwipe) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val targetPage by rememberUpdatedState(pageForSwipe)
    val capture by rememberUpdatedState(onCapture)
    val release by rememberUpdatedState(onRelease)
    val haptics = LocalHapticFeedback.current
    var progress by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf(PracticeSwipe.SUBMIT) }
    val bubbleWidthFraction by animateFloatAsState(
        targetValue = 2f * progress / (1f + progress),
        animationSpec = if (progress > 0f) snap() else tween(180),
        label = "提交气泡伸缩"
    )
    var travel by remember { mutableFloatStateOf(0f) }
    val questionShift by animateFloatAsState(
        targetValue = travel / (1f + travel),
        animationSpec = if (travel > 0f) snap() else tween(140),
        label = "题目跟手位移"
    )
    Box(modifier.clipToBounds().pointerInput(haptics) {
        val thresholdHaptic = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackType.GestureThresholdActivate
            else HapticFeedbackType.LongPress
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val (page, swipe) = targetPage() ?: return@awaitEachGesture
            val threshold = minOf(96.dp.toPx(), size.width * .32f)
            val motion = SwipeSubmitMotion(threshold, down.uptimeMillis)
            var captured = false
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || event.changes.size > 1) break
                    val delta = change.position - down.position
                    val distance = -delta.x
                    val nextProgress = motion.progressAt(distance, change.uptimeMillis)
                    if (!captured) {
                        if (maxOf(abs(delta.x), abs(delta.y)) < viewConfiguration.touchSlop) continue
                        if (distance <= abs(delta.y)) break
                        captured = true
                        action = swipe
                        capture(page)
                    }
                    travel = (distance / threshold).coerceAtLeast(0f)
                    if (progress < 1f && nextProgress >= 1f) {
                        haptics.performHapticFeedback(thresholdHaptic)
                    }
                    progress = nextProgress
                    armed = nextProgress >= 1f
                    val shouldActivate = change.changedToUp() && armed
                    change.consume()
                    if (shouldActivate) release(page, swipe)
                } while (change.pressed)
            } finally {
                progress = 0f
                travel = 0f
            }
        }
    }) {
        Box(Modifier.matchParentSize().graphicsLayer {
            translationX = -16.dp.toPx() * questionShift
        }) {
            content()
        }
        val colors = MaterialTheme.colorScheme
        val showArmedColor = armed && bubbleWidthFraction > 0f
        val bubbleColor by animateColorAsState(
            targetValue = if (showArmedColor) colors.primary else colors.primaryContainer,
            animationSpec = tween(160), label = "提交气泡背景色"
        )
        val contentColor by animateColorAsState(
            targetValue = if (showArmedColor) colors.onPrimary else colors.onPrimaryContainer,
            animationSpec = tween(160), label = "提交气泡内容色"
        )
        if (bubbleWidthFraction > 0f) {
            Surface(Modifier.align(AbsoluteAlignment.BottomRight).padding(bottom = 44.dp),
                shape = AbsoluteRoundedCornerShape(topLeft = 28.dp, bottomLeft = 28.dp),
                color = bubbleColor, contentColor = contentColor) {
                Row(Modifier.layout { measurable, constraints ->
                    val row = measurable.measure(constraints)
                    val visibleWidth = row.width * bubbleWidthFraction.coerceAtMost(1f)
                    val extraWidth = 16.dp.toPx() * (bubbleWidthFraction - 1f).coerceAtLeast(0f)
                    val width = (visibleWidth + extraWidth).roundToInt()
                        .coerceIn(constraints.minWidth, constraints.maxWidth)
                    layout(width, row.height) {
                        row.place(((width - row.width) / 2).coerceAtLeast(0), 0)
                    }
                }.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    AnimatedVisibility(visible = armed) {
                        Icon(Icons.Outlined.ArrowForward, contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp).size(20.dp))
                    }
                    val label = when (action) {
                        PracticeSwipe.SUBMIT -> if (armed) "松手提交" else "滑动提交"
                        PracticeSwipe.FINISH -> "结束练习"
                    }
                    Text(label, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}
