package app.strata3d.capture.recon

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.strata3d.R
import app.strata3d.capture.format.CaptureStore
import java.io.File

/**
 * Runs one reconstruction at a time as a foreground service in its own process (":recon"), so a tool that runs out of
 * memory or crashes never takes the app down, and the work continues with the screen off.
 *
 * Start with [start] (one capture), stop with [cancel]. Progress is read from `status.json` ([ReconRunner.readStatus]),
 * which also survives the app being closed. A partial wake lock keeps the CPU running for the job's duration only.
 */
class ReconService : Service() {

    private class Job(val id: String, val action: String, val review: Boolean) {
        val check get() = action == ACTION_CHECK
    }

    @Volatile private var runner: ReconRunner? = null
    // Guarded by this.
    private var running: Job? = null
    private var next: Job? = null
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> synchronized(this) {
                next = null; runner?.cancel()
                lastStart = startId
                if (running == null) stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_RESUME, ACTION_CHECK -> {
                val id = intent.getStringExtra(EXTRA_CAPTURE_ID) ?: return START_NOT_STICKY
                val job = Job(id, intent.action!!, intent.getBooleanExtra(EXTRA_REVIEW, false))
                synchronized(this) {
                    lastStart = startId
                    val now = running
                    if (now != null) {
                        // Every start must be answered with startForeground; the notification is up already.
                        startInForeground(notification(getString(if (now.check) R.string.check_running else R.string.recon_notification_starting), now.check))
                        // A check makes room: for a build of the same scan it finishes first (the build goes on from
                        // it), anything else ends it. A check never interrupts or displaces a build.
                        if (now.check && !(job.check && (now.id == id || next?.check == false))) {
                            next = job
                            if (!job.check && now.id == id) runner?.buildNext() else runner?.cancel()
                        } else Log.w(TAG, "busy with ${now.id}; ignoring $id")
                        return START_NOT_STICKY
                    }
                    startInForeground(notification(getString(if (job.check) R.string.check_running else R.string.recon_notification_starting), job.check))
                    startJobs(job)
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Runs [first], and then what was asked for meanwhile. */
    private fun startJobs(first: Job) {
        running = first
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "strata3d:recon")
        Thread({
            wake.acquire(MAX_JOB_MS)
            var job: Job? = first
            try {
                while (job != null) {
                    val now: Job = job
                    val r = ReconRunner(File(File(filesDir, CaptureStore.DIR), now.id), workRoot(this), File(applicationInfo.nativeLibraryDir))
                    synchronized(this) { runner = r; if (next != null && now.check) r.cancel() }
                    if (now.check) PhotoCheck.freeOthers(workRoot(this), now.id)
                    val final = r.run(review = now.review, resume = now.action == ACTION_RESUME, check = now.check) { s -> updateNotification(s, now.check) }
                    if (final.state == ReconStatus.State.REVIEW) postReviewNotification(now.id)
                    job = synchronized(this) {
                        runner = null
                        next.also { next = null; if (it == null) end() else running = it }
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "job", e)
                synchronized(this) { next = null; runner = null; end() }
            } finally {
                if (wake.isHeld) wake.release()
            }
        }, "strata-recon").start()
    }

    /** Nothing left to do: stops, unless a start that hasn't arrived yet is on its way. Guarded by this. */
    private fun end() {
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStart)
    }

    private fun startInForeground(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, type) else startForeground(NOTIFICATION_ID, n)
    }

    private fun updateNotification(s: ReconStatus, check: Boolean) {
        if (s.state != ReconStatus.State.RUNNING) return
        val text = if (check) getString(R.string.check_running) else stageText(this, s)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text, check))
    }

    /** Mockup G: the build is paused for the user's check; tapping opens the capture. Nothing is running. */
    private fun postReviewNotification(captureId: String) {
        val open = PendingIntent.getActivity(
            this, 2,
            Intent().setClassName(this, "app.strata3d.capture.ui.CaptureActivity")
                .putExtra(EXTRA_OPEN_CAPTURE, captureId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_recon)
            .setContentTitle(getString(R.string.recon_review_title))
            .setContentText(getString(R.string.recon_review_notification))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(REVIEW_NOTIFICATION_ID, n)
    }

    private fun notification(text: String, check: Boolean = false): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.recon_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, ReconService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_recon)
            .setContentTitle(getString(if (check) R.string.check_notification_title else R.string.recon_notification_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.cancel), cancel).build())
            .build()
    }

    companion object {
        private const val TAG = "ReconService"
        const val ACTION_START = "app.strata3d.recon.START"
        const val ACTION_CANCEL = "app.strata3d.recon.CANCEL"
        const val ACTION_RESUME = "app.strata3d.recon.RESUME"
        const val ACTION_CHECK = "app.strata3d.recon.CHECK"
        const val EXTRA_CAPTURE_ID = "captureId"
        /** Boolean: pause after the object box for the user's check. */
        const val EXTRA_REVIEW = "review"
        /** For the capture activity: open this capture's summary. */
        const val EXTRA_OPEN_CAPTURE = "app.strata3d.capture.OPEN_CAPTURE"
        private const val REVIEW_NOTIFICATION_ID = 3002
        private const val CHANNEL = "reconstruction"
        private const val NOTIFICATION_ID = 3001
        /** Upper bound for the wake lock (a large capture on a slow phone). */
        private const val MAX_JOB_MS = 3 * 60 * 60 * 1000L

        /**
         * True while the service runs (a status that says "running" without it was interrupted). Not the process:
         * Android keeps the ":recon" process cached after the service stops.
         */
        fun isRunning(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            @Suppress("DEPRECATION") // still returns the caller's own services, which is all this needs
            return am.getRunningServices(Int.MAX_VALUE).orEmpty().any { it.service.className == ReconService::class.java.name && it.started }
        }

        fun workRoot(context: Context) = File(context.filesDir, "recon")

        fun start(context: Context, captureId: String, review: Boolean = false) {
            ContextCompat.startForegroundService(
                context, Intent(context, ReconService::class.java).setAction(ACTION_START)
                    .putExtra(EXTRA_CAPTURE_ID, captureId).putExtra(EXTRA_REVIEW, review),
            )
        }

        /** Finds out how many photos of [captureId] fit together ([PhotoCheck]). */
        fun check(context: Context, captureId: String) {
            ContextCompat.startForegroundService(
                context, Intent(context, ReconService::class.java).setAction(ACTION_CHECK).putExtra(EXTRA_CAPTURE_ID, captureId),
            )
        }

        /** Continues a build paused for review, with the box the user saved in the scene. */
        fun resume(context: Context, captureId: String) {
            context.getSystemService(NotificationManager::class.java).cancel(REVIEW_NOTIFICATION_ID)
            ContextCompat.startForegroundService(
                context, Intent(context, ReconService::class.java).setAction(ACTION_RESUME).putExtra(EXTRA_CAPTURE_ID, captureId),
            )
        }

        fun dismissReviewNotification(context: Context) =
            context.getSystemService(NotificationManager::class.java).cancel(REVIEW_NOTIFICATION_ID)

        fun cancel(context: Context) {
            context.startService(Intent(context, ReconService::class.java).setAction(ACTION_CANCEL))
        }

        /** "Depth maps (3 of 9)" etc. */
        fun stageText(context: Context, s: ReconStatus): String {
            val name = when (s.stage) {
                ReconPlan.Stage.IMPORT -> R.string.recon_stage_import
                ReconPlan.Stage.CAMERAS -> R.string.recon_stage_cameras
                ReconPlan.Stage.BOX -> R.string.recon_stage_box
                ReconPlan.Stage.DEPTH -> R.string.recon_stage_depth
                ReconPlan.Stage.POINTS -> R.string.recon_stage_points
                ReconPlan.Stage.SURFACE -> R.string.recon_stage_surface
                ReconPlan.Stage.GROUND -> R.string.recon_stage_ground
                ReconPlan.Stage.CLEAN -> R.string.recon_stage_clean
                ReconPlan.Stage.TEXTURE -> R.string.recon_stage_texture
                null -> R.string.recon_notification_starting
            }
            val base = context.getString(name)
            return if (s.steps > 0) context.getString(R.string.recon_stage_steps, base, s.step, s.steps) else base
        }
    }
}
