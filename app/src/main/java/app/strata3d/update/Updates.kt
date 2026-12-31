package app.strata3d.update

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Compares this version with the latest release on GitHub. This package is the only part of the app that uses the
 * internet, and nothing else depends on it: whatever goes wrong here ends as a [Result]. Only the release's number is
 * asked for; the browser downloads the new version.
 */
object Updates {
    private const val RELEASES = "https://github.com/damzenquis/Strata-3D/releases"

    /** GitHub sends this address on to the newest published release (no drafts or pre-releases). */
    const val LATEST = "$RELEASES/latest"

    /** Not again this soon after an answer: coming back from the camera or the file picker is not opening the app. */
    private const val AGAIN_MS = 60 * 60 * 1000L
    private var answeredAt = 0L

    sealed interface Result {
        /** [url]: the APK, or the release's page if it has none by the usual name. */
        class Newer(val version: String, val url: String) : Result
        data object UpToDate : Result
        /** GitHub answered, but has no release that everyone can see. */
        data object NoRelease : Result
        data object Failed : Result
    }

    /** Whether opening the app should look for a new version. */
    fun isDue(): Boolean = answeredAt == 0L || SystemClock.elapsedRealtime() - answeredAt >= AGAIN_MS

    /** The user has the answer. */
    fun answered() { answeredAt = SystemClock.elapsedRealtime() }

    fun installed(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    suspend fun check(installed: String): Result = withContext(Dispatchers.IO) {
        try {
            val (code, address) = ask(LATEST)
            val version = versionOf(address)
            when {
                version == null -> if (hasNoRelease(code, address)) Result.NoRelease else Result.Failed
                isNewer(version, installed) -> {
                    val apk = "$RELEASES/download/v$version/Strata-3D-v$version.apk"
                    Result.Newer(version, if (ask(apk).first in 200..399) apk else LATEST)
                }
                else -> Result.UpToDate
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.Failed
        }
    }

    /** The answer's code and the address it sends on to; nothing is downloaded. */
    private fun ask(url: String): Pair<Int, String?> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "HEAD"
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            // Android's own name for it would tell the phone's model.
            c.setRequestProperty("User-Agent", "Strata-3D")
            return c.responseCode to c.getHeaderField("Location")
        } finally {
            c.disconnect()
        }
    }

    /** ".../releases/tag/v0.10.1" -> "0.10.1"; null for any other address, such as a public Wi-Fi's sign-in page. */
    fun versionOf(address: String?): String? =
        address?.let { Regex("""^https://github\.com/.+/releases/tag/v(\d+(?:\.\d+)*)$""").find(it)?.groupValues?.get(1) }

    /** The repository can't be seen by everyone (404), or it has no release yet and GitHub answers with the empty list. */
    fun hasNoRelease(code: Int, address: String?): Boolean = code == 404 || address == RELEASES

    fun isNewer(latest: String, installed: String): Boolean {
        fun parts(s: String) = s.split('.').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val a = parts(latest)
        val b = parts(installed)
        for (i in 0 until maxOf(a.size, b.size)) {
            val order = a.getOrElse(i) { 0 } compareTo b.getOrElse(i) { 0 }
            if (order != 0) return order > 0
        }
        return false
    }
}
