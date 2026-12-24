package app.strata3d.capture.format

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Takes photos from elsewhere into the finished capture in [dir], one at a time. A photo is prepared in a file that
 * neither a build nor an export reads ([INCOMING]). Only when it is complete and stored does it get its place among
 * the images, in one step. So whenever the app stops, the capture holds whole photos only.
 *
 * Plain java.io (unit-tested); [app.strata3d.capture.PhotoImport] prepares the photos.
 */
class PhotoIntake(private val store: CaptureStore, private val dir: File) {

    private val end: CaptureStore.End

    init {
        clearLeftovers(dir)
        end = store.end(dir)
    }

    /** Photos added so far. */
    var added = 0
        private set

    /**
     * Adds one photo. [prepare] writes it to the file it gets and returns its record, for the given number and session.
     * Whatever goes wrong, the capture is as it was before, and the exception is passed on.
     */
    fun add(prepare: (file: File, index: Int, session: Int) -> FrameRecord) {
        val incoming = File(dir, INCOMING)
        val index = end.lastIndex + added + 1
        val target = File(dir, CaptureStore.imageName(index))
        val frames = File(dir, CaptureStore.FRAMES)
        val framesBytes = frames.length()
        var placed = false
        try {
            val record = prepare(incoming, index, end.session)
            if (!incoming.isFile || incoming.length() == 0L) throw IOException("the photo is empty")
            if (!JpegFile.isComplete(incoming)) throw IOException("the photo is incomplete")
            FileOutputStream(incoming, true).use { it.fd.sync() }
            if (target.exists()) throw IOException("$target exists already")
            Files.move(incoming.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            placed = true
            store.appendFrame(dir, record)
            store.setFrameCount(dir, end.manifest.frameCount + added + 1)
            added++
        } catch (t: Throwable) {
            if (placed) target.delete()
            if (frames.length() > framesBytes) runCatching { RandomAccessFile(frames, "rw").use { it.setLength(framesBytes) } }
            throw t
        } finally {
            incoming.delete()
        }
    }

    /** Removes the photos added so far. */
    fun undo() {
        store.restore(dir, end)
        added = 0
    }

    companion object {
        /** Not an image name, and `.tmp` files are left out of exports. */
        const val INCOMING = "incoming.tmp"

        /** Removes a photo that was on its way when the app was stopped. */
        fun clearLeftovers(dir: File) {
            File(dir, INCOMING).delete()
        }
    }
}
