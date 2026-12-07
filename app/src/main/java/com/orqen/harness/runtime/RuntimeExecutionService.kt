package com.orqen.harness.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.orqen.harness.MainActivity
import com.orqen.harness.R
import com.orqen.harness.data.FileCheckpointStorage
import com.orqen.harness.data.TaskCheckpointStore
import com.orqen.harness.ui.AppStrings
import java.io.File

internal object RuntimeTaskController {
    @Volatile var stopAction: (() -> Unit)? = null

    fun requestStop() {
        stopAction?.invoke()
    }
}

class RuntimeExecutionService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    // Resolved lazily: string resources are not reachable before the Service is attached.
    private var projectNameOverride: String? = null
    private var notificationTitleOverride: String? = null
    private val projectName: String
        get() = projectNameOverride ?: AppStrings.get(this, R.string.rt_exec_default_project)
    private val notificationTitle: String
        get() = notificationTitleOverride ?: AppStrings.get(this, R.string.rt_exec_default_title)
    private var canStop: Boolean = true
    private var taskRunning: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Timestamp of the last progress notification, used to throttle the flood of updates. */
    private var lastProgressNotificationAt: Long = 0L
    private var pendingProgressDetail: String? = null
    private var progressFlushScheduled: Boolean = false

    /**
     * Re-arms the wake lock before the platform drops it.
     *
     * A wake lock acquired with a timeout expires silently. Without renewal, a task that runs
     * longer than the timeout loses the CPU as soon as the screen turns off, the model stream
     * stalls and the run looks like it stopped by itself. Renewing keeps long jobs alive.
     */
    private val wakeLockRenewal = object : Runnable {
        override fun run() {
            if (!taskRunning) return
            renewWakeLock()
            mainHandler.postDelayed(this, WAKE_LOCK_RENEW_INTERVAL_MS)
        }
    }

    /** Writes the deferred progress text once the throttle window has passed. */
    private val progressFlush = object : Runnable {
        override fun run() {
            progressFlushScheduled = false
            val detail = pendingProgressDetail ?: return
            pendingProgressDetail = null
            lastProgressNotificationAt = SystemClock.elapsedRealtime()
            runCatching {
                getSystemService(NotificationManager::class.java).notify(
                    RUNNING_NOTIFICATION_ID,
                    runningNotification(detail, includeStop = canStop),
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            // Restarted by the system after the process was reclaimed. Nothing is running in this
            // fresh process, but a task may still be unfinished on disk — so the restart is
            // answered from persistent state instead of a blind stopSelf() that hides the work.
            taskRunning = false
            val pending = pendingTaskLabel()
            if (pending != null) {
                notifyPendingRecovery(pending)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        intent.getStringExtra(EXTRA_PROJECT_NAME)?.takeIf(String::isNotBlank)?.let { projectNameOverride = it }
        intent.getStringExtra(EXTRA_TITLE)?.takeIf(String::isNotBlank)?.let { notificationTitleOverride = it }
        if (intent.hasExtra(EXTRA_CAN_STOP)) canStop = intent.getBooleanExtra(EXTRA_CAN_STOP, true)
        when (intent.action ?: ACTION_START) {
            ACTION_STOP -> {
                RuntimeTaskController.requestStop()
                getSystemService(NotificationManager::class.java).notify(
                    RUNNING_NOTIFICATION_ID,
                    runningNotification(AppStrings.get(this, R.string.rt_exec_stopping), includeStop = false),
                )
            }
            ACTION_PROGRESS -> {
                // Live step updates only matter while a task is actually running.
                if (!taskRunning) return START_NOT_STICKY
                val detail = intent.getStringExtra(EXTRA_DETAIL)?.takeIf { it.isNotBlank() }
                    ?: AppStrings.get(this, R.string.rt_exec_working_in, projectName)
                pushProgressNotification(detail)
            }
            ACTION_COMPLETE -> finishTask(
                title = AppStrings.get(this, R.string.rt_exec_task_completed),
                detail = intent.getStringExtra(EXTRA_DETAIL) ?: AppStrings.get(this, R.string.rt_exec_finished_in, projectName),
                failed = false,
            )
            ACTION_FAILED -> {
                // A continuation in flight means the task is not over: keep the progress
                // notification instead of flashing a failure the supervisor will erase.
                val reason = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
                if (AgentRunHost.plansToResume(reason)) {
                    taskRunning = true
                    return START_STICKY
                }
                finishTask(
                    title = AppStrings.get(this, R.string.rt_exec_task_attention),
                    detail = intent.getStringExtra(EXTRA_DETAIL) ?: AppStrings.get(this, R.string.rt_exec_could_not_finish),
                    failed = true,
                )
            }
            ACTION_CANCELLED -> {
                taskRunning = false
                stopWakeLockRenewal()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> {
                taskRunning = true
                val detail = intent.getStringExtra(EXTRA_DETAIL)?.takeIf(String::isNotBlank)
                    ?: AppStrings.get(this, R.string.rt_exec_working_in, projectName)
                startForeground(
                    RUNNING_NOTIFICATION_ID,
                    runningNotification(detail, includeStop = canStop),
                )
                acquireWakeLock()
                scheduleWakeLockRenewal()
            }
        }
        // While a task runs the service is sticky, so a system kill restarts it instead of
        // silently dropping the foreground state. The null-intent branch above stops it again
        // when nothing is actually running.
        return if (taskRunning) START_STICKY else START_NOT_STICKY
    }

    /**
     * Rate-limits progress notifications.
     *
     * A busy session emits many steps per second; posting each one wakes the notification
     * shade repeatedly, wastes battery and makes the panel stutter. The latest text is kept
     * and written once the window has elapsed, so nothing important is lost.
     */
    private fun pushProgressNotification(detail: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastProgressNotificationAt >= PROGRESS_NOTIFICATION_INTERVAL_MS) {
            lastProgressNotificationAt = now
            pendingProgressDetail = null
            runCatching {
                getSystemService(NotificationManager::class.java).notify(
                    RUNNING_NOTIFICATION_ID,
                    runningNotification(detail, includeStop = canStop),
                )
            }
            return
        }
        pendingProgressDetail = detail
        if (progressFlushScheduled) return
        progressFlushScheduled = true
        mainHandler.postDelayed(
            progressFlush,
            (PROGRESS_NOTIFICATION_INTERVAL_MS - (now - lastProgressNotificationAt)).coerceAtLeast(0L),
        )
    }

    private fun scheduleWakeLockRenewal() {
        mainHandler.removeCallbacks(wakeLockRenewal)
        if (!taskRunning) return
        mainHandler.postDelayed(wakeLockRenewal, WAKE_LOCK_RENEW_INTERVAL_MS)
    }

    private fun stopWakeLockRenewal() {
        mainHandler.removeCallbacks(wakeLockRenewal)
        mainHandler.removeCallbacks(progressFlush)
        progressFlushScheduled = false
        pendingProgressDetail = null
    }

    private fun runningNotification(detail: String, includeStop: Boolean): android.app.Notification {
        val builder = NotificationCompat.Builder(this, RUNNING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(notificationTitle)
            .setContentText(detail)
            .setContentIntent(openAppIntent())
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (includeStop) {
            val stopIntent = PendingIntent.getService(
                this,
                2,
                Intent(this, RuntimeExecutionService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, AppStrings.get(this, R.string.rt_exec_stop_task), stopIntent)
        }
        return builder.build()
    }

    /**
     * Describes an unfinished task left on disk, or `null` when there is nothing to recover.
     *
     * The service cannot resume an agent on its own — the runtime host lives in the app process
     * and needs the screen to rebuild the request — but it can tell "a task is waiting" from
     * "nothing was running", which is the difference between a restart that silently drops work
     * and one that tells the user to reopen the app.
     */
    private fun pendingTaskLabel(): String? = runCatching {
        val store = TaskCheckpointStore(FileCheckpointStorage(File(filesDir, CHECKPOINT_DIR)))
        store.loadAll().firstOrNull { !it.phase.terminal }?.let { checkpoint ->
            val name = checkpoint.gitBranch?.takeIf { it.isNotBlank() }
            listOfNotNull(checkpoint.phase.id, name).joinToString(" · ")
        }
    }.getOrNull()

    /** Surfaces a recoverable task after a system restart, so the user can reopen and continue. */
    private fun notifyPendingRecovery(label: String) {
        runCatching {
            val notification = NotificationCompat.Builder(this, RESULT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(AppStrings.get(this, R.string.rt_exec_recovery_pending_title))
                .setContentText(AppStrings.get(this, R.string.rt_exec_recovery_pending_detail, label))
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(AppStrings.get(this, R.string.rt_exec_recovery_pending_detail, label)),
                )
                .setContentIntent(openAppIntent())
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            getSystemService(NotificationManager::class.java).notify(RESULT_NOTIFICATION_ID, notification)
        }
    }

    private fun finishTask(title: String, detail: String, failed: Boolean) {
        taskRunning = false
        stopWakeLockRenewal()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        val notification = NotificationCompat.Builder(this, RESULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setCategory(if (failed) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        getSystemService(NotificationManager::class.java).notify(RESULT_NOTIFICATION_ID, notification)
        stopSelf()
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        1,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun acquireWakeLock() {
        acquireWifiLock()
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "com.orqen.harness:active-coding-task")
            .apply {
                // Not reference counted: a renewal re-acquires the same single lock instead of
                // stacking counts that a single release could never clear.
                setReferenceCounted(false)
                acquire(MAX_WAKE_LOCK_MS)
            }
    }

    /** Re-takes the CPU lock when the previous timeout lapsed, so a long task keeps running. */
    private fun renewWakeLock() {
        if (!taskRunning) return
        if (wakeLock?.isHeld != true) {
            wakeLock = null
            acquireWakeLock()
        } else {
            acquireWifiLock()
        }
    }

    /**
     * Many phones power Wi-Fi down shortly after the screen turns off, which cuts long model
     * streams mid-task (#57, #89). Hold a Wi-Fi lock only while a coding task runs.
     */
    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        wifiLock = runCatching {
            val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
            @Suppress("DEPRECATION")
            val mode = if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
            } else {
                android.net.wifi.WifiManager.WIFI_MODE_FULL
            }
            wifi?.createWifiLock(mode, "com.orqen.harness:active-coding-task")
                ?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
    }

    private fun releaseWakeLock() {
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        stopWakeLockRenewal()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.orqen.harness.START_RUNTIME"
        const val ACTION_STOP = "com.orqen.harness.STOP_RUNTIME"
        const val ACTION_PROGRESS = "com.orqen.harness.PROGRESS_RUNTIME"
        const val ACTION_COMPLETE = "com.orqen.harness.COMPLETE_RUNTIME"
        const val ACTION_FAILED = "com.orqen.harness.FAIL_RUNTIME"
        const val ACTION_CANCELLED = "com.orqen.harness.CANCEL_RUNTIME"
        const val EXTRA_PROJECT_NAME = "project_name"
        const val EXTRA_DETAIL = "detail"
        const val EXTRA_TITLE = "title"
        const val EXTRA_CAN_STOP = "can_stop"

        private const val RUNNING_CHANNEL_ID = "runtime"
        private const val RESULT_CHANNEL_ID = "task-results"
        private const val RUNNING_NOTIFICATION_ID = 41
        private const val RESULT_NOTIFICATION_ID = 42
        private const val MAX_WAKE_LOCK_MS = 90 * 60 * 1_000L

        /**
         * How often the wake lock is renewed. Comfortably below [MAX_WAKE_LOCK_MS] so the lock
         * is always re-taken before the platform drops it.
         */
        private const val WAKE_LOCK_RENEW_INTERVAL_MS = 30 * 60 * 1_000L

        /** Minimum gap between progress notification writes; changes are coalesced. */
        private const val PROGRESS_NOTIFICATION_INTERVAL_MS = 750L

        /** Directory of the per-task checkpoints, shared with the view model's store. */
        private const val CHECKPOINT_DIR = "task-checkpoints"

        fun ensureNotificationChannels(context: android.content.Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    RUNNING_CHANNEL_ID,
                    AppStrings.get(context, R.string.rt_exec_channel_running),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = AppStrings.get(context, R.string.rt_exec_channel_running_description)
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    RESULT_CHANNEL_ID,
                    AppStrings.get(context, R.string.rt_exec_channel_results),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = AppStrings.get(context, R.string.rt_exec_channel_results_description)
                },
            )
        }
    }
}
