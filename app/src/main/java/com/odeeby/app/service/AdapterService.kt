package com.odeeby.app.service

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
import com.odeeby.app.MainActivity
import com.odeeby.app.OdeebyApp
import com.odeeby.app.adapter.AdapterConnectionManager
import com.odeeby.core.obd.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * Keeps the adapter link alive while the mechanic walks around the car.
 *
 * The service owns no protocol logic and never opens a link itself: it watches
 * the one shared [AdapterConnectionManager] the screens already use, so
 * starting it cannot close and reopen a working connection. It is started when
 * a connection opens and stops itself when the connection closes.
 */
class AdapterService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var connections: AdapterConnectionManager
    private var watcher: Job? = null

    override fun onCreate() {
        super.onCreate()
        connections = (application as OdeebyApp).connections
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requested = intent?.getLongExtra(EXTRA_SESSION, -1) ?: -1
        val current = connections.adapter.currentSession?.id
        if (intent?.action == ACTION_DISCONNECT && requested == current) {
            scope.launch {
                connections.disconnect(requested)
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        // A late start/disconnect intent must not stop a newer foreground link.
        val sessionId = current ?: requested
        watcher?.cancel()
        try {
            createChannel()
            val text = AdapterNotificationText.describe(connections.adapter.state.value)
            val notification = buildNotification(text, sessionId)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            watcher = scope.launch { watchConnection(sessionId, startId) }
        } catch (_: RuntimeException) {
            connections.adapter.reportBackgroundFailure(sessionId)
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    private suspend fun watchConnection(sessionId: Long, startId: Int) {
        // StateFlow immediately supplies its current value, including a link
        // which already ended before the service was scheduled.
        connections.adapter.state.takeWhile { state ->
            state.sessionId == sessionId && state.link == LinkState.CONNECTED
        }.collect { state ->
            try {
                notify(AdapterNotificationText.describe(state), sessionId)
            } catch (_: SecurityException) {
                connections.adapter.reportBackgroundFailure(sessionId)
            }
        }
        stopSelfResult(startId)
    }

    override fun onDestroy() {
        // The service does not own the link, so it must not close it here:
        // the user may still be reading the car in an open screen.
        watcher?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notify(text: String, sessionId: Long) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification(text, sessionId))
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Adapter connection",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows that Odeeby is talking to the vLinker adapter."
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String, sessionId: Long): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val disconnect = PendingIntent.getService(
            this,
            sessionId.toInt(),
            startIntent(this, sessionId).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Odeeby adapter")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Disconnect", disconnect)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "adapter"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_DISCONNECT = "com.odeeby.app.DISCONNECT"

        private const val EXTRA_SESSION = "sessionId"

        fun startIntent(context: Context, sessionId: Long): Intent =
            Intent(context, AdapterService::class.java).putExtra(EXTRA_SESSION, sessionId)
    }
}
