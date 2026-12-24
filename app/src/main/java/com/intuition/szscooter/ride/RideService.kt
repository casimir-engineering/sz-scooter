package com.intuition.szscooter.ride

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.util.Log
import com.intuition.szscooter.App
import com.intuition.szscooter.LinkState
import com.intuition.szscooter.MainActivity
import com.intuition.szscooter.R
import kotlin.math.roundToInt

/** Keeps the app going while a ride runs, the floating window is open or an export is written. The work itself is in [RideController]. */
class RideService : Service() {
    private lateinit var controller: RideController
    private val notices by lazy { getSystemService(NotificationManager::class.java) }
    private var shown: String? = null
    private var types = 0

    internal var inForeground = false
        private set

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        controller = (application as App).controller as RideController
        notices.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.ride_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_END) controller.endRide()
        if (!controller.serviceWanted) {
            finish()
            return START_NOT_STICKY
        }
        goForeground()
        if (!inForeground) {
            // Not allowed from here. The ride is kept, and goes on when the app is opened: ask for that.
            if (controller.riding) notices.notify(PAUSED_ID, paused())
            stopSelf()
            return START_NOT_STICKY
        }
        notices.cancel(PAUSED_ID)
        controller.attach(this)
        return if (controller.riding) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        inForeground = false
        controller.detach(this)
        super.onDestroy()
    }

    /** Also called again when a permission was granted, to take in what it allows. */
    internal fun goForeground() {
        val held = heldTypes(this)
        if (inForeground && held == types) return
        // Restarted in the background, the location part is refused; the battery part may still be allowed.
        val attempts = listOf(held, held and ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        for (type in attempts.distinct()) {
            if (type == 0) continue
            try {
                startForeground(NOTICE_ID, notice(), type)
                inForeground = true
                types = type
                return
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Not allowed in the foreground now: $e")
            } catch (e: SecurityException) {
                Log.w(TAG, "Not allowed in the foreground with type $type: $e")
            }
        }
    }

    internal fun finish() {
        inForeground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    internal fun refreshNotice() {
        if (!inForeground || text() == shown) return
        notices.notify(NOTICE_ID, notice())
    }

    private fun text(): String {
        if (!controller.riding) return getString(if (controller.exporting) R.string.ride_exporting else R.string.ride_floating)
        val state = controller.live.engine
        val km = getString(R.string.ride_km, state.ride?.km ?: 0f)
        val percent = state.battery?.percent?.takeIf { controller.live.link == LinkState.CONNECTED } ?: return getString(R.string.ride_notice, km)
        return getString(R.string.ride_notice_battery, km, percent.roundToInt())
    }

    private fun open() = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun paused() = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_ride_notice)
        .setContentTitle(getString(R.string.ride_paused))
        .setContentText(getString(R.string.ride_paused_hint))
        .setContentIntent(open())
        .setAutoCancel(true)
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .build()

    private fun notice(): Notification {
        val text = text()
        shown = text
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_ride_notice)
            .setContentTitle(text)
            .setContentIntent(open())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (controller.riding) {
            val end = PendingIntent.getService(
                this, 1, Intent(this, RideService::class.java).setAction(ACTION_END), PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(Notification.Action.Builder(null, getString(R.string.ride_end), end).build())
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "SzScooterService"
        private const val CHANNEL = "ride"
        private const val NOTICE_ID = 1
        private const val PAUSED_ID = 2
        private const val ACTION_END = "com.intuition.szscooter.END_RIDE"

        /** Android asks for at least one of the two permissions behind the service. */
        internal fun canRun(context: Context) = heldTypes(context) != 0

        private fun heldTypes(context: Context): Int {
            fun held(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            var types = 0
            if (held(Manifest.permission.ACCESS_FINE_LOCATION)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            if (held(Manifest.permission.BLUETOOTH_CONNECT)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            return types
        }
    }
}
