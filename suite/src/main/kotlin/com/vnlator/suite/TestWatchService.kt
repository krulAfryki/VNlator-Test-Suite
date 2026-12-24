package com.vnlator.suite

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.provider.Settings
import android.util.Log
import com.winlator.cmod.R
import java.io.File

/**
 * The watchdog of a test run, in its own process (":testwatch"): shows the progress with a Stop button and starts the
 * app again when it died in the middle of a run. Android allows that from the background only with "display over other
 * apps"; without it the notification asks for a tap.
 */
class TestWatchService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var store: RunStore
    private var restarts = 0
    private var lastRestart = 0L
    private var seenBeat = -1L
    private var seenAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = RunController.store(this)
        val channel = NotificationChannel(CHANNEL, getString(R.string.testlab_title), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION, notification(store.load(), false))
        if (intent?.action == ACTION_STOP) {
            // The running game (or the screen between games) sees this within seconds.
            store.requestStop()
            if (!appAlive()) {
                store.update { TestRun.stop(it, "stopped from the notification") }
                stopSelf()
                return START_NOT_STICKY
            }
        }
        handler.removeCallbacks(check)
        handler.postDelayed(check, INTERVAL_MS)
        return START_STICKY
    }

    private val check = object : Runnable {
        override fun run() {
            val state = store.load()
            if (state == null || !state.active) {
                stopSelf()
                return
            }
            // Measured in uptime: a sleeping phone is not a hanging app.
            val beat = store.lastBeat()
            if (beat != seenBeat) { seenBeat = beat; seenAt = SystemClock.uptimeMillis() }
            val action = Watch.decide(SystemClock.uptimeMillis() - seenAt, appAlive())
            if (action == Watch.Action.END_AND_START) {
                Log.w("TestLab", "the app no longer answers during a test run, ending it")
                store.markStalled()
                endApp()
                seenAt = SystemClock.uptimeMillis()
            }
            val dead = action != Watch.Action.NOTHING
            if (dead) restart()
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(state, dead))
            handler.postDelayed(this, INTERVAL_MS)
        }
    }

    private fun restart() {
        val now = System.currentTimeMillis()
        // Once every few minutes at most; an app that cannot start at all must not be started for ever.
        if (now - lastRestart < 3 * 60_000L || restarts >= 30 || !Settings.canDrawOverlays(this)) return
        lastRestart = now
        restarts++
        Log.w("TestLab", "the app is gone during a test run, starting it again")
        openIntent()?.let { startActivity(it) }
    }

    /** Every process of this app but this one: the app and the programs it started. */
    private fun endApp() {
        File("/proc").listFiles().orEmpty().forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            val uid = try { Os.stat(dir.path).st_uid } catch (e: ErrnoException) { return@forEach }
            if (uid == Process.myUid() && pid != Process.myPid()) Process.killProcess(pid)
        }
    }

    private fun openIntent(): Intent? =
        packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

    private fun appAlive(): Boolean =
        getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.processName == packageName }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        super.onDestroy()
    }

    private fun notification(state: RunState?, dead: Boolean): Notification {
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(this, 1, Intent(this, TestWatchService::class.java).setAction(ACTION_STOP), immutable)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ab_gear_0011)
            .setContentTitle(getString(R.string.testlab_title))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (state != null) {
            builder.setContentText(if (dead) getString(R.string.testlab_watch_tap)
                else getString(R.string.testlab_watch_progress, state.done, state.games.size))
            builder.setProgress(state.games.size, state.done, false)
        }
        openIntent()?.let { builder.setContentIntent(PendingIntent.getActivity(this, 2, it, immutable)) }
        builder.addAction(Notification.Action.Builder(null, getString(R.string.testlab_stop), stop).build())
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "testlab"
        private const val NOTIFICATION = 7301
        private const val ACTION_STOP = "com.vnlator.suite.STOP"
        private const val INTERVAL_MS = 30_000L

        fun start(context: Context) {
            val intent = Intent(context, TestWatchService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.w("TestLab", "no watchdog", e)
            }
        }

        fun stop(context: Context) { context.stopService(Intent(context, TestWatchService::class.java)) }
    }
}
