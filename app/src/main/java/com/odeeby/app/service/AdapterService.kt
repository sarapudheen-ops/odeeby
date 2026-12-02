package com.odeeby.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.odeeby.app.MainActivity
import com.odeeby.app.OdeebyApp
import com.odeeby.app.adapter.AdapterConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the adapter link alive while the mechanic walks around the car.
 *
 * The service owns no protocol logic. It exists so Android does not freeze or
 * kill the Bluetooth link when the screen is off. It is started only when the
 * user connects, and stopped when they disconnect or leave the app.
 */
class AdapterService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var connections: AdapterConnectionManager

    override fun onCreate() {
        super.onCreate()
        connections = (application as OdeebyApp).connections
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Waiting for the adapter"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val address = intent.getStringExtra(EXTRA_ADDRESS)
                val name = intent.getStringExtra(EXTRA_NAME) ?: "vLinker"
                val transport = intent.getStringExtra(EXTRA_TRANSPORT)
                if (address != null && transport != null) {
                    scope.launch {
                        val ok = connections.connect(
                            address = address,
                            name = name,
                            transport = runCatching {
                                com.odeeby.core.obd.Transport.valueOf(transport)
                            }.getOrDefault(com.odeeby.core.obd.Transport.SPP),
                        )
                        val volts = connections.adapter.state.value.voltage?.let { "%.1f V".format(it) }
                        notify(
                            when {
                                !ok -> "Adapter not connected"
                                volts != null -> "Adapter ready · $volts"
                                else -> "Adapter ready"
                            },
                        )
                    }
                }
            }
            ACTION_DISCONNECT -> {
                scope.launch {
                    connections.disconnect()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.launch { connections.disconnect() }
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
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Odeeby adapter")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "adapter"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_CONNECT = "com.odeeby.app.CONNECT"
        private const val ACTION_DISCONNECT = "com.odeeby.app.DISCONNECT"
        private const val EXTRA_ADDRESS = "address"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_TRANSPORT = "transport"

        fun connectIntent(context: Context, address: String, name: String, transport: String): Intent =
            Intent(context, AdapterService::class.java)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_ADDRESS, address)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_TRANSPORT, transport)

        fun disconnectIntent(context: Context): Intent =
            Intent(context, AdapterService::class.java).setAction(ACTION_DISCONNECT)
    }
}
