package app.strata3d.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** Narrower sides than a lone button's, so that three buttons fit next to each other on a phone. */
val ButtonRowPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

/**
 * Buttons side by side, equally wide and together as wide as the screen's other content, so both edges line up.
 * When a label would not fit on one line (small screen, large text, long translation), they go below each other,
 * each at full width.
 */
@Composable
fun ButtonRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier.fillMaxWidth()) { buttons, constraints ->
        val gap = 8.dp.roundToPx()
        val width = constraints.maxWidth
        val count = buttons.size.coerceAtLeast(1)
        val share = (width - gap * (count - 1)) / count
        val sideBySide = buttons.all { it.maxIntrinsicWidth(Constraints.Infinity) <= share }
        val each = if (sideBySide) share else width
        val placed = buttons.map { it.measure(Constraints.fixedWidth(each.coerceAtLeast(0))) }
        val height = if (sideBySide) placed.maxOfOrNull { it.height } ?: 0 else placed.sumOf { it.height } + gap * (count - 1)
        layout(width, height) {
            var next = 0
            placed.forEach {
                if (sideBySide) it.placeRelative(next, (height - it.height) / 2) else it.placeRelative(0, next)
                next += gap + if (sideBySide) it.width else it.height
            }
        }
    }
}
