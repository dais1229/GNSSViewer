package com.example.gnssviewer

data class GnssSatellite(
    val constellation: Constellation,
    val svid: Int,
    val elevationDeg: Float,
    val azimuthDeg: Float,
    val cn0DbHz: Int?,
    val usedInFix: Boolean
)

data class GnssFix(
    val fixQuality: Int = 0,
    val fixMode: Int = 1,
    val lat: Double? = null,
    val lon: Double? = null,
    val altitudeM: Float? = null,
    val hdop: Float? = null,
    val pdop: Float? = null,
    val vdop: Float? = null,
    val satellitesInUse: Int = 0,
    val speedKnots: Float? = null,
    val courseDeg: Float? = null,
    val timeUtc: String? = null
)

data class GnssSnapshot(
    val satellites: List<GnssSatellite> = emptyList(),
    val fix: GnssFix = GnssFix(),
    val updatedAtMs: Long = 0L
)

class GnssAccumulator {

    private data class Key(val c: Constellation, val id: Int)
    private data class Timed(val sat: GnssSatellite, val at: Long)

    private val sats = HashMap<Key, Timed>()
    private val used = HashMap<Constellation, Set<Int>>()
    private var fix = GnssFix()

    fun accept(msg: NmeaMessage, nowMs: Long): GnssSnapshot {
        when (msg) {
            is NmeaMessage.Gsv -> msg.entries.forEach { e ->
                val el = e.elevationDeg
                val az = e.azimuthDeg
                if (el != null && az != null) {
                    sats[Key(e.constellation, e.svid)] = Timed(
                        GnssSatellite(e.constellation, e.svid, el, az, e.cn0DbHz, false),
                        nowMs
                    )
                }
            }

            is NmeaMessage.Gsa -> {
                msg.used.groupBy({ it.first }, { it.second })
                    .forEach { (c, ids) -> used[c] = ids.toSet() }
                fix = fix.copy(
                    fixMode = msg.fixMode,
                    pdop = msg.pdop ?: fix.pdop,
                    hdop = msg.hdop ?: fix.hdop,
                    vdop = msg.vdop ?: fix.vdop
                )
            }

            is NmeaMessage.Gga -> fix = fix.copy(
                fixQuality = msg.fixQuality,
                satellitesInUse = msg.numSv,
                hdop = msg.hdop ?: fix.hdop,
                lat = msg.lat ?: fix.lat,
                lon = msg.lon ?: fix.lon,
                altitudeM = msg.altM ?: fix.altitudeM,
                timeUtc = msg.timeUtc ?: fix.timeUtc
            )

            is NmeaMessage.Rmc -> fix = fix.copy(
                lat = msg.lat ?: fix.lat,
                lon = msg.lon ?: fix.lon,
                speedKnots = msg.speedKnots,
                courseDeg = msg.courseDeg,
                timeUtc = msg.timeUtc ?: fix.timeUtc
            )
        }

        val stale = sats.filterValues { nowMs - it.at > STALE_MS }.keys.toList()
        stale.forEach { sats.remove(it) }

        val list = sats.values.map { t ->
            val u = used[t.sat.constellation]?.contains(t.sat.svid) == true
            if (u) t.sat.copy(usedInFix = true) else t.sat
        }.sortedWith(compareBy<GnssSatellite> { it.constellation.ordinal }.thenBy { it.svid })

        return GnssSnapshot(list, fix, nowMs)
    }

    fun reset() {
        sats.clear(); used.clear(); fix = GnssFix()
    }

    companion object {
        const val STALE_MS = 3000L
    }
}