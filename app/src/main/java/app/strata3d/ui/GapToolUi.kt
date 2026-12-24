package app.strata3d.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.strata3d.R
import app.strata3d.capture.PhotoImports
import app.strata3d.model.LengthFormat
import app.strata3d.model.ModelScale
import app.strata3d.render.ModelSurfaceView
import app.strata3d.render.SnapshotException
import app.strata3d.render.SnapshotRequest
import app.strata3d.snapshot.SnapshotExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/**
 * The panel that goes with the gap on show.
 *
 * @param canAddPhotos the model was built from a scan in this app; otherwise there are no photos to add to.
 * @param blocked why no photos can be added at the moment, or null.
 */
@Composable
internal fun GapPanel(
    tool: GapToolState,
    scale: ModelScale,
    canAddPhotos: Boolean,
    blocked: PhotoImports.Blocked?,
    onStep: (Int) -> Unit,
    onAddPhotos: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gaps = tool.report?.gaps.orEmpty()
    val gap = tool.gap
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f),
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        modifier = modifier,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (gaps.isEmpty()) stringResource(R.string.gap_title) else stringResource(R.string.gap_number, tool.index + 1, gaps.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (gaps.size > 1) {
                    IconButton(onClick = { onStep(-1) }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Outlined.ChevronLeft, contentDescription = stringResource(R.string.gap_previous))
                    }
                    IconButton(onClick = { onStep(1) }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Outlined.ChevronRight, contentDescription = stringResource(R.string.gap_next))
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.gap_close))
                }
            }
            Column(Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    tool.failed -> Main(stringResource(R.string.gap_failed))
                    tool.report == null -> {
                        Main(stringResource(R.string.gap_searching))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
                    }
                    gap == null -> Main(stringResource(R.string.gap_none))
                    else -> {
                        val reachable = canAddPhotos && !gap.underneath
                        if (canAddPhotos && gap.underneath) Main(stringResource(R.string.gap_underside))
                        else if (scale.isKnown) Main(stringResource(R.string.gap_width, LengthFormat.roughLength(scale.toMm(gap.width))))
                        else Main(stringResource(R.string.gap_here))
                        Note(
                            stringResource(
                                when {
                                    !canAddPhotos -> R.string.gap_not_ours
                                    gap.underneath -> R.string.gap_underside_hint
                                    blocked == PhotoImports.Blocked.BUILDING -> R.string.gap_building
                                    blocked == PhotoImports.Blocked.IMPORTING -> R.string.gap_importing
                                    else -> R.string.gap_photo_hint
                                },
                            ),
                        )
                        if (reachable) {
                            FilledTonalButton(onClick = onAddPhotos, enabled = blocked == null, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Outlined.AddAPhoto, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(stringResource(R.string.gap_add_photos), modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
                val small = tool.report?.small ?: 0
                if (small > 0) Note(pluralStringResource(R.plurals.gap_small, small, small))
            }
        }
    }
}

@Composable
private fun Main(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/**
 * The current view, with the gap's outline, as a picture for the capture screen: the side to photograph. Null when it
 * can't be rendered or stored; the photos can be taken without it.
 */
internal suspend fun saveSideToPhotograph(context: Context, view: ModelSurfaceView?, background: FloatArray): File? {
    if (view == null) return null
    return try {
        val size = view.visibleSizePx()
        val factor = SIDE_LONG_EDGE.toFloat() / max(1, max(size[0], size[1]))
        val whole = SnapshotExporter.toBitmap(
            view.capture(
                SnapshotRequest(
                    max(1, (size[0] * factor).toInt()), max(1, (size[1] * factor).toInt()),
                    transparent = false, background = background, showGrid = false, edgeScale = 1f, outline = true,
                ),
            ),
        )
        // The gap is in the middle; a square keeps it large in the corner of the capture screen.
        val edge = min(whole.width, whole.height)
        val square = Bitmap.createBitmap(whole, (whole.width - edge) / 2, (whole.height - edge) / 2, edge, edge)
        withContext(Dispatchers.IO) {
            File(context.cacheDir, SIDE_FILE).also { f -> f.outputStream().use { square.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
    } catch (e: SnapshotException) {
        Log.w(TAG, "no picture of the side", e)
        null
    } catch (e: IOException) {
        Log.w(TAG, "no picture of the side", e)
        null
    }
}

private const val TAG = "GapTool"
private const val SIDE_FILE = "side.png"
private const val SIDE_LONG_EDGE = 900
