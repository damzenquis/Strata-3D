package app.strata3d.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.strata3d.R
import app.strata3d.capture.recon.ReconService
import app.strata3d.ui.theme.accentTextButtonColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Looks for a new version each time the app is opened and shows [UpdateDialog] if there is one. It says nothing
 * otherwise, nor while a model is being built (installing would end the build) or another window is open.
 */
@Composable
fun UpdateOnOpen() {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var found by remember { mutableStateOf<Updates.Result.Newer?>(null) }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!Updates.isDue() || isBuilding(context)) return@repeatOnLifecycle
            when (val result = Updates.check(Updates.installed(context))) {
                is Updates.Result.Newer -> {
                    // The screen may still be opening. If the user is busy with something else, the next time.
                    val free = withTimeoutOrNull(5_000) {
                        while (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !view.hasWindowFocus()) delay(200)
                    } != null
                    if (free && !isBuilding(context)) {
                        found = result
                        Updates.answered()
                    }
                }
                Updates.Result.UpToDate, Updates.Result.NoRelease -> Updates.answered()
                Updates.Result.Failed -> {}
            }
        }
    }
    found?.let { UpdateDialog(onDismiss = { found = null }, known = it) }
}

/** The Update window: the installed version, whether there is a newer one, and a button to download it. */
@Composable
fun UpdateDialog(
    onDismiss: () -> Unit,
    /** What was just found; otherwise the window looks itself. */
    known: Updates.Result.Newer? = null,
) {
    val context = LocalContext.current
    val installed = remember { Updates.installed(context) }
    var result by remember { mutableStateOf<Updates.Result?>(known) }   // null: still checking
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        if (result != null) return@LaunchedEffect
        result = Updates.check(installed).also { if (it != Updates.Result.Failed) Updates.answered() }
    }
    val now = result
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.update_installed, installed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    when (now) {
                        null -> stringResource(R.string.update_checking)
                        is Updates.Result.Newer -> stringResource(R.string.update_available, now.version)
                        Updates.Result.UpToDate -> stringResource(R.string.update_none)
                        Updates.Result.NoRelease -> stringResource(R.string.update_no_release)
                        Updates.Result.Failed -> stringResource(R.string.update_failed)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (now is Updates.Result.Newer) {
                    if (remember { isBuilding(context) }) {
                        Text(
                            stringResource(R.string.update_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    MainButton(stringResource(R.string.update_download, now.version)) { openInBrowser(context, now.url) }
                }
                if (now == Updates.Result.Failed) {
                    MainButton(stringResource(R.string.update_retry)) {
                        result = null
                        attempt++
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, colors = accentTextButtonColors()) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun MainButton(label: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Text(label, modifier = Modifier.padding(vertical = 4.dp))
    }
}

private fun isBuilding(context: Context): Boolean = runCatching { ReconService.isRunning(context) }.getOrDefault(false)

private fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, context.getString(R.string.update_no_browser, Updates.LATEST.removePrefix("https://")), Toast.LENGTH_LONG).show()
    }
}
