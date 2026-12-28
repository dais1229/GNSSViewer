package com.example.gnssviewer

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class DeviceKind { CLASSIC, BLE }

data class BtDevice(
    val name: String?,
    val address: String,
    val kind: DeviceKind,
    val rssi: Int
)

@SuppressLint("MissingPermission")
class DeviceScanner(private val context: Context, private val scope: CoroutineScope) {

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = manager?.adapter

    private val found = LinkedHashMap<String, BtDevice>()

    private val _devices = MutableStateFlow<List<BtDevice>>(emptyList())
    val devices: StateFlow<List<BtDevice>> = _devices

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private var stopJob: Job? = null
    private var bleScanning = false

    private val leCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val d = result.device ?: return
            put(BtDevice(d.name, d.address, DeviceKind.BLE, result.rssi))
        }
        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { onScanResult(0, it) }
        }
    }

    private val classicReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != BluetoothDevice.ACTION_FOUND) return
            val d: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return
            val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
            put(BtDevice(d.name, d.address, DeviceKind.CLASSIC, rssi))
        }
    }

    private fun put(dev: BtDevice) {
        val prev = found[dev.address]
        if (prev == null) found[dev.address] = dev
        else if (prev.name == null && dev.name != null) found[dev.address] = dev
        else if (dev.rssi > prev.rssi) found[dev.address] = dev
        _devices.value = found.values.sortedWith(
            compareByDescending<BtDevice> { it.rssi }.thenBy { it.name ?: "~" }
        )
    }

    fun start() {
        val a = adapter ?: return
        if (!a.isEnabled || _scanning.value) return
        found.clear()
        _devices.value = emptyList()
        _scanning.value = true

        val scanner = a.bluetoothLeScanner
        if (scanner != null) {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            runCatching { scanner.startScan(null, settings, leCallback) }
                .onSuccess { bleScanning = true }
        }

        runCatching {
            ContextCompat.registerReceiver(
                context, classicReceiver,
                IntentFilter(BluetoothDevice.ACTION_FOUND),
                ContextCompat.RECEIVER_EXPORTED
            )
            a.startDiscovery()
        }

        stopJob?.cancel()
        stopJob = scope.launch {
            delay(15_000)
            stop()
        }
    }

    fun stop() {
        stopJob?.cancel(); stopJob = null
        if (!_scanning.value) return
        _scanning.value = false
        val a = adapter
        if (bleScanning) {
            runCatching { a?.bluetoothLeScanner?.stopScan(leCallback) }
            bleScanning = false
        }
        runCatching { a?.cancelDiscovery() }
        runCatching { context.unregisterReceiver(classicReceiver) }
    }
}