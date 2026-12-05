package com.cruyfford.discplayer

import android.app.Activity
import android.app.AlertDialog
import android.widget.Toast
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : Activity() {

    companion object {
        private const val ACTION_PERMISSION = "com.cruyfford.discplayer.USB_PERMISSION"
        private const val TAG = "DiscPlayer"
    }

    private lateinit var usb: UsbManager
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var destroyed = false
    @Volatile private var generation = 0
    private val pending = ArrayDeque<UsbDevice>()

    private lateinit var statusIcon: TextView
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var driveName: TextView
    private lateinit var playButton: TextView
    private lateinit var ejectButton: TextView
    private lateinit var regionButton: TextView
    private lateinit var titlesHeader: TextView
    private lateinit var titlesList: LinearLayout

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device: UsbDevice? = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            when (intent.action) {
                ACTION_PERMISSION -> {
                    if (device != null && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) probe(device)
                    else nextDevice()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (DiscSession.scsi == null) connect()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> if (DiscSession.scsi != null && device != null) {
                    if (usb.deviceList.values.none { UsbScsi.hasMassStorage(it) }) {
                        generation++
                        worker.execute { DiscSession.reset() }
                        showNoDrive()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usb = getSystemService(Context.USB_SERVICE) as UsbManager
        buildUi()
        val filter = IntentFilter().apply {
            addAction(ACTION_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        if (intent.getBooleanExtra("demo", false)) { loadDemo(); return }
        if (DiscSession.ready) showTitles() else connect()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (DiscSession.scsi == null) connect()
    }

    override fun onDestroy() {
        destroyed = true
        generation++
        runCatching { unregisterReceiver(receiver) }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val c = this
        val root = FrameLayout(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Ui.BG_TOP, Ui.BG_BOTTOM))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(c, 56), Ui.dp(c, 36), Ui.dp(c, 56), Ui.dp(c, 24))
        }
        root.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Header
        val header = Ui.row(c)
        val logo = Ui.text(c, "💿", 40f).apply { setPadding(0, 0, 0, 0) }
        val titles = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 16), 0) }
        titles.addView(Ui.text(c, "مشغّل الأقراص", 30f, bold = true))
        driveName = Ui.text(c, "Disc Player TV", 15f, Ui.SUB)
        titles.addView(driveName)
        header.addView(logo)
        header.addView(titles)
        col.addView(header)

        // Status card
        val card = Ui.row(c).apply {
            background = Ui.rounded(c, Ui.CARD, 22)
            setPadding(Ui.dp(c, 28), Ui.dp(c, 22), Ui.dp(c, 28), Ui.dp(c, 22))
        }
        statusIcon = Ui.text(c, "🔌", 42f)
        val st = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(c, 20), 0, Ui.dp(c, 20), 0) }
        statusTitle = Ui.text(c, "", 22f, bold = true)
        statusDetail = Ui.text(c, "", 16f, Ui.SUB)
        st.addView(statusTitle)
        st.addView(statusDetail)
        spinner = ProgressBar(c).apply { isIndeterminate = true; visibility = View.GONE }
        card.addView(statusIcon)
        card.addView(st, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        card.addView(spinner, LinearLayout.LayoutParams(Ui.dp(c, 40), Ui.dp(c, 40)))
        col.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = Ui.dp(c, 24) })

        // Buttons
        val buttons = Ui.row(c)
        playButton = Ui.button(c, "▶  تشغيل الفيلم", true) { DiscSession.titles.firstOrNull { it.isMain }?.let(::play) }
        val rescan = Ui.button(c, "↻  إعادة الفحص", false) { rescan() }
        regionButton = Ui.button(c, "🌍  ضبط منطقة القارئ", true) { askRegion() }
        val diag = Ui.button(c, "🛠  تشخيص", false) { startActivity(Intent(this, DiagActivity::class.java)) }
        ejectButton = Ui.button(c, "⏏  إخراج القرص", false) { eject() }
        val lp = { LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = Ui.dp(c, 16) } }
        buttons.addView(playButton, lp())
        buttons.addView(rescan, lp())
        buttons.addView(ejectButton, lp())
        buttons.addView(regionButton, lp())
        buttons.addView(diag, lp())
        col.addView(buttons, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = Ui.dp(c, 22) })

        titlesHeader = Ui.text(c, "محتوى القرص", 20f, Ui.SUB, true)
        col.addView(titlesHeader, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = Ui.dp(c, 26) })

        val scroll = ScrollView(c).apply { isFillViewport = true; clipToPadding = false }
        titlesList = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8))
            clipChildren = false
        }
        scroll.addView(titlesList)
        col.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = Ui.dp(c, 8) })

        setContentView(root)
        showDiscControls(false)
    }

    private fun setStatus(icon: String, title: String, detail: String, busy: Boolean) = runOnUiThread {
        statusIcon.text = icon
        statusTitle.text = title
        statusDetail.text = detail
        spinner.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun showDiscControls(show: Boolean) {
        val v = if (show) View.VISIBLE else View.GONE
        playButton.visibility = v
        titlesHeader.visibility = v
        if (!show) titlesList.removeAllViews()
        ejectButton.visibility = if (DiscSession.scsi != null) View.VISIBLE else View.GONE
        regionButton.visibility = if (show && DiscSession.regionProblem) View.VISIBLE else View.GONE
    }

    private fun showNoDrive() = runOnUiThread {
        driveName.text = "Disc Player TV"
        showDiscControls(false)
        setStatus("🔌", "وصّل قارئ الأقراص", "وصّل القارئ بمنفذ USB في التلفاز. إذا كان الكيبل برأسين وصّل الاثنين.", false)
    }

    private fun showTitles() = runOnUiThread {
        val s = DiscSession.scsi
        driveName.text = listOfNotNull(s?.vendor, s?.product).joinToString(" ").ifBlank { "قارئ USB" }
        val name = DiscSession.label.replace('_', ' ').ifBlank { "قرص DVD" }
        val lock = if (DiscSession.encrypted) "قرص أصلي محمي، تم فك الحماية ✓" else "قرص غير محمي"
        setStatus("📀", name, "$lock · ${DiscSession.titles.size} عنوان", false)
        showDiscControls(true)
        titlesList.removeAllViews()
        DiscSession.titles.forEachIndexed { i, t -> titlesList.addView(titleCard(t, i)) }
        if (DiscSession.regionProblem) {
            val r = DiscSession.rpc
            val disc = DiscSession.discRegions.joinToString("، ")
            setStatus("🌍", "منطقة القارئ غير مضبوطة",
                "القارئ ${if (r?.unset == true) "ما له منطقة" else "على المنطقة ${r?.region}"} والقرص للمنطقة $disc. اضغط \"ضبط منطقة القارئ\" وإلا الفيلم ما يشتغل.", false)
            regionButton.requestFocus()
        } else playButton.requestFocus()
    }

    private fun askRegion() {
        val s = DiscSession.scsi ?: return
        val r = DiscSession.rpc
        val regions = DiscSession.discRegions.ifEmpty { listOf(2) }
        val target = if (2 in regions) 2 else regions.first()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("ضبط منطقة القارئ على $target؟")
            .setMessage("قارئ DVD يشغّل أفلام منطقة وحدة فقط. هذا القرص للمنطقة ${regions.joinToString("، ")} (الخليج = 2).\n\n" +
                "تغيير المنطقة مسموح عدد محدود من المرات (المتبقي: ${r?.changesLeft ?: "?"}). بعد آخر مرة تثبت المنطقة نهائياً.")
            .setPositiveButton("اضبط") { _, _ ->
                worker.execute {
                    val ok = s.setRegion(target)
                    runOnUiThread {
                        Toast.makeText(this, if (ok) "تم ضبط المنطقة $target" else "فشل ضبط المنطقة: ${s.senseText()}", Toast.LENGTH_LONG).show()
                        rescan()
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun titleCard(t: DiscTitle, index: Int): View {
        val c = this
        val card = Ui.row(c).apply {
            setPadding(Ui.dp(c, 24), Ui.dp(c, 18), Ui.dp(c, 24), Ui.dp(c, 18))
            Ui.focusStyle(this, Ui.CARD, Ui.CARD_FOCUS)
            setOnClickListener { play(t) }
        }
        val badge = Ui.text(c, if (t.isMain) "★" else "${index + 1}", 22f, if (t.isMain) Ui.GOLD else Ui.TEXT, true).apply {
            gravity = Gravity.CENTER
            background = Ui.rounded(c, if (t.isMain) 0x33FFC857 else 0x22FFFFFF, 30)
        }
        card.addView(badge, LinearLayout.LayoutParams(Ui.dp(c, 54), Ui.dp(c, 54)))
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(c, 20), 0, Ui.dp(c, 20), 0) }
        val name = if (t.isMain) "الفيلم الرئيسي" else "عنوان ${t.vts}"
        texts.addView(Ui.text(c, name, 20f, bold = true))
        val gb = "%.2f GB".format(t.sizeBytes / 1_073_741_824.0)
        texts.addView(Ui.text(c, "⏱ ${Ui.formatTime(t.durationMs)}   ·   $gb", 15f, Ui.SUB))
        if (t.audio.isNotEmpty()) texts.addView(Ui.text(c, "🔊 " + t.audio.joinToString("،  "), 14f, Ui.SUB))
        if (t.subs.isNotEmpty()) texts.addView(Ui.text(c, "💬 " + t.subs.distinct().joinToString("،  "), 14f, Ui.SUB))
        card.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        card.addView(Ui.text(c, "▶", 22f, Ui.ACCENT))
        card.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = Ui.dp(c, 14) }
        return card
    }

    private fun play(t: DiscTitle) {
        if (DiscSession.server == null) return
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_VTS, t.vts))
    }

    // ----------------------------------------------------------- USB flow

    private fun connect() {
        if (DiscSession.scsi != null) { waitAndLoad(); return }
        pending.clear()
        pending.addAll(usb.deviceList.values.filter { UsbScsi.hasMassStorage(it) })
        if (pending.isEmpty()) { showNoDrive(); return }
        setStatus("🔍", "جاري البحث عن القارئ…", "", true)
        nextDevice()
    }

    private fun nextDevice() {
        val d = pending.removeFirstOrNull()
        if (d == null) {
            if (DiscSession.scsi == null)
                setStatus("⚠️", "ما لقيت قارئ أقراص", "تأكد من توصيل القارئ ووافق على صلاحية USB، ثم اضغط إعادة الفحص.", false)
            return
        }
        if (usb.hasPermission(d)) { probe(d); return }
        setStatus("🔐", "اسمح للتطبيق باستخدام القارئ", "اضغط \"موافق\" في الرسالة اللي ظهرت.", true)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_PERMISSION).setPackage(packageName), flags)
        usb.requestPermission(d, pi)
    }

    private fun probe(device: UsbDevice) {
        worker.execute {
            val s = runCatching { UsbScsi.open(usb, device) }.getOrNull()
            if (s == null) { runOnUiThread { nextDevice() }; return@execute }
            DiscSession.scsi = s
            pending.clear()
            runOnUiThread { driveName.text = "${s.vendor} ${s.product}".trim(); showDiscControls(false) }
            waitAndLoadOnWorker(generation)
        }
    }

    private fun waitAndLoad() {
        val gen = ++generation
        worker.execute { waitAndLoadOnWorker(gen) }
    }

    /** Waits for a disc, unlocks it and lists its titles. Runs on [worker]. */
    private fun waitAndLoadOnWorker(gen: Int) {
        val s = DiscSession.scsi ?: return
        setStatus("⏳", "جاري تجهيز القارئ…", "", true)
        while (!destroyed && gen == generation) {
            when (s.testUnitReady()) {
                UsbScsi.Ready.READY -> break
                UsbScsi.Ready.NO_DISC -> setStatus("💿", "أدخل قرص الفيلم", "حط قرص DVD في القارئ وبيبدأ تلقائياً.", false)
                UsbScsi.Ready.BUSY -> setStatus("⏳", "جاري قراءة القرص…", "القارئ يدوّر القرص، لحظات.", true)
                UsbScsi.Ready.GONE -> { DiscSession.reset(); showNoDrive(); return }
            }
            Thread.sleep(1000)
        }
        if (destroyed || gen != generation) return

        DiscSession.rpc = s.rpcState()
        DiscSession.discRegions = s.discRegions()
        DLog.add("drive: ${s.vendor} ${s.product}, ${DiscSession.rpc ?: "no RPC info"}")
        DLog.add("disc regions: ${DiscSession.discRegions}")

        setStatus("🔓", "جاري فتح القرص…", "التعرف على القرص وفك حماية الأفلام الأصلية.", true)
        if (!DvdNative.nativeOpen(s)) {
            setStatus("⚠️", "تعذّر فتح القرص", DvdNative.nativeError(), false)
            return
        }
        try {
            DiscSession.loadDisc()
        } catch (e: Exception) {
            Log.e(TAG, "parse failed", e)
            DiscSession.closeDisc()
            setStatus("⚠️", "هذا ليس قرص أفلام DVD", "التطبيق يشغّل أقراص DVD-Video. (${e.message})", false)
            return
        }
        if (DiscSession.titles.isEmpty()) {
            setStatus("⚠️", "ما فيه أفلام على القرص", "", false)
            return
        }
        showTitles()
    }

    /** Sample disc used only for screenshots (adb: --ez demo true). */
    private fun loadDemo() {
        DiscSession.label = "SAMPLE_MOVIE"
        DiscSession.encrypted = true
        DiscSession.titles = listOf(
            DiscTitle(1, listOf(Extent(0, 3_200_000)), 5_322_000,
                listOf("الإنجليزية · AC3 · 5.1", "العربية · AC3 · ستيريو"), listOf("العربية", "الإنجليزية", "الفرنسية")).apply { isMain = true },
            DiscTitle(3, listOf(Extent(0, 210_000)), 725_000, listOf("الإنجليزية · AC3 · ستيريو"), emptyList()),
            DiscTitle(4, listOf(Extent(0, 40_000)), 154_000, listOf("الإنجليزية · AC3 · ستيريو"), emptyList()),
        )
        showTitles()
    }

    private fun rescan() {
        generation++
        worker.execute { DiscSession.closeDisc() }
        runOnUiThread { showDiscControls(false) }
        if (DiscSession.scsi == null) connect() else waitAndLoad()
    }

    private fun eject() {
        val s = DiscSession.scsi ?: return
        generation++
        runOnUiThread { showDiscControls(false) }
        setStatus("⏏", "جاري إخراج القرص…", "", true)
        worker.execute {
            DiscSession.closeDisc()
            s.loadOrEject(true)
            Thread.sleep(1500)
            runOnUiThread { waitAndLoad() }
        }
    }
}
