package com.eyadmkv.watch6r

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Request/reply layer on top of [GattLink], the Android twin of WatchClient.query: write a command to
 * FEE2, collect reassembled packets from FEE3, hand back the payload of the matching reply. Packets that
 * nobody asked for (find phone, media keys, camera) go to [onEvent]. Queries are serialised.
 */
class WatchSession(private val link: GattLink, private val onEvent: (Protocol.Packet) -> Unit) {
    private class Pending(val command: Int, val firstByte: Int?, val done: CompletableDeferred<ByteArray>)

    private val queryLock = Mutex()
    private val reassembler = Protocol.Reassembler()
    private val rxLock = Any()
    @Volatile private var pending: Pending? = null

    /** Feed raw FEE3 notification bytes here (called from the binder thread). */
    fun onFee3(data: ByteArray) {
        val packets = synchronized(rxLock) { reassembler.feed(data) }
        for (p in packets) {
            val w = pending
            if (w != null && p.command == w.command &&
                (!Protocol.replyMustMatchFirstByte(p.command) || w.firstByte == null ||
                    (p.payload.isNotEmpty() && (p.payload[0].toInt() and 0xFF) == w.firstByte))
            ) {
                w.done.complete(p.payload)
            } else {
                onEvent(p)
            }
        }
    }

    /** Payload of the reply, or null on timeout. The watch answers some commands with nothing at all. */
    suspend fun query(command: Int, payload: ByteArray = ByteArray(0), timeoutMs: Long = 5_000): ByteArray? =
        queryLock.withLock {
            val w = Pending(command, payload.firstOrNull()?.toInt()?.and(0xFF), CompletableDeferred())
            pending = w
            try {
                link.write(Protocol.FEE2, Protocol.buildPacket(command, payload))
                withTimeoutOrNull(timeoutMs) { w.done.await() }
            } finally {
                pending = null
            }
        }

    /** A fire-and-forget write (message, heart-rate trigger). Shares the lock so it never interleaves with a query. */
    suspend fun write(packet: ByteArray) = queryLock.withLock { link.write(Protocol.FEE2, packet) }
}
