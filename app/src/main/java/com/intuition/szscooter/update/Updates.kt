package com.intuition.szscooter.update

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.intuition.szscooter.App
import com.intuition.szscooter.BuildConfig
import com.intuition.szscooter.MainActivity
import com.intuition.szscooter.R
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * New versions, the way SZ Chat gets them: once a day it asks for the signed description of the latest one, loads the
 * file, checks both and offers to install it. Android asks before it replaces the app. Never during a ride.
 */
object Updates {
    enum class Phase { UNKNOWN, CHECKING, CURRENT, AVAILABLE, LOADING, PAUSED, READY, NO_ANSWER, WRONG }

    data class State(val phase: Phase, val build: Int = 0, val version: String = "", val size: Long = 0, val notes: String = "", val share: Float = 0f)

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "updates") }
    private val prefs by lazy { app.getSharedPreferences("updates", Context.MODE_PRIVATE) }
    private val folder by lazy { File(app.filesDir, "updates").apply { mkdirs() } }
    private val notices by lazy { app.getSystemService(NotificationManager::class.java) }
    private val observers = ArrayList<() -> Unit>()

    @Volatile var state = State(Phase.UNKNOWN); private set
    @Volatile private var stopped = false
    /** A check is waiting or under way. */
    @Volatile private var busy = false

    /** Loading by itself, on Wi-Fi only: a map comes with the app, so a version is some megabytes. */
    var auto: Boolean
        get() = prefs.getBoolean("auto", true)
        set(on) { prefs.edit().putBoolean("auto", on).apply(); if (on && state.phase == Phase.AVAILABLE) check() }

    fun observe(observer: () -> Unit) { observers += observer }
    fun unobserve(observer: () -> Unit) { observers -= observer }

    private fun become(phase: Phase, release: Release? = null, share: Float = 0f) {
        state = State(phase, release?.build ?: 0, release?.version.orEmpty(), release?.size ?: 0, release?.notes.orEmpty(), share)
        main.post { observers.toList().forEach { it() } }
    }

    private fun apk(release: Release) = File(folder, "${release.build}.apk")
    private fun saved() = prefs.getString("feed", null)?.let(Release::parse)?.takeIf { it.build > BuildConfig.VERSION_CODE }

    fun start(context: Context) {
        app = context.applicationContext
        worker.execute {
            val known = try { saved() } catch (_: Untrusted) { null }
            keepOnly(known)
            if (known == null) {
                if (prefs.contains("feed")) { prefs.edit().remove("feed").remove("told").apply(); notices.cancel(NOTICE) }
                if (prefs.contains("checked")) become(Phase.CURRENT)
            } else become(if (good(known)) Phase.READY else Phase.AVAILABLE, known)
            val jobs = app.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(DAILY) == null) jobs.schedule(
                JobInfo.Builder(DAILY, ComponentName(app, UpdateJob::class.java)).setPeriodic(DAY)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }
    }

    private fun good(release: Release) = try { release.verify(app, apk(release)); true } catch (_: Exception) { apk(release).delete(); false }

    private fun keepOnly(release: Release?) {
        folder.listFiles()?.forEach { if (it.name.substringBefore('.') != release?.build?.toString()) it.delete() }
    }

    /** The app came to the front. Phones that hold back daily jobs still ask once a day this way. */
    fun foreground() = worker.execute {
        val age = System.currentTimeMillis() - prefs.getLong("checked", 0)
        val open = state.phase == Phase.AVAILABLE && auto && !metered()
        if (age !in 0 until DAY || open) work(load = false)
    }

    /** [load]: the rider asked for the file, so mobile data is fine too. */
    fun check(load: Boolean = false) {
        if (busy) return
        busy = true
        worker.execute { work(load) }
    }

    private fun metered() = app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    fun stop() { stopped = true }

    /** Runs on the worker. True when it is worth another try later. */
    internal fun work(load: Boolean): Boolean {
        busy = true
        stopped = false
        val before = state
        var next: Release? = null
        try {
            if (before.phase != Phase.READY) become(Phase.CHECKING)
            val old = try { saved() } catch (_: Untrusted) { null }
            val highest = prefs.getInt("highest", 0)
            val sources = Source.all()
            val (from, feed) = sources.firstGood { source ->
                val feed = source.feed()
                val release = Release.parse(feed)
                // An old description, or the same version with other contents, is no answer.
                if (highest > BuildConfig.VERSION_CODE && release.build < highest || old?.build == release.build && old.sha256 != release.sha256) throw Untrusted()
                source to feed
            }
            val release = Release.parse(feed)
            prefs.edit().putLong("checked", System.currentTimeMillis()).putInt("highest", maxOf(highest, release.build)).apply()
            if (release.build <= BuildConfig.VERSION_CODE) {
                prefs.edit().remove("feed").apply()
                keepOnly(null); notices.cancel(NOTICE)
                become(Phase.CURRENT)
                return false
            }
            next = release
            prefs.edit().putString("feed", feed).apply()
            keepOnly(release)
            if (!apk(release).exists()) {
                if (!load && (!auto || metered())) { become(Phase.AVAILABLE, release); return false }
                val part = File(folder, "${release.build}.part")
                become(Phase.LOADING, release, part.length().toFloat() / release.size)
                var told = 0L
                (listOf(from) + sources.filter { it !== from }).firstGood { source ->
                    try {
                        release.download(source, part, { !stopped }) { done ->
                            if (done - told > release.size / 100 || done == release.size) { told = done; become(Phase.LOADING, release, done.toFloat() / release.size) }
                        }
                        release.verify(app, part)
                    } catch (e: Untrusted) { part.delete(); told = 0; throw e }
                }
                if (!part.renameTo(apk(release))) throw IOException("could not keep the file")
            } else release.verify(app, apk(release))
            become(Phase.READY, release)
            tell(release)
            return false
        } catch (_: Stopped) {
            become(Phase.PAUSED, next)
        } catch (e: IOException) {
            Log.i(TAG, "No update: $e")
            state = before
            if (before.phase == Phase.READY) main.post { observers.toList().forEach { it() } }
            else become(if (next == null) Phase.NO_ANSWER else Phase.PAUSED, next ?: try { saved() } catch (_: Untrusted) { null })
            return true
        } catch (_: Untrusted) {
            Log.w(TAG, "The update could not be verified")
            next?.let { apk(it).delete() }
            // Without even a description it was no answer from us, but perhaps the login page of a Wi-Fi.
            become(if (next == null) Phase.NO_ANSWER else Phase.WRONG)
        } finally { busy = false }
        return false
    }

    private fun tell(release: Release) {
        if (prefs.getInt("told", 0) == release.build || !observers.isEmpty() || !notices.areNotificationsEnabled()) return
        notices.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.updates), NotificationManager.IMPORTANCE_LOW)
            .apply { setSound(null, null); enableVibration(false); setShowBadge(false) })
        val open = Intent(app, MainActivity::class.java).setAction(MainActivity.UPDATES)
        notices.notify(NOTICE, Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_ride_notice)
            .setContentTitle(app.getString(R.string.update_ready, release.version))
            .setContentText(app.getString(R.string.update_ready_hint))
            .setContentIntent(PendingIntent.getActivity(app, NOTICE, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true).setOnlyAlertOnce(true).build())
        prefs.edit().putInt("told", release.build).apply()
    }

    fun riding() = (app as App).controller.live.engine.ride != null

    /** Android shows its own question; before the first time it also asks to allow this app to install. */
    fun install(activity: Activity) {
        if (state.phase != Phase.READY || riding()) return
        worker.execute {
            val release = try { saved() } catch (_: Untrusted) { null }
            if (release == null || !good(release)) { become(Phase.WRONG); return@execute }
            main.post {
                if (activity.isFinishing || activity.isDestroyed || riding()) return@post
                val intent = if (!app.packageManager.canRequestPackageInstalls())
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                else Intent(Intent.ACTION_VIEW)
                    .setDataAndType(FileProvider.getUriForFile(app, "${app.packageName}.updates", apk(release)), "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try { activity.startActivity(intent) } catch (e: RuntimeException) { Log.w(TAG, "The installer did not open", e) }
            }
        }
    }

    internal fun inBackground(done: (Boolean) -> Unit) = worker.execute { val again = work(load = false); main.post { done(again) } }

    private const val TAG = "SzScooterUpdates"
    private const val DAILY = 7
    private const val NOTICE = 7
    private const val CHANNEL = "updates"
    private const val DAY = 86_400_000L
}

@SuppressLint("SpecifyJobSchedulerIdRange") // No other jobs here.
class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Updates.inBackground { again -> jobFinished(params, again) }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { Updates.stop(); return true }
}
