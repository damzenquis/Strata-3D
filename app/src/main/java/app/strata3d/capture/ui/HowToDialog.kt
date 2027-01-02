package app.strata3d.capture.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.strata3d.R
import app.strata3d.capture.CameraXCapture

/** How to take the photos, and what the two rings on the camera screen mean. Shown before every new scan. */
@Composable
internal fun HowToDialog(onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.padding(16.dp).widthIn(max = 420.dp)) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.howto_title), style = MaterialTheme.typography.titleLarge)
                // Scrolls on small screens and with large text; the button stays in reach.
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Way(above = false, stringResource(R.string.howto_side), stringResource(R.string.howto_side_body), stringResource(R.string.howto_side_desc))
                    Way(above = true, stringResource(R.string.howto_above), stringResource(R.string.howto_above_body), stringResource(R.string.howto_above_desc))
                    Text(stringResource(R.string.howto_rings), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.howto_ok)) }
            }
        }
    }
}

@Composable
private fun Way(above: Boolean, title: String, body: String, description: String) {
    val full = List(CameraXCapture.CELLS) { true }; val empty = List(CameraXCapture.CELLS) { false }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp)).padding(12.dp)) {
        Row(
            Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Photographer(above, Modifier.weight(1f))
            CoverageDome(if (above) listOf(empty, full) else listOf(full, empty), null, Modifier.size(72.dp))
        }
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A person photographing an object on a table, from the side or from [above]. Drawn on a grid of 200 × 111. */
@Composable
private fun Photographer(above: Boolean, modifier: Modifier) {
    val line = MaterialTheme.colorScheme.onSurfaceVariant; val phone = MaterialTheme.colorScheme.primary; val part = MaterialTheme.colorScheme.surfaceVariant
    Canvas(modifier.aspectRatio(200f / 111f)) {
        scale(size.width / 200f, pivot = Offset.Zero) {
            val pen = Stroke(2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun trace(vararg p: Float) = drawPath(Path().apply { moveTo(p[0], p[1]); for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1]) }, line, style = pen)
            trace(10f, 106f, 192f, 106f)
            trace(124f, 75f, 190f, 75f); trace(132f, 75f, 132f, 106f); trace(182f, 75f, 182f, 106f)
            drawRect(part, Offset(148f, 57f), Size(18f, 18f)); drawRect(line, Offset(148f, 57f), Size(18f, 18f), style = pen)
            val x = if (above) 76f else 40f
            drawCircle(line, 9f, Offset(x, 21f), style = pen)
            trace(x, 30f, x, 70f); trace(x - 8, 106f, x, 70f, x + 9, 106f)
            if (above) trace(x, 40f, 94f, 36f, 108f, 20f) else trace(x, 40f, 52f, 53f, 63f, 54f)
            // The phone, and where it looks: 8° and 45° down.
            val at = if (above) Offset(112f, 19f) else Offset(65.5f, 54f)
            rotate(if (above) 45f else 8f, at) { drawRoundRect(phone, Offset(at.x - 3f, at.y - 11f), Size(6f, 22f), CornerRadius(1.5f)) }
            val dashes = PathEffect.dashPathEffect(floatArrayOf(4f, 5f))
            if (above) drawLine(phone, Offset(118f, 25f), Offset(146f, 54f), 2.5f, StrokeCap.Round, dashes)
            else drawLine(phone, Offset(72f, 55f), Offset(143f, 65f), 2.5f, StrokeCap.Round, dashes)
        }
    }
}
