package com.niraj.drivetest

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import java.io.File

/**
 * Builds the PDF report for one log: loads the CSV, draws the route on a real
 * OpenStreetMap view three times (RSRP, SINR, serving cell), screenshots each,
 * then writes the PDF.
 */
class ReportMaker(
    private val act: Activity,
    private val csv: File,
    private val done: (File?, String?) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var dialog: Dialog
    private lateinit var status: TextView
    private lateinit var map: MapView
    private val density = act.resources.displayMetrics.density
    private val dots = DotsOverlay(density)
    private val sites = SiteOverlay(density)
    private var cancelled = false
    private var anyTiles = false

    private class Mode(val title: String, val dots: List<Pair<GeoPoint, Int>>, val legend: List<Pair<String, Int>>)

    fun start() {
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.BG)
            setPadding(act.dp(14), act.dp(40), act.dp(14), act.dp(20))
        }
        root.addView(act.label("Preparing PDF report", 20f, C.TEXT, true))
        status = act.label("Reading log…", 13f, C.MUTED).apply { setPadding(0, act.dp(4), 0, act.dp(12)) }
        root.addView(status)
        map = MapView(act).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(false)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            overlays.add(sites)
            overlays.add(dots)
        }
        val w = act.resources.displayMetrics.widthPixels - act.dp(28)
        root.addView(map, LinearLayout.LayoutParams(w, (w * 0.8f).toInt()))
        val cancel = act.button("CANCEL", C.CARD2) {
            cancelled = true
            finish(null, null)
        }
        root.addView(cancel, LinearLayout.LayoutParams(WRAP, WRAP).apply {
            topMargin = act.dp(14); gravity = Gravity.END
        })
        dialog = Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar).apply {
            setContentView(root)
            setCancelable(false)
            show()
        }
        map.onResume()

        Thread {
            val log = try { LogData.read(csv) } catch (e: Exception) { null }
            handler.post {
                if (cancelled) return@post
                if (log == null) { finish(null, "Could not read ${csv.name}"); return@post }
                prepare(log)
            }
        }.start()
    }

    private fun prepare(log: LogData) {
        val gps = log.rows.filter { it.hasGps }
        if (gps.size < 2) {
            status.text = "No GPS points — writing report without maps…"
            write(log, emptyList())
            return
        }
        val pts = gps.map { GeoPoint(it.lat!!, it.lon!!) }
        val rsrpDots = gps.mapIndexed { i, r -> Pair(pts[i], Scale.RSRP_COLORS[Scale.rsrpBucket(r.rsrp)]) }
        val sinrDots = gps.mapIndexed { i, r -> Pair(pts[i], Scale.SINR_COLORS[Scale.sinrBucket(r.sinr)]) }

        val ranked = gps.groupingBy { it.cellLabel }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        val colorOf = HashMap<String, Int>()
        ranked.forEachIndexed { i, k -> colorOf[k] = if (i < Scale.CELL_PALETTE.size) Scale.CELL_PALETTE[i] else C.NONE }
        val cellDots = gps.mapIndexed { i, r -> Pair(pts[i], colorOf[r.cellLabel] ?: C.NONE) }
        val pciOf = gps.associate { it.cellLabel to it.pci }
        val cellLegend = ranked.take(Scale.CELL_PALETTE.size).map {
            Pair("$it" + (pciOf[it]?.takeIf { p -> p.isNotEmpty() }?.let { p -> " (PCI $p)" } ?: ""), colorOf[it] ?: C.NONE)
        } + if (ranked.size > Scale.CELL_PALETTE.size) listOf(Pair("other cells", C.NONE)) else emptyList()

        val modes = ArrayList<Mode>()
        modes.add(Mode("Map 1 — RSRP / RSCP (dBm)", rsrpDots, Scale.RSRP_LABELS.indices.map { Pair(Scale.RSRP_LABELS[it], Scale.RSRP_COLORS[it]) }))
        if (gps.any { it.sinr != null })
            modes.add(Mode("Map ${modes.size + 1} — SINR (dB)", sinrDots, Scale.SINR_LABELS.indices.map { Pair(Scale.SINR_LABELS[it], Scale.SINR_COLORS[it]) }))
        modes.add(Mode("Map ${modes.size + 1} — Serving site / sector", cellDots, cellLegend))

        var north = pts.maxOf { it.latitude }; var south = pts.minOf { it.latitude }
        var east = pts.maxOf { it.longitude }; var west = pts.minOf { it.longitude }
        val padLat = maxOf((north - south) * 0.08, 0.002)
        val padLon = maxOf((east - west) * 0.08, 0.002)
        north += padLat; south -= padLat; east += padLon; west -= padLon
        val box = BoundingBox(north, east, south, west)

        dots.radius = if (pts.size > 3000) 2.6f else 3.6f
        val shots = ArrayList<ReportMap>()
        fun next(i: Int) {
            if (cancelled) return
            if (i >= modes.size) { write(log, shots); return }
            val m = modes[i]
            status.text = "Drawing ${m.title.substringAfter("— ")} map (${i + 1}/${modes.size})…"
            dots.dots = m.dots
            map.zoomToBoundingBox(box, false, act.dp(16))
            map.invalidate()
            waitForTiles(SystemClock.uptimeMillis()) {
                val bm = capture()
                shots.add(ReportMap(m.title, bm, m.legend))
                next(i + 1)
            }
        }
        // let the dialog lay out before zooming
        handler.postDelayed({ next(0) }, 700)
    }

    /** Wait until the visible tiles are loaded (or give up after 12 s, e.g. offline). */
    private fun waitForTiles(started: Long, then: () -> Unit) {
        handler.postDelayed({
            if (cancelled) return@postDelayed
            val st = map.overlayManager.tilesOverlay.tileStates
            val ready = st.isDone && st.total > 0 && st.upToDate + st.expired >= st.total
            val waited = SystemClock.uptimeMillis() - started
            if (ready) anyTiles = true
            if ((ready && waited >= 1200) || waited > 12000) then()
            else { map.invalidate(); waitForTiles(started, then) }
        }, 500)
    }

    private fun capture(): Bitmap? = try {
        val bm = Bitmap.createBitmap(map.width, map.height, Bitmap.Config.ARGB_8888)
        map.draw(Canvas(bm))
        bm
    } catch (e: Throwable) { null }

    private fun write(log: LogData, maps: List<ReportMap>) {
        status.text = "Writing PDF…"
        val out = File(LogFileProvider.dir(act), csv.nameWithoutExtension + "_report.pdf")
        PdfReport.mapsHaveTiles = anyTiles
        Thread {
            val err = try { PdfReport.build(log, maps, out); null } catch (e: Throwable) { e.message ?: e.toString() }
            handler.post { if (!cancelled) finish(if (err == null) out else null, err?.let { "Report failed: $it" }) }
        }.start()
    }

    private fun finish(f: File?, err: String?) {
        try { map.onDetach() } catch (e: Exception) {}
        try { dialog.dismiss() } catch (e: Exception) {}
        if (!cancelled || f != null) done(f, err)
    }
}
