package app.strata3d.capture.recon

import app.strata3d.capture.recon.ReconStatus.State
import java.io.File

/**
 * How many photos of a scan fit together, found out right after it was taken ([ReconRunner.run] with `check`). Kept as
 * `files/recon/<captureId>/check.json`, next to the status of the build, with the scene the build goes on from.
 */
object PhotoCheck {
    const val FILE = "check.json"

    enum class Result { GOOD, SOME, FEW }

    /** What [placed] of [photos] means: as good as the build wants, enough to build from, or not enough. */
    fun result(placed: Int, photos: Int): Result = when {
        placed < ReconPlan.minPlacement(photos) -> Result.FEW
        placed < ReconPlan.goodPlacement(photos) -> Result.SOME
        else -> Result.GOOD
    }

    fun read(workRoot: File, captureId: String): ReconStatus? = readIn(File(workRoot, captureId))

    private fun readIn(workDir: File): ReconStatus? = try {
        File(workDir, FILE).takeIf { it.isFile }?.readText()?.let { ReconStatus.decode(it) }
    } catch (e: Exception) { null }

    /**
     * The finished check in [workDir] whose scene a build of [photos] photos can go on from. Not when too few photos
     * fit: placing them has a random part, so the build tries again from the start.
     */
    fun reusable(workDir: File, photos: Int): ReconStatus? = readIn(workDir)?.takeIf {
        it.state == State.DONE && it.photos == photos && result(it.placed, it.photos) != Result.FEW && File(workDir, "scene/prebundle.sfm").isFile
    }

    /** The scan that is being checked now, if any (only true while the service runs). */
    fun running(workRoot: File): String? =
        workRoot.listFiles { f -> f.isDirectory }.orEmpty().firstOrNull { readIn(it)?.state == State.RUNNING }?.name

    /**
     * Deletes the scenes other checks kept (about as large as the photos), so at most one waits for its build. The
     * scene of a build that is paused for review stays.
     */
    fun freeOthers(workRoot: File, captureId: String) {
        workRoot.listFiles { f -> f.isDirectory && f.name != captureId }.orEmpty().forEach { dir ->
            if (File(dir, FILE).isFile && ReconRunner.readStatus(workRoot, dir.name)?.state != State.REVIEW) {
                File(dir, "scene").deleteRecursively()
                if (readIn(dir)?.state == State.RUNNING) File(dir, FILE).delete()   // left behind by a killed process
            }
        }
    }
}
