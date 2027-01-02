package app.strata3d.capture

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import app.strata3d.R
import app.strata3d.capture.export.ExportJobs
import app.strata3d.capture.format.CaptureStore
import app.strata3d.capture.format.PhotoIntake
import app.strata3d.capture.recon.PhotoCheck
import app.strata3d.capture.recon.ReconRunner
import app.strata3d.capture.recon.ReconService
import app.strata3d.capture.recon.ReconStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * The import of gallery photos that is running, for the whole app: it goes on when its screen closes (as exports do,
 * [ExportJobs]), there is never a second one, and every screen shows the same one.
 */
object PhotoImports {
    /** [photo] of [total] is being added to the capture [captureId]. */
    data class Running(val captureId: String, val photo: Int, val total: Int, val cancelling: Boolean = false)

    /** [result] is null when the capture couldn't be opened or written at all. */
    class Finished(val captureId: String, val result: PhotoImport.Result?)

    private val lock = Any()
    private val _running = MutableStateFlow<Running?>(null)
    val running: StateFlow<Running?> = _running.asStateFlow()

    private val _finished = MutableStateFlow<Finished?>(null)
    /** The last import that ended, until it was shown ([shown]). */
    val finished: StateFlow<Finished?> = _finished.asStateFlow()

    fun shown(what: Finished) { _finished.compareAndSet(what, null) }

    /** Starts adding [photos] to the capture [id]; false when an import is running already. Main thread. */
    fun start(context: Context, store: CaptureStore, id: String, photos: List<Uri>): Boolean {
        synchronized(lock) {
            if (_running.value != null) return false
            _running.value = Running(id, 1, photos.size)
        }
        val app = context.applicationContext
        val resolver = app.contentResolver
        // Without this the access may end with the screen that got the photos. Not every gallery offers it.
        val held = photos.filter { runCatching { resolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess }
        ExportJobs.start(app, R.string.import_notification) {
            var result: PhotoImport.Result? = null
            try {
                result = PhotoImport.add(
                    resolver, store, id, photos,
                    onPhoto = { n -> _running.update { it?.copy(photo = n) } },
                    isCancelled = { _running.value?.cancelling == true },
                )
            } catch (t: Throwable) {
                Log.e(TAG, "adding photos to $id", t)
            } finally {
                for (uri in held) runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                _finished.value = Finished(id, result)
                synchronized(lock) { _running.value = null }
            }
        }
        return true
    }

    /** Stops the import into [id] and removes what it added. */
    fun cancel(id: String) = _running.update { if (it?.captureId == id) it.copy(cancelling = true) else it }

    /** [cancel], and waits until nothing is written any more. */
    suspend fun cancelAndWait(id: String) {
        cancel(id)
        running.first { it?.captureId != id }
    }

    /** Removes photos that were on their way when the app was stopped. Off the main thread. */
    fun clearLeftovers(store: CaptureStore) = synchronized(lock) {
        if (_running.value == null) store.root.listFiles { f -> f.isDirectory }.orEmpty().forEach { PhotoIntake.clearLeftovers(it) }
    }

    /** Why no photos can be added to a capture at the moment. */
    enum class Blocked { BUILDING, IMPORTING }

    /** Null when photos can be added to the capture [id]: no build may be reading them. Off the main thread. */
    fun blocked(context: Context, id: String): Blocked? {
        if (_running.value != null) return Blocked.IMPORTING
        val state = ReconRunner.readStatus(ReconService.workRoot(context), id)?.state
        val building = state == ReconStatus.State.REVIEW || (state == ReconStatus.State.RUNNING && ReconService.isRunning(context) && PhotoCheck.running(ReconService.workRoot(context)) == null)
        return if (building) Blocked.BUILDING else null
    }

    private const val TAG = "PhotoImports"
}
