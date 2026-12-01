package com.eyadmkv.watch6r

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val NAME_NEEDLE = "oraimo watch 6r" // same discovery rule as WatchClient.scan

/** Scan for the watch by advertised name; falls back to a bonded device of the same name. */
@SuppressLint("MissingPermission")
suspend fun findWatch(ctx: Context, timeoutMs: Long): BluetoothDevice? {
    val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        ?: throw IOException("no Bluetooth adapter")
    if (!adapter.isEnabled) throw IOException("Bluetooth is off")
    val scanner = adapter.bluetoothLeScanner ?: throw IOException("BLE scanner unavailable")

    val scanned = suspendCancellableCoroutine<BluetoothDevice?> { cont ->
        val done = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        lateinit var callback: ScanCallback
        val timeout = Runnable {
            if (done.compareAndSet(false, true)) {
                runCatching { scanner.stopScan(callback) }
                cont.resume(null)
            }
        }
        callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName
                    ?: runCatching { result.device.name }.getOrNull()
                    ?: return
                if (name.contains(NAME_NEEDLE, ignoreCase = true) && done.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeout)
                    runCatching { scanner.stopScan(this) }
                    cont.resume(result.device)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                if (done.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeout)
                    cont.resumeWithException(IOException("scan failed ($errorCode)"))
                }
            }
        }
        cont.invokeOnCancellation {
            done.set(true)
            handler.removeCallbacks(timeout)
            runCatching { scanner.stopScan(callback) }
        }
        scanner.startScan(
            null,
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            callback,
        )
        handler.postDelayed(timeout, timeoutMs)
    }
    if (scanned != null) return scanned
    return adapter.bondedDevices?.firstOrNull { it.name?.contains(NAME_NEEDLE, ignoreCase = true) == true }
}

/**
 * One GATT connection with suspend-style operations. Android allows only one outstanding GATT
 * operation at a time, so every operation takes [opLock]. Any timeout is treated as a dead link.
 */
@SuppressLint("MissingPermission")
class GattLink(private val ctx: Context) {
    private var gatt: BluetoothGatt? = null
    private val opLock = Mutex()
    private val connectD = CompletableDeferred<Unit>()
    private val servicesD = CompletableDeferred<Unit>()
    @Volatile private var readD: CompletableDeferred<ByteArray>? = null
    @Volatile private var writeD: CompletableDeferred<Unit>? = null
    @Volatile private var descD: CompletableDeferred<Unit>? = null

    /** Completes when the link is gone for any reason. */
    val disconnected = CompletableDeferred<Unit>()

    @Volatile var isConnected = false
        private set

    @Volatile var onNotify: ((UUID, ByteArray) -> Unit)? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                isConnected = true
                connectD.complete(Unit)
                g.discoverServices()
            } else {
                fail(IOException("disconnected (status $status)"))
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) servicesD.complete(Unit)
            else servicesD.completeExceptionally(IOException("service discovery failed ($status)"))
        }

        // API 33+
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            finishRead(value, status)
        }

        // API 32 and below
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            finishRead(ch.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            val d = writeD ?: return
            if (status == BluetoothGatt.GATT_SUCCESS) d.complete(Unit)
            else d.completeExceptionally(IOException("write failed ($status)"))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, desc: BluetoothGattDescriptor, status: Int) {
            val d = descD ?: return
            if (status == BluetoothGatt.GATT_SUCCESS) d.complete(Unit)
            else d.completeExceptionally(IOException("descriptor write failed ($status)"))
        }

        // API 33+
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            onNotify?.invoke(ch.uuid, value)
        }

        // API 32 and below
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val v = ch.value ?: return
            onNotify?.invoke(ch.uuid, v)
        }
    }

    private fun finishRead(value: ByteArray, status: Int) {
        val d = readD ?: return
        if (status == BluetoothGatt.GATT_SUCCESS) d.complete(value)
        else d.completeExceptionally(IOException("read failed ($status)"))
    }

    private fun fail(e: Throwable) {
        isConnected = false
        connectD.completeExceptionally(e)
        servicesD.completeExceptionally(e)
        readD?.completeExceptionally(e)
        writeD?.completeExceptionally(e)
        descD?.completeExceptionally(e)
        disconnected.complete(Unit)
    }

    private suspend fun <T> awaitOp(d: CompletableDeferred<T>, ms: Long): T =
        try {
            withTimeout(ms) { d.await() }
        } catch (e: TimeoutCancellationException) {
            val err = IOException("BLE operation timed out")
            fail(err)
            throw err
        }

    suspend fun connect(device: BluetoothDevice) {
        gatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
        awaitOp(connectD, 20_000)
        awaitOp(servicesD, 15_000)
    }

    private fun find(uuid: UUID): BluetoothGattCharacteristic =
        gatt?.services?.firstNotNullOfOrNull { it.getCharacteristic(uuid) }
            ?: throw IOException("characteristic $uuid not found")

    suspend fun read(uuid: UUID, timeoutMs: Long = 5_000): ByteArray = opLock.withLock {
        val ch = find(uuid)
        val d = CompletableDeferred<ByteArray>()
        readD = d
        try {
            if (gatt?.readCharacteristic(ch) != true) throw IOException("read refused")
            awaitOp(d, timeoutMs)
        } finally {
            readD = null
        }
    }

    suspend fun write(uuid: UUID, value: ByteArray, timeoutMs: Long = 5_000): Unit = opLock.withLock {
        val g = gatt ?: throw IOException("not connected")
        val ch = find(uuid)
        val noResponse = (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val d = CompletableDeferred<Unit>()
        writeD = d
        try {
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                legacyWrite(g, ch, value, type)
            }
            if (!ok) throw IOException("write refused")
            if (noResponse) {
                // The callback normally fires for no-response writes too, but never depend on it.
                withTimeoutOrNull(1_500) { d.await() }
            } else {
                awaitOp(d, timeoutMs)
            }
        } finally {
            writeD = null
        }
    }

    suspend fun subscribe(uuid: UUID): Unit = opLock.withLock {
        val g = gatt ?: throw IOException("not connected")
        val ch = find(uuid)
        if (!g.setCharacteristicNotification(ch, true)) throw IOException("notify refused")
        val cccd = ch.getDescriptor(Protocol.CCCD) ?: throw IOException("no CCCD on $uuid")
        val value = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        val d = CompletableDeferred<Unit>()
        descD = d
        try {
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                legacyDescriptorWrite(g, cccd, value)
            }
            if (!ok) throw IOException("descriptor write refused")
            awaitOp(d, 5_000)
        } finally {
            descD = null
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, type: Int): Boolean {
        ch.writeType = type
        ch.value = value
        return g.writeCharacteristic(ch)
    }

    @Suppress("DEPRECATION")
    private fun legacyDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean {
        d.value = value
        return g.writeDescriptor(d)
    }

    fun close() {
        fail(IOException("closed"))
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
    }
}
