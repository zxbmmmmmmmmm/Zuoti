package com.zuoti.app.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val pageSpring = spring<Float>(dampingRatio = 1f, stiffness = 300f, visibilityThreshold = .0001f)

private data class PageEntry(val depth: Int, val route: String) {
    val stateKey get() = "$depth:$route"
}

private class PageSlide(val below: PageEntry, val above: PageEntry, initial: Float) {
    val position = Animatable(initial)
    var releaseVelocity = 0f
}

@Composable
internal fun PageTransitions(
    stack: List<String>,
    onBack: () -> Unit,
    active: Boolean = true,
    content: @Composable (route: String, active: Boolean) -> Unit
) {
    val top = PageEntry(stack.lastIndex, stack.last())
    val latestTop by rememberUpdatedState(top)
    val stateHolder = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    var previousStack by remember { mutableStateOf(stack) }
    var shown by remember { mutableStateOf(top) }
    var slide by remember { mutableStateOf<PageSlide?>(null) }
    var width by remember { mutableIntStateOf(1) }
    val scope = rememberCoroutineScope()

    fun slideBetween(below: PageEntry, above: PageEntry, initial: Float): PageSlide {
        return slide?.takeIf { it.below == below && it.above == above }
            ?: PageSlide(below, above, initial).also { slide = it }
    }

    LaunchedEffect(stack) {
        previousStack.forEachIndexed { index, route ->
            if (stack.getOrNull(index) != route) stateHolder.removeState(PageEntry(index, route).stateKey)
        }
        previousStack = stack
        if (shown == top) return@LaunchedEffect
        focus.clearFocus()
        val entering = top.depth >= shown.depth
        val motion = if (entering) slideBetween(shown, top, 0f) else slideBetween(top, shown, 1f)
        shown = top
        motion.position.animateTo(if (entering) 1f else 0f, pageSpring, motion.releaseVelocity)
        if (slide === motion) slide = null
    }

    PredictiveBackHandler(enabled = active && stack.size > 1) { events ->
        val parent = PageEntry(top.depth - 1, stack[stack.lastIndex - 1])
        var drag: PageSlide? = null
        var startX = 0f
        var startPosition = 1f
        var lastTime = 0L
        var lastPosition = 1f
        try {
            events.collect { event ->
                if (latestTop != top) return@collect
                val motion = drag ?: slideBetween(parent, top, 1f).also {
                    drag = it
                    startX = event.touchX
                    startPosition = it.position.value
                    lastPosition = startPosition
                }
                val distance = if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) startX - event.touchX
                    else event.touchX - startX
                val position = (startPosition - distance / width).coerceIn(0f, 1f)
                val now = System.nanoTime()
                if (lastTime != 0L && now > lastTime) {
                    motion.releaseVelocity = (position - lastPosition) * 1_000_000_000f / (now - lastTime)
                }
                lastTime = now
                lastPosition = position
                motion.position.snapTo(position)
            }
            if (latestTop == top) onBack()
        } catch (cancel: CancellationException) {
            drag?.let { motion ->
                scope.launch {
                    if (latestTop == top && slide === motion) {
                        motion.position.animateTo(1f, pageSpring)
                        if (slide === motion) slide = null
                    }
                }
            }
            throw cancel
        }
    }

    val motion = slide
    val layers = if (motion == null) listOf(shown) else listOf(motion.below, motion.above)
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { width = it.width.coerceAtLeast(1) }) {
        for (entry in layers) key(entry) {
            val behind = entry == motion?.below
            val current = active && entry == top
            Box(Modifier.fillMaxSize().graphicsLayer {
                val p = motion?.position?.value?.coerceIn(0f, 1f) ?: 1f
                translationX = if (behind) -size.width * p / 3f else size.width * (1f - p)
            }.background(MaterialTheme.colorScheme.surface).drawWithContent {
                drawContent()
                if (behind) drawRect(Color.Black, alpha = .6f * motion.position.value.coerceIn(0f, 1f))
            }.then(if (current) Modifier else Modifier.clearAndSetSemantics { })) {
                stateHolder.SaveableStateProvider(entry.stateKey) { content(entry.route, current) }
                // Keep the exposed strip and the outgoing page from handling a tap.
                if (behind || !current) Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                })
            }
        }
    }
}
