package com.example.gnssviewer

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.io.IOException
import java.util.UUID

sealed interface TransportEvent {
    data object Connected : TransportEvent
    data object Disconnected : TransportEvent
    data class Error(val message: String) : TransportEvent
}

interface GnssTransport {
    val frames: Flow<ByteArray>
    val events: Flow<TransportEvent>
    suspend fun connect(address: String)
    suspend fun disconnect()
}

private val SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

@SuppressLint("MissingPermission")
class SppTransport(private val context: Context) : GnssTransport {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: BluetoothSocket? = null
    private var readJob: Job? = null

    private val _frames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 512)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 16)
    override val frames: Flow<ByteArray> = _frames
    override val events: Flow<TransportEvent> = _events

    override suspend fun connect(address: String) {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        val device = adapter.getRemoteDevice(address)

        val s = withContext(Dispatchers.IO) {
            runCatching { adapter.cancelDiscovery() }
            val sock = device.createRfcommSocketToServiceRecord(SPP_UUID)
            sock.connect()
            sock
        }
        socket = s
        _events.emit(TransportEvent.Connected)

        readJob = scope.launch {
            val buf = ByteArray(1024)
            try {
                while (isActive) {
                    val n = s.inputStream.read(buf)
                    if (n <= 0) break
                    _frames.emit(buf.copyOf(n))
                }
            } catch (_: IOException) {
            } finally {
                _events.tryEmit(TransportEvent.Disconnected)
            }
        }
    }

    override suspend fun disconnect() {
        readJob?.cancel(); readJob = null
        runCatching { socket?.close() }
        socket = null
    }
}

@SuppressLint("MissingPermission")
class BleTransport(private val context: Context) : GnssTransport {

    private val manager = context.getSystemService(BluetoothManager::class.java)

    private val _frames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 512)
    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 16)
    override val frames: Flow<ByteArray> = _frames
    override val events: Flow<TransportEvent> = _events

    private var gatt: BluetoothGatt? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var ready: CompletableDeferred<Unit>? = null

    private val callback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.requestMtu(247)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                runCatching { g.close() }
                _events.tryEmit(TransportEvent.Disconnected)
                ready?.completeExceptionally(IOException("接続失敗 (status=$status)"))
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                ready?.completeExceptionally(IOException("サービス探索失敗 (status=$status)"))
                return
            }
            val chars = g.services.flatMap { it.characteristics }
            fun isUartNotify(u: UUID): Boolean {
                val s = u.toString().lowercase()
                return s.startsWith("0000ffe1") ||
                    u == UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
            }
            fun isUartWrite(u: UUID): Boolean {
                val s = u.toString().lowercase()
                return s.startsWith("0000ffe1") || s.startsWith("0000ffe2") ||
                    u == UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
            }

            notifyChar = chars
                .filter {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                        BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                }
                .let { list -> list.firstOrNull { isUartNotify(it.uuid) } ?: list.firstOrNull() }

            writeChar = chars
                .filter {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                        BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                }
                .let { list -> list.firstOrNull { isUartWrite(it.uuid) } ?: list.firstOrNull() }

            val nc = notifyChar
            if (nc == null) {
                ready?.completeExceptionally(
                    IllegalStateException("Notify対応のCharacteristicが見つかりません")
                )
                return
            }

            g.setCharacteristicNotification(nc, true)
            val d = nc.getDescriptor(CCCD_UUID)
            if (d == null) {
                ready?.complete(Unit)
                _events.tryEmit(TransportEvent.Connected)
                return
            }

            val value =
                if (nc.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else
                    BluetoothGattDescriptor.ENABLE_INDICATION_VALUE

            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(d, value)
            } else {
                @Suppress("DEPRECATION")
                d.value = value
                @Suppress("DEPRECATION")
                g.writeDescriptor(d)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (d.uuid == CCCD_UUID) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    ready?.complete(Unit)
                    _events.tryEmit(TransportEvent.Connected)
                } else {
                    ready?.completeExceptionally(IOException("Notify有効化失敗 (status=$status)"))
                }
            }
        }

        @Deprecated("API 33未満用")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val v = c.value
            if (v != null && v.isNotEmpty()) _frames.tryEmit(v.copyOf())
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray
        ) {
            if (value.isNotEmpty()) _frames.tryEmit(value.copyOf())
        }
    }

    override suspend fun connect(address: String) {
        val device = manager.adapter.getRemoteDevice(address)
        val deferred = CompletableDeferred<Unit>()
        ready = deferred
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("GATT接続を開始できませんでした")
        withTimeout(20_000L) { deferred.await() }
    }

    override suspend fun disconnect() {
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        notifyChar = null
        writeChar = null
    }
}