package app.strata3d.capture

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import app.strata3d.capture.camera.CameraGeometry
import app.strata3d.capture.camera.DeviceGuards
import app.strata3d.capture.export.SafeExport
import app.strata3d.capture.format.CaptureStore
import app.strata3d.capture.format.FrameRecord
import app.strata3d.capture.format.Intrinsics
import app.strata3d.capture.format.JpegFile
import app.strata3d.capture.format.PhotoIntake
import java.io.File
import java.io.IOException
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Copies photos that were taken with another app into a finished capture. [PhotoIntake] makes sure that only whole
 * photos get there; the copy itself is written and checked like an export ([SafeExport]). Blocking: call off the main
 * thread. [PhotoImports] runs it.
 *
 * Adapted from Strata-3D-c5.6.mobiscan by Jeu1337 (AGPL-3.0), see NOTICE.
 */
object PhotoImport {
    /** [skipped] photos couldn't be read, or there was no space for them. */
    class Result(val added: Int, val skipped: Int, val cancelled: Boolean)

    private class Cancelled : IOException("cancelled")

    /** [onPhoto] gets the number of the photo being added, from 1. Cancelling removes the ones added so far. */
    fun add(
        resolver: ContentResolver, store: CaptureStore, id: String, photos: List<Uri>,
        onPhoto: (Int) -> Unit = {}, isCancelled: () -> Boolean = { false },
    ): Result {
        val dir = store.dirOf(id)
        val intake = PhotoIntake(store, dir)
        var skipped = 0
        for ((i, photo) in photos.withIndex()) {
            onPhoto(i + 1)
            try {
                if (isCancelled()) throw Cancelled()
                if (dir.usableSpace < DeviceGuards.MIN_FREE_TO_CONTINUE) throw IOException("storage is almost full")
                intake.add { file, index, session ->
                    copy(resolver, photo, file, isCancelled)
                    makeUsable(file)
                    record(file, index, session)
                }
            } catch (e: Cancelled) {
                intake.undo()
                return Result(0, 0, cancelled = true)
            } catch (e: Exception) {
                Log.e(TAG, "photo ${i + 1} could not be added", e)
                skipped++
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "photo ${i + 1} is too large", e)
                skipped++
            }
        }
        if (isCancelled()) {
            intake.undo()
            return Result(0, 0, cancelled = true)
        }
        return Result(intake.added, skipped, cancelled = false)
    }

    private fun copy(resolver: ContentResolver, photo: Uri, file: File, isCancelled: () -> Boolean) {
        val source = resolver.openAssetFileDescriptor(photo, "r") ?: throw IOException("no data")
        source.use { afd ->
            val expected = afd.length
            val bytes = SafeExport.write(SafeExport.FileDestination(file)) { out ->
                afd.createInputStream().use { input ->
                    val buffer = ByteArray(SafeExport.BUFFER)
                    while (true) {
                        if (isCancelled()) throw Cancelled()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (expected != AssetFileDescriptor.UNKNOWN_LENGTH && bytes < expected) throw IOException("got $bytes of $expected bytes")
        }
    }

    /**
     * The reconstruction reads JPEG only, at a few megapixels. A JPEG of a normal size stays as it is; anything else is
     * converted, and a very large photo made smaller. The place where it was taken is removed.
     */
    private fun makeUsable(file: File) {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, size)
        if (size.outWidth <= 0 || size.outHeight <= 0) throw IOException("not a picture")
        val pixels = size.outWidth.toLong() * size.outHeight
        val jpeg = JpegFile.isJpeg(file)
        if (jpeg && !JpegFile.isComplete(file)) throw IOException("the photo is incomplete")
        if (jpeg && pixels <= MAX_PIXELS) removePlace(file) else convert(file, pixels)
    }

    private fun removePlace(file: File) {
        val exif = ExifInterface(file)
        val tags = PLACE.filter { exif.hasAttribute(it) }.toMutableList()
        if (exif.getAttribute(ExifInterface.TAG_XMP)?.contains("GPS") == true) tags += ExifInterface.TAG_XMP
        if (tags.isEmpty()) return
        for (tag in tags) exif.setAttribute(tag, null)
        exif.saveAttributes()
    }

    private fun convert(file: File, pixels: Long) {
        val old = ExifInterface(file)
        val kept = LENS.associateWith { old.getAttribute(it) }.toMutableMap()
        val bitmap = if (Build.VERSION.SDK_INT >= 28) {
            // Fails for a file that was cut short, and turns the picture upright.
            kept[ExifInterface.TAG_ORIENTATION] = ExifInterface.ORIENTATION_NORMAL.toString()
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                if (pixels > MAX_PIXELS) {
                    val f = sqrt(REDUCED_PIXELS.toDouble() / pixels)
                    decoder.setTargetSize((info.size.width * f).roundToInt().coerceAtLeast(1), (info.size.height * f).roundToInt().coerceAtLeast(1))
                }
            }
        } else {
            var sample = 1
            while (pixels / (sample.toLong() * sample) > MAX_PIXELS) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw IOException("not a picture")
        }
        try {
            SafeExport.write(SafeExport.FileDestination(file)) { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) throw IOException("JPEG encoding failed")
            }
        } finally {
            bitmap.recycle()
        }
        val new = ExifInterface(file)
        for ((tag, value) in kept) if (value != null) new.setAttribute(tag, value)
        new.saveAttributes()
    }

    private fun record(file: File, index: Int, session: Int): FrameRecord {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, size)
        val w = size.outWidth; val h = size.outHeight
        if (w <= 0 || h <= 0) throw IOException("not a picture")
        val exif = ExifInterface(file)
        val focal35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        val intrinsics = if (focal35 > 0) {
            val f = focal35 / FILM_DIAGONAL_MM * hypot(w.toDouble(), h.toDouble())
            Intrinsics(f, f, (w - 1) / 2.0, (h - 1) / 2.0, w, h)
        } else {
            CameraGeometry.assumedIntrinsics(w, h)
        }
        return FrameRecord(
            index = index, image = CaptureStore.imageName(index), timestampNs = SystemClock.elapsedRealtimeNanos(), pose = null,
            intrinsics = intrinsics, tracking = null, manual = true, rotationDegrees = exif.rotationDegrees, session = session,
        )
    }

    private const val TAG = "PhotoImport"
    private const val QUALITY = 95
    /** Larger photos are reduced to [REDUCED_PIXELS]: a build uses 3.2 megapixels, but has to load the whole photo. */
    private const val MAX_PIXELS = 24_000_000L
    private const val REDUCED_PIXELS = 12_000_000L
    /** Diagonal of a 36 × 24 mm film frame, which 35 mm equivalent focal lengths refer to. */
    private const val FILM_DIAGONAL_MM = 43.27
    private val LENS = listOf(
        ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
    )
    private val PLACE = listOf(
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_AREA_INFORMATION, ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_SPEED, ExifInterface.TAG_GPS_SPEED_REF, ExifInterface.TAG_GPS_TRACK, ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE, ExifInterface.TAG_GPS_DEST_LATITUDE_REF, ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE_REF, ExifInterface.TAG_GPS_DEST_BEARING, ExifInterface.TAG_GPS_DEST_BEARING_REF,
        ExifInterface.TAG_GPS_DEST_DISTANCE, ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
    )
}
