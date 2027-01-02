package app.strata3d.capture.recon

import app.strata3d.capture.recon.PhotoCheck.Result
import app.strata3d.capture.recon.ReconStatus.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PhotoCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun put(id: String, file: String, s: ReconStatus, scene: Boolean = true): File {
        val dir = File(tmp.root, id).apply { mkdirs() }
        File(dir, file).writeText(s.encode())
        if (scene) File(dir, "scene").apply { mkdirs() }.resolve("prebundle.sfm").writeText("x")
        return dir
    }

    @Test fun resultsFollowTheBuildsOwnLimits() {
        assertEquals(Result.FEW, PhotoCheck.result(5, 48)); assertEquals(Result.FEW, PhotoCheck.result(13, 48))
        assertEquals(Result.SOME, PhotoCheck.result(14, 48)); assertEquals(Result.SOME, PhotoCheck.result(27, 48))
        assertEquals(Result.GOOD, PhotoCheck.result(28, 48)); assertEquals(Result.FEW, PhotoCheck.result(9, 10))
    }

    @Test fun aBuildGoesOnOnlyFromAFinishedCheckOfTheSamePhotos() {
        val ok = ReconStatus("a", State.DONE, photos = 48, placed = 44)
        val dir = put("a", PhotoCheck.FILE, ok)
        assertEquals(44, PhotoCheck.reusable(dir, 48)?.placed)
        assertNull(PhotoCheck.reusable(dir, 50))
        put("a", PhotoCheck.FILE, ok.copy(placed = 5)); assertNull(PhotoCheck.reusable(dir, 48))
        put("a", PhotoCheck.FILE, ok.copy(state = State.RUNNING)); assertNull(PhotoCheck.reusable(dir, 48))
        put("a", PhotoCheck.FILE, ok); File(dir, "scene").deleteRecursively(); assertNull(PhotoCheck.reusable(dir, 48))
    }

    @Test fun onlyOneCheckKeepsItsSceneAndAReviewKeepsIts() {
        val old = put("old", PhotoCheck.FILE, ReconStatus("old", State.DONE, photos = 40, placed = 40))
        val review = put("rev", PhotoCheck.FILE, ReconStatus("rev", State.DONE, photos = 40, placed = 40)); put("rev", ReconRunner.STATUS, ReconStatus("rev", State.REVIEW))
        val dead = put("dead", PhotoCheck.FILE, ReconStatus("dead", State.RUNNING)); val mine = put("me", PhotoCheck.FILE, ReconStatus("me", State.DONE))
        PhotoCheck.freeOthers(tmp.root, "me")
        assertFalse(File(old, "scene").exists()); assertFalse(File(dead, "scene").exists())
        assertTrue(File(review, "scene").exists()); assertTrue(File(mine, "scene").exists())
        assertNotNull(PhotoCheck.read(tmp.root, "old")); assertNull(PhotoCheck.running(tmp.root))
    }

    @Test fun noPairToStartFromIsNotAFault() {
        assertTrue(ReconPlan.nothingToStartFrom("Searching for pair with best score...\nError finding initial pair, exiting!\nTry manually specifying an initial pair.\n"))
        assertTrue(ReconPlan.nothingToStartFrom("Error: No matching image pairs. Exiting.\n"))
        assertFalse(ReconPlan.nothingToStartFrom("OMP: Error #13: Assertion failure"))
    }

    @Test fun buildNextIsKeptInTheFile() {
        assertTrue(ReconStatus.decode(ReconStatus("a", State.RUNNING, buildNext = true).encode()).buildNext)
        assertFalse(ReconStatus.decode(ReconStatus("a", State.RUNNING).encode()).buildNext)
    }
}
