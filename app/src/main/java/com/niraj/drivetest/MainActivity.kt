package com.niraj.drivetest

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds
import java.io.File

class MainActivity : Activity(), LiveMonitor.Listener {

    companion object {
        private const val REQ_PERMS = 1
        private const val REQ_SAVE = 2
        private const val REQ_SITES = 3
    }

    private lateinit var cellPage: CellPage
    private lateinit var graphPage: GraphPage
    private lateinit var mapPage: MapPage
    private lateinit var logsPage: LogsPage
    private lateinit var pages: List<View>
    private lateinit var tabs: List<TextView>
    private lateinit var statusText: TextView
    private lateinit var infoText: TextView
    private lateinit var startBtn: TextView
    private lateinit var simChip: TextView
    private var tab = 0
    private var pendingSave: File? = null
    private var wasRecording = false
    private var adView: AdView? = null

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapPage.initOsm(this)
        SiteDb.load(this)
        setupEdgeToEdge()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.BG)
        }

        // header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(6))
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(label("Niraj Drive Test", 20f, C.TEXT, true))
        titleCol.addView(label("Network drive test & cell monitor · v" + appVersion(), 12f, C.MUTED))
        header.addView(titleCol, lp(0, WRAP, 1f))
        simChip = pill("SIM ▾", C.CARD2, C.TEXT, 12f).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { chooseSim() }
        }
        header.addView(simChip)
        root.addView(header)

        // tabs
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), dp(8))
        }
        tabs = listOf("CELL", "MAP", "GRAPHS", "LOGS").mapIndexed { i, t ->
            label(t, 13f, C.MUTED, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(9), 0, dp(9))
                setOnClickListener { selectTab(i) }
                tabBar.addView(this, lp(0, WRAP, 1f).apply { if (i < 3) rightMargin = dp(6) })
            }
        }
        root.addView(tabBar)

        // pages
        val content = FrameLayout(this)
        cellPage = CellPage(this)
        mapPage = MapPage(this)
        graphPage = GraphPage(this)
        logsPage = LogsPage(this, ::uploadSites, ::confirmClearSites, ::siteTemplate, ::shareFile, ::saveFile, ::exportKml, ::makeReport, ::confirmDelete)
        pages = listOf(cellPage.view, mapPage.view, graphPage.view, logsPage.view)
        pages.forEach { content.addView(it, FrameLayout.LayoutParams(MATCH, MATCH)) }
        root.addView(content, lp(MATCH, 0, 1f))

        // bottom control bar
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(C.CARD, dp(16).toFloat(), dp(1), C.LINE)
            setPadding(dp(14), dp(10), dp(10), dp(10))
        }
        val barText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusText = label("Idle", 15f, C.TEXT, true, mono = true)
        infoText = label("Press start to log a drive test", 11.5f, C.MUTED)
        barText.addView(statusText); barText.addView(infoText)
        bar.addView(barText, lp(0, WRAP, 1f))
        startBtn = button("START", C.GREEN) { toggleRecording() }.apply {
            textSize = 15f
            setPadding(dp(22), dp(13), dp(22), dp(13))
        }
        bar.addView(startBtn)
        root.addView(bar, lp(MATCH, WRAP).apply { setMargins(dp(10), dp(4), dp(10), dp(4)) })

        // banner ad under the control bar
        val adBox = FrameLayout(this)
        root.addView(adBox, lp(MATCH, WRAP))
        setupAd(adBox)

        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }

        selectTab(0)
        updateSimChip()
        showDisclosureThenAsk()
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    @Suppress("DEPRECATION")
    private fun setupEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = 0
            window.navigationBarColor = 0
        }
    }

    override fun onStart() {
        super.onStart()
        LiveMonitor.acquire(this)
        LiveMonitor.addListener(this)
        wasRecording = LiveMonitor.isRecording
        LiveMonitor.latest?.let { onSample(it) }
        refreshState()
    }

    override fun onStop() {
        LiveMonitor.removeListener(this)
        LiveMonitor.release()
        super.onStop()
    }

    override fun onResume() { super.onResume(); mapPage.onResume(); adView?.resume() }
    override fun onPause() { adView?.pause(); mapPage.onPause(); super.onPause() }
    override fun onDestroy() { adView?.destroy(); mapPage.onDetach(); super.onDestroy() }

    private fun setupAd(box: FrameLayout) {
        try {
            MobileAds.initialize(this) {}
            val widthDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt()
            val ad = AdView(this)
            ad.adUnitId = getString(R.string.admob_banner_id)
            ad.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(this, widthDp))
            box.addView(ad, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_HORIZONTAL))
            ad.loadAd(AdRequest.Builder().build())
            adView = ad
        } catch (e: Throwable) {
            box.visibility = View.GONE
        }
    }

    // ───── tabs ─────
    private fun selectTab(i: Int) {
        tab = i
        pages.forEachIndexed { idx, v -> v.visibility = if (idx == i) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { idx, t ->
            val sel = idx == i
            t.setTextColor(if (sel) C.BG else C.MUTED)
            t.background = rounded(if (sel) C.ACCENT else C.CARD, dp(10).toFloat())
        }
        val s = LiveMonitor.latest
        when (i) {
            1 -> if (s != null) mapPage.update(s)
            2 -> graphPage.update()
            3 -> logsPage.refresh()
        }
    }

    // ───── monitor callbacks ─────
    override fun onSample(s: Snapshot) {
        cellPage.update(s)
        when (tab) {
            1 -> mapPage.update(s)
            2 -> graphPage.update()
        }
        updateBar()
    }

    override fun onStateChanged() {
        refreshState()
        updateSimChip()
        if (wasRecording && !LiveMonitor.isRecording) {
            LiveMonitor.lastFinished?.let { (f, n) ->
                Toast.makeText(this, "Saved $n samples → ${f.name}", Toast.LENGTH_LONG).show()
            }
        }
        wasRecording = LiveMonitor.isRecording
        if (tab == 3) logsPage.refresh()
    }

    private fun refreshState() {
        val rec = LiveMonitor.isRecording
        startBtn.text = if (rec) "STOP" else "START"
        startBtn.background = rounded(if (rec) C.RED else C.GREEN, dp(12).toFloat())
        if (rec) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateBar()
    }

    private fun updateBar() {
        if (LiveMonitor.isRecording) {
            val sec = (System.currentTimeMillis() - LiveMonitor.recordStart) / 1000
            statusText.text = String.format(java.util.Locale.US, "● REC  %02d:%02d:%02d", sec / 3600, (sec % 3600) / 60, sec % 60)
            statusText.setTextColor(C.RED)
            val gps = if (LiveMonitor.latest?.lat == null) " · no GPS" else ""
            val f = LiveMonitor.recordFilter
            infoText.text = if (f == null) "${LiveMonitor.recordRows} samples · All sites$gps"
            else {
                val on = LiveMonitor.latest?.let { f.matches(it) } == true
                "Site ${f.label}: ${LiveMonitor.recordRows} saved" + (if (on) "" else " · not on this site") + " · ${LiveMonitor.skipped} skipped$gps"
            }
        } else {
            statusText.text = "Idle"
            statusText.setTextColor(C.TEXT)
            infoText.text = "Press START to begin a drive test"
        }
    }

    // ───── recording ─────
    private fun hasLocation() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun toggleRecording() {
        if (LiveMonitor.isRecording) {
            DriveTestService.stop(this)
            return
        }
        if (!hasLocation()) {
            Toast.makeText(this, "Location permission is needed for cell info and GPS", Toast.LENGTH_LONG).show()
            askPermissions()
            return
        }
        if (!LiveMonitor.isGpsEnabled(this)) {
            AlertDialog.Builder(this)
                .setTitle("GPS is off")
                .setMessage("Turn on Location so the drive test can record your route.")
                .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                .setNegativeButton("Start anyway") { _, _ -> chooseRecordMode() }
                .show()
            return
        }
        chooseRecordMode()
    }

    /** Ask: record all sites, or only one site (no neighbours). */
    private fun chooseRecordMode() {
        val s = LiveMonitor.latest
        val labels = ArrayList<String>()
        val filters = ArrayList<RecordFilter?>()
        labels.add("All sites (normal drive test)"); filters.add(null)
        s?.site?.let { m ->
            val name = m.site?.let { if (it.name != it.siteId) " – ${it.name}" else "" } ?: ""
            labels.add("Serving now: ${m.label}$name"); filters.add(RecordFilter(m.key, m.label))
        }
        if (s?.lat != null && s.lon != null) {
            for ((site, d) in SiteDb.nearest(s.lat, s.lon, 8)) {
                if (filters.any { it?.siteKey.equals(site.siteId, true) }) continue
                labels.add("${site.siteId}${if (site.name != site.siteId) " – " + site.name else ""}  (${SiteDb.distText(d)})")
                filters.add(RecordFilter(site.siteId, site.siteId))
            }
        }
        labels.add("Type Site ID / eNB ID…"); filters.add(null)
        val manualIdx = labels.size - 1
        AlertDialog.Builder(this)
            .setTitle("Which site to record?")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == manualIdx) askSiteId()
                else startDriveTest(filters[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askSiteId() {
        val input = android.widget.EditText(this).apply {
            hint = "e.g. KTM0123 or 104001"
            setSingleLine()
        }
        val box = android.widget.FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Record only this site")
            .setMessage("Enter the Site ID from your site list, or the eNB ID shown on the CELL tab. Only samples served by this site are saved; neighbour cells are not logged.")
            .setView(box)
            .setPositiveButton("Start") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                val site = SiteDb.findById(t)
                startDriveTest(RecordFilter(site?.siteId ?: t, site?.siteId ?: t))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startDriveTest(filter: RecordFilter?) {
        LiveMonitor.pendingFilter = filter
        DriveTestService.start(this)
    }

    // ───── permissions ─────
    private fun showDisclosureThenAsk() {
        val prefs = getSharedPreferences("ndt", MODE_PRIVATE)
        if (prefs.getBoolean("disclosed", false)) { askPermissions(); return }
        AlertDialog.Builder(this)
            .setTitle("Location & phone access")
            .setMessage(
                "Niraj Drive Test uses your precise location and phone state to read the serving and " +
                    "neighbour cell information (Cell ID, PCI, RSRP, RSRQ, SINR…) and to plot your route on the map.\n\n" +
                    "While a drive test is running, location is collected in the background (with a visible " +
                    "notification) even when the screen is off.\n\n" +
                    "All measurements stay on your phone in CSV files that only you export or share."
            )
            .setCancelable(false)
            .setPositiveButton("Continue") { _, _ ->
                prefs.edit().putBoolean("disclosed", true).apply()
                askPermissions()
            }
            .show()
    }

    private fun askPermissions() {
        val want = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE
        )
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            LiveMonitor.refreshPermissions()
            updateSimChip()
        }
    }

    // ───── SIM selection ─────
    private fun updateSimChip() {
        simChip.text = "${LiveMonitor.simLabel.substringBefore(":")} ▾"
    }

    private fun chooseSim() {
        if (LiveMonitor.isRecording) {
            Toast.makeText(this, "Stop the drive test before changing SIM", Toast.LENGTH_SHORT).show()
            return
        }
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            askPermissions(); return
        }
        val subs = try {
            getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty()
        } catch (e: SecurityException) { emptyList() }
        val ids = mutableListOf(-1)
        val names = mutableListOf("Default SIM")
        subs.forEach {
            ids.add(it.subscriptionId)
            names.add("SIM${it.simSlotIndex + 1}: ${it.displayName ?: it.carrierName ?: ""}")
        }
        AlertDialog.Builder(this)
            .setTitle("Measure which SIM?")
            .setItems(names.toTypedArray()) { _, which ->
                LiveMonitor.setSubscription(this, ids[which], names[which])
                updateSimChip()
            }
            .show()
    }

    // ───── export ─────
    private fun shareFile(f: File) {
        val uri = LogFileProvider.uri(this, f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = LogFileProvider.mime(f.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Drive test ${f.nameWithoutExtension}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share ${f.name}"))
    }

    private fun openFile(f: File) {
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(LogFileProvider.uri(this@MainActivity, f), LogFileProvider.mime(f.name))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { startActivity(i) }
        catch (e: Exception) { Toast.makeText(this, "No app installed to open ${f.extension.uppercase()} files", Toast.LENGTH_LONG).show() }
    }

    private fun fileReady(f: File, what: String) {
        AlertDialog.Builder(this)
            .setTitle("$what ready")
            .setMessage(f.name)
            .setPositiveButton("Share") { _, _ -> shareFile(f) }
            .setNeutralButton("Save to phone") { _, _ -> saveFile(f) }
            .setNegativeButton("Open") { _, _ -> openFile(f) }
            .show()
    }

    private fun exportKml(f: File) {
        Toast.makeText(this, "Making KML…", Toast.LENGTH_SHORT).show()
        Thread {
            val out = File(LogFileProvider.dir(this), f.nameWithoutExtension + ".kml")
            val err = try { KmlWriter.write(LogData.read(f), out); null } catch (e: Exception) { e.message ?: e.toString() }
            runOnUiThread {
                if (err == null) fileReady(out, "KML file")
                else Toast.makeText(this, "KML failed: $err", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun makeReport(f: File) {
        ReportMaker(this, f) { pdf, err ->
            if (pdf != null) fileReady(pdf, "PDF report")
            else if (err != null) Toast.makeText(this, err, Toast.LENGTH_LONG).show()
        }.start()
    }

    // ───── site list ─────
    @Suppress("DEPRECATION")
    private fun uploadSites() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "text/csv", "text/comma-separated-values", "text/plain", "application/csv",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.ms-excel", "application/octet-stream"
            ))
        }
        try { startActivityForResult(i, REQ_SITES) }
        catch (e: Exception) { Toast.makeText(this, "No file manager available", Toast.LENGTH_SHORT).show() }
    }

    private fun importSites(uri: android.net.Uri) {
        var name = "site list"
        try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (e: Exception) {}
        Toast.makeText(this, "Reading $name…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = SiteDb.import(this, uri, name)
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle(if (r.ok) "Site list loaded" else "Could not load site list")
                    .setMessage(r.message)
                    .setPositiveButton("OK", null)
                    .show()
                LiveMonitor.latest?.let { onSample(it) }
                if (tab == 3) logsPage.refresh()
            }
        }.start()
    }

    /** Example site list the user can fill in Excel and upload. */
    private fun siteTemplate() {
        val f = File(LogFileProvider.dir(this), "site_list_template.csv")
        try {
            f.writeText("\uFEFFSite ID,Site Name,Latitude,Longitude\r\n" +
                "EXAMPLE001,Example site 1,27.69500,85.31400\r\n" +
                "EXAMPLE002,Example site 2,27.67850,85.34950\r\n", Charsets.UTF_8)
            fileReady(f, "Site list template")
        } catch (e: Exception) {
            Toast.makeText(this, "Could not make template: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmClearSites() {
        AlertDialog.Builder(this)
            .setTitle("Remove site list?")
            .setMessage("${SiteDb.sites.size} sites will be removed from the app. Your drive-test logs are not affected.")
            .setPositiveButton("Remove") { _, _ ->
                SiteDb.clear(this)
                logsPage.refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @Suppress("DEPRECATION")
    private fun saveFile(f: File) {
        pendingSave = f
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = LogFileProvider.mime(f.name)
            putExtra(Intent.EXTRA_TITLE, f.name)
        }
        try { startActivityForResult(i, REQ_SAVE) }
        catch (e: Exception) { Toast.makeText(this, "No file manager available", Toast.LENGTH_SHORT).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SITES && resultCode == RESULT_OK) {
            data?.data?.let { importSites(it) }
            return
        }
        if (requestCode != REQ_SAVE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val f = pendingSave ?: return
        try {
            contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
            Toast.makeText(this, "Saved ${f.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(f: File) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${f.name}?")
            .setMessage("This drive test log will be removed from the phone.")
            .setPositiveButton("Delete") { _, _ ->
                f.delete()
                logsPage.refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
