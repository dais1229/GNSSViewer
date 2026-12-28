package com.example.gnssviewer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class DemoTransport : GnssTransport {

    private val _frames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 128)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 8)
    override val frames: Flow<ByteArray> = _frames
    override val events: Flow<TransportEvent> = _events

    private var job: Job? = null

    override suspend fun connect(address: String) {
        _events.emit(TransportEvent.Connected)
        job = CoroutineScope(Dispatchers.Default).launch {
            var tick = 0
            while (isActive) {
                DemoNmea.cycle(tick++).forEach { line ->
                    _frames.emit("$line\r\n".toByteArray(Charsets.US_ASCII))
                }
                kotlinx.coroutines.delay(1000)
            }
        }
    }

    override suspend fun disconnect() {
        job?.cancel(); job = null
    }
}

object DemoNmea {

    private data class Def(
        val talker: String, val raw: Int,
        val az0: Float, val el0: Float, val amp: Float,
        val cn0: Int, val used: Boolean, val phase: Float
    )

    private data class Vis(val d: Def, val el: Float, val az: Float, val cn0: Int)

    private val defs = listOf(
        Def("GP", 5, 40f, 62f, 2f, 45, true, 0f),
        Def("GP", 12, 130f, 45f, 2f, 42, true, 1f),
        Def("GP", 19, 215f, 33f, 2f, 40, true, 2f),
        Def("GP", 24, 290f, 22f, 2f, 34, true, 3f),
        Def("GP", 7, 75f, 12f, 1f, 28, false, 4f),
        Def("GP", 15, 170f, 8f, 1f, 22, false, 5f),
        Def("GL", 68, 95f, 50f, 2f, 41, true, 0.5f),
        Def("GL", 73, 250f, 35f, 2f, 37, true, 1.5f),
        Def("GL", 80, 320f, 18f, 2f, 30, true, 2.5f),
        Def("GL", 77, 15f, 28f, 2f, 33, false, 3.5f),
        Def("GA", 3, 200f, 55f, 2f, 43, true, 0.2f),
        Def("GA", 11, 60f, 40f, 2f, 39, true, 1.2f),
        Def("GA", 26, 140f, 20f, 2f, 31, true, 2.2f),
        Def("GB", 104, 230f, 48f, 2f, 44, true, 0.7f),
        Def("GB", 110, 30f, 37f, 2f, 38, true, 1.7f),
        Def("GB", 125, 300f, 15f, 2f, 29, false, 2.7f),
        Def("GQ", 193, 190f, 58f, 2f, 46, true, 0.9f),
        Def("GQ", 195, 150f, 30f, 2f, 35, false, 2.9f)
    )

    private fun cs(body: String): String {
        var x = 0
        for (c in body) x = x xor c.code
        return "$" + body + "*" + x.toString(16).uppercase().padStart(2, '0')
    }

    private fun f0(v: Float): String = String.format(Locale.US, "%.0f", v)

    private fun latStr(v: Double): String {
        val a = abs(v); val d = a.toInt(); val m = (a - d) * 60.0
        return String.format(Locale.US, "%02d%08.5f", d, m)
    }

    private fun lonStr(v: Double): String {
        val a = abs(v); val d = a.toInt(); val m = (a - d) * 60.0
        return String.format(Locale.US, "%03d%08.5f", d, m)
    }

    fun cycle(tick: Int): List<String> {
        val t = tick.toFloat()
        val out = ArrayList<String>()

        val vis = defs.map { d ->
            val el = (d.el0 + d.amp * sin(t * 0.05f + d.phase)).coerceIn(0f, 89f)
            val az = (((d.az0 + t * 0.4f) % 360f) + 360f) % 360f
            val cn0 = (d.cn0 + (2f * sin(t * 0.11f + d.phase)).roundToInt()).coerceIn(5, 55)
            Vis(d, el, az, cn0)
        }

        vis.groupBy { it.d.talker }.forEach { (talker, list) ->
            val pages = (list.size + 3) / 4
            list.chunked(4).forEachIndexed { index, chunk ->
                val sb = StringBuilder()
                sb.append(talker).append("GSV,")
                    .append(pages).append(',').append(index + 1).append(',').append(list.size)
                chunk.forEach { v ->
                    sb.append(',').append(v.d.raw)
                        .append(',').append(f0(v.el))
                        .append(',').append(f0(v.az))
                        .append(',').append(v.cn0)
                }
                out += cs(sb.toString())
            }
        }

        vis.groupBy { it.d.talker }.forEach { (talker, list) ->
            val used = list.filter { it.d.used }.map { it.d.raw }
            val f = ArrayList<String>()
            f += talker + "GSA"
            f += "A"
            f += "3"
            for (i in 0 until 12) {
                f += used.getOrNull(i)?.let { String.format(Locale.US, "%02d", it) } ?: ""
            }
            f += "1.8"; f += "1.2"; f += "1.4"
            out += cs(f.joinToString(","))
        }

        val total = ((12 * 3600) + tick) % 86400
        val hh = total / 3600
        val mm = (total % 3600) / 60
        val ss = total % 60
        val timeStr = String.format(Locale.US, "%02d%02d%02d.00", hh, mm, ss)

        val lat = 35.6812 + 0.00005 * sin(t * 0.02f)
        val lon = 139.7671 + 0.00005 * sin(t * 0.015f)
        val usedCount = vis.count { it.d.used }

        out += cs(
            "GPGGA,$timeStr,${latStr(lat)},N,${lonStr(lon)},E,1,$usedCount," +
                "0.9,545.4,M,46.9,M,,"
        )
        out += cs(
            "GPRMC,$timeStr,A,${latStr(lat)},N,${lonStr(lon)},E,0.5,90.0,281226,,"
        )
        return out
    }
}