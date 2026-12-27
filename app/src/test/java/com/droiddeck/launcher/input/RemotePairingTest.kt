package com.droiddeck.launcher.input

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CompletableFuture

class RemotePairingTest {
    @Test fun invitationRoundTripsOnPrivateNetworks() {
        for (ip in listOf("192.168.1.230", "10.0.1.45", "172.31.255.9")) {
            val address = InetAddress.getByName(ip) as Inet4Address
            val target = RemotePairing.scan(RemotePairing.qr(address))
            assertEquals(address, target?.address)
            assertEquals(RemotePad.PORT, target?.port)
        }
    }

    @Test fun ignoresUnrelatedAndNonLocalQrCodes() {
        for (invalid in listOf("https://example.org", "192.168.0.100", "droiddeck:pad:1:localhost",
            "droiddeck:pad:1:127.0.0.1", "droiddeck:pad:1:0.0.0.0", "droiddeck:pad:1:8.8.8.8",
            "droiddeck:pad:1:10.1.1.256", "droiddeck:pad:1:10.1.1.2:22", "droiddeck:pad:1:192.168.0"))
            assertNull(invalid, RemotePairing.scan(invalid))
    }

    @Test fun pairingCodesHaveSixDigits() {
        repeat(100) { assertTrue(RemotePairing.code().matches(Regex("[0-9]{6}"))) }
    }

    private class Wire {
        private val sink = PipedOutputStream()
        val input = DataInputStream(PipedInputStream(sink))
        val output = DataOutputStream(sink)
    }

    private fun agree(hostKeys: ByteArray, clientKeys: ByteArray): Pair<String, String> {
        val up = Wire()
        val down = Wire()
        val host = CompletableFuture.supplyAsync { RemotePairing.agree(true, up.input, down.output, hostKeys) }
        return host.let { RemotePairing.agree(false, down.input, up.output, clientKeys) to it.get() }
    }

    @Test fun bothScreensShowTheSameCodeAndEveryPairingANewOne() {
        val keys = ByteArray(64) { it.toByte() }
        val (client, host) = agree(keys, keys)
        assertEquals(client, host)
        assertTrue(client.matches(Regex("[0-9A-F]{5} [0-9A-F]{5}")))
        assertNotEquals(client, agree(keys, keys).first)
    }

    @Test fun aDeviceInBetweenChangesTheCode() {
        val (client, host) = agree(ByteArray(64) { 1 }, ByteArray(64) { 2 })
        assertNotEquals(client, host)
    }

    @Test fun theHostRefusesANumberThatWasNotPromised() {
        val up = Wire()
        val down = Wire()
        up.output.write(ByteArray(64))
        up.output.flush()
        assertThrows(IllegalArgumentException::class.java) { RemotePairing.agree(true, up.input, down.output, ByteArray(64)) }
    }
}
