package com.intuition.szscooter.ui

import android.app.Activity
import android.text.format.Formatter
import android.widget.ProgressBar
import com.intuition.szscooter.BuildConfig
import com.intuition.szscooter.LiveState
import com.intuition.szscooter.R
import com.intuition.szscooter.update.Updates
import com.intuition.szscooter.update.Updates.Phase

/** Which version this is, whether there is a newer one, and the button that installs it. */
class UpdateScreen(host: Host) : PageScreen(host) {
    private val words = look.text(24f, look.semibold)
    private val more = look.text(17f, look.medium, look.ink2)
    private val bar = ProgressBar(look.context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = android.content.res.ColorStateList.valueOf(look.ink)
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(look.ink2)
    }
    private val go = look.button(R.string.update_install) { act() }
    private val check = look.button(R.string.update_check, Look.Kind.PLAIN) { Updates.check() }
    private val auto = RecordRow(look, R.string.update_auto, R.string.update_auto_hint) { Updates.auto = it; draw() }
    private val changed = { draw() }

    init {
        title.setText(R.string.updates)
        body.add(words, top = look.dp(8)); body.add(more, top = look.dp(8))
        body.add(bar, top = look.dp(18), height = look.dp(8))
        body.add(go, top = look.dp(22)); body.add(check, top = look.dp(14))
        body.add(look.rule(), top = look.dp(26), height = look.dp(1))
        body.add(auto, top = look.dp(4))
        fact(R.string.version).value.text = BuildConfig.VERSION_NAME
    }

    private fun act() {
        if (Updates.state.phase == Phase.READY) Updates.install(look.context as Activity) else Updates.check(load = true)
    }

    private fun draw() {
        val s = Updates.state
        val busy = s.phase == Phase.CHECKING || s.phase == Phase.LOADING
        words.put(when (s.phase) {
            Phase.CHECKING -> look.str(R.string.update_checking)
            Phase.AVAILABLE, Phase.PAUSED -> look.str(R.string.update_available, s.version)
            Phase.LOADING -> look.str(R.string.update_loading, s.version)
            Phase.READY -> look.str(R.string.update_ready, s.version)
            Phase.NO_ANSWER -> look.str(R.string.update_no_answer)
            Phase.WRONG -> look.str(R.string.update_wrong)
            else -> look.str(R.string.update_current)
        })
        val riding = Updates.riding()
        more.put(when {
            s.phase == Phase.READY && riding -> look.str(R.string.update_riding)
            s.phase == Phase.NO_ANSWER -> look.str(R.string.update_no_answer_hint)
            s.phase == Phase.WRONG -> look.str(R.string.update_wrong_hint)
            else -> s.notes
        })
        more.show(more.text.isNotEmpty())
        bar.show(s.phase == Phase.LOADING); bar.progress = (s.share * 1000).toInt()
        val newer = s.phase == Phase.READY || s.phase == Phase.AVAILABLE || s.phase == Phase.PAUSED
        go.show(newer && !(s.phase == Phase.READY && riding))
        go.put(if (s.phase == Phase.READY) look.str(R.string.update_install)
               else look.str(R.string.update_download, Formatter.formatShortFileSize(look.context, s.size)))
        check.show(!busy && !newer)
        auto.set(Updates.auto)
    }

    override fun show(s: LiveState) = draw()
    override fun start() { Updates.observe(changed); draw() }
    override fun stop() = Updates.unobserve(changed)
}
