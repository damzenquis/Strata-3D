package app.strata3d.capture.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO

/** Gallery photos enter a scan whole or not at all, whatever happens on the way. */
class PhotoIntakeTest {

    @get:Rule val folder = TemporaryFolder()

    private lateinit var store: CaptureStore
    private lateinit var dir: File
    private val jpeg = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()

    private fun frame(i: Int, session: Int = 0) = FrameRecord(
        index = i, image = CaptureStore.imageName(i), timestampNs = i * 1000L, pose = null,
        intrinsics = Intrinsics(50.0, 50.0, 31.5, 23.5, 64, 48), tracking = null, session = session,
    )

    @Before fun aScanWithThreePhotos() {
        store = CaptureStore(File(folder.root, CaptureStore.DIR))
        dir = store.create(
            CaptureManifest(
                id = "", name = "Tin", createdAt = 1L, updatedAt = 1L, appVersion = "0.10.0", device = DeviceInfo("a", "b", null, 36),
                camera = CameraInfo("0", 64, 48, null, null, null, IntrinsicsSource.ASSUMED), arcoreVersion = null, target = null,
                frameCount = 3, coverage = 0.6, state = CaptureState.COMPLETE, objectTap = ObjectTap(0.5, 0.5, 1L, null),
            ),
        ).dir
        for (i in 1..3) { File(dir, CaptureStore.imageName(i)).writeBytes(jpeg); store.appendFrame(dir, frame(i)) }
    }

    private fun contents() = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readBytes().toList() }
    private fun PhotoIntake.add(bytes: ByteArray) = add { file, i, session -> file.writeBytes(bytes); frame(i, session) }

    @Test fun aWholePhotoIsAddedAfterTheOthers() {
        val intake = PhotoIntake(store, dir)
        intake.add(jpeg); intake.add(jpeg)
        assertEquals(listOf(0, 0, 0, 1, 1), store.readFrames(dir).map { it.session })
        assertEquals(5, store.readManifest(dir).frameCount)
        assertEquals(jpeg.toList(), File(dir, CaptureStore.imageName(5)).readBytes().toList())
        assertFalse(File(dir, PhotoIntake.INCOMING).exists())
    }

    @Test fun emptyOrCutPhotosLeaveNoTrace() {
        val before = contents()
        val intake = PhotoIntake(store, dir)
        for (bad in listOf(ByteArray(0), jpeg.copyOf(jpeg.size / 2), jpeg.copyOf(jpeg.size - 2), "not a photo".toByteArray())) {
            try { intake.add(bad); fail("accepted ${bad.size} bytes") } catch (e: IOException) { /* expected */ }
        }
        try { intake.add { _, _, _ -> throw IOException("unplugged") }; fail() } catch (e: IOException) { /* expected */ }
        try { intake.add { _, i, s -> frame(i, s) }; fail("nothing was written") } catch (e: IOException) { /* expected */ }
        assertEquals(before, contents())
        // And the next good one takes the free number.
        intake.add(jpeg)
        assertEquals(listOf(1, 2, 3, 4), store.readFrames(dir).map { it.index })
    }

    @Test fun aPhotoIsNoImageOfTheScanWhileItIsBeingWritten() {
        PhotoIntake(store, dir).add { file, i, session ->
            file.writeBytes(jpeg.copyOf(10))
            assertEquals(3, File(dir, CaptureStore.IMAGES).list()!!.size)
            assertTrue("left out of exports", file.name.endsWith(".tmp"))
            file.writeBytes(jpeg)
            frame(i, session)
        }
    }

    @Test fun whatAStoppedImportLeftIsClearedByTheNext() {
        File(dir, PhotoIntake.INCOMING).writeBytes(jpeg.copyOf(100))
        PhotoIntake(store, dir)
        assertFalse(File(dir, PhotoIntake.INCOMING).exists())
    }

    @Test fun undoRemovesOnlyTheNewPhotosAndKeepsANewName() {
        val before = contents().filterKeys { it != CaptureStore.MANIFEST }
        val intake = PhotoIntake(store, dir)
        intake.add(jpeg)
        store.rename(dir, "Coffee tin")
        intake.add(jpeg)
        assertEquals("Coffee tin", store.readManifest(dir).name)
        intake.undo()
        assertEquals(before, contents().filterKeys { it != CaptureStore.MANIFEST })
        assertEquals("Coffee tin", store.readManifest(dir).name)
        assertEquals(3, store.readManifest(dir).frameCount)
    }

    @Test fun aDamagedScanIsRefusedAndNotChanged() {
        File(dir, CaptureStore.MANIFEST).writeText("{ damaged")
        val before = contents()
        try { PhotoIntake(store, dir); fail() } catch (e: Exception) { /* a message for the user, see PhotoImports */ }
        assertEquals(before, contents())
    }

    @Test fun completeIsToldFromCutShort() {
        assertTrue(JpegFile.isComplete(jpeg.inputStream()))
        assertTrue("a motion photo", JpegFile.isComplete((jpeg + ByteArray(5000) { 7 }).inputStream()))
        for (n in 0 until jpeg.size - 1) assertFalse("$n of ${jpeg.size}", JpegFile.isComplete(jpeg.copyOf(n).inputStream()))
    }
}
