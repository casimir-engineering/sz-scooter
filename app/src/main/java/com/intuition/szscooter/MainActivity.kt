package com.intuition.szscooter

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PictureInPictureParams
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.Configuration
import android.graphics.Insets
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.provider.Settings
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.intuition.szscooter.bms.BmsFactory
import com.intuition.szscooter.ride.RideController
import com.intuition.szscooter.ui.*
import com.intuition.szscooter.update.Updates

/** The one window: it holds the open screens, asks for permissions, and shrinks into the floating window. */
class MainActivity : Activity(), Host {
    override lateinit var controller: Controller private set
    override lateinit var look: Look private set
    override lateinit var fmt: Fmt private set
    override lateinit var drafts: Bundle private set
    override val hiddenRides get() = Bin.rides

    private lateinit var stage: Stage
    private lateinit var parked: ParkedScreen
    /** Open pages over the main (or riding) screen, innermost last. */
    private val routes = ArrayList<String>()
    private var current: Screen? = null
    private var currentKey = ""
    private var bars = Insets.NONE
    private var keyboard = 0
    private var resumed = false
    /** How each permission step has to be put, once Android has given an answer. */
    private val modes = HashMap<String, StepScreen.Mode>()
    private var bar: View? = null
    private val hideBar = Runnable { dropBar() }
    /** The export whose place to be saved is being asked for. */
    private var asking: String? = null
    private val observer: (LiveState) -> Unit = { render(it) }

    @Suppress("DEPRECATION")
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        controller = Demo.controller(this) ?: (application as App).controller
        look = Look(this); fmt = Fmt(this)
        drafts = saved?.getBundle("drafts") ?: Bundle()
        saved?.getStringArrayList("routes")?.let { routes.addAll(it) }
        for (step in STEPS) saved?.getString("mode:$step")?.let { modes[step] = StepScreen.Mode.valueOf(it) }

        asking = saved?.getString("asking")

        // A ride under way goes straight on; so does the way to a new version.
        if (saved == null && !openAsked() && controller.live.engine.ride == null && Demo.opensAtChoice(this)) routes.add("vehicle")
        window.setDecorFitsSystemWindows(false)
        stage = Stage(look) { isInPictureInPictureMode }
        stage.setOnApplyWindowInsetsListener { _, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val k = i.getInsets(WindowInsets.Type.ime()).bottom
            if (!isInPictureInPictureMode && (b != bars || k != keyboard)) {
                bars = b; keyboard = k
                current?.insets(bars, keyboard); placeBar()
            }
            WindowInsets.CONSUMED
        }
        stage.isFocusableInTouchMode = true // so that a text box does not take the focus by itself
        stage.defaultFocusHighlightEnabled = false
        parked = ParkedScreen(this)
        parked.scroll = saved?.getParcelable<Parcelable>("scroll")
        setContentView(stage)
        // The floating window shrinks out of the sign, wherever scrolling or rotation has put it.
        stage.viewTreeObserver.addOnPreDrawListener(ViewTreeObserver.OnPreDrawListener { updateFloating(); true })
        render(controller.live)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBundle("drafts", drafts)
        out.putStringArrayList("routes", routes)
        out.putString("asking", asking)
        out.putParcelable("scroll", parked.scroll)
        modes.forEach { (step, mode) -> out.putString("mode:$step", mode.name) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (Demo.controller(this).let { it != null && it !== controller }) recreate()
        else { openAsked(); render(controller.live) }
    }

    /** From the notification about a new version. */
    private fun openAsked(): Boolean {
        val asked = intent.action == UPDATES
        if (asked && routes.lastOrNull() != "updates") routes.add("updates")
        intent.action = Intent.ACTION_MAIN
        return asked
    }

    override fun onStart() {
        super.onStart()
        (controller as? RideController)?.setVisible(true)
        controller.refresh()
        controller.observe(observer)
        current?.start()
        render(controller.live)
        Bin.onEmptied = { parked.loadRides() }
        Updates.foreground()
        if (Bin.left > 0) sayDeleted()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Back from the settings with the permission given: carry on where the rider was.
        step()?.let { (name, then) -> if (granted(name)) proceed(then) }
    }

    override fun onPause() { resumed = false; super.onPause() }

    /** Also reached by closing the floating window. The ride belongs to the controller and goes on. */
    override fun onStop() {
        current?.stop()
        controller.unobserve(observer)
        (controller as? RideController)?.setVisible(false)
        Bin.onEmptied = null
        dropBar()
        super.onStop()
    }

    override fun onDestroy() {
        current?.takeIf { it !== parked }?.close()
        parked.close()
        super.onDestroy()
    }

    // ---------- What is on screen ----------

    private fun render(s: LiveState) {
        stage.float.set(Reading(look, fmt, s))
        val riding = s.engine.ride != null
        // The scooter rode off before anything was chosen.
        if (riding) routes.remove("vehicle")
        if (s.vehicle != parked.vehicle) renewParked()
        val key = routes.lastOrNull() ?: if (riding) "riding" else "parked"
        if (key != currentKey) swap(key)
        if (!stage.floating || !isInPictureInPictureMode) current?.show(s)
        val keepOn = riding && !isInPictureInPictureMode
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (keepOn != (window.attributes.flags and flag != 0)) if (keepOn) window.addFlags(flag) else window.clearFlags(flag)
        floats = riding || s.link == LinkState.CONNECTED && key != "vehicle"
        updateFloating()
    }

    /** The main screen is made for one vehicle. */
    private fun renewParked() {
        val old = parked
        parked = ParkedScreen(this)
        if (current === old) currentKey = "" else old.close()
    }

    override fun choose(vehicle: Vehicle) {
        controller.choose(vehicle)
        routes.remove("vehicle")
        render(controller.live)
    }

    private fun swap(key: String) {
        current?.let { it.stop(); stage.pages.removeView(it.view); if (it !== parked) it.close(); Exports.forgetFinished() }
        currentKey = key
        val parts = key.split(':')
        val next = when (parts[0]) {
            "parked" -> parked
            "vehicle" -> VehicleScreen(this)
            "riding" -> RideScreen(this)
            "battery" -> BatteryScreen(this)
            "password" -> PasswordScreen(this)
            "chooser" -> ChooserScreen(this)
            "ride" -> OneRideScreen(this, parts[1].toLong())
            "map" -> MapScreen(this, parts.getOrNull(1)?.toLong())
            "directions" -> controller.parking?.let { DirectionsScreen(this, it, onFoot(it)) } ?: parked
            "updates" -> UpdateScreen(this)
            else -> StepScreen(this, parts[1], { ask(parts[1]) }, { skip(parts[1], parts[2]) })
                .apply { mode(modes[parts[1]] ?: StepScreen.Mode.ASK) }
        }
        current = next
        next.insets(bars, keyboard)
        stage.pages.addView(next.view, 0, FrameLayout.LayoutParams(-1, -1))
        next.start()
    }

    override fun open(route: String) {
        if (routes.lastOrNull() == route) return
        routes.add(route); render(controller.live)
    }

    override fun back() { routes.removeLastOrNull(); render(controller.live) }
    override fun home() { routes.clear(); render(controller.live) }

    @Deprecated("Deprecated in Java")
    @SuppressLint("GestureBackNavigation", "MissingSuperCall")
    override fun onBackPressed() {
        when {
            // Nothing is chosen yet: there is nothing behind it to go back to.
            currentKey == "vehicle" -> @Suppress("DEPRECATION") super.onBackPressed()
            routes.isNotEmpty() -> back()
            floats && enterFloating() -> {}
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ---------- The floating window ----------

    private var floats = false
    private var sentFloats: Boolean? = null
    private var sentRect: Rect? = null
    private val scratch = Rect()

    private fun params(rect: Rect?) = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(16, 9))
        .setAutoEnterEnabled(floats)
        .setSeamlessResizeEnabled(false)
        .setSourceRectHint(rect)
        .build()

    /** Tells Android ahead of time where to shrink from, because leaving the app floats it without asking us first. */
    private fun updateFloating() {
        if (stage.floating || isInPictureInPictureMode) {
            if (floats != sentFloats) { sentFloats = floats; setPictureInPictureParams(params(sentRect)) }
            return
        }
        val rect = current?.floatFrom(scratch)
        if (floats == sentFloats && rect == sentRect) return
        sentFloats = floats; sentRect = rect?.let { Rect(it) }
        setPictureInPictureParams(params(sentRect))
    }

    private fun enterFloating() = try { enterPictureInPictureMode(params(sentRect)) } catch (_: IllegalStateException) { false }

    override fun float() { enterFloating() }

    override fun onPictureInPictureModeChanged(inWindow: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(inWindow, config)
        if (inWindow) current?.stop() else current?.start()
        stage.requestLayout()
        render(controller.live)
    }

    // ---------- Permissions, one at a time, when they are needed ----------

    private fun has(p: String) = checkSelfPermission(p) == PERMISSION_GRANTED
    private fun granted(step: String) = when (step) {
        "nearby" -> has(BLUETOOTH_SCAN) && has(BLUETOOTH_CONNECT)
        "location" -> has(ACCESS_FINE_LOCATION)
        else -> Build.VERSION.SDK_INT < 33 || has(POST_NOTIFICATIONS)
    }
    private fun wanted(step: String) = when (step) {
        "nearby" -> arrayOf(BLUETOOTH_SCAN, BLUETOOTH_CONNECT)
        "location" -> arrayOf(ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        else -> arrayOf(POST_NOTIFICATIONS)
    }
    private fun step() = routes.lastOrNull()?.split(':')?.takeIf { it[0] == "step" }?.let { it[1] to it[2] }
    private val prefs get() = getSharedPreferences("ui", MODE_PRIVATE)

    override fun findBattery() = proceed("chooser")
    override fun beginRide() = proceed("ride")
    override fun allow(step: String) = proceed("none", step)

    /** Asks for whatever is still missing, then does what the rider wanted. */
    private fun proceed(then: String, only: String? = null) {
        if (step() != null) routes.removeLast()
        val missing = when {
            only != null -> only.takeIf { !granted(it) }
            then == "chooser" -> "nearby".takeIf { !granted(it) }
            then == "ride" && !granted("location") -> "location"
            then == "ride" && !granted("notify") && !prefs.getBoolean("notifyAsked", false) -> "notify"
            else -> null
        }
        if (missing != null) { open("step:$missing:$then"); return }
        controller.refresh()
        when (then) {
            "chooser" -> if (routes.lastOrNull() != "chooser") routes.add("chooser")
            "ride" -> { routes.clear(); if (controller.live.engine.ride == null) controller.startRide(controller.live.engine.people.coerceIn(1, 2)) }
        }
        render(controller.live)
    }

    private fun ask(step: String) {
        if (modes[step] == StepScreen.Mode.SETTINGS)
            launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        else requestPermissions(wanted(step), 1)
    }

    private fun skip(step: String, then: String) {
        if (step == "notify") { prefs.edit().putBoolean("notifyAsked", true).apply(); proceed(then) } else back()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        val (name, then) = step() ?: return
        if (results.isEmpty()) return // The question was interrupted; it is still on the screen.
        if (name == "notify") prefs.edit().putBoolean("notifyAsked", true).apply()
        if (granted(name) || name == "notify") { proceed(then); return }
        modes[name] = when {
            name == "location" && has(ACCESS_COARSE_LOCATION) -> StepScreen.Mode.PRECISE
            shouldShowRequestPermissionRationale(wanted(name)[0]) -> StepScreen.Mode.ASK
            else -> StepScreen.Mode.SETTINGS
        }
        (current as? StepScreen)?.mode(modes.getValue(name))
    }

    @SuppressLint("MissingPermission")
    override fun turnOnBluetooth() {
        if (!granted("nearby")) allow("nearby") else launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
    }
    override fun turnOnLocation() = launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
    private fun launch(intent: Intent) { try { startActivity(intent) } catch (_: ActivityNotFoundException) {} }

    override fun scanner() = Demo.scanner(this) ?: BmsFactory.scanner(this)

    // ---------- Rides ----------

    override fun endRide() {
        val ride = controller.endRide()
        parked.loadRides()
        if (ride != null) routes.add("ride:${ride.startMs}") else say(getString(R.string.ride_too_short), 3500)
        render(controller.live)
    }

    /** The ride leaves the list at once and is really deleted when the time for "Undo" is over, not when the app is left. */
    override fun deleteRide(startMs: Long) {
        Bin.put(controller, startMs)
        back()
        sayDeleted()
    }

    private fun sayDeleted() {
        val n = Bin.rides.size
        say(resources.getQuantityString(R.plurals.rides_deleted, n, n), Bin.left, R.string.undo) { Bin.restore(); parked.loadRides() }
    }

    /** Nobody walks further than this to a scooter. */
    private fun onFoot(to: Place) = controller.here?.let { Directions.meters(it, to) < 4000 } ?: true

    override fun directions(to: Place) {
        val directions = Directions(this)
        val apps = directions.apps(to, onFoot(to), controller.live.vehicle)
        if (apps.size != 1 || !directions.open(apps[0])) open("directions")
    }

    override fun copy(text: String) {
        getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
        // Newer phones show what was copied by themselves, right where this would be.
        if (Build.VERSION.SDK_INT < 33) say(getString(R.string.copied), 2000)
    }
    override fun offerCopy(text: String) = say(text, 8000, R.string.copy) { copy(text) }

    // ---------- Export ----------

    override fun export(key: String) {
        if (asking != null) return
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(ZIP).putExtra(Intent.EXTRA_TITLE, controller.exportName(Exports.startMs(key)))
        try {
            @Suppress("DEPRECATION") startActivityForResult(intent, SAVE)
            asking = key
        } catch (_: ActivityNotFoundException) { Exports.fail(key) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, result, data)
        if (code != SAVE) return
        val key = asking ?: return
        asking = null
        val file = data?.data
        if (result != RESULT_OK || file == null) return
        // Kept beyond this window, so that writing goes on and sharing works after it is closed.
        val rights = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            contentResolver.persistedUriPermissions.filter { !Exports.uses(it.uri) }
                .forEach { contentResolver.releasePersistableUriPermission(it.uri, rights) }
            contentResolver.takePersistableUriPermission(file, rights)
        } catch (_: SecurityException) {}
        Exports.begin(controller, key, file)
    }

    override fun share(file: Uri) {
        val send = Intent(Intent.ACTION_SEND).setType(ZIP).putExtra(Intent.EXTRA_STREAM, file)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, file)
        launch(Intent.createChooser(send, null))
    }

    // ---------- The bar at the bottom ----------

    private fun dropBar() {
        bar?.let { stage.pages.removeView(it); it.removeCallbacks(hideBar) }
        bar = null
    }

    private fun say(text: String, forMs: Long, action: Int = 0, run: () -> Unit = {}) {
        dropBar()
        val row = look.row().apply {
            background = look.shape(14f, look.ink)
            isClickable = true
            setPadding(look.dp(18), look.dp(4), look.dp(6), look.dp(4))
            minimumHeight = look.dp(60)
            add(look.text(18f, look.medium, look.ground).also { it.text = text; it.setPadding(0, look.dp(8), 0, look.dp(8)) }, width = 0, weight = 1f)
            if (action != 0) add(look.text(18f, look.bold, look.ground).apply {
                setText(action); gravity = Gravity.CENTER
                minHeight = look.dp(56); minWidth = look.dp(88)
                background = look.pressable(null, look.ground)
                accessibilityDelegate = AsButton
                setOnClickListener { dropBar(); run() }
            }, width = LinearLayout.LayoutParams.WRAP_CONTENT)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        bar = row
        stage.pages.addView(row, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        placeBar()
        row.postDelayed(hideBar, forMs)
    }

    private fun placeBar() {
        val p = bar?.layoutParams as? FrameLayout.LayoutParams ?: return
        p.setMargins(bars.left + look.dp(12), 0, bars.right + look.dp(12), bars.bottom + look.dp(12))
        bar?.requestLayout()
    }

    companion object {
        const val UPDATES = "com.intuition.szscooter.UPDATES"
        private val STEPS = listOf("nearby", "location", "notify")
        private const val ZIP = "application/zip"
        private const val SAVE = 2
    }
}
