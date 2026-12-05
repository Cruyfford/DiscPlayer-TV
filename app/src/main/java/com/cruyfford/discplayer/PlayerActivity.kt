package com.cruyfford.discplayer

import android.app.Activity
import android.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

class PlayerActivity : Activity() {

    companion object { const val EXTRA_VTS = "vts" }

    private lateinit var libVlc: LibVLC
    private lateinit var player: MediaPlayer
    private lateinit var title: DiscTitle

    private lateinit var overlay: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var timeNow: TextView
    private lateinit var timeTotal: TextView
    private lateinit var stateIcon: TextView
    private lateinit var loading: LinearLayout
    private lateinit var loadingStats: TextView
    private lateinit var loadingLog: TextView
    private val startedAt = System.currentTimeMillis()
    private lateinit var hint: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val hideOverlay = Runnable { overlay.animate().alpha(0f).setDuration(300).withEndAction { overlay.visibility = View.GONE }.start() }
    private val ticker = object : Runnable {
        override fun run() {
            DiscSession.playError?.let { msg ->
                DiscSession.playError = null
                if (::player.isInitialized) player.stop()
                AlertDialog.Builder(this@PlayerActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("القارئ رفض قراءة الفيلم")
                    .setMessage(msg)
                    .setCancelable(false)
                    .setPositiveButton("رجوع") { _, _ -> finish() }
                    .show()
                return
            }
            updateProgress(); updateLoading(); handler.postDelayed(this, 500)
        }
    }
    private var autoSubsDone = false
    private var resumeAt = 0L
    private var ended = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getIntExtra(EXTRA_VTS, -1)
        val t = DiscSession.titles.firstOrNull { it.id == id }
        val server = DiscSession.server
        if (t == null || server == null) { finish(); return }
        title = t
        resumeAt = Resume.get(this, t)
        Ui.fullscreen(window)

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val videoLayout = VLCVideoLayout(this)
        root.addView(videoLayout, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        buildOverlay(root)
        setContentView(root)

        DLog.bytesServed = 0
        DiscSession.playError = null
        DiscSession.scsi?.consecutiveSkips = 0
        DLog.readErrors = 0
        DLog.add("player: #${t.id} VTS ${t.vts} PGC ${t.pgc}, ${t.extents.size} ranges, ${t.totalSectors} sectors, key @${t.keyStart}")
        libVlc = LibVLC(this, arrayListOf("--network-caching=3000", "--http-reconnect", "--audio-time-stretch"))
        player = MediaPlayer(libVlc)
        player.attachViews(videoLayout, null, true, false)
        player.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Playing -> {
                    loading.visibility = View.GONE
                    if (resumeAt > 0) {
                        val at = resumeAt; resumeAt = 0
                        if (player.length > 0) player.setTime(at)
                        else if (title.durationMs > 0) player.position = at.toFloat() / title.durationMs
                        Toast.makeText(this, "متابعة من ${Ui.formatTime(at)}", Toast.LENGTH_SHORT).show()
                    }
                    stateIcon.text = "▶"
                    if (!autoSubsDone) { autoSubsDone = true; handler.postDelayed({ autoSelectArabic() }, 2500) }
                }
                MediaPlayer.Event.Paused -> stateIcon.text = "❚❚"
                MediaPlayer.Event.Buffering -> loading.visibility = if (e.buffering < 100f) View.VISIBLE else View.GONE
                MediaPlayer.Event.EndReached -> { ended = true; Resume.save(this, title, 0, 0); finish() }
                MediaPlayer.Event.EncounteredError -> {
                    DLog.add("VLC: EncounteredError")
                    Toast.makeText(this, "تعذّر تشغيل الفيلم", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
        val media = Media(libVlc, Uri.parse(server.urlFor(t))).apply {
            addOption(":demux=ps")
            setHWDecoderEnabled(true, false)
        }
        player.media = media
        media.release()
        player.play()
        showOverlay()
        handler.post(ticker)
    }

    private fun buildOverlay(root: FrameLayout) {
        val c = this
        loadingStats = Ui.text(c, "", 15f, Ui.SUB).apply { gravity = Gravity.CENTER }
        loadingLog = Ui.text(c, "", 12f, Ui.SUB).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = Gravity.START
        }
        loading = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dp(c, 40), 0, Ui.dp(c, 40), 0)
            addView(ProgressBar(c).apply { isIndeterminate = true }, LinearLayout.LayoutParams(Ui.dp(c, 64), Ui.dp(c, 64)))
            addView(Ui.text(c, "جاري تحميل الفيلم…", 20f, Ui.TEXT, true).apply { gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 12), 0, Ui.dp(c, 6)) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(loadingStats, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(loadingLog, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(c, 16) })
        }
        root.addView(loading, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))

        overlay = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xE6000000.toInt(), 0x00000000))
            setPadding(Ui.dp(c, 56), Ui.dp(c, 60), Ui.dp(c, 56), Ui.dp(c, 32))
        }
        val top = Ui.row(c)
        stateIcon = Ui.text(c, "▶", 26f, Ui.ACCENT, true)
        top.addView(stateIcon)
        val name = title.displayName
        val label = DiscSession.label.replace('_', ' ')
        top.addView(Ui.text(c, if (label.isNotBlank()) "$label — $name" else name, 22f, bold = true).apply {
            setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 16), 0)
        })
        overlay.addView(top)

        progress = ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
        }
        overlay.addView(progress, LinearLayout.LayoutParams(MATCH_PARENT, Ui.dp(c, 10)).apply { topMargin = Ui.dp(c, 16) })

        val times = Ui.row(c).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        timeNow = Ui.text(c, "00:00", 16f, Ui.TEXT)
        timeTotal = Ui.text(c, Ui.formatTime(title.durationMs), 16f, Ui.SUB)
        times.addView(timeNow)
        times.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        times.addView(timeTotal)
        overlay.addView(times, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(c, 6) })

        hint = Ui.text(c, "OK: إيقاف/تشغيل   ·   ◀ ▶: 10 ثواني   ·   ▲: الصوت والترجمة   ·   رجوع: خروج", 14f, Ui.SUB)
        overlay.addView(hint, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = Ui.dp(c, 10) })

        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun showOverlay() {
        handler.removeCallbacks(hideOverlay)
        overlay.animate().cancel()
        overlay.alpha = 1f
        overlay.visibility = View.VISIBLE
        updateProgress()
        handler.postDelayed(hideOverlay, 4000)
    }

    private fun lengthMs(): Long = player.length.takeIf { it > 0 } ?: title.durationMs

    private fun currentMs(): Long {
        val t = player.time
        return if (player.length > 0 || t > 0) t else (player.position * title.durationMs).toLong()
    }

    private fun updateProgress() {
        if (!::player.isInitialized) return
        val len = lengthMs()
        val now = currentMs()
        progress.progress = if (len > 0) (now * 1000 / len).toInt().coerceIn(0, 1000) else (player.position * 1000).toInt()
        timeNow.text = Ui.formatTime(now)
        timeTotal.text = Ui.formatTime(len)
    }

    private fun updateLoading() {
        if (loading.visibility != View.VISIBLE) return
        val secs = (System.currentTimeMillis() - startedAt) / 1000
        loadingStats.text = "مقروء: %.1f MB  ·  أخطاء قراءة: %d  ·  آخر قراءة: %d ms  ·  %d ث".f(
            DLog.bytesServed / 1048576.0, DLog.readErrors, DLog.lastReadMs, secs)
        loadingLog.text = DLog.tail(8).joinToString("\n")
    }

    private fun seekBy(deltaMs: Long) {
        val len = player.length
        if (len > 0) {
            player.setTime((player.time + deltaMs).coerceIn(0, len - 1000))
        } else if (title.durationMs > 0) {
            player.position = (player.position + deltaMs.toFloat() / title.durationMs).coerceIn(0f, 0.999f)
        }
        showOverlay()
    }

    private fun togglePause() {
        if (player.isPlaying) player.pause() else player.play()
        showOverlay()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { togglePause(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); showOverlay(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); showOverlay(); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-10_000); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(10_000); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-60_000); return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(60_000); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU -> { showTrackMenu(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_INFO -> { showOverlay(); return true }
            KeyEvent.KEYCODE_MEDIA_STOP -> { finish(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ------------------------------------------------------- audio / subs

    private fun audioChoices(): List<Pair<Int, String>> {
        val tracks = player.audioTracks?.filter { it.id >= 0 } ?: return emptyList()
        val names = if (title.audio.size == tracks.size) title.audio else tracks.map { it.name }
        return tracks.mapIndexed { i, tr -> tr.id to names[i] }
    }

    private fun subChoices(): List<Pair<Int, String>> {
        val tracks = player.spuTracks?.filter { it.id >= 0 } ?: emptyList()
        val names = if (title.subs.size == tracks.size) title.subs else tracks.map { it.name }
        return listOf(-1 to "بدون ترجمة") + tracks.mapIndexed { i, tr -> tr.id to names[i] }
    }

    private fun autoSelectArabic() {
        if (isFinishing) return
        subChoices().firstOrNull { it.second.startsWith("العربية") }?.let { player.setSpuTrack(it.first) }
        audioChoices().firstOrNull { it.second.startsWith("العربية") }?.let { player.setAudioTrack(it.first) }
    }

    private fun showTrackMenu() {
        val items = arrayOf("🔊  الصوت", "💬  الترجمة")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("الإعدادات")
            .setItems(items) { _, which -> if (which == 0) pickTrack(true) else pickTrack(false) }
            .show()
    }

    private fun pickTrack(audio: Boolean) {
        val choices = if (audio) audioChoices() else subChoices()
        if (choices.isEmpty()) {
            Toast.makeText(this, "ما فيه خيارات متاحة الحين", Toast.LENGTH_SHORT).show()
            return
        }
        val current = if (audio) player.audioTrack else player.spuTrack
        val checked = choices.indexOfFirst { it.first == current }.coerceAtLeast(0)
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (audio) "الصوت" else "الترجمة")
            .setSingleChoiceItems(choices.map { it.second }.toTypedArray(), checked) { d, which ->
                val id = choices[which].first
                if (audio) player.setAudioTrack(id) else player.setSpuTrack(id)
                d.dismiss()
            }
            .show()
    }

    override fun onStop() {
        super.onStop()
        if (::player.isInitialized && !ended && loading.visibility != View.VISIBLE) Resume.save(this, title, currentMs(), lengthMs())
        if (::player.isInitialized && player.isPlaying) player.pause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) {
            player.setEventListener(null)
            player.stop()
            player.detachViews()
            player.release()
            libVlc.release()
        }
        super.onDestroy()
    }
}
