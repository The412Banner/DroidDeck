package com.droiddeck.launcher.input

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom

internal object RemotePairing {
    private const val PREFIX = "DroidDeck-Pad/1/"
    private const val QR = "droiddeck:pad:1:"

    fun code() = SecureRandom().nextInt(1000000).toString().padStart(6, '0')

    fun qr(address: Inet4Address) = QR + address.address.joinToString(".") { (it.toInt() and 255).toString() }

    fun scan(text: String): InetSocketAddress? {
        if (!text.startsWith(QR)) return null
        val fields = text.removePrefix(QR).split('.')
        if (fields.size != 4) return null
        val bytes = fields.map { it.toIntOrNull()?.takeIf { part -> part in 0..255 }?.toByte() ?: return null }
        val address = InetAddress.getByAddress(bytes.toByteArray())
        if (!address.isSiteLocalAddress) return null
        return InetSocketAddress(address, RemotePad.PORT)
    }

    /** The client is bound to its number before it sees the host's, so a device in between cannot steer the code. */
    fun agree(hosting: Boolean, input: DataInputStream, output: DataOutputStream, keys: ByteArray): String {
        val own = ByteArray(32).also(SecureRandom()::nextBytes)
        val other = ByteArray(32)
        if (!hosting) {
            output.write(RemoteIdentity.digest(own))
            output.flush()
            input.readFully(other)
            output.write(own)
            output.flush()
            return RemoteIdentity.verification(keys, own, other)
        }
        val promise = ByteArray(32).also(input::readFully)
        output.write(own)
        output.flush()
        input.readFully(other)
        require(RemoteIdentity.digest(other).contentEquals(promise))
        return RemoteIdentity.verification(keys, other, own)
    }

    suspend fun advertise(code: String, socket: DatagramSocket) {
        val query = (PREFIX + code).toByteArray()
        val response = (PREFIX + "ok").toByteArray()
        val packet = DatagramPacket(ByteArray(64), 64)
        while (currentCoroutineContext().isActive) {
            packet.length = packet.data.size
            socket.receive(packet)
            if (packet.address.isSiteLocalAddress && packet.data.copyOf(packet.length).contentEquals(query)) {
                socket.send(DatagramPacket(response, response.size, packet.socketAddress))
            }
        }
    }

    suspend fun find(code: String): InetSocketAddress? = withContext(Dispatchers.IO) {
        val query = (PREFIX + code).toByteArray()
        val response = (PREFIX + "ok").toByteArray()
        val broadcast = InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1))
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 650
            repeat(4) {
                ensureActive()
                socket.send(DatagramPacket(query, query.size, broadcast, RemotePad.PORT))
                val packet = DatagramPacket(ByteArray(64), 64)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    return@repeat
                }
                if (packet.address.isSiteLocalAddress && packet.data.copyOf(packet.length).contentEquals(response))
                    return@withContext InetSocketAddress(packet.address, RemotePad.PORT)
            }
        }
        null
    }
}
