package com.cruyfford.discplayer

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView

/** Live diagnostics: drive, region, disc and the libdvdcss / USB log. */
class DiagActivity : Activity() {
    private lateinit var info: TextView
    private lateinit var log: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Ui.BG_TOP, Ui.BG_BOTTOM))
            setPadding(Ui.dp(c, 40), Ui.dp(c, 24), Ui.dp(c, 40), Ui.dp(c, 16))
        }
        col.addView(Ui.text(c, "🛠 تشخيص — صوّر هذي الشاشة وأرسلها", 22f, bold = true))
        info = Ui.text(c, "", 14f, Ui.TEXT).apply {
            typeface = Typeface.MONOSPACE
            textDirection = View.TEXT_DIRECTION_LTR
            setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 10))
        }
        log = Ui.text(c, "", 11f, Ui.SUB).apply {
            typeface = Typeface.MONOSPACE
            textDirection = View.TEXT_DIRECTION_LTR
        }
        col.addView(info, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(log, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(col)
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { handler.removeCallbacks(tick); super.onPause() }

    private fun refresh() {
        val s = DiscSession.scsi
        val main = DiscSession.titles.firstOrNull { it.isMain }
        info.text = buildString {
            appendLine("App ${BuildConfig.VERSION_NAME}  |  Drive: ${s?.let { "${it.vendor} ${it.product}" } ?: "-"}")
            appendLine("Region: ${DiscSession.rpc ?: "-"}  |  Disc regions: ${DiscSession.discRegions}")
            appendLine("Disc: ${DiscSession.label}  CSS=${DiscSession.encrypted}  titles=${DiscSession.titles.size}  " +
                "main=VTS${main?.vts} ${main?.totalSectors} sect @${main?.keyStart}")
            append("Served: %.1f MB  readErrors=%d  lastRead=%d ms".format(DLog.bytesServed / 1048576.0, DLog.readErrors, DLog.lastReadMs))
        }
        log.text = DLog.tail(32).joinToString("\n")
    }
}
