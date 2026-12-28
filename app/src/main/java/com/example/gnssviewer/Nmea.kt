package com.example.gnssviewer

enum class Constellation(val label: String, val prefix: String, val color: Long) {
    GPS("GPS", "G", 0xFF4FC3F7),
    GLONASS("GLO", "R", 0xFFFFB74D),
    GALILEO("GAL", "E", 0xFF81C784),
    BEIDOU("BDS", "C", 0xFFE57373),
    QZSS("QZS", "J", 0xFFCE93D8),
    SBAS("SBA", "S", 0xFF90A4AE),
    UNKNOWN("GN", "?", 0xFFB0BEC5)
}

fun polar(talker: String, raw: Int): Pair<Constellation, Int> = when (talker) {
    "GP" -> if (raw > 32) Constellation.SBAS to (raw + 87) else Constellation.GPS to raw
    "GL" -> Constellation.GLONASS to (if (raw > 64) raw - 64 else raw)
    "GA" -> Constellation.GALILEO to raw
    "GB" -> Constellation.BEIDOU to (if (raw > 100) raw - 100 else raw)
    "GQ" -> Constellation.QZSS to (if (raw > 192) raw - 192 else raw)
    "GN" -> if (raw in 1..32) Constellation.GPS to raw else Constellation.UNKNOWN to raw
    else -> Constellation.UNKNOWN to raw
}

data class SvEntry(
    val constellation: Constellation,
    val svid: Int,
    val elevationDeg: Float?,
    val azimuthDeg: Float?,
    val cn0DbHz: Int?
)

sealed interface NmeaMessage {
    data class Gga(
        val fixQuality: Int, val numSv: Int, val hdop: Float?,
        val lat: Double?, val lon: Double?, val altM: Float?, val timeUtc: String?
    ) : NmeaMessage

    data class Gsa(
        val fixMode: Int, val used: List<Pair<Constellation, Int>>,
        val pdop: Float?, val hdop: Float?, val vdop: Float?
    ) : NmeaMessage

    data class Gsv(val talker: String, val entries: List<SvEntry>) : NmeaMessage

    data class Rmc(
        val valid: Boolean, val timeUtc: String?, val lat: Double?, val lon: Double?,
        val speedKnots: Float?, val courseDeg: Float?
    ) : NmeaMessage
}

object NmeaParser {

    fun checksumOk(line: String): Boolean {
        val star = line.lastIndexOf('*')
        if (star < 0 || star + 3 > line.length) return false
        val expected = line.substring(star + 1, star + 3).toIntOrNull(16) ?: return false
        var x = 0
        for (i in 1 until star) x = x xor line[i].code
        return x == expected
    }

    fun parse(raw: String): NmeaMessage? {
        val line = raw.trim()
        if (!line.startsWith("$") || !checksumOk(line)) return null
        val body = line.substring(1, line.lastIndexOf('*'))
        val f = body.split(',')
        if (f.size < 2) return null
        val tag = f[0]
        if (tag.length != 5) return null
        val talker = tag.substring(0, 2)
        return when (tag.substring(2)) {
            "GSV" -> parseGsv(talker, f)
            "GGA" -> parseGga(f)
            "GSA" -> parseGsa(talker, f)
            "RMC" -> parseRmc(f)
            else -> null
        }
    }

    private fun parseGsv(talker: String, f: List<String>): NmeaMessage.Gsv? {
        if (f.size < 4) return null
        val entries = ArrayList<SvEntry>()
        var i = 4
        while (i + 3 < f.size) {
            val rawId = f[i].trim().toIntOrNull()
            if (rawId != null && rawId > 0) {
                val (c, id) = polar(talker, rawId)
                entries += SvEntry(
                    constellation = c,
                    svid = id,
                    elevationDeg = f[i + 1].trim().toFloatOrNull(),
                    azimuthDeg = f[i + 2].trim().toFloatOrNull(),
                    cn0DbHz = f[i + 3].trim().toIntOrNull()
                )
            }
            i += 4
        }
        return NmeaMessage.Gsv(talker, entries)
    }

    private fun parseGga(f: List<String>): NmeaMessage.Gga? {
        if (f.size < 10) return null
        return NmeaMessage.Gga(
            fixQuality = f[6].toIntOrNull() ?: 0,
            numSv = f[7].toIntOrNull() ?: 0,
            hdop = f[8].toFloatOrNull(),
            lat = parseLatLon(f[2], f[3]),
            lon = parseLatLon(f[4], f[5]),
            altM = f[9].toFloatOrNull(),
            timeUtc = f[1].ifEmpty { null }
        )
    }

    private fun parseGsa(talker: String, f: List<String>): NmeaMessage.Gsa? {
        if (f.size < 18) return null
        val used = (3..14).mapNotNull { f[it].toIntOrNull() }
            .filter { it > 0 }
            .map { polar(talker, it) }
        return NmeaMessage.Gsa(
            fixMode = f[2].toIntOrNull() ?: 1,
            used = used,
            pdop = f[15].toFloatOrNull(),
            hdop = f[16].toFloatOrNull(),
            vdop = f[17].toFloatOrNull()
        )
    }

    private fun parseRmc(f: List<String>): NmeaMessage.Rmc? {
        if (f.size < 9) return null
        return NmeaMessage.Rmc(
            valid = f[2].uppercase().startsWith("A"),
            timeUtc = f[1].ifEmpty { null },
            lat = parseLatLon(f[3], f[4]),
            lon = parseLatLon(f[5], f[6]),
            speedKnots = f[7].toFloatOrNull(),
            courseDeg = f[8].toFloatOrNull()
        )
    }

    private fun parseLatLon(value: String, hemi: String): Double? {
        if (value.isEmpty() || hemi.isEmpty()) return null
        val dot = value.indexOf('.')
        if (dot < 3) return null
        val deg = value.substring(0, dot - 2).toDoubleOrNull() ?: return null
        val min = value.substring(dot - 2).toDoubleOrNull() ?: return null
        val sign = if (hemi == "S" || hemi == "W") -1 else 1
        return sign * (deg + min / 60.0)
    }
}

class NmeaLineAssembler(private val maxLen: Int = 160) {
    private val buf = StringBuilder()

    fun feed(chunk: ByteArray): List<String> {
        val out = ArrayList<String>()
        for (b in chunk) {
            when (val c = b.toInt().toChar()) {
                '\n' -> {
                    val line = buf.toString().trim()
                    if (line.startsWith("$") && line.length >= 6) out += line
                    buf.clear()
                }
                '\r' -> Unit
                '$' -> { buf.clear(); buf.append('$') }
                else -> {
                    if (buf.length >= maxLen) buf.clear() else buf.append(c)
                }
            }
        }
        return out
    }

    fun reset() { buf.clear() }
}