package com.feiji.bulletnotes.data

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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.feiji.bulletnotes.MainActivity
import com.feiji.bulletnotes.R
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 长视频压缩前台进度服务：
 * - 仅在视频转码耗时较长时自动拉起，防止切去其他应用或锁屏期间被系统后台查杀；
 * - 通知栏静默展示压缩进度并提供「取消」按钮，转码结束或取消后立即销毁零常驻；
 * - 兼容 Android 14/15 dataSync 前台服务类型与 onTimeout 优雅退出。
 */
class VideoImportForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "feiji_video_import_channel"
        private const val NOTIFICATION_ID = 4109
        private const val ACTION_START_OR_UPDATE = "com.feiji.bulletnotes.action.VIDEO_IMPORT_UPDATE"
        private const val ACTION_CANCEL = "com.feiji.bulletnotes.action.VIDEO_IMPORT_CANCEL"
        private const val ACTION_STOP = "com.feiji.bulletnotes.action.VIDEO_IMPORT_STOP"
        private const val EXTRA_PROGRESS = "extra_progress"

        private val serviceActive = AtomicBoolean(false)
        @Volatile
        private var activeCancelCallback: (() -> Unit)? = null
        @Volatile
        private var lastProgress: Int = 0
        @Volatile
        private var lastNotifyAtMs: Long = 0L

        fun setActiveCancelCallback(callback: (() -> Unit)?) {
            activeCancelCallback = callback
        }

        fun start(context: Context, initialProgress: Int) {
            val pct = initialProgress.coerceIn(0, 100)
            lastProgress = pct
            lastNotifyAtMs = System.currentTimeMillis()
            serviceActive.set(true)
            val intent = Intent(context.applicationContext, VideoImportForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_PROGRESS, pct)
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }.onFailure {
                // 若应用已退后台导致 Android 12+ 禁止新拉起前台服务，安全降级不崩溃（WakeLock 仍继续保活）
                serviceActive.set(false)
            }
        }

        fun updateProgress(context: Context, progress: Int) {
            if (!serviceActive.get()) return
            val pct = progress.coerceIn(0, 100)
            val now = System.currentTimeMillis()
            if (pct < 100 && kotlin.math.abs(pct - lastProgress) < 2 && now - lastNotifyAtMs < 600L) {
                return
            }
            lastProgress = pct
            lastNotifyAtMs = now
            runCatching {
                val manager = context.applicationContext.getSystemService(NotificationManager::class.java)
                manager?.notify(NOTIFICATION_ID, buildNotificationStatic(context.applicationContext, pct))
            }
        }

        fun stop(context: Context) {
            val wasActive = serviceActive.getAndSet(false)
            lastProgress = 0
            lastNotifyAtMs = 0L
            if (!wasActive) return
            val app = context.applicationContext
            runCatching {
                app.stopService(Intent(app, VideoImportForegroundService::class.java))
            }
            runCatching {
                val manager = app.getSystemService(NotificationManager::class.java)
                manager?.cancel(NOTIFICATION_ID)
            }
        }

        private fun buildNotificationStatic(context: Context, progress: Int): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                41090,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val cancelIntent = Intent(context, VideoImportForegroundService::class.java).apply {
                action = ACTION_CANCEL
            }
            val cancelPending = PendingIntent.getService(
                context,
                41091,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val clamped = progress.coerceIn(0, 100)
            val statusText = if (clamped >= 95) {
                "正在保存视频与封面…"
            } else {
                "进度 $clamped% · 可切后台等待完成"
            }

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("飞记 · 正在压缩视频")
                .setContentText(statusText)
                .setProgress(100, clamped, clamped <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(openPending)
                .addAction(0, "取消", cancelPending)
                .build()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()

        when (intent?.action) {
            ACTION_CANCEL -> {
                val callback = activeCancelCallback
                activeCancelCallback = null
                serviceActive.set(false)
                stopForegroundCompat()
                stopSelf()
                runCatching { callback?.invoke() }
                return START_NOT_STICKY
            }

            ACTION_STOP -> {
                serviceActive.set(false)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            else -> {
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, lastProgress) ?: lastProgress
                val notification = buildNotificationStatic(this, progress)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                if (!serviceActive.get()) {
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 dataSync 前台服务超限回调：优雅结束前台状态，避免系统抛 RemoteServiceException
        serviceActive.set(false)
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        serviceActive.set(false)
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "视频压缩进度",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "导入长视频时保持后台稳定压缩并展示进度"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
    }
}
