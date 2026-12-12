package com.tomone.companion.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.tomone.companion.BuildConfig
import com.tomone.companion.MainActivity
import com.tomone.companion.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 进程级共享投屏引擎单例：防止切后台 / 屏幕旋转 / Activity 重建时 ViewModel.onCleared() 误杀正在进行的视频或流动弹幕投屏！
 */
object CastEngineHolder {
    @Volatile
    private var instance: TomVideoCaster? = null

    fun get(context: Context): TomVideoCaster {
        return instance ?: synchronized(this) {
            instance ?: TomVideoCaster(context.applicationContext).also { instance = it }
        }
    }
}

/**
 * Android 前台投屏保活服务（mediaPlayback）：
 *  - 投屏视频 / 流动弹幕期间自动挂起状态栏通知（支持通知栏直接「暂停/继续」与「停止投屏」）；
 *  - 同步持有 PARTIAL_WAKE_LOCK + 低延迟 WifiLock，防止 ColorOS/MIUI/HarmonyOS 切后台或锁屏墓碑冻结 TCP :8081；
 *  - 投屏结束/停止后立即释放所有锁并自动退出服务，待机零耗电！
 */
class TomCastForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastTitle: String = ""
    private var lastPaused: Boolean = false
    private var lastSessionId: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val caster = CastEngineHolder.get(applicationContext)
        val st = caster.state.value
        val requestedId = intent?.getLongExtra(EXTRA_SESSION_ID, 0L) ?: 0L
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE, ACTION_STOP_CAST -> {
                // A pending notification action from an old session cannot affect its replacement.
                if (st.active && requestedId == st.sessionId) {
                    if (intent.action == ACTION_STOP_CAST) caster.stop(requestedId)
                    else caster.togglePause(requestedId)
                }
                if (!caster.state.value.active) endService()
                return START_NOT_STICKY
            }
        }

        lastTitle = st.title.ifBlank { intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "汤姆猫投屏" } }
        lastPaused = st.paused
        lastSessionId = st.sessionId
        val notif = buildNotification(lastTitle, lastPaused)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            endService()
            return START_NOT_STICKY
        }

        // A failed worker can reach inactive before Android delivers onStartCommand.
        if (!caster.state.value.active) {
            endService()
            return START_NOT_STICKY
        }
        acquireLocks()
        startObservingCaster()
        return START_NOT_STICKY
    }

    private fun startObservingCaster() {
        if (observeJob?.isActive == true) return
        val caster = CastEngineHolder.get(applicationContext)
        observeJob = serviceScope.launch {
            caster.state.collectLatest { st ->
                if (st.active) {
                    val t = st.title.ifBlank { "汤姆猫投屏" }
                    if (t != lastTitle || st.paused != lastPaused || st.sessionId != lastSessionId) {
                        lastSessionId = st.sessionId
                        lastTitle = t
                        lastPaused = st.paused
                        updateNotification(t, st.paused)
                    }
                } else if (!caster.state.value.active) {
                    endService()
                }
            }
        }
    }

    private fun endService() {
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TomOneCompanion:CastWakeLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                // 4-hour safety cap so a lock can never leak indefinitely
                wakeLock?.acquire(4 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {
        }
        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "TomOneCompanion:CastWifiLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "汤姆猫后台投屏保活",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "切后台或锁屏时保持视频与流动弹幕持续推流"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun updateNotification(title: String, paused: Boolean) {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIF_ID, buildNotification(title, paused))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(title: String, paused: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val pauseIntent = Intent(this, TomCastForegroundService::class.java).apply {
            action = ACTION_TOGGLE_PAUSE
            putExtra(EXTRA_SESSION_ID, lastSessionId)
        }
        val pausePi = PendingIntent.getService(
            this,
            lastSessionId.toInt(),
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, TomCastForegroundService::class.java).apply {
            action = ACTION_STOP_CAST
            putExtra(EXTRA_SESSION_ID, lastSessionId)
        }
        val stopPi = PendingIntent.getService(
            this,
            lastSessionId.toInt(),
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val statusLine = if (paused) "已暂停 · 后台保活中（点击返回控制）" else "正在向汤姆猫双眼推流 · 后台/锁屏保活中"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(statusLine)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPi)
            .addAction(0, if (paused) "继续" else "暂停", pausePi)
            .addAction(0, "停止投屏", stopPi)
            .build()
    }

    override fun onDestroy() {
        observeJob?.cancel()
        serviceScope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "tom_cast_keepalive"
        private const val NOTIF_ID = 2701
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SESSION_ID = "cast_session_id"
        private const val ACTION_TOGGLE_PAUSE = BuildConfig.APPLICATION_ID + ".action.TOGGLE_PAUSE"
        private const val ACTION_STOP_CAST = BuildConfig.APPLICATION_ID + ".action.STOP_CAST"

        fun start(context: Context, title: String) {
            try {
                val intent = Intent(context.applicationContext, TomCastForegroundService::class.java).apply {
                    putExtra(EXTRA_TITLE, title)
                }
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (_: Exception) {
                // Safe fallback if system temporarily disallows background FGS start
            }
        }

        fun stop(context: Context) {
            CastEngineHolder.get(context).stop()
        }
    }
}
