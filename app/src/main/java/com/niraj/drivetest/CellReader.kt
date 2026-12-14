package com.niraj.drivetest

import android.os.Build
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.SignalStrength
import android.telephony.TelephonyManager
import android.annotation.TargetApi

/** One cell (serving or neighbour), normalised across 2G/3G/4G/5G. */
data class CellRec(
    val rat: String,            // LTE, NR, WCDMA, GSM
    val registered: Boolean,
    val mcc: String? = null,
    val mnc: String? = null,
    val cid: Long? = null,      // ECI / NCI / UTRAN CID / GSM CID
    val nodeId: Long? = null,   // eNB ID / gNB ID / RNC ID
    val sector: Long? = null,   // local cell ID / sector
    val tac: Int? = null,       // TAC (4G/5G) or LAC (2G/3G)
    val pci: Int? = null,       // PCI / PSC / BSIC
    val arfcn: Int? = null,     // EARFCN / NR-ARFCN / UARFCN / ARFCN
    val band: String? = null,
    val bwMhz: Int? = null,
    val rsrp: Int? = null,      // RSRP / SS-RSRP / RSCP / RxLev(dBm)
    val rsrq: Int? = null,      // RSRQ / SS-RSRQ / Ec/No
    val sinr: Int? = null,      // RS-SNR / SS-SINR
    val rssi: Int? = null,
    val cqi: Int? = null,
    val ta: Int? = null,
    val level: Int? = null      // 0..4 bars
)

/** 5G NR leg of an LTE anchor (NSA / EN-DC). */
data class NrNsa(val ssRsrp: Int?, val ssRsrq: Int?, val ssSinr: Int?)

data class CellResult(val serving: CellRec?, val neighbors: List<CellRec>, val nsa: NrNsa?)

object CellReader {

    private fun Int.ok(): Int? =
        if (this == Int.MAX_VALUE || this == Int.MIN_VALUE) null else this

    private fun Int?.range(lo: Int, hi: Int): Int? = if (this != null && this in lo..hi) this else null

    fun read(tm: TelephonyManager?, cells: List<CellInfo>?, sig: SignalStrength?): CellResult {
        val parsed = cells.orEmpty().mapNotNull { runCatching { parse(it) }.getOrNull() }
        val regs = parsed.filter { it.registered }
        val op = runCatching { tm?.networkOperator }.getOrNull().orEmpty()
        var serving = regs.firstOrNull {
            op.length >= 5 && it.mcc == op.substring(0, 3) && it.mnc == op.substring(3)
        } ?: regs.firstOrNull()

        // Some phones leave signal fields empty in CellInfo; fill from SignalStrength.
        if (serving != null && serving.rat == "LTE" && serving.rsrp == null && sig != null && Build.VERSION.SDK_INT >= 29) {
            val l = sig.getCellSignalStrengths(CellSignalStrengthLte::class.java).firstOrNull()
            if (l != null) serving = serving.copy(
                rsrp = l.rsrp.ok().range(-156, -31),
                rsrq = l.rsrq.ok().range(-43, 20),
                sinr = l.rssnr.ok().range(-23, 40)
            )
        }

        val neighbors = parsed.filter { it !== serving && !it.registered }
            .sortedByDescending { it.rsrp ?: -999 }

        var nsa: NrNsa? = null
        if (sig != null && Build.VERSION.SDK_INT >= 29 && serving?.rat != "NR") {
            val nr = sig.getCellSignalStrengths(CellSignalStrengthNr::class.java).firstOrNull()
            if (nr != null) {
                val n = NrNsa(
                    nr.ssRsrp.ok().range(-156, -31),
                    nr.ssRsrq.ok().range(-43, 20),
                    nr.ssSinr.ok().range(-23, 40)
                )
                if (n.ssRsrp != null || n.ssSinr != null) nsa = n
            }
        }
        return CellResult(serving, neighbors, nsa)
    }

    private fun parse(info: CellInfo): CellRec? {
        if (Build.VERSION.SDK_INT >= 29 && isNr(info)) return parseNr(info)
        return when (info) {
            is CellInfoLte -> parseLte(info)
            is CellInfoWcdma -> parseWcdma(info)
            is CellInfoGsm -> parseGsm(info)
            else -> null
        }
    }

    @TargetApi(29)
    private fun isNr(info: CellInfo) = info is CellInfoNr

    @Suppress("DEPRECATION")
    private fun parseLte(info: CellInfoLte): CellRec {
        val id = info.cellIdentity
        val ss = info.cellSignalStrength
        val ci = id.ci.ok()?.toLong()
        val earfcn = id.earfcn.ok()
        val bands = if (Build.VERSION.SDK_INT >= 30)
            id.bands.takeIf { it.isNotEmpty() }?.joinToString("/") { "B$it" } else null
        val mcc = if (Build.VERSION.SDK_INT >= 28) id.mccString else id.mcc.ok()?.toString()
        val mnc = if (Build.VERSION.SDK_INT >= 28) id.mncString else id.mnc.ok()?.toString()
        return CellRec(
            rat = "LTE",
            registered = info.isRegistered,
            mcc = mcc, mnc = mnc,
            cid = ci,
            nodeId = ci?.shr(8),
            sector = ci?.and(0xFF),
            tac = id.tac.ok(),
            pci = id.pci.ok(),
            arfcn = earfcn,
            band = Bands.lte(earfcn) ?: bands,
            bwMhz = if (Build.VERSION.SDK_INT >= 28) id.bandwidth.ok()?.let { if (it > 0) it / 1000 else null } else null,
            rsrp = ss.rsrp.ok().range(-156, -31),
            rsrq = ss.rsrq.ok().range(-43, 20),
            sinr = ss.rssnr.ok().range(-23, 40),
            rssi = if (Build.VERSION.SDK_INT >= 29) ss.rssi.ok().range(-130, -10) else null,
            cqi = ss.cqi.ok().range(0, 15),
            ta = ss.timingAdvance.ok().range(0, 1282),
            level = ss.level
        )
    }

    @TargetApi(29)
    private fun parseNr(info: CellInfo): CellRec {
        val nrInfo = info as CellInfoNr
        val id = nrInfo.cellIdentity as CellIdentityNr
        val ss = nrInfo.cellSignalStrength as CellSignalStrengthNr
        val nci = id.nci.takeIf { it != Long.MAX_VALUE && it >= 0 }
        val arfcn = id.nrarfcn.ok()
        val bands = if (Build.VERSION.SDK_INT >= 30)
            id.bands.takeIf { it.isNotEmpty() }?.joinToString("/") { "n$it" } else null
        return CellRec(
            rat = "NR",
            registered = info.isRegistered,
            mcc = id.mccString, mnc = id.mncString,
            cid = nci,
            nodeId = nci?.shr(12),          // assumes 24-bit gNB ID
            sector = nci?.and(0xFFF),
            tac = id.tac.ok(),
            pci = id.pci.ok(),
            arfcn = arfcn,
            band = Bands.nr(arfcn) ?: bands,
            rsrp = ss.ssRsrp.ok().range(-156, -31),
            rsrq = ss.ssRsrq.ok().range(-43, 20),
            sinr = ss.ssSinr.ok().range(-23, 40),
            level = ss.level
        )
    }

    @Suppress("DEPRECATION")
    private fun parseWcdma(info: CellInfoWcdma): CellRec {
        val id = info.cellIdentity
        val ss = info.cellSignalStrength
        val cid = id.cid.ok()?.toLong()
        val mcc = if (Build.VERSION.SDK_INT >= 28) id.mccString else id.mcc.ok()?.toString()
        val mnc = if (Build.VERSION.SDK_INT >= 28) id.mncString else id.mnc.ok()?.toString()
        return CellRec(
            rat = "WCDMA",
            registered = info.isRegistered,
            mcc = mcc, mnc = mnc,
            cid = cid,
            nodeId = cid?.shr(16),
            sector = cid?.and(0xFFFF)?.rem(10),   // NTC: last digit of the cell ID = sector
            tac = id.lac.ok(),
            pci = id.psc.ok(),
            arfcn = id.uarfcn.ok(),
            band = Bands.umts(id.uarfcn.ok()),
            rsrp = ss.dbm.ok().range(-130, -20),
            rsrq = if (Build.VERSION.SDK_INT >= 30) ss.ecNo.ok().range(-30, 0) else null,
            level = ss.level
        )
    }

    @Suppress("DEPRECATION")
    private fun parseGsm(info: CellInfoGsm): CellRec {
        val id = info.cellIdentity
        val ss = info.cellSignalStrength
        val mcc = if (Build.VERSION.SDK_INT >= 28) id.mccString else id.mcc.ok()?.toString()
        val mnc = if (Build.VERSION.SDK_INT >= 28) id.mncString else id.mnc.ok()?.toString()
        return CellRec(
            rat = "GSM",
            registered = info.isRegistered,
            mcc = mcc, mnc = mnc,
            cid = id.cid.ok()?.toLong(),
            sector = id.cid.ok()?.toLong()?.rem(10),   // NTC: last digit of the cell ID = sector
            tac = id.lac.ok(),
            pci = id.bsic.ok(),
            arfcn = id.arfcn.ok(),
            band = Bands.gsm(id.arfcn.ok()),
            rsrp = ss.dbm.ok().range(-120, -20),
            rssi = if (Build.VERSION.SDK_INT >= 30) ss.rssi.ok().range(-120, -20) else null,
            ta = ss.timingAdvance.ok().range(0, 219),
            level = ss.level
        )
    }

    fun networkTypeName(t: Int): String = when (t) {
        1 -> "GPRS"; 2 -> "EDGE"; 3 -> "UMTS"; 8 -> "HSDPA"; 9 -> "HSUPA"
        10 -> "HSPA"; 15 -> "HSPA+"; 13 -> "LTE"; 19 -> "LTE-CA"; 20 -> "NR"
        16 -> "GSM"; 17 -> "TD-SCDMA"; 18 -> "IWLAN"
        else -> "Unknown"
    }

    fun primaryLabel(rat: String?) = when (rat) {
        "NR" -> "SS-RSRP"; "WCDMA" -> "RSCP"; "GSM" -> "RxLev"; else -> "RSRP"
    }

    fun qualityLabel(rat: String?) = when (rat) {
        "NR" -> "SS-RSRQ"; "WCDMA" -> "Ec/No"; "GSM" -> "—"; else -> "RSRQ"
    }

    fun sinrLabel(rat: String?) = when (rat) {
        "NR" -> "SS-SINR"; else -> "SINR"
    }
}

/** Frequency-number → band lookups (used when the phone doesn't report the band). */
/** Frequency-number → band and downlink frequency lookups. */
object Bands {
    // band, DL low edge (MHz), N_offs, range start, range end, common name
    private class Lte(val b: Int, val fLow: Double, val nOff: Int, val lo: Int, val hi: Int, val name: String)

    private val LTE = listOf(
        Lte(1, 2110.0, 0, 0, 599, "2100"), Lte(2, 1930.0, 600, 600, 1199, "1900"),
        Lte(3, 1805.0, 1200, 1200, 1949, "1800"), Lte(4, 2110.0, 1950, 1950, 2399, "AWS"),
        Lte(5, 869.0, 2400, 2400, 2649, "850"), Lte(7, 2620.0, 2750, 2750, 3449, "2600"),
        Lte(8, 925.0, 3450, 3450, 3799, "900"), Lte(12, 729.0, 5010, 5010, 5179, "700"),
        Lte(13, 746.0, 5180, 5180, 5279, "700"), Lte(17, 734.0, 5730, 5730, 5849, "700"),
        Lte(18, 860.0, 5850, 5850, 5999, "800"), Lte(19, 875.0, 6000, 6000, 6149, "800"),
        Lte(20, 791.0, 6150, 6150, 6449, "800"), Lte(25, 1930.0, 8040, 8040, 8689, "1900"),
        Lte(26, 859.0, 8690, 8690, 9039, "850"), Lte(28, 758.0, 9210, 9210, 9659, "700"),
        Lte(32, 1452.0, 9920, 9920, 10359, "1500"), Lte(38, 2570.0, 37750, 37750, 38249, "2600 TDD"),
        Lte(39, 1880.0, 38250, 38250, 38649, "1900 TDD"), Lte(40, 2300.0, 38650, 38650, 39649, "2300 TDD"),
        Lte(41, 2496.0, 39650, 39650, 41589, "2500 TDD"), Lte(42, 3400.0, 41590, 41590, 43589, "3500 TDD"),
        Lte(43, 3600.0, 43590, 43590, 45589, "3700 TDD"), Lte(66, 2110.0, 66436, 66436, 67335, "AWS-3"),
        Lte(71, 617.0, 68586, 68586, 68935, "600")
    )

    private val NAMES = mapOf(
        "B1" to "2100", "B2" to "1900", "B3" to "1800", "B5" to "850", "B7" to "2600", "B8" to "900",
        "B20" to "800", "B28" to "700", "B38" to "2600 TDD", "B40" to "2300 TDD", "B41" to "2500 TDD",
        "n1" to "2100", "n3" to "1800", "n5" to "850", "n8" to "900", "n28" to "700", "n41" to "2500",
        "n77" to "3700", "n78" to "3500", "n258" to "26 GHz"
    )

    fun lte(earfcn: Int?): String? {
        earfcn ?: return null
        return LTE.firstOrNull { earfcn in it.lo..it.hi }?.let { "B${it.b}" }
    }

    fun nr(arfcn: Int?): String? {
        arfcn ?: return null
        return when (arfcn) {
            in 620000..653333 -> "n78"
            in 653334..680000 -> "n77"
            in 499200..537999 -> "n41"
            in 151600..160600 -> "n28"
            in 422000..434000 -> "n1"
            in 361000..376000 -> "n3"
            in 185000..192000 -> "n8"
            in 173800..178800 -> "n5"
            in 2054166..2104165 -> "n258"
            else -> null
        }
    }

    fun umts(uarfcn: Int?): String? {
        uarfcn ?: return null
        return when (uarfcn) {
            in 10562..10838 -> "B1"
            in 2937..3088 -> "B8"
            in 4357..4458 -> "B5"
            in 9662..9938 -> "B2"
            else -> null
        }
    }

    fun gsm(arfcn: Int?): String? {
        arfcn ?: return null
        return when (arfcn) {
            in 0..124, in 975..1023 -> "GSM900"
            in 512..885 -> "DCS1800"
            in 128..251 -> "GSM850"
            else -> null
        }
    }

    /** Short band label with common frequency name, e.g. "B3 (1800)". */
    fun pretty(band: String?): String? {
        band ?: return null
        val first = band.substringBefore("/")
        val n = NAMES[first] ?: return band
        return "$band ($n)"
    }

    /** Downlink centre frequency in MHz for the given RAT and channel number. */
    fun dlMhz(rat: String?, ch: Int?): Double? {
        ch ?: return null
        return when (rat) {
            "LTE" -> LTE.firstOrNull { ch in it.lo..it.hi }?.let { it.fLow + 0.1 * (ch - it.nOff) }
            "NR" -> when {
                ch < 600000 -> 0.005 * ch
                ch < 2016667 -> 3000.0 + 0.015 * (ch - 600000)
                else -> 24250.08 + 0.06 * (ch - 2016667)
            }
            "WCDMA" -> when (ch) {
                in 2937..3088 -> 340.0 + 0.2 * ch
                else -> 0.2 * ch
            }
            "GSM" -> when (ch) {
                in 0..124 -> 935.0 + 0.2 * ch
                in 975..1023 -> 935.0 + 0.2 * (ch - 1024)
                in 512..885 -> 1805.2 + 0.2 * (ch - 512)
                in 128..251 -> 869.2 + 0.2 * (ch - 128)
                else -> null
            }
            else -> null
        }
    }

    fun mhzText(v: Double?): String? = v?.let { String.format(java.util.Locale.US, "%.1f", it) }
}
