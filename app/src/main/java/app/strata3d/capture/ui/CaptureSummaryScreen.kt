package app.strata3d.capture.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.strata3d.R
import app.strata3d.capture.CameraXCapture
import app.strata3d.capture.PhotoImports
import app.strata3d.capture.recon.ModelSize
import app.strata3d.capture.recon.PhotoCheck
import app.strata3d.capture.recon.ReconStatus
import app.strata3d.capture.shutter.CoverageRings
import app.strata3d.capture.shutter.DeviceOrientation
import app.strata3d.ui.ButtonRow
import app.strata3d.ui.ButtonRowPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.withContext

/** After a capture (or when a capture is opened from the library): what was captured, rename, export. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureSummaryScreen(
    viewModel: CaptureLibraryViewModel,
    captureId: String?,
    onDone: () -> Unit,
    onCheckBox: (String) -> Unit,
    /** Opens the camera to add photos to the capture with this id. */
    onAddPhotos: (String) -> Unit,
) {
    val captures by viewModel.captures.collectAsState()
    val export by viewModel.export.collectAsState()
    val message by viewModel.messages.collectAsState()
    val capture = captures?.firstOrNull { it.id == captureId }
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbar = remember { SnackbarHostState() }
    val messageScope = rememberCoroutineScope()
    var renaming by remember { mutableStateOf(false) }
    val exporter = rememberCaptureExporter(viewModel)
    // Photos from the gallery: the import belongs to the app, not to this screen, and goes on when it closes.
    val importing by PhotoImports.running.collectAsState()
    val imported by PhotoImports.finished.collectAsState()
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_IMPORT)) { photos ->
        if (captureId != null && photos.isNotEmpty()) viewModel.addPhotos(captureId, photos)
    }
    LaunchedEffect(imported) {
        val end = imported?.takeIf { it.captureId == captureId } ?: return@LaunchedEffect
        viewModel.refresh()
        val r = end.result
        val text = when {
            r != null && r.cancelled -> resources.getString(R.string.capture_import_cancelled)
            r == null || r.added == 0 -> resources.getString(R.string.capture_import_failed)
            r.skipped > 0 -> resources.getQuantityString(R.plurals.capture_added, r.added, r.added) + ". " +
                resources.getQuantityString(R.plurals.capture_import_skipped, r.skipped, r.skipped)
            else -> resources.getQuantityString(R.plurals.capture_added, r.added, r.added)
        }
        PhotoImports.shown(end)
        if (r != null && r.added > 0) captureId?.let(viewModel::startCheck)
        messageScope.launch { snackbar.showSnackbar(text) }
    }

    // Reconstruction status, read from the status file (written by the reconstruction process): every second while
    // building, otherwise every few seconds.
    var recon by remember { mutableStateOf<ReconStatus?>(null) }
    var reconAlive by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<ReconStatus?>(null) }
    var checking by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(captureId) {
        val id = captureId ?: return@LaunchedEffect
        var looks = 0
        while (true) {
            val (s, alive) = withContext(Dispatchers.IO) { viewModel.reconStatus(id) to viewModel.reconServiceRunning() }
            val (found, now) = withContext(Dispatchers.IO) { viewModel.photoCheck(id) to if (alive) viewModel.checkingNow() else null }
            // One job at a time: a build that says it runs while photos are checked was stopped with the app.
            recon = if (s?.state == ReconStatus.State.RUNNING && now != null) s.copy(state = ReconStatus.State.FAILED, error = ReconStatus.Error.INTERRUPTED) else s
            reconAlive = alive; check = found; checking = now
            // Often at first: the photo check starts as this screen opens.
            kotlinx.coroutines.delay(if (looks++ < 10) 300 else if (s?.state == ReconStatus.State.RUNNING || alive) 1000 else 3000)
        }
    }
    // Android 13+: ask once for notification permission when building starts; building works either way.
    val prefs = remember { context.getSharedPreferences(CameraXCapture.PREFS, android.content.Context.MODE_PRIVATE) }
    var pendingBuild by remember { mutableStateOf<String?>(null) }
    // "Review the box before building": off every time the summary opens (each object differs).
    var review by remember(captureId) { mutableStateOf(false) }
    val notificationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { _ -> pendingBuild?.let { viewModel.startBuild(it, review) }; pendingBuild = null }
    val build: (String) -> Unit = { id ->
        val needsAsk = android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false)
        if (needsAsk) {
            prefs.edit().putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply()
            pendingBuild = id
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.startBuild(id, review)
        }
    }

    // Real size: re-read when a build finishes (it applies the stored size) and after the user changes it.
    var size by remember { mutableStateOf<ModelSize.Record?>(null) }
    var sizing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    // The model's picture for the card; drawn now for models built before pictures existed.
    val preview by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, captureId, recon?.state, recon?.updatedAt, capture != null) {
        val dir = capture?.let { java.io.File(it.dir, "model") }
        value = if (dir == null || recon?.state != ReconStatus.State.DONE) null else withContext(Dispatchers.IO) {
            val png = java.io.File(dir, app.strata3d.capture.recon.ModelPreview.FILE)
            if (!png.isFile && java.io.File(dir, "model.obj").isFile) {
                runCatching { app.strata3d.capture.recon.ModelPreview.write(dir) }.onFailure { android.util.Log.e("CaptureSummary", "preview", it) }
            }
            android.graphics.BitmapFactory.decodeFile(png.path)?.asImageBitmap()
        }
    }
    var applyingSize by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(captureId, recon?.state, recon?.updatedAt, capture != null) {
        val id = captureId ?: return@LaunchedEffect
        if (!applyingSize) size = withContext(Dispatchers.IO) { viewModel.size(id) }
    }

    LaunchedEffect(captureId) { if (capture == null) viewModel.refresh() }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(resources.getString(it)); viewModel.messageShown() } }
    BackHandler(onBack = onDone)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(capture?.let { captureTitle(it) } ?: stringResource(R.string.capture_saved)) },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.capture_back)) } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (capture == null) return@Scaffold
        val m = capture.manifest
        // Scrolls: the Model ready card (picture, size, export, review switch) can be taller than the screen.
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric(stringResource(R.string.capture_summary_photos), m.frameCount.toString(), Modifier.weight(1f))
                Metric(stringResource(R.string.capture_summary_covered), "${(m.coverage * 100).toInt()}%", Modifier.weight(1f))
                Metric(stringResource(R.string.capture_summary_size), Formatter.formatShortFileSize(context, capture.sizeBytes), Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                // Coverage rings from the phone orientation stored with each photo (version 2 captures). Version 1
                // captures (ARCore) have none: only the stored percentage is shown.
                val cells by produceState<List<List<Boolean>>?>(null, capture.id) {
                    value = withContext(Dispatchers.IO) {
                        val rings = CoverageRings(CoverageRings.Settings(cells = CameraXCapture.CELLS))
                        // Photos added later start with a heading of their own, so they don't fit into the rings.
                        val frames = viewModel.store.readFrames(capture.dir).filter { it.session == 0 }
                        frames.forEach { f -> f.orientation?.let { o -> rings.add(DeviceOrientation.of(o.x, o.y, o.z, o.w)) } }
                        if (frames.none { it.orientation != null }) null
                        else listOf(rings.cells(CoverageRings.Ring.LOWER), rings.cells(CoverageRings.Ring.UPPER))
                    }
                }
                cells?.let { CoverageDome(it, m.coverage, Modifier.size(96.dp)) }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    cells?.let { Text(missingText(it), style = MaterialTheme.typography.bodyMedium) }
                }
            }
            val running = recon?.state == ReconStatus.State.RUNNING
            // Photos the finished model doesn't have yet: only ones added later can be, however old the scan is.
            val (newPhotos, addedPhotos) = produceState(0 to 0, capture.id, recon?.state, recon?.photos, m.frameCount) {
                val built = recon?.takeIf { it.state == ReconStatus.State.DONE }?.photos ?: 0
                value = withContext(Dispatchers.IO) {
                    val frames = viewModel.store.readFrames(capture.dir)
                    val added = frames.count { it.session > 0 }
                    (if (built == 0) 0 else (frames.size - built).coerceIn(0, added)) to added
                }
            }.value
            val open: (String) -> Unit = { model ->
                context.startActivity(
                    android.content.Intent(context, app.strata3d.MainActivity::class.java)
                        .putExtra(app.strata3d.MainActivity.EXTRA_MODEL_PATH, java.io.File(capture.dir, model).path)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
            // A failed or cancelled build leaves the model of the build before it in place.
            val earlier by produceState(false, capture.id, recon?.state) {
                value = withContext(Dispatchers.IO) { java.io.File(capture.dir, MODEL).isFile }
            }
            val adding = importing?.takeIf { it.captureId == capture.id }
            val checkingHere = check?.takeIf { it.state == ReconStatus.State.RUNNING && checking == capture.id }
            // A result counts until the photos change or a build has said more.
            val checked = check?.takeIf { c ->
                c.state == ReconStatus.State.DONE && c.photos == m.frameCount && !(running && reconAlive) && recon?.state != ReconStatus.State.REVIEW &&
                    (recon?.updatedAt ?: 0) < c.updatedAt && adding == null
            }
            val addPhotos = { if (checkingHere != null) viewModel.cancelBuild(); onAddPhotos(capture.id) }
            (checkingHere ?: checked)?.let { PhotoCheckCard(it, onSkip = viewModel::cancelBuild, onAddPhotos = addPhotos) }
            BuildModelCard(
                status = recon,
                interrupted = running && !reconAlive,
                buildingElsewhere = reconAlive && !running && checking == null,
                review = review,
                onReviewChange = { review = it },
                onBuild = { build(capture.id) },
                onCancel = {
                    if (recon?.state == ReconStatus.State.REVIEW) viewModel.abandonReview(capture.id) else viewModel.cancelBuild()
                },
                onCheckBox = { onCheckBox(capture.id) },
                size = size,
                onSize = { if (!applyingSize) sizing = true },
                preview = preview,
                onExport = { exporting = true },
                newPhotos = newPhotos,
                hasAddedPhotos = addedPhotos > 0,
                addingPhotos = adding != null || checkingHere?.buildNext == true,
                buildAnyway = checked != null && PhotoCheck.result(checked.placed, checked.photos) == PhotoCheck.Result.FEW,
                onOpen = { recon?.model?.let(open) },
                onOpenEarlier = if (earlier) { { open(MODEL) } } else null,
            )
            export?.let { e ->
                if (e.captureId == capture.id) {
                    Text(stringResource(R.string.capture_exporting, e.percent), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { e.percent / 100f }, modifier = Modifier.fillMaxWidth())
                }
            }
            if (adding != null) {
                AddingPhotos(adding) { PhotoImports.cancel(capture.id) }
            } else {
                // Not while a build reads the photos.
                val canAdd = importing == null && recon?.state != ReconStatus.State.REVIEW && !(running && reconAlive)
                ButtonRow {
                    OutlinedButton(onClick = addPhotos, enabled = canAdd, contentPadding = ButtonRowPadding) {
                        Icon(Icons.Outlined.AddAPhoto, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.capture_add_camera), modifier = Modifier.padding(start = 8.dp))
                    }
                    OutlinedButton(onClick = { if (checkingHere != null) viewModel.cancelBuild(); gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = canAdd, contentPadding = ButtonRowPadding) {
                        Text(stringResource(R.string.capture_add_gallery))
                    }
                }
            }
            ButtonRow {
                OutlinedButton(onClick = { renaming = true }, contentPadding = ButtonRowPadding) { Text(stringResource(R.string.capture_rename)) }
                OutlinedButton(onClick = { exporter(capture) }, enabled = export == null, contentPadding = ButtonRowPadding) { Text(stringResource(R.string.capture_export)) }
                Button(onClick = onDone, contentPadding = ButtonRowPadding) { Text(stringResource(R.string.capture_done)) }
            }
        }
    }
    if (exporting && capture != null) {
        val base = captureTitle(capture).replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').ifEmpty { "model" }
        ExportSheet(java.io.File(capture.dir, "model"), base, sized = size?.dimensionsMm != null, onDismiss = { exporting = false })
    }
    if (sizing && capture != null) {
        SizeSheet(size?.request, onSave = { r ->
            sizing = false; applyingSize = true
            val model = recon?.takeIf { it.state == ReconStatus.State.DONE }?.model?.let { java.io.File(capture.dir, it) }
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { viewModel.saveSize(capture.id, r, model) } }
                result.onSuccess { size = it }.onFailure {
                    android.util.Log.e("CaptureSummary", "sizing", it)
                    size = withContext(Dispatchers.IO) { viewModel.size(capture.id) }
                    snackbar.showSnackbar(resources.getString(R.string.size_failed))
                }
                applyingSize = false
            }
        }, onDismiss = { sizing = false })
    }
    if (renaming && capture != null) {
        RenameDialog(capture, onDismiss = { renaming = false }, onSave = { viewModel.rename(capture, it); renaming = false })
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp)).padding(12.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleLarge)
    }
}

/** The import of gallery photos that is running. */
@Composable
private fun AddingPhotos(import: PhotoImports.Running, onCancel: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(R.string.capture_importing, import.photo, import.total), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(progress = { (import.photo - 1f) / import.total }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.capture_importing_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onCancel, enabled = !import.cancelling, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
    }
}

@Composable
private fun missingText(cells: List<List<Boolean>>): String {
    // Report the ring with the largest share of empty cells.
    val worst = cells.indices.maxByOrNull { r -> cells[r].count { !it }.toDouble() / cells[r].size.coerceAtLeast(1) }
    val emptyShare = worst?.let { r -> cells[r].count { !it }.toDouble() / cells[r].size.coerceAtLeast(1) } ?: 0.0
    return when {
        worst == null || emptyShare == 0.0 -> stringResource(R.string.capture_summary_complete)
        worst == 0 -> stringResource(R.string.capture_summary_missing_low)
        else -> stringResource(R.string.capture_summary_missing_mid)
    }
}

/** Photos from the gallery at a time. */
private const val MAX_IMPORT = 100
/** The finished model in a capture's folder. */
private const val MODEL = "model/model.obj"
private const val KEY_ASKED_NOTIFICATIONS = "askedNotifications"
