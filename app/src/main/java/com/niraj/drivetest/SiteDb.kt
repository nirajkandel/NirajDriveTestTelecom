package com.niraj.drivetest

import android.content.Context
import android.net.Uri
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class Site(
    val siteId: String,
    val name: String,
    val lat: Double,
    val lon: Double
)

/** How the serving cell was tied to a site. */
data class SiteMatch(val site: Site?, val key: String, val label: String)

/**
 * The user's site list (Site ID, Name, Lat, Long and optional eNB/gNB/Cell ID),
 * imported from CSV or Excel (.xlsx) and kept in the app's private storage.
 */
object SiteDb {

    var sites: List<Site> = emptyList(); private set
    var sourceName: String = ""; private set
    private val bySiteId = HashMap<String, Site>()
    private val byEnb = HashMap<Long, Site>()
    private val byGnb = HashMap<Long, Site>()
    private val byCid = HashMap<Long, Site>()
    /** Number inside the Site ID, e.g. KTM321_TTC → 321 (NTC eNB 1321 ends with it). */
    private val byNum = HashMap<Long, MutableList<Site>>()
    private var loaded = false

    private fun store(ctx: Context) = File(ctx.filesDir, "sites.tsv")

    val isEmpty get() = sites.isEmpty()

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = store(ctx)
        if (!f.exists()) return
        try {
            val lines = f.readLines(Charsets.UTF_8)
            sourceName = lines.firstOrNull()?.removePrefix("#") ?: ""
            val rows = lines.drop(1).map { it.split('\t') }
            build(rows.map { r -> Imported(r[0], r[1], r[2].toDouble(), r[3].toDouble(), r[4].toLongOrNull(), r[5].toLongOrNull(), r[6].toLongOrNull()) })
        } catch (e: Exception) {
            clearMemory()
        }
    }

    fun clear(ctx: Context) {
        store(ctx).delete()
        clearMemory()
        sourceName = ""
    }

    private fun clearMemory() {
        sites = emptyList(); bySiteId.clear(); byEnb.clear(); byGnb.clear(); byCid.clear(); byNum.clear()
    }

    private class Imported(
        val siteId: String, val name: String, val lat: Double, val lon: Double,
        val enb: Long?, val gnb: Long?, val cid: Long?
    )

    private fun build(rows: List<Imported>) {
        clearMemory()
        val list = ArrayList<Site>()
        for (r in rows) {
            val key = r.siteId.trim().uppercase()
            val site = bySiteId[key] ?: Site(r.siteId.trim(), r.name.trim(), r.lat, r.lon).also {
                bySiteId[key] = it; list.add(it)
            }
            r.enb?.let { byEnb[it] = site }
            r.gnb?.let { byGnb[it] = site }
            r.cid?.let { byCid[it] = site }
        }
        sites = list
        for (st in list) {
            val digits = Regex("\\d+").find(st.siteId)?.value ?: continue
            digits.toLongOrNull()?.let { byNum.getOrPut(it) { ArrayList() }.add(st) }
        }
    }

    /**
     * Site whose ID number is the end of the eNB/gNB ID (eNB 1321 → KTM321),
     * the nearest one to the phone when several districts share the number.
     */
    private fun byNodeNumber(node: Long, lat: Double?, lon: Double?): Site? {
        val cands = ArrayList<Pair<Site, Int>>()
        var mod = 10L
        while (mod <= 1_000_000L) {
            val rem = node % mod
            if (rem * 10 >= mod || mod == 10L) byNum[rem]?.forEach { cands.add(Pair(it, rem.toString().length)) }
            mod *= 10
        }
        if (cands.isEmpty()) return null
        if (lat != null && lon != null) {
            val near = cands.map { Triple(it.first, it.second, distanceM(lat, lon, it.first.lat, it.first.lon)) }
                .filter { it.third < 20000 }
            if (near.isEmpty()) return null
            // closest wins; on near-ties the longer number match wins
            return near.sortedWith(compareBy<Triple<Site, Int, Double>> { (it.third / 3000).toInt() }.thenByDescending { it.second }.thenBy { it.third }).first().first
        }
        return cands.maxByOrNull { it.second }?.first
    }

    /** Find the site of the serving cell (by eNB/gNB ID, cell ID, or Site ID = eNB ID). */
    fun match(c: CellRec?, lat: Double? = null, lon: Double? = null): SiteMatch? {
        c ?: return null
        val node = c.nodeId
        var site: Site? = null
        if (c.cid != null) site = byCid[c.cid]
        if (site == null && node != null) {
            site = when (c.rat) {
                "LTE" -> byEnb[node]
                "NR" -> byGnb[node] ?: byEnb[node]
                else -> null
            }
        }
        if (site == null && node != null && (c.rat == "LTE" || c.rat == "NR")) site = bySiteId[node.toString()]
        if (site == null && node != null && (c.rat == "LTE" || c.rat == "NR")) site = byNodeNumber(node, lat, lon)
        if (site == null && c.rat == "GSM" && c.cid != null) site = bySiteId[c.cid.toString()]
        // 2G/3G: cell ID = site number + sector digit (e.g. 3211 → site 321, sector 1)
        if (site == null && (c.rat == "GSM" || c.rat == "WCDMA") && c.cid != null) {
            val local = if (c.rat == "WCDMA") c.cid and 0xFFFF else c.cid
            site = byNodeNumber(local / 10, lat, lon)
        }
        val key = site?.siteId ?: when (c.rat) {
            "LTE", "NR" -> node?.toString()
            "WCDMA" -> c.cid?.let { ((it and 0xFFFF) / 10).toString() }
            else -> c.cid?.let { (it / 10).toString() }
        } ?: return null
        val label = when {
            site != null -> site.siteId
            c.rat == "LTE" -> "eNB $key"
            c.rat == "NR" -> "gNB $key"
            else -> "Site no. $key"
        }
        return SiteMatch(site, key, label)
    }

    fun findById(id: String): Site? = bySiteId[id.trim().uppercase()]

    fun nearest(lat: Double, lon: Double, n: Int): List<Pair<Site, Double>> =
        sites.asSequence().map { Pair(it, distanceM(lat, lon, it.lat, it.lon)) }
            .sortedBy { it.second }.take(n).toList()

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun distText(m: Double): String =
        if (m < 1000) "${m.toInt()} m" else String.format(java.util.Locale.US, "%.1f km", m / 1000)

    // ───────────── import ─────────────

    class ImportResult(val ok: Boolean, val count: Int, val message: String)

    fun import(ctx: Context, uri: Uri, displayName: String): ImportResult {
        val table: List<List<String>> = try {
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                val bytes = ins.readBytes()
                val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
                when {
                    isZip -> readXlsx(bytes.inputStream())
                    displayName.lowercase().endsWith(".xls") ->
                        return ImportResult(false, 0, "Old .xls format is not supported. In Excel use Save As → .xlsx or .csv")
                    else -> readCsv(String(bytes, Charsets.UTF_8))
                }
            } ?: return ImportResult(false, 0, "Could not open the file")
        } catch (e: Exception) {
            return ImportResult(false, 0, "Could not read the file: ${e.message}")
        }

        // find header row (first row that has a latitude column)
        val headerIdx = table.indexOfFirst { row -> row.any { norm(it).startsWith("lat") } }
        if (headerIdx < 0) return ImportResult(false, 0, "No Latitude column found. Required columns: Site ID, Site Name, Latitude, Longitude")
        val h = table[headerIdx].map { norm(it) }
        fun col(vararg tests: (String) -> Boolean): Int = h.indexOfFirst { name -> tests.any { it(name) } }
        val cLat = col({ it.startsWith("lat") })
        val cLon = col({ it.startsWith("lon") }, { it.startsWith("lng") }, { it == "long" })
        val cId = col({ it == "siteid" }, { it == "site" }, { it == "sitecode" }, { it == "siteno" }, { it.startsWith("siteid") }, { it == "id" })
        val cName = col({ it == "sitename" }, { it == "name" }, { it.contains("name") })
        val cEnb = col({ it.contains("enb") }, { it.contains("enodeb") })
        val cGnb = col({ it.contains("gnb") })
        val cCid = col({ it == "ci" }, { it == "cid" }, { it == "cellid" }, { it == "eci" }, { it == "nci" })
        if (cLon < 0) return ImportResult(false, 0, "No Longitude column found")
        if (cId < 0 && cName < 0) return ImportResult(false, 0, "No Site ID or Site Name column found")

        val out = ArrayList<Imported>()
        for (row in table.drop(headerIdx + 1)) {
            fun cell(i: Int) = if (i >= 0 && i < row.size) row[i].trim() else ""
            var lat = cell(cLat).toDoubleOrNull() ?: continue
            var lon = cell(cLon).toDoubleOrNull() ?: continue
            if (lat == 0.0 && lon == 0.0) continue
            if (kotlin.math.abs(lat) > 90 && kotlin.math.abs(lon) <= 90) { val t = lat; lat = lon; lon = t }
            val id = cell(cId).ifEmpty { cell(cName) }.removeSuffix(".0")
            if (id.isEmpty()) continue
            out.add(Imported(
                id.replace('\t', ' '),
                cell(cName).ifEmpty { id }.replace('\t', ' '),
                lat, lon,
                cell(cEnb).removeSuffix(".0").toLongOrNull(),
                cell(cGnb).removeSuffix(".0").toLongOrNull(),
                cell(cCid).removeSuffix(".0").toLongOrNull()
            ))
        }
        if (out.isEmpty()) return ImportResult(false, 0, "No rows with valid latitude/longitude found")

        build(out)
        sourceName = displayName
        try {
            store(ctx).bufferedWriter(Charsets.UTF_8).use { w ->
                w.write("#$displayName\n")
                for (r in out) {
                    w.write(listOf(r.siteId, r.name, r.lat, r.lon, r.enb ?: "", r.gnb ?: "", r.cid ?: "").joinToString("\t"))
                    w.write("\n")
                }
            }
        } catch (e: Exception) { }
        return ImportResult(true, sites.size, "Loaded ${sites.size} sites from $displayName")
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** CSV with comma, semicolon or tab separator and quoted fields. */
    fun readCsv(text: String): List<List<String>> {
        val t = text.removePrefix("﻿")
        val firstLine = t.lineSequence().firstOrNull() ?: ""
        val sep = listOf(',', ';', '\t').maxByOrNull { c -> firstLine.count { it == c } } ?: ','
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < t.length) {
            val ch = t[i]
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < t.length && t[i + 1] == '"') { sb.append('"'); i++ } else quoted = false
                } else sb.append(ch)
            } else when (ch) {
                '"' -> quoted = true
                sep -> { row.add(sb.toString()); sb.setLength(0) }
                '\r' -> {}
                '\n' -> { row.add(sb.toString()); sb.setLength(0); rows.add(row); row = ArrayList() }
                else -> sb.append(ch)
            }
            i++
        }
        if (sb.isNotEmpty() || row.isNotEmpty()) { row.add(sb.toString()); rows.add(row) }
        return rows
    }

    /** Minimal .xlsx reader: first worksheet, shared + inline strings. */
    private fun readXlsx(ins: InputStream): List<List<String>> {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ins).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val n = e.name
                if (n == "xl/sharedStrings.xml" || (n.startsWith("xl/worksheets/sheet") && n.endsWith(".xml")))
                    entries[n] = z.readBytes()
            }
        }
        val shared = ArrayList<String>()
        entries["xl/sharedStrings.xml"]?.let { data ->
            val p = Xml.newPullParser()
            p.setInput(data.inputStream(), "UTF-8")
            var inSi = false
            var inT = false
            val sb = StringBuilder()
            while (p.eventType != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "si" -> { inSi = true; sb.setLength(0) }
                        "t" -> inT = inSi
                    }
                    XmlPullParser.TEXT -> if (inT) sb.append(p.text)
                    XmlPullParser.END_TAG -> when (p.name) {
                        "t" -> inT = false
                        "si" -> { shared.add(sb.toString()); inSi = false }
                    }
                }
                p.next()
            }
        }
        val sheetName = entries.keys.filter { it.startsWith("xl/worksheets/sheet") }
            .minByOrNull { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 999 } ?: return emptyList()
        val p = Xml.newPullParser()
        p.setInput(entries[sheetName]!!.inputStream(), "UTF-8")
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        var colIdx = 0
        var type = ""
        var inV = false
        var inIs = false
        val sb = StringBuilder()
        while (p.eventType != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "row" -> row = ArrayList()
                    "c" -> {
                        val ref = p.getAttributeValue(null, "r") ?: ""
                        colIdx = colIndex(ref).takeIf { it >= 0 } ?: row.size
                        type = p.getAttributeValue(null, "t") ?: ""
                        sb.setLength(0)
                    }
                    "v" -> inV = true
                    "is" -> inIs = true
                }
                XmlPullParser.TEXT -> if (inV || inIs) sb.append(p.text)
                XmlPullParser.END_TAG -> when (p.name) {
                    "v" -> inV = false
                    "is" -> inIs = false
                    "c" -> {
                        val raw = sb.toString()
                        val v = if (type == "s") raw.toIntOrNull()?.let { shared.getOrNull(it) } ?: "" else raw
                        while (row.size < colIdx) row.add("")
                        if (row.size == colIdx) row.add(v) else row[colIdx] = v
                    }
                    "row" -> rows.add(row)
                }
            }
            p.next()
        }
        return rows
    }

    private fun colIndex(ref: String): Int {
        var n = 0
        var any = false
        for (ch in ref) {
            if (ch in 'A'..'Z') { n = n * 26 + (ch - 'A' + 1); any = true } else break
        }
        return if (any) n - 1 else -1
    }
}
