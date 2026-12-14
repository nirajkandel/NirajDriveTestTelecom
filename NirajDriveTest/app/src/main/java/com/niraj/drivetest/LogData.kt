package com.niraj.drivetest

import java.io.File

/** One row of a saved drive-test CSV. */
class LogRow(
    val date: String,
    val time: String,
    val lat: Double?,
    val lon: Double?,
    val speed: Double?,
    val operator: String,
    val rat: String,
    val siteId: String,
    val siteName: String,
    val sector: String,
    val band: String,
    val freq: String,
    val tac: String,
    val cid: String,
    val pci: String,
    val arfcn: String,
    val rsrp: Int?,
    val rsrq: Int?,
    val sinr: Int?,
    val mode: String
) {
    val hasGps get() = lat != null && lon != null
    /** Serving cell identity used for grouping and handover counting. */
    val cellKey get() = if (cid.isNotEmpty()) cid else "$siteId/$sector/$pci"
    val cellLabel: String
        get() {
            val s = siteId.ifEmpty { "?" }
            val sec = if (sector.isNotEmpty()) "-$sector" else ""
            return "$s$sec"
        }
}

class LogData(val file: File, val rows: List<LogRow>) {

    companion object {
        fun read(f: File): LogData {
            val table = SiteDb.readCsv(f.readText(Charsets.UTF_8))
            if (table.isEmpty()) return LogData(f, emptyList())
            val h = table[0].map { it.trim().removePrefix("﻿") }
            fun idx(vararg names: String): Int = names.map { h.indexOf(it) }.firstOrNull { it >= 0 } ?: -1
            val iDate = idx("Date"); val iTime = idx("Time")
            val iLat = idx("Latitude"); val iLon = idx("Longitude"); val iSpd = idx("Speed_kmh")
            val iOp = idx("Operator"); val iRat = idx("RAT")
            val iSite = idx("Site_ID"); val iName = idx("Site_Name")
            val iSec = idx("Sector", "Sector_LCID"); val iBand = idx("Band"); val iFreq = idx("DL_Freq_MHz")
            val iTac = idx("TAC_LAC"); val iCid = idx("Cell_ID_ECI_NCI_CID"); val iNode = idx("eNB_gNB_RNC_ID")
            val iPci = idx("PCI_PSC_BSIC"); val iArfcn = idx("ARFCN")
            val iRsrp = idx("RSRP_RSCP_dBm"); val iRsrq = idx("RSRQ_EcNo_dB"); val iSinr = idx("SINR_dB")
            val iMode = idx("Record_Mode")
            val rows = ArrayList<LogRow>(table.size)
            for (r in table.drop(1)) {
                if (r.size < 4) continue
                fun s(i: Int) = if (i >= 0 && i < r.size) r[i].trim() else ""
                val rat = s(iRat)
                val site = s(iSite).ifEmpty { s(iNode) }
                rows.add(LogRow(
                    s(iDate), s(iTime), s(iLat).toDoubleOrNull(), s(iLon).toDoubleOrNull(), s(iSpd).toDoubleOrNull(),
                    s(iOp), rat, site, s(iName), s(iSec),
                    s(iBand).ifEmpty { "" }, s(iFreq).ifEmpty { Bands.mhzText(Bands.dlMhz(rat, s(iArfcn).toIntOrNull())) ?: "" },
                    s(iTac), s(iCid), s(iPci), s(iArfcn),
                    s(iRsrp).toIntOrNull(), s(iRsrq).toIntOrNull(), s(iSinr).toIntOrNull(), s(iMode)
                ))
            }
            return LogData(f, rows)
        }
    }

    val gpsRows get() = rows.filter { it.hasGps }

    fun distanceKm(): Double {
        var d = 0.0
        var prev: LogRow? = null
        for (r in rows) {
            if (!r.hasGps) continue
            val p = prev
            if (p != null) {
                val m = SiteDb.distanceM(p.lat!!, p.lon!!, r.lat!!, r.lon!!)
                if (m < 500) d += m
            }
            prev = r
        }
        return d / 1000
    }

    fun handovers(): Int {
        var n = 0
        var last: String? = null
        for (r in rows) {
            if (r.cid.isEmpty() && r.pci.isEmpty()) continue
            val k = r.cellKey
            if (last != null && k != last) n++
            last = k
        }
        return n
    }
}

/** Shared colour scales for map dots, KML and the report. */
object Scale {
    fun rsrpBucket(v: Int?): Int = when {
        v == null -> 5
        v >= -80 -> 0
        v >= -90 -> 1
        v >= -100 -> 2
        v >= -110 -> 3
        else -> 4
    }
    val RSRP_LABELS = listOf("≥ -80 Excellent", "-80 to -90 Good", "-90 to -100 Fair", "-100 to -110 Poor", "< -110 Very poor", "No signal")
    val RSRP_COLORS = intArrayOf(C.GREEN, C.LIME, C.YELLOW, C.ORANGE, C.RED, C.NONE)

    fun sinrBucket(v: Int?): Int = when {
        v == null -> 4
        v >= 20 -> 0
        v >= 13 -> 1
        v >= 0 -> 2
        else -> 3
    }
    val SINR_LABELS = listOf("≥ 20 Excellent", "13 to 20 Good", "0 to 13 Fair", "< 0 Poor", "Not reported")
    val SINR_COLORS = intArrayOf(C.GREEN, C.LIME, C.YELLOW, C.RED, C.NONE)

    val CELL_PALETTE = intArrayOf(
        0xFF3B82F6.toInt(), 0xFFEF4444.toInt(), 0xFF22C55E.toInt(), 0xFFF59E0B.toInt(), 0xFFA855F7.toInt(),
        0xFF06B6D4.toInt(), 0xFFEC4899.toInt(), 0xFF84CC16.toInt(), 0xFF6366F1.toInt(), 0xFFF97316.toInt(),
        0xFF14B8A6.toInt(), 0xFF8B5CF6.toInt()
    )
}
