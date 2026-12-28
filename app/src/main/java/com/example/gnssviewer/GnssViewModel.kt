package com.example.gnssviewer

import android.annotation.SuppressLint
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class ConnectionState { IDLE, CONNECTING, CONNECTED, DEMO }

@SuppressLint("MissingPermission")
class GnssViewModel(app: Application) : AndroidViewModel(app) {

    private val assembler = NmeaLineAssembler()
    private val accumulator = GnssAccumulator()
    private var transport: GnssTransport? = null
    private var receiveJob: Job? = null

    private val _connection = MutableStateFlow(ConnectionState.IDLE)
    val connection: StateFlow<ConnectionState> = _connection

    private val _snapshot = MutableStateFlow(GnssSnapshot())
    val snapshot: StateFlow<GnssSnapshot> = _snapshot

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    val scanner = DeviceScanner(app, viewModelScope)

    fun startScan() = scanner.start()
    fun stopScan() = scanner.stop()

    fun demo() {
        viewModelScope.launch {
            disconnectInternal()
            _connection.value = ConnectionState.DEMO
            _message.value = "内蔵デモデータを表示中"
            val t = DemoTransport()
            transport = t
            attach(t)
            t.connect("demo")
        }
    }

    fun connect(device: BtDevice) {
        viewModelScope.launch {
            disconnectInternal()
            _connection.value = ConnectionState.CONNECTING
            _message.value = "接続中: ${device.name ?: device.address}"
            val t: GnssTransport =
                if (device.kind == DeviceKind.BLE) BleTransport(getApplication())
                else SppTransport(getApplication())
            attach(t)
            try {
                t.connect(device.address)
                transport = t
                _connection.value = ConnectionState.CONNECTED
                _message.value = "接続しました: ${device.name ?: device.address}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                receiveJob?.cancel(); receiveJob = null
                runCatching { t.disconnect() }
                _connection.value = ConnectionState.IDLE
                _message.value = "接続できませんでした: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            disconnectInternal()
            _message.value = "切断しました"
        }
    }

    fun clearMessage() { _message.value = null }

    private suspend fun disconnectInternal() {
        scanner.stop()
        receiveJob?.cancel(); receiveJob = null
        val t = transport
        transport = null
        runCatching { t?.disconnect() }
        _connection.value = ConnectionState.IDLE
        _snapshot.value = GnssSnapshot()
        _log.value = emptyList()
        assembler.reset()
        accumulator.reset()
    }

    private fun attach(t: GnssTransport) {
        receiveJob?.cancel()
        receiveJob = viewModelScope.launch {
            launch {
                t.events.collect { ev ->
                    when (ev) {
                        TransportEvent.Disconnected -> {
                            if (_connection.value == ConnectionState.CONNECTED) {
                                _connection.value = ConnectionState.IDLE
                                _message.value = "接続が切れました"
                            }
                        }
                        is TransportEvent.Error -> _message.value = ev.message
                        TransportEvent.Connected -> Unit
                    }
                }
            }
            t.frames.collect { chunk -> onChunk(chunk) }
        }
    }

    private fun onChunk(chunk: ByteArray) {
        for (line in assembler.feed(chunk)) {
            val msg = NmeaParser.parse(line) ?: continue
            _snapshot.value = accumulator.accept(msg, System.currentTimeMillis())
            _log.value = (listOf(line) + _log.value).take(60)
        }
    }
}