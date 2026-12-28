package com.example.gnssviewer

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
fun GnssTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF4FC3F7),
            background = Color(0xFF101418),
            surface = Color(0xFF161B22),
            onSurface = Color(0xFFE6EDF3)
        ),
        content = content
    )
}

@Composable
fun AppScreen(vm: GnssViewModel = viewModel()) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()

    val scanner = vm.scanner
    val devices by scanner.devices.collectAsStateWithLifecycle()
    val scanning by scanner.scanning.collectAsStateWithLifecycle()

    val context = LocalContext.current
    var showDevices by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            showDevices = true
            scanner.start()
        } else {
            Toast.makeText(context, "Bluetoothの権限が必要です", Toast.LENGTH_LONG).show()
        }
    }

    fun onScanClick() {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            Toast.makeText(context, "Bluetooth非搭載です", Toast.LENGTH_SHORT).show()
            return
        }
        if (!adapter.isEnabled) {
            Toast.makeText(context, "BluetoothをONにしてください", Toast.LENGTH_SHORT).show()
            return
        }
        val needed =
            if (Build.VERSION.SDK_INT >= 31)
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

        val allGranted = needed.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        if (allGranted) {
            showDevices = true
            scanner.start()
        } else {
            permLauncher.launch(needed)
        }
    }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                ConnectionCard(connection, message, onScan = { onScanClick() },
                    onDemo = { vm.demo() }, onDisconnect = { vm.disconnect() })
            }
            item { SkyplotCard(snapshot) }
            item { SignalCard(snapshot) }
            item { FixCard(snapshot) }
            item { LogCard(log, showLog) { showLog = !showLog } }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showDevices) {
        DeviceDialog(
            devices = devices,
            scanning = scanning,
            onDismiss = { showDevices = false; scanner.stop() },
            onPick = { d -> showDevices = false; scanner.stop(); vm.connect(d) }
        )
    }
}

@Composable
private fun ConnectionCard(
    connection: ConnectionState,
    message: String?,
    onScan: () -> Unit,
    onDemo: () -> Unit,
    onDisconnect: () -> Unit
) {
    val (label, color) = when (connection) {
        ConnectionState.IDLE -> "未接続" to Color.Gray
        ConnectionState.CONNECTING -> "接続中…" to Color.Yellow
        ConnectionState.CONNECTED -> "受信機に接続中" to Color(0xFF81C784)
        ConnectionState.DEMO -> "デモ表示中" to Color(0xFF4FC3F7)
    }
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(8.dp))
                Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            if (message != null) {
                Spacer(Modifier.height(4.dp))
                Text(message, style = MaterialTheme.typography.bodySmall, color = Color(0xFF9FB0C0))
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onScan, enabled = connection != ConnectionState.CONNECTING) {
                    Text("受信機を探す")
                }
                OutlinedButton(onClick = onDemo) { Text("デモ") }
                if (connection == ConnectionState.CONNECTED || connection == ConnectionState.DEMO) {
                    OutlinedButton(onClick = onDisconnect) { Text("切断") }
                }
            }
        }
    }
}

@Composable
private fun SkyplotCard(snapshot: GnssSnapshot) {
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text("スカイプロット", style = MaterialTheme.typography.titleMedium)
            Text("中心=天頂 / 外周=地平線・Nが上", fontSize = 11.sp, color = Color(0xFF9FB0C0))
            Spacer(Modifier.height(8.dp))
            Skyplot(snapshot.satellites, Modifier.fillMaxWidth().aspectRatio(1.1f))
            Spacer(Modifier.height(8.dp))
            Legend(snapshot.satellites)
        }
    }
}

@Composable
private fun Skyplot(sats: List<GnssSatellite>, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = min(cx, cy) * 0.80f

        val grid = Color.White.copy(alpha = 0.15f)
        val gridStroke = 1.5.dp.toPx()

        drawCircle(grid, r, Offset(cx, cy), style = Stroke(gridStroke))
        drawCircle(grid, r * 2f / 3f, Offset(cx, cy), style = Stroke(gridStroke))
        drawCircle(grid, r / 3f, Offset(cx, cy), style = Stroke(gridStroke))
        drawLine(grid, Offset(cx - r, cy), Offset(cx + r, cy), gridStroke)
        drawLine(grid, Offset(cx, cy - r), Offset(cx, cy + r), gridStroke)

        val canvas = drawContext.canvas.nativeCanvas
        val labelPaint = android.graphics.Paint().apply {
            color = android.graphics.Color.argb(180, 255, 255, 255)
            textSize = 12.dp.toPx()
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
        }
        val satPaint = android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE
            textSize = 10.dp.toPx()
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
        }

        canvas.drawText("N", cx, cy - r - 6.dp.toPx(), labelPaint)
        canvas.drawText("E", cx + r + 14.dp.toPx(), cy + 4.dp.toPx(), labelPaint)
        canvas.drawText("S", cx, cy + r + 16.dp.toPx() + labelPaint.textSize, labelPaint)
        canvas.drawText("W", cx - r - 14.dp.toPx(), cy + 4.dp.toPx(), labelPaint)

        sats.forEach { s ->
            val elev = s.elevationDeg.coerceIn(0f, 90f)
            val rr = r * (90f - elev) / 90f
            val rad = Math.toRadians(s.azimuthDeg.toDouble())
            val sinA = sin(rad).toFloat()
            val cosA = cos(rad).toFloat()
            val p = Offset(cx + rr * sinA, cy - rr * cosA)
            val color = Color(s.constellation.color)
            val dot = 9.dp.toPx()

            if (s.usedInFix) {
                drawCircle(color, dot, p)
                drawCircle(Color.White, dot, p, style = Stroke(1.5.dp.toPx()))
            } else {
                drawCircle(color.copy(alpha = 0.25f), dot, p)
                drawCircle(color, dot, p, style = Stroke(1.5.dp.toPx()))
            }
            canvas.drawText(s.svid.toString(), p.x, p.y + satPaint.textSize * 0.35f, satPaint)
        }
    }
}

@Composable
private fun Legend(sats: List<GnssSatellite>) {
    val groups = sats.groupBy { it.constellation }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Constellation.entries.forEach { c ->
            val g = groups[c] ?: return@forEach
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(Color(c.color)))
                Spacer(Modifier.width(4.dp))
                Text(
                    "${c.label} ${g.count { it.usedInFix }}/${g.size}",
                    fontSize = 11.sp,
                    color = Color(0xFFC9D6E2)
                )
            }
        }
    }
}

@Composable
private fun SignalCard(snapshot: GnssSnapshot) {
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text("信号強度 C/N0 (dB-Hz)", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            if (snapshot.satellites.isEmpty()) {
                Text("衛星データなし", fontSize = 12.sp, color = Color.Gray)
            } else {
                snapshot.satellites.forEach { s -> SignalRow(s) }
            }
        }
    }
}

@Composable
private fun SignalRow(s: GnssSatellite) {
    val color = Color(s.constellation.color)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${s.constellation.prefix}${s.svid}",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.width(44.dp)
        )
        Box(
            Modifier.weight(1f).height(10.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White.copy(alpha = 0.08f))
        ) {
            val f = ((s.cn0DbHz ?: 0) / 55f).coerceIn(0f, 1f)
            if (f > 0f) {
                Box(
                    Modifier.fillMaxWidth(f).fillMaxHeight()
                        .background(if (s.usedInFix) color else color.copy(alpha = 0.55f))
                )
            }
        }
        Text(
            s.cn0DbHz?.toString() ?: "–",
            fontSize = 11.sp,
            textAlign = TextAlign.End,
            modifier = Modifier.width(32.dp)
        )
    }
}

@Composable
private fun FixCard(snapshot: GnssSnapshot) {
    val f = snapshot.fix
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text("測位情報", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            InfoRow("測位状態", fixLabel(f.fixQuality, f.fixMode))
            InfoRow("使用衛星数", if (f.satellitesInUse > 0) "${f.satellitesInUse}" else "–")
            InfoRow(
                "HDOP / PDOP / VDOP",
                listOf(f.hdop, f.pdop, f.vdop).joinToString(" / ") {
                    it?.let { v -> String.format(Locale.US, "%.1f", v) } ?: "–"
                }
            )
            InfoRow(
                "緯度 / 経度",
                if (f.lat != null && f.lon != null)
                    String.format(Locale.US, "%.6f, %.6f", f.lat, f.lon) else "–"
            )
            InfoRow("高度", f.altitudeM?.let { String.format(Locale.US, "%.1f m", it) } ?: "–")
            InfoRow(
                "速度",
                f.speedKnots?.let { String.format(Locale.US, "%.1f km/h", it * 1.852f) } ?: "–"
            )
            InfoRow("UTC時刻", f.timeUtc ?: "–")
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, fontSize = 12.sp, color = Color(0xFF9FB0C0), modifier = Modifier.width(130.dp))
        Text(value, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
    }
}

private fun fixLabel(quality: Int, mode: Int): String {
    val q = when (quality) {
        0 -> "測位なし"
        1 -> "単独測位"
        2 -> "DGPS"
        4 -> "RTK固定解"
        5 -> "RTKフロート解"
        6 -> "推定測位"
        else -> "その他($quality)"
    }
    val m = when (mode) {
        1 -> "無効"; 2 -> "2D"; 3 -> "3D"; else -> "–"
    }
    return "$q ($m)"
}

@Composable
private fun LogCard(log: List<String>, expanded: Boolean, onToggle: () -> Unit) {
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text(
                "受信NMEA (${log.size})  ${if (expanded) "▲" else "▼"}",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.clickable { onToggle() }
            )
            if (expanded) {
                Spacer(Modifier.height(6.dp))
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 240.dp)
                        .horizontalScroll(rememberScrollState())
                ) {
                    log.forEach { line ->
                        Text(
                            line,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF9FE3A0),
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceDialog(
    devices: List<BtDevice>,
    scanning: Boolean,
    onDismiss: () -> Unit,
    onPick: (BtDevice) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } },
        title = { Text(if (scanning) "受信機を検索中…" else "受信機を選択") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (devices.isEmpty()) {
                    Text(
                        "周辺のBluetooth機器を探しています。\n受信機の電源を入れ、ペアリング可能な状態にしてください。",
                        fontSize = 12.sp
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(devices.size) { i ->
                            val d = devices[i]
                            Column(
                                Modifier.fillMaxWidth().clickable { onPick(d) }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(d.name ?: "(名称なし)", fontWeight = FontWeight.Bold)
                                Text(
                                    "${d.address}  ${if (d.kind == DeviceKind.BLE) "BLE" else "Classic"}  ${d.rssi}dBm",
                                    fontSize = 11.sp,
                                    color = Color(0xFF9FB0C0)
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    )
}