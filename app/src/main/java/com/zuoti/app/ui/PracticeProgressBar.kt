package com.zuoti.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.zuoti.app.data.PracticeScreen

@Composable
internal fun PracticeProgressBar(screen: PracticeScreen, completed: Int?, memorizing: Boolean, showResults: Boolean) {
    val total = screen.session.questionIds.size
    val colors = MaterialTheme.colorScheme
    val bar = Modifier.fillMaxWidth().height(4.dp)
    if (total == 0 || completed == null) {
        Spacer(bar.background(colors.surfaceContainerHighest))
        return
    }
    val done = completed.coerceIn(0, total)
    val correct = if (showResults) screen.correctCount else 0
    val wrong = if (showResults) done - correct - screen.pendingCount else 0
    val success = if (isSystemInDarkTheme()) Color(0xFF81DC75) else Color(0xFF1CB807)
    // Keep all four animation slots stable until a disappearing segment has shrunk to zero.
    val segments = listOf(
        correct to success,
        wrong to colors.error,
        (done - correct - wrong) to colors.primary,
        (total - done) to colors.surfaceContainerHighest
    ).map { (amount, color) ->
        val width = animateFloatAsState(amount.toFloat(), tween(320), label = "答题进度")
        width.value to color
    }.filter { it.first > 0f }
    val description = buildString {
        append(if (memorizing) "背题进度" else "已作答")
        append(" $done / $total 题")
        if (showResults) {
            append("，答对 $correct 题，答错 $wrong 题")
            if (screen.pendingCount > 0) append("，待自评 ${screen.pendingCount} 题")
        }
    }
    Row(
        bar.progressSemantics(done.toFloat() / total)
            .semantics { stateDescription = description },
    ) {
        segments.forEachIndexed { index, (amount, color) ->
            if (index > 0) {
                val gap = minOf(1f, amount, segments[index - 1].first)
                Spacer(Modifier.width(2.dp * gap))
            }
            val start = if (index == 0) 0.dp else 2.dp
            val end = if (index == segments.lastIndex) 0.dp else 2.dp
            Spacer(Modifier.weight(amount).fillMaxHeight()
                .background(color, RoundedCornerShape(start, end, end, start)))
        }
    }
}
