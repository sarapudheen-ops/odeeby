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
        createChannel()
        val text = AdapterNotificationText.describe(connections.adapter.state.value)
        // API 34+ requires the type to be passed at call time as well as
        // declared in the manifest.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, buildNotification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification(text))
        }
        watcher = scope.launch { watchConnection() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The screens own connecting and disconnecting. A DISCONNECT intent
        // just closes the shared link; the watcher then stops the service.
        if (intent?.action == ACTION_DISCONNECT) scope.launch { connections.disconnect() }
        return START_NOT_STICKY
    }

    /**
     * Mirrors the shared connection into the notification, and stops the
     * service once the link goes down so it never lingers as a stray
     * foreground notification.
     */
    private suspend fun watchConnection() {
        // The service can be started a moment before the link reports
        // CONNECTED, so it only stops after it has seen a live connection.
        var seenLive = connections.adapter.state.value.link != LinkState.DISCONNECTED
        connections.adapter.state.collect { state ->
            notify(AdapterNotificationText.describe(state))
            if (state.link != LinkState.DISCONNECTED) seenLive = true
            if (state.link == LinkState.DISCONNECTED && seenLive) stopSelf()
        }
    }

    override fun onDestroy() {
        // The service does not own the link, so it must not close it here:
        // the user may still be reading the car in an open screen.
        watcher?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notify(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification(text))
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

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val disconnect = PendingIntent.getService(
            this,
            1,
            disconnectIntent(this),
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

        /**
         * Starts the foreground service that keeps the link alive. Call it after
         * a connection opens; calling it again is harmless because the service
         * only observes the shared connection.
         */
        fun startIntent(context: Context): Intent = Intent(context, AdapterService::class.java)

        fun disconnectIntent(context: Context): Intent =
            Intent(context, AdapterService::class.java).setAction(ACTION_DISCONNECT)
    }
}
