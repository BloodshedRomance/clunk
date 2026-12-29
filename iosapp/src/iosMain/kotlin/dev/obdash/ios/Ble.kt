@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package dev.obdash.ios

import dev.obdash.obd.BleSerial
import dev.obdash.obd.BlockedException
import dev.obdash.obd.IOException
import dev.obdash.obd.LinkLost
import dev.obdash.obd.NotAnElm
import dev.obdash.obd.Transport
import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.ByteVar
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreBluetooth.*
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.darwin.NSObject

data class Found(val id: String, val name: String, val signal: Int)

/** The phone's Bluetooth. Created on first use, because that is when iOS asks for permission. Everything here runs on the main thread. */
class Bluetooth : NSObject(), CBCentralManagerDelegateProtocol {
    val found = MutableStateFlow<List<Found>>(emptyList())
    val state = MutableStateFlow(CBManagerStateUnknown)
    internal var link: BleTransport? = null
    internal val central = CBCentralManager(this, null)
    private var wanted = false

    /** Null when Bluetooth can be used, otherwise what to do about it. */
    fun problem(): String? = when (state.value) {
        CBManagerStatePoweredOn -> null
        CBManagerStatePoweredOff -> "Bluetooth is off"
        CBManagerStateUnauthorized -> "CLUNK may not use Bluetooth. Allow it in the iPhone's Settings, under CLUNK."
        CBManagerStateUnsupported -> "This device has no Bluetooth LE"
        else -> "Bluetooth is starting"
    }
    fun scan(on: Boolean) { wanted = on; if (on) found.value = emptyList(); go() }
    private fun go() { if (state.value != CBManagerStatePoweredOn) return
        if (wanted) central.scanForPeripheralsWithServices(null, null) else central.stopScan() }

    override fun centralManagerDidUpdateState(central: CBCentralManager) {
        state.value = central.state; go()
        if (central.state != CBManagerStatePoweredOn) link?.lost(problem() ?: "Bluetooth is off")
    }
    override fun centralManager(central: CBCentralManager, didDiscoverPeripheral: CBPeripheral, advertisementData: Map<Any?, *>, RSSI: NSNumber) {
        // Nameless ones are other people's earbuds and trackers.
        val name = didDiscoverPeripheral.name ?: advertisementData[CBAdvertisementDataLocalNameKey] as? String ?: return
        val f = Found(didDiscoverPeripheral.identifier.UUIDString, name, RSSI.intValue)
        found.value = (found.value.filter { it.id != f.id } + f).sortedBy { it.name.lowercase() }
    }
    override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) { link?.takeIf { it.device == didConnectPeripheral }?.connected?.complete(Unit) }
    @ObjCSignatureOverride
    override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) { link?.takeIf { it.device == didFailToConnectPeripheral }?.lost("Adapter not reachable") }
    @ObjCSignatureOverride
    override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) { link?.takeIf { it.device == didDisconnectPeripheral }?.lost("Bluetooth connection lost") }
}

/** The adapter's serial port over Bluetooth LE, the only kind iOS lets apps use without Apple's hardware program. */
class BleTransport(private val bt: Bluetooth, private val id: String) : Transport {
    override val label = "Bluetooth LE"
    override val incoming = Channel<String>(Channel.UNLIMITED)
    internal var device: CBPeripheral? = null
    internal val connected = CompletableDeferred<Unit>()
    private val services = CompletableDeferred<Unit>(); private val subscribed = CompletableDeferred<Boolean>()
    private val wrote = Channel<Boolean>(Channel.CONFLATED); private val ready = Channel<Unit>(Channel.CONFLATED)
    private var left = 0
    private var out: CBCharacteristic? = null
    @Volatile private var open = false

    internal fun lost(m: String) { val e = LinkLost(m); open = false
        connected.completeExceptionally(e); services.completeExceptionally(e); subscribed.completeExceptionally(e); wrote.trySend(false); incoming.close(e) }

    private val events = object : NSObject(), CBPeripheralDelegateProtocol {
        override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
            val s = peripheral.services.orEmpty().map { it as CBService }; left = s.size
            if (didDiscoverServices != null || s.isEmpty()) lost("Could not read the adapter's services") else s.forEach { peripheral.discoverCharacteristics(null, it) }
        }
        override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) { if (--left == 0) services.complete(Unit) }
        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateNotificationStateForCharacteristic: CBCharacteristic, error: NSError?) { subscribed.complete(error == null) }
        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didWriteValueForCharacteristic: CBCharacteristic, error: NSError?) { wrote.trySend(error == null) }
        @ObjCSignatureOverride
        override fun peripheral(peripheral: CBPeripheral, didUpdateValueForCharacteristic: CBCharacteristic, error: NSError?) { didUpdateValueForCharacteristic.value?.let { incoming.trySend(it.text()) } }
        override fun peripheralIsReadyToSendWriteWithoutResponse(peripheral: CBPeripheral) { ready.trySend(Unit) }
    }

    override suspend fun open() = withContext(Dispatchers.Main) {
        withTimeoutOrNull(3000) { while (bt.state.value == CBManagerStateUnknown || bt.state.value == CBManagerStateResetting) delay(50) }
        bt.problem()?.let { throw BlockedException(it) }
        val d = bt.central.retrievePeripheralsWithIdentifiers(listOf(NSUUID(uUIDString = id))).firstOrNull() as? CBPeripheral ?: throw IOException("Adapter not found. Choose it again if this keeps happening")
        device = d; d.delegate = events; bt.link = this@BleTransport
        bt.central.connectPeripheral(d, null)
        // iOS itself would keep trying forever.
        withTimeoutOrNull(10_000) { connected.await() } ?: throw IOException("Adapter not reachable")
        d.discoverServices(null)
        withTimeoutOrNull(10_000) { services.await() } ?: throw IOException("Could not read the adapter's services")
        fun all(s: CBService) = s.characteristics.orEmpty().map { it as CBCharacteristic }
        val have = d.services.orEmpty().map { it as CBService }
        val pick = BleSerial.pick(have.map { s -> BleSerial.Svc(BleSerial.u(s.UUID.UUIDString), all(s).map {
            BleSerial.Ch(BleSerial.u(it.UUID.UUIDString), it.has(CBCharacteristicPropertyNotify) || it.has(CBCharacteristicPropertyIndicate), it.has(CBCharacteristicPropertyWrite) || it.has(CBCharacteristicPropertyWriteWithoutResponse)) }) })
            ?: throw NotAnElm("This device has no serial port over Bluetooth LE")
        val chars = all(have.first { BleSerial.u(it.UUID.UUIDString) == pick.first }).associateBy { BleSerial.u(it.UUID.UUIDString) }
        out = chars.getValue(pick.third); d.setNotifyValue(true, chars.getValue(pick.second))
        if (withTimeoutOrNull(5000) { subscribed.await() } != true) throw IOException("Could not subscribe to the adapter")
        open = true
    }

    override suspend fun send(text: String) = withContext(Dispatchers.Main) {
        val d = device; val c = out; if (!open || d == null || c == null) throw LinkLost("Not connected")
        val answered = c.has(CBCharacteristicPropertyWrite); val type = if (answered) CBCharacteristicWriteWithResponse else CBCharacteristicWriteWithoutResponse
        for (part in text.chunked(d.maximumWriteValueLengthForType(type).toInt().coerceAtLeast(20))) {
            if (answered) wrote.tryReceive() else { ready.tryReceive(); if (!d.canSendWriteWithoutResponse && withTimeoutOrNull(3000) { ready.receive() } == null) throw LinkLost("Bluetooth connection lost") }
            d.writeValue(part.data(), c, type)
            if (answered && withTimeoutOrNull(3000) { wrote.receive() } != true) throw LinkLost("Bluetooth connection lost")
        }
    }

    override fun close() { open = false; incoming.close()
        platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) { device?.let { bt.central.cancelPeripheralConnection(it) }; if (bt.link === this) bt.link = null } }
}

private fun CBCharacteristic.has(p: ULong) = properties and p != 0uL
/** One character per byte, as the adapter means it. */
private fun NSData.text(): String { val p = bytes?.reinterpret<ByteVar>() ?: return ""; return CharArray(length.toInt()) { (p[it].toInt() and 0xFF).toChar() }.concatToString() }
private fun String.data(): NSData { val b = ByteArray(length) { this[it].code.toByte() }; return b.usePinned { NSData.create(bytes = it.addressOf(0), length = b.size.toULong()) } }
