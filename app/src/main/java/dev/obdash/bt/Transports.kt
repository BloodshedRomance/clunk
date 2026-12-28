package dev.obdash.bt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.obdash.obd.BlockedException
import dev.obdash.obd.Elm327
import dev.obdash.obd.LinkLost
import dev.obdash.obd.NotAnElm
import dev.obdash.obd.Transport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume

enum class Radio(val label: String) { CLASSIC("Classic Bluetooth"), BLE("Bluetooth LE") }

object Bt {
    fun hasPermission(c: Context) = c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    fun adapter(c: Context) = c.getSystemService(BluetoothManager::class.java)?.adapter

    const val UNKNOWN = BluetoothDevice.ADDRESS_TYPE_UNKNOWN

    fun open(c: Context, address: String, radio: Radio, addressType: Int = UNKNOWN, foundType: (Int) -> Unit = {}): Transport {
        if (!hasPermission(c)) throw BlockedException("Nearby devices permission is off")
        val a = adapter(c) ?: throw BlockedException("This phone has no Bluetooth")
        if (!a.isEnabled) throw BlockedException("Bluetooth is off")
        if (radio == Radio.CLASSIC) return ClassicTransport(c, a.getRemoteDevice(address))
        // An LE address is either public or random, and connecting with the wrong kind just hangs. Try the likely one, then the other.
        val kinds = if (addressType == BluetoothDevice.ADDRESS_TYPE_RANDOM) listOf(1, 0) else listOf(0, 1)
        val ways = if (Build.VERSION.SDK_INT >= 33) kinds.map { it to a.getRemoteLeDevice(address, it) } else listOf(UNKNOWN to a.getRemoteDevice(address))
        return BleTransport(c, ways, foundType)
    }

    /** Which radio to try first. The phone knows for paired devices; a dual device usually has its serial port on classic. */
    @SuppressLint("MissingPermission")
    fun order(d: BluetoothDevice): List<Radio> = when (d.type) {
        BluetoothDevice.DEVICE_TYPE_LE -> listOf(Radio.BLE)
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> listOf(Radio.CLASSIC)
        else -> listOf(Radio.CLASSIC, Radio.BLE)
    }

    /** Connects each way until something identifies itself as an ELM327. Reports what happened at every step. */
    suspend fun probe(c: Context, address: String, addressType: Int, foundType: (Int) -> Unit, step: (String) -> Unit): Pair<Radio, String>? {
        val d = adapter(c)?.getRemoteDevice(address) ?: return null
        for (r in order(d)) {
            step("Trying ${r.label}…")
            var t: Transport? = null
            try {
                t = open(c, address, r, addressType, foundType); t.open()
                val e = Elm327(t); e.reset()
                step("${r.label}: ${e.adapterId}")
                return r to e.adapterId
            } catch (e: CancellationException) { throw e
            } catch (e: NotAnElm) { step("${r.label}: connected, but ${e.message}")
            } catch (e: Exception) { step("${r.label}: ${e.message}") } finally { t?.close() }
        }
        return null
    }
}

/** Serial port over classic Bluetooth, which most ELM327 dongles use. */
@SuppressLint("MissingPermission")
class ClassicTransport(private val c: Context, private val d: BluetoothDevice) : Transport {
    override val label = Radio.CLASSIC.label
    override val incoming = Channel<String>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var socket: BluetoothSocket? = null

    override suspend fun open() {
        if (c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) Bt.adapter(c)?.cancelDiscovery()
        val spp = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        val ways = listOf<() -> BluetoothSocket>({ d.createRfcommSocketToServiceRecord(spp) }, { d.createInsecureRfcommSocketToServiceRecord(spp) })
        var last: Exception? = null
        for (w in ways) try {
            val s = w(); socket = s; connect(s)
            scope.launch { read(s) }
            return
        } catch (e: IOException) { last = e; runCatching { socket?.close() } }
        throw IOException("Adapter not reachable", last)
    }

    /** connect() blocks and ignores interruption; closing the socket is the only way to cancel it. */
    private suspend fun connect(s: BluetoothSocket) = suspendCancellableCoroutine { k ->
        k.invokeOnCancellation { runCatching { s.close() } }
        scope.launch { val r = runCatching { s.connect() }; if (k.isActive) k.resumeWith(r) }
    }

    private fun read(s: BluetoothSocket) {
        val b = ByteArray(1024)
        try { while (true) { val n = s.inputStream.read(b); if (n < 0) throw IOException("closed"); incoming.trySend(String(b, 0, n, Charsets.ISO_8859_1)) } }
        catch (e: IOException) { incoming.close(LinkLost("Bluetooth connection lost", e)) }
    }

    override suspend fun send(text: String) = withContext(Dispatchers.IO) {
        try { socket?.outputStream?.write(text.toByteArray(Charsets.ISO_8859_1)) ?: throw LinkLost("Not connected") }
        catch (e: LinkLost) { throw e } catch (e: IOException) { throw LinkLost("Bluetooth connection lost", e) }
    }

    override fun close() { runCatching { socket?.close() }; incoming.close(); scope.cancel() }
}

/** BLE dongles have no standard serial service, so match the common ones, then anything shaped like a serial port. */
object BleSerial {
    private fun u(s: String) = UUID.fromString("0000$s-0000-1000-8000-00805f9b34fb")
    data class Ch(val uuid: UUID, val notify: Boolean, val write: Boolean)
    data class Svc(val uuid: UUID, val chars: List<Ch>)

    private val known: List<Triple<UUID, UUID, UUID>> = listOf( // service, notify, write
        Triple(u("fff0"), u("fff1"), u("fff2")), Triple(u("ffe0"), u("ffe1"), u("ffe1")), Triple(u("18f0"), u("2af0"), u("2af1")),
        Triple(UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455"), UUID.fromString("49535343-1e4d-4bd9-ba61-23c647249616"), UUID.fromString("49535343-8841-43f4-a8d4-ecbe34729bb3")),
        Triple(UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"), UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"), UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")),
        Triple(UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2"), UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"), UUID.fromString("bef8d6c9-9c21-4c9e-b632-bd58c1009f9f")),
    )
    private val standard = setOf(u("1800"), u("1801"), u("180a"), u("180f"))

    /** Service, notify characteristic, write characteristic. */
    fun pick(s: List<Svc>): Triple<UUID, UUID, UUID>? {
        for (k in known) { val v = s.firstOrNull { it.uuid == k.first } ?: continue
            if (v.chars.any { it.uuid == k.second && it.notify } && v.chars.any { it.uuid == k.third && it.write }) return k }
        for (v in s) { if (v.uuid in standard) continue
            val n = v.chars.firstOrNull { it.notify } ?: continue; val w = v.chars.firstOrNull { it.write } ?: continue
            return Triple(v.uuid, n.uuid, w.uuid) }
        return null
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@SuppressLint("MissingPermission")
class BleTransport(private val c: Context, private val ways: List<Pair<Int, BluetoothDevice>>, private val foundType: (Int) -> Unit) : Transport {
    override val label = Radio.BLE.label
    override val incoming = Channel<String>(Channel.UNLIMITED)
    private var gatt: BluetoothGatt? = null
    private var out: BluetoothGattCharacteristic? = null
    @Volatile private var mtu = 23
    @Volatile private var connected = CompletableDeferred<Unit>(); private val services = CompletableDeferred<Unit>()
    private val mtuDone = CompletableDeferred<Unit>(); private val subscribed = CompletableDeferred<Boolean>()
    private val wrote = Channel<Boolean>(Channel.CONFLATED)

    private fun fail(m: String) { val e = LinkLost(m)
        connected.completeExceptionally(e); services.completeExceptionally(e); mtuDone.completeExceptionally(e); subscribed.completeExceptionally(e)
        wrote.trySend(false); incoming.close(e) }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (gatt != null && g !== gatt) return // late news from an attempt already given up on
            if (state == BluetoothProfile.STATE_CONNECTED && status == 0) connected.complete(Unit)
            else if (state == BluetoothProfile.STATE_DISCONNECTED) { if (connected.isCompleted && !connected.let { it.getCompletionExceptionOrNull() != null }) fail("Bluetooth connection lost") else connected.completeExceptionally(IOException("Adapter not reachable")) }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { if (status == 0) services.complete(Unit) else fail("Could not read the adapter's services") }
        override fun onMtuChanged(g: BluetoothGatt, m: Int, status: Int) { if (status == 0) mtu = m; mtuDone.complete(Unit) }
        override fun onDescriptorWrite(g: BluetoothGatt, x: BluetoothGattDescriptor, status: Int) { subscribed.complete(status == 0) }
        override fun onCharacteristicWrite(g: BluetoothGatt, x: BluetoothGattCharacteristic, status: Int) { wrote.trySend(status == 0) }
        override fun onCharacteristicChanged(g: BluetoothGatt, x: BluetoothGattCharacteristic, v: ByteArray) { incoming.trySend(String(v, Charsets.ISO_8859_1)) }
        @Deprecated("Called on Android 12 only")
        override fun onCharacteristicChanged(g: BluetoothGatt, x: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") if (Build.VERSION.SDK_INT < 33) x.value?.let { incoming.trySend(String(it, Charsets.ISO_8859_1)) }
        }
    }

    override suspend fun open() {
        var up: BluetoothGatt? = null
        for ((kind, d) in ways) {
            connected = CompletableDeferred(); val g = d.connectGatt(c, false, cb, BluetoothDevice.TRANSPORT_LE) ?: continue; gatt = g
            if (withTimeoutOrNull(5_000) { runCatching { connected.await() }.onFailure { if (it is CancellationException) throw it }.isSuccess } == true) { up = g; if (kind != Bt.UNKNOWN) foundType(kind); break }
            runCatching { g.disconnect(); g.close() }; gatt = null
        }
        val g = up ?: throw IOException("Adapter not reachable")
        if (g.requestMtu(247)) withTimeoutOrNull(3000) { mtuDone.await() }
        if (!g.discoverServices()) throw IOException("Could not read the adapter's services")
        withTimeoutOrNull(10_000) { services.await() } ?: throw IOException("Could not read the adapter's services")
        val pick = BleSerial.pick(g.services.map { s -> BleSerial.Svc(s.uuid, s.characteristics.map { x ->
            BleSerial.Ch(x.uuid, x.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0,
                x.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) }) })
            ?: throw NotAnElm("This device has no serial port over Bluetooth LE")
        val svc = g.getService(pick.first); val n = svc.getCharacteristic(pick.second); out = svc.getCharacteristic(pick.third)
        g.setCharacteristicNotification(n, true)
        n.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))?.let { x ->
            val v = if (n.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            val ok = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(x, v) == BluetoothStatusCodes.SUCCESS
                else @Suppress("DEPRECATION") { x.value = v; g.writeDescriptor(x) }
            if (!ok || withTimeoutOrNull(5000) { subscribed.await() } != true) throw IOException("Could not subscribe to the adapter")
        }
    }

    override suspend fun send(text: String) {
        val g = gatt ?: throw LinkLost("Not connected"); val x = out ?: throw LinkLost("Not connected")
        val type = if (x.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        for (part in text.toByteArray(Charsets.ISO_8859_1).toList().chunked(mtu - 3)) {
            wrote.tryReceive(); val b = part.toByteArray()
            val ok = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(x, b, type) == BluetoothStatusCodes.SUCCESS
                else @Suppress("DEPRECATION") { x.value = b; x.writeType = type; g.writeCharacteristic(x) }
            if (!ok || withTimeoutOrNull(3000) { wrote.receive() } != true) throw LinkLost("Bluetooth connection lost")
        }
    }

    override fun close() { runCatching { gatt?.disconnect(); gatt?.close() }; gatt = null; incoming.close() }
}
