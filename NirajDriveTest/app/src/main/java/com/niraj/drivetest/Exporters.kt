package com.niraj.drivetest

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ───────────────────────────── KML ─────────────────────────────

object KmlWriter {

    private fun kmlColor(argb: Int): String {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return String.format(Locale.US, "ff%02x%02x%02x", b, g, r)
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun write(log: LogData, out: File) {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
        sb.append("<name>").append(esc(log.file.nameWithoutExtension)).append("</name>\n")
        for (i in Scale.RSRP_COLORS.indices) {
            sb.append("<Style id=\"r$i\"><IconStyle><color>").append(kmlColor(Scale.RSRP_COLORS[i]))
                .append("</color><scale>0.55</scale><Icon><href>http://maps.google.com/mapfiles/kml/shapes/shaded_dot.png</href></Icon></IconStyle><LabelStyle><scale>0</scale></LabelStyle></Style>\n")
        }
        sb.append("<Style id=\"site\"><IconStyle><color>ffed3a7c</color><scale>1.1</scale><Icon><href>http://maps.google.com/mapfiles/kml/shapes/triangle.png</href></Icon></IconStyle></Style>\n")

        // Drive route, one folder per RSRP class so layers can be toggled in Google Earth
        sb.append("<Folder><name>Drive route (RSRP)</name>\n")
        for (bucket in Scale.RSRP_LABELS.indices) {
            val pts = log.rows.filter { it.hasGps && Scale.rsrpBucket(it.rsrp) == bucket }
            if (pts.isEmpty()) continue
            sb.append("<Folder><name>").append(esc(Scale.RSRP_LABELS[bucket])).append(" (").append(pts.size).append(")</name>\n")
            for (r in pts) {
                sb.append("<Placemark><name>").append(r.rsrp ?: "-").append("</name><styleUrl>#r").append(bucket).append("</styleUrl>")
                sb.append("<description><![CDATA[")
                sb.append(r.date).append(' ').append(r.time).append("<br>")
                sb.append(r.rat).append(" · Site ").append(r.siteId)
                if (r.siteName.isNotEmpty() && r.siteName != r.siteId) sb.append(" (").append(r.siteName).append(")")
                sb.append(" · Sector ").append(r.sector).append(" · PCI ").append(r.pci).append("<br>")
                sb.append("Band ").append(r.band).append(" · DL ").append(r.freq).append(" MHz · ARFCN ").append(r.arfcn).append("<br>")
                sb.append("RSRP ").append(r.rsrp ?: "-").append(" dBm · RSRQ ").append(r.rsrq ?: "-")
                    .append(" dB · SINR ").append(r.sinr ?: "-").append(" dB")
                sb.append("]]></description>")
                sb.append("<Point><coordinates>").append(r.lon).append(',').append(r.lat).append(",0</coordinates></Point></Placemark>\n")
            }
            sb.append("</Folder>\n")
        }
        sb.append("</Folder>\n")

        // Sites that served during the drive (needs the uploaded site list for positions)
        val used = log.rows.map { it.siteId }.filter { it.isNotEmpty() }.toSet()
        val sites = used.mapNotNull { SiteDb.findById(it) }
        if (sites.isNotEmpty()) {
            sb.append("<Folder><name>Serving sites</name>\n")
            for (s in sites) {
                sb.append("<Placemark><name>").append(esc(s.siteId)).append("</name><styleUrl>#site</styleUrl><description>")
                    .append(esc(s.name)).append("</description><Point><coordinates>")
                    .append(s.lon).append(',').append(s.lat).append(",0</coordinates></Point></Placemark>\n")
            }
            sb.append("</Folder>\n")
        }
        sb.append("</Document>\n</kml>\n")
        out.writeText(sb.toString(), Charsets.UTF_8)
    }
}

// ───────────────────────────── PDF REPORT ─────────────────────────────

class ReportMap(val title: String, val bitmap: Bitmap?, val legend: List<Pair<String, Int>>)

object PdfReport {

    private const val W = 595
    private const val H = 842
    private const val M = 36f

    private class Doc(val out: File) {
        val pdf = PdfDocument()
        var page: PdfDocument.Page? = null
        lateinit var c: Canvas
        var y = 0f
        var pageNo = 0
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; typeface = Typeface.DEFAULT_BOLD; color = 0xFF0B1220.toInt() }
        val h2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; color = 0xFF0E7490.toInt() }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9.5f; color = 0xFF1F2937.toInt() }
        val bold = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9.5f; typeface = Typeface.DEFAULT_BOLD; color = 0xFF111827.toInt() }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8f; color = 0xFF6B7280.toInt() }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val line = Paint().apply { color = 0xFFE5E7EB.toInt(); strokeWidth = 0.7f }

        fun newPage() {
            finishPage()
            pageNo++
            val p = pdf.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            page = p
            c = p.canvas
            c.drawColor(0xFFFFFFFF.toInt())
            fill.color = 0xFF0B1220.toInt()
            c.drawRect(0f, 0f, W.toFloat(), 6f, fill)
            c.drawText("Niraj Drive Test · ${out.nameWithoutExtension}", M, H - 18f, small)
            val pn = "Page $pageNo"
            c.drawText(pn, W - M - small.measureText(pn), H - 18f, small)
            y = M
        }

        fun finishPage() { page?.let { pdf.finishPage(it) }; page = null }

        fun need(h: Float) { if (page == null || y + h > H - 40f) newPage() }

        fun heading(t: String) {
            need(40f)
            y += 10f
            c.drawText(t, M, y + 12f, h2)
            y += 18f
            c.drawLine(M, y, W - M, y, line)
            y += 8f
        }

        fun wrap(text: String, p: Paint, width: Float): List<String> {
            val out = ArrayList<String>()
            for (para in text.split("\n")) {
                var cur = ""
                for (w in para.split(" ")) {
                    val t = if (cur.isEmpty()) w else "$cur $w"
                    if (p.measureText(t) > width && cur.isNotEmpty()) { out.add(cur); cur = w } else cur = t
                }
                out.add(cur)
            }
            return out
        }

        fun paragraph(text: String, p: Paint = body, indent: Float = 0f) {
            for (l in wrap(text, p, W - 2 * M - indent)) {
                need(13f)
                c.drawText(l, M + indent, y + 10f, p)
                y += 13f
            }
        }

        fun bullet(text: String, color: Int = 0xFF0E7490.toInt()) {
            val lines = wrap(text, body, W - 2 * M - 14f)
            need(13f * lines.size)
            fill.color = color
            c.drawCircle(M + 4f, y + 7f, 2.6f, fill)
            for (l in lines) { c.drawText(l, M + 14f, y + 10f, body); y += 13f }
            y += 2f
        }

        /** Simple table; widths are fractions of the content width. */
        fun table(header: List<String>, rows: List<List<String>>, widths: List<Float>) {
            val cw = W - 2 * M
            fun drawRow(cells: List<String>, p: Paint, shade: Boolean) {
                need(15f)
                if (shade) { fill.color = 0xFFF3F4F6.toInt(); c.drawRect(M, y, W - M, y + 15f, fill) }
                var x = M
                for (i in cells.indices) {
                    val w = widths[i] * cw
                    var s = cells[i]
                    while (s.length > 1 && p.measureText(s) > w - 4f) s = s.dropLast(1)
                    c.drawText(s, x + 2f, y + 10.5f, p)
                    x += w
                }
                y += 15f
            }
            drawRow(header, bold, true)
            rows.forEachIndexed { i, r -> drawRow(r, body, i % 2 == 1) }
            y += 4f
        }

        fun bars(labels: List<String>, colors: IntArray, counts: IntArray, total: Int) {
            val labelW = 120f
            val barMax = W - 2 * M - labelW - 70f
            for (i in labels.indices) {
                if (counts[i] == 0 && i == labels.lastIndex) continue
                need(16f)
                val pct = if (total > 0) counts[i] * 100f / total else 0f
                c.drawText(labels[i], M, y + 10.5f, body)
                fill.color = 0xFFF3F4F6.toInt()
                c.drawRect(M + labelW, y + 2f, M + labelW + barMax, y + 13f, fill)
                fill.color = colors[i]
                c.drawRect(M + labelW, y + 2f, M + labelW + barMax * pct / 100f, y + 13f, fill)
                c.drawText(String.format(Locale.US, "%.1f%%  (%d)", pct, counts[i]), M + labelW + barMax + 6f, y + 10.5f, body)
                y += 16f
            }
            y += 4f
        }

        fun image(bm: Bitmap, maxH: Float) {
            val cw = W - 2 * M
            var w = cw
            var h = w * bm.height / bm.width
            if (h > maxH) { h = maxH; w = h * bm.width / bm.height }
            need(h + 6f)
            val x = M + (cw - w) / 2
            c.drawBitmap(bm, Rect(0, 0, bm.width, bm.height), RectF(x, y, x + w, y + h), null)
            line.style = Paint.Style.STROKE
            c.drawRect(x, y, x + w, y + h, line)
            line.style = Paint.Style.FILL
            y += h + 6f
        }

        fun legend(items: List<Pair<String, Int>>) {
            var x = M
            need(14f)
            for ((label, col) in items) {
                val w = 14f + small.measureText(label) + 12f
                if (x + w > W - M) { x = M; y += 13f; need(14f) }
                fill.color = col
                c.drawCircle(x + 4f, y + 7f, 4f, fill)
                c.drawText(label, x + 11f, y + 10f, small)
                x += w
            }
            y += 16f
        }

        fun close() {
            finishPage()
            FileOutputStream(out).use { pdf.writeTo(it) }
            pdf.close()
        }
    }

    private fun stats(v: List<Int>): List<String> {
        if (v.isEmpty()) return listOf("—", "—", "—", "—", "0")
        val s = v.sorted()
        return listOf(
            String.format(Locale.US, "%.1f", v.average()), s.first().toString(), s.last().toString(),
            s[s.size / 2].toString(), v.size.toString()
        )
    }

    private fun pct(n: Int, t: Int) = if (t == 0) 0.0 else n * 100.0 / t
    private fun f1(d: Double) = String.format(Locale.US, "%.1f", d)

    private fun seconds(t: String): Int? {
        val p = t.split(":")
        if (p.size != 3) return null
        return (p[0].toIntOrNull() ?: return null) * 3600 + (p[1].toIntOrNull() ?: return null) * 60 + (p[2].toIntOrNull() ?: return null)
    }

    private class CellStat(val key: String, val first: LogRow) {
        var n = 0
        val rsrp = ArrayList<Int>()
        val sinr = ArrayList<Int>()
    }

    fun build(log: LogData, maps: List<ReportMap>, out: File) {
        val d = Doc(out)
        val rows = log.rows
        val total = rows.size
        d.newPage()

        // ── title
        d.c.drawText("Drive Test Report", M, d.y + 20f, d.title)
        d.y += 30f
        d.paragraph(log.file.name + " · generated " + SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US).format(Date()), d.small)
        d.y += 4f

        if (total == 0) {
            d.paragraph("This log has no samples.")
            d.close(); return
        }

        // ── overview
        val first = rows.first(); val last = rows.last()
        val dur = run {
            val a = seconds(first.time); val b = seconds(last.time)
            if (a != null && b != null && first.date == last.date && b >= a) b - a else total
        }
        val km = log.distanceKm()
        val gps = rows.count { it.hasGps }
        val ho = log.handovers()
        val rats = rows.groupingBy { it.rat.ifEmpty { "No service" } }.eachCount().entries.sortedByDescending { it.value }
        val ops = rows.map { it.operator }.filter { it.isNotEmpty() }.distinct().joinToString(", ").ifEmpty { "—" }
        val mode = rows.map { it.mode }.firstOrNull { it.isNotEmpty() } ?: "All sites"
        val sitesServed = rows.map { it.siteId }.filter { it.isNotEmpty() }.distinct()

        d.heading("1. Overview")
        val ov = listOf(
            "Date" to (if (first.date == last.date) first.date else "${first.date} → ${last.date}"),
            "Time" to "${first.time} – ${last.time}",
            "Duration" to "${dur / 3600}h ${(dur % 3600) / 60}m ${dur % 60}s",
            "Samples" to "$total (GPS fix: $gps)",
            "Distance driven" to "${f1(km)} km" + if (dur > 0 && km > 0) "  (avg ${f1(km / (dur / 3600.0))} km/h)" else "",
            "Operator" to ops,
            "Record mode" to mode,
            "Technology" to rats.joinToString(", ") { "${it.key} ${f1(pct(it.value, total))}%" },
            "Serving sites" to "${sitesServed.size}",
            "Cell changes (handovers)" to "$ho" + if (km > 0.2) "  (${f1(ho / km)} per km)" else ""
        )
        for ((k, v) in ov) {
            d.need(14f)
            d.c.drawText(k, M, d.y + 10f, d.bold)
            val lines = d.wrap(v, d.body, W - 2 * M - 150f)
            for (l in lines) { d.need(13f); d.c.drawText(l, M + 150f, d.y + 10f, d.body); d.y += 13f }
        }

        // ── KPI
        val rsrp = rows.mapNotNull { it.rsrp }
        val rsrq = rows.mapNotNull { it.rsrq }
        val sinr = rows.mapNotNull { it.sinr }
        d.heading("2. Signal summary")
        d.table(
            listOf("Metric", "Average", "Min", "Max", "Median", "Samples"),
            listOf(listOf("RSRP / RSCP (dBm)") + stats(rsrp), listOf("RSRQ / EcNo (dB)") + stats(rsrq), listOf("SINR (dB)") + stats(sinr)),
            listOf(0.3f, 0.14f, 0.14f, 0.14f, 0.14f, 0.14f)
        )

        d.heading("3. RSRP distribution")
        val rc = IntArray(Scale.RSRP_LABELS.size)
        rows.forEach { rc[Scale.rsrpBucket(it.rsrp)]++ }
        d.bars(Scale.RSRP_LABELS, Scale.RSRP_COLORS, rc, total)
        if (sinr.isNotEmpty()) {
            d.heading("4. SINR distribution")
            val sc = IntArray(Scale.SINR_LABELS.size)
            rows.forEach { sc[Scale.sinrBucket(it.sinr)]++ }
            d.bars(Scale.SINR_LABELS, Scale.SINR_COLORS, sc, total)
        }

        // ── cell stats
        val cells = LinkedHashMap<String, CellStat>()
        for (r in rows) {
            if (r.rat.isEmpty()) continue
            val k = "${r.siteId}|${r.sector}|${r.pci}|${r.band}"
            val cs = cells.getOrPut(k) { CellStat(k, r) }
            cs.n++
            r.rsrp?.let { cs.rsrp.add(it) }
            r.sinr?.let { cs.sinr.add(it) }
        }
        val cellList = cells.values.sortedByDescending { it.n }

        // ── weak spots: runs of ≥5 consecutive samples below -110 dBm
        class Spot(val start: LogRow, val mid: LogRow, val len: Int, val min: Int)
        val spots = ArrayList<Spot>()
        var runStart = -1
        for (i in 0..rows.size) {
            val weak = i < rows.size && (rows[i].rsrp ?: 0) < -110 && rows[i].rsrp != null
            if (weak && runStart < 0) runStart = i
            if (!weak && runStart >= 0) {
                val len = i - runStart
                if (len >= 5) {
                    val seg = rows.subList(runStart, i)
                    val mid = seg.filter { it.hasGps }.let { g -> if (g.isEmpty()) seg[len / 2] else g[g.size / 2] }
                    spots.add(Spot(seg.first(), mid, len, seg.mapNotNull { it.rsrp }.minOrNull() ?: 0))
                }
                runStart = -1
            }
        }

        // ── analysis
        d.heading("5. Analysis")
        val withRsrp = rsrp.size
        if (withRsrp > 0) {
            val cov = pct(rsrp.count { it >= -100 }, withRsrp)
            val poor = pct(rsrp.count { it < -110 }, withRsrp)
            val grade = when { cov >= 95 -> "excellent"; cov >= 85 -> "good"; cov >= 70 -> "acceptable"; else -> "poor" }
            d.bullet("Coverage is $grade: ${f1(cov)}% of samples are at or above -100 dBm (average ${f1(rsrp.average())} dBm).",
                if (cov >= 85) C.GREEN else if (cov >= 70) C.YELLOW else C.RED)
            if (poor > 2) d.bullet("${f1(poor)}% of samples are below -110 dBm (very weak). ${spots.size} weak area(s) of 5 s or longer are listed in section 8 — check antenna tilt/azimuth, obstruction, or need for a new site / capacity there.", C.RED)
        }
        if (sinr.isNotEmpty()) {
            val bad = pct(sinr.count { it < 0 }, sinr.size)
            val avg = sinr.average()
            if (bad > 10) d.bullet("Interference is high: ${f1(bad)}% of samples have SINR below 0 dB (average ${f1(avg)} dB). Check overshooting cells, overlapping sectors, tilts and PCI mod-3 planning.", C.RED)
            else d.bullet("Signal quality is ${if (avg >= 13) "good" else "fair"}: average SINR ${f1(avg)} dB, ${f1(bad)}% of samples below 0 dB.", if (avg >= 13) C.GREEN else C.YELLOW)
        }
        if (rsrq.isNotEmpty() && rsrq.average() < -12)
            d.bullet("Average RSRQ is ${f1(rsrq.average())} dB, which points to high load or interference on the serving cells.", C.ORANGE)
        val lteShare = pct(rows.count { it.rat == "LTE" || it.rat == "NR" }, total)
        val noSvc = pct(rows.count { it.rat.isEmpty() }, total)
        if (lteShare < 95 && lteShare > 0) d.bullet("4G/5G was available ${f1(lteShare)}% of the time; the rest fell back to 3G/2G or had no service.", C.ORANGE)
        if (noSvc > 0.5) d.bullet("No service for ${f1(noSvc)}% of samples.", C.RED)
        if (km > 0.5) {
            val perKm = ho / km
            d.bullet("${ho} cell changes over ${f1(km)} km (${f1(perKm)} per km)" + if (perKm > 3) " — frequent handovers, possible ping-pong; review neighbour lists and handover offsets." else ".", if (perKm > 3) C.ORANGE else C.GREEN)
        }
        if (mode.startsWith("Site")) {
            d.bullet("Only the selected site was recorded ($mode); neighbour cells were not logged.")
            val bySector = cellList.groupBy { it.first.sector }
            for ((sec, list) in bySector.entries.sortedBy { it.key }) {
                val n = list.sumOf { it.n }
                val r = list.flatMap { it.rsrp }
                val s = list.flatMap { it.sinr }
                d.bullet("Sector ${sec.ifEmpty { "?" }}: $n samples, avg RSRP ${if (r.isEmpty()) "—" else f1(r.average())} dBm, avg SINR ${if (s.isEmpty()) "—" else f1(s.average())} dB, PCI ${list.map { it.first.pci }.distinct().joinToString("/")}.")
            }
        }
        // PCI mod-3 clash between sectors of the same site and band (LTE)
        val clashes = cellList.filter { it.first.rat == "LTE" && it.first.pci.toIntOrNull() != null }
            .groupBy { "${it.first.siteId}|${it.first.band}" }
            .flatMap { (_, l) ->
                val distinct = l.distinctBy { it.first.pci }
                distinct.groupBy { it.first.pci.toInt() % 3 }.values.filter { g -> g.map { it.first.sector }.distinct().size > 1 }
                    .map { g -> "Site ${g.first().first.siteId} ${g.first().first.band}: PCI ${g.joinToString(", ") { it.first.pci }}" }
            }
        if (clashes.isNotEmpty()) d.bullet("Possible PCI mod-3 conflict between sectors of the same site: " + clashes.take(5).joinToString("; ") + ".", C.ORANGE)

        // ── maps
        if (maps.isNotEmpty()) {
            d.heading("6. Maps")
            var n = 0
            for (m in maps) {
                if (m.bitmap == null) continue
                n++
                d.need(330f)
                d.paragraph(m.title, d.bold)
                d.image(m.bitmap, 300f)
                d.legend(m.legend)
            }
            if (n == 0) d.paragraph("Map images could not be made (no GPS points in this log).")
            else if (maps.any { it.bitmap != null } && !mapsHaveTiles) d.paragraph("Note: the background map needs internet. Without it only the route is drawn.", d.small)
        }

        // ── cell table
        d.heading("7. Serving cells")
        d.table(
            listOf("Site ID", "Site name", "Sector", "PCI", "Band", "DL MHz", "Samples", "Share", "Avg RSRP", "Avg SINR"),
            cellList.take(30).map {
                val r = it.first
                listOf(
                    r.siteId.ifEmpty { "—" }, r.siteName.ifEmpty { "—" }, r.sector.ifEmpty { "—" }, r.pci.ifEmpty { "—" },
                    r.band.ifEmpty { r.rat }, r.freq.ifEmpty { "—" }, it.n.toString(), f1(pct(it.n, total)) + "%",
                    if (it.rsrp.isEmpty()) "—" else f1(it.rsrp.average()), if (it.sinr.isEmpty()) "—" else f1(it.sinr.average())
                )
            },
            listOf(0.11f, 0.17f, 0.07f, 0.07f, 0.13f, 0.09f, 0.09f, 0.08f, 0.1f, 0.09f)
        )
        if (cellList.size > 30) d.paragraph("…and ${cellList.size - 30} more cells (see the CSV).", d.small)

        d.heading("8. Weak coverage areas (RSRP < -110 dBm for 5 s or more)")
        if (spots.isEmpty()) d.paragraph("None found.")
        else d.table(
            listOf("Time", "Length", "Min RSRP", "Site / sector", "Latitude", "Longitude"),
            spots.sortedByDescending { it.len }.take(15).map {
                listOf(it.start.time, "${it.len} s", "${it.min} dBm", it.mid.cellLabel,
                    it.mid.lat?.let { v -> String.format(Locale.US, "%.5f", v) } ?: "—",
                    it.mid.lon?.let { v -> String.format(Locale.US, "%.5f", v) } ?: "—")
            },
            listOf(0.14f, 0.12f, 0.14f, 0.24f, 0.18f, 0.18f)
        )

        d.close()
    }

    /** Set by the caller when map tiles were loaded for the screenshots. */
    var mapsHaveTiles = true
}
