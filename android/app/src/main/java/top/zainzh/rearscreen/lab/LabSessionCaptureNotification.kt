package top.zainzh.rearscreen.lab

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Owns the ongoing capture notification and the dynamically registered one-tap stop action. */
class LabSessionCaptureNotification(
    context: Context,
    private val stopCapture: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val notificationManager = NotificationManagerCompat.from(appContext)
    private var startedAtMs: Long? = null
    private var receiverRegistered = false

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_STOP_CAPTURE) {
                stopCapture()
                hide()
            }
        }
    }

    /** Call while RECORDING; subsequent elapsed/remaining updates are posted once per second. */
    fun showRecording(state: LabSessionCaptureState.RECORDING) {
        if (startedAtMs != state.startedAtMs) {
            stopUpdates()
            startedAtMs = state.startedAtMs
        }
        ensureChannel()
        registerStopReceiver()
        show(state.elapsedMs, state.remainingMs)
        handler.removeCallbacks(updateNotification)
        handler.postDelayed(updateNotification, UPDATE_INTERVAL_MS)
    }

    /** Removes the active reminder and unregisters its stop action after completion or cancellation. */
    fun hide() {
        startedAtMs = null
        stopUpdates()
        if (receiverRegistered) {
            appContext.unregisterReceiver(stopReceiver)
            receiverRegistered = false
        }
        notificationManager.cancel(NOTIFICATION_ID)
    }

    private val updateNotification = object : Runnable {
        override fun run() {
            val start = startedAtMs ?: return
            val elapsed = (clock() - start).coerceIn(0, LabSessionCaptureEngine.MAX_DURATION_MS)
            show(elapsed, LabSessionCaptureEngine.MAX_DURATION_MS - elapsed)
            if (elapsed < LabSessionCaptureEngine.MAX_DURATION_MS) handler.postDelayed(this, UPDATE_INTERVAL_MS)
        }
    }

    private fun show(elapsedMs: Long, remainingMs: Long) {
        val stopIntent = PendingIntent.getBroadcast(
            appContext,
            NOTIFICATION_ID,
            Intent(ACTION_STOP_CAPTURE).setPackage(appContext.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("正在录证")
            .setContentText("已录制 ${formatDuration(elapsedMs)} · 最多还可录制 ${formatDuration(remainingMs)}")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "停止录证", stopIntent)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = appContext.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "单次录证", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "显示录证时长并提供快捷停止操作" })
        }
    }

    private fun registerStopReceiver() {
        if (receiverRegistered) return
        ContextCompat.registerReceiver(
            appContext,
            stopReceiver,
            IntentFilter(ACTION_STOP_CAPTURE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private fun stopUpdates() { handler.removeCallbacks(updateNotification) }

    private fun formatDuration(durationMs: Long): String {
        val seconds = durationMs / 1000
        return "%d:%02d".format(seconds / 60, seconds % 60)
    }

    companion object {
        const val ACTION_STOP_CAPTURE = "top.zainzh.rearscreen.lab.action.STOP_SESSION_CAPTURE"
        private const val CHANNEL_ID = "lab_session_capture"
        private const val NOTIFICATION_ID = 4606
        private const val UPDATE_INTERVAL_MS = 1_000L
    }
}
