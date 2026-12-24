package app.strata3d.ui

import android.util.Log
import app.strata3d.gaps.Gap
import app.strata3d.gaps.GapFinder
import app.strata3d.gaps.GapReport
import app.strata3d.model.Mesh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GapToolState(
    val active: Boolean = false,
    /** Null while the search runs, and before the first one. */
    val report: GapReport? = null,
    val failed: Boolean = false,
    /** The gap on show, in the order of the report. */
    val index: Int = 0,
) {
    val gap: Gap? get() = report?.gaps?.getOrNull(index)
}

/**
 * Goes through the places a scan is missing, one after the other. Nothing is searched before the tool is opened; the
 * result is kept while the model is open. Main thread, except the search itself.
 *
 * Adapted from Strata-3D-c5.6.mobiscan by Jeu1337 (AGPL-3.0), see NOTICE.
 */
class GapTool(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(GapToolState())
    val state: StateFlow<GapToolState> = _state.asStateFlow()

    private var mesh: Mesh? = null
    private var search: Job? = null

    /** Switches to another model (or none). */
    fun setMesh(newMesh: Mesh?) {
        search?.cancel()
        mesh = newMesh
        _state.value = GapToolState()
    }

    fun toggle() {
        if (_state.value.active) return close()
        val m = mesh ?: return
        _state.update { it.copy(active = true, failed = false, index = 0) }
        if (_state.value.report == null) search = scope.launch { search(m) }
    }

    /** Also stops a search that is running. */
    fun close() {
        search?.cancel()
        _state.update { it.copy(active = false) }
    }

    /** Shows the next gap, or the one before with -1; after the last comes the first. */
    fun step(by: Int) = _state.update { s ->
        val n = s.report?.gaps?.size ?: 0
        if (n == 0) s else s.copy(index = Math.floorMod(s.index + by, n))
    }

    private suspend fun search(m: Mesh) {
        try {
            val start = System.nanoTime()
            val report = withContext(Dispatchers.Default) { GapFinder.find(m) { ensureActive() } }
            Log.i(TAG, "${report.gaps.size} gaps and ${report.small} small ones in ${m.triangleCount} triangles, ${(System.nanoTime() - start) / 1_000_000} ms")
            _state.update { it.copy(report = report, index = 0) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "the search failed", e)
            _state.update { it.copy(failed = true) }
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "the search ran out of memory", e)
            _state.update { it.copy(failed = true) }
        }
    }

    private companion object {
        const val TAG = "GapTool"
    }
}
