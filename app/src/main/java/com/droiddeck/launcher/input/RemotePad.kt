package com.droiddeck.launcher.input

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.core.DeviceSupport
import com.droiddeck.launcher.files.LanShare
import com.droiddeck.launcher.session.SessionState
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.DatagramSocket
import java.net.Socket
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

internal object RemotePad {
    const val PORT = 39872
    var link by mutableStateOf<Link?>(null)
        private set

    fun start(context: Context, address: InetSocketAddress? = null, player: Int = 0) {
        stop()
        link = Link(context.applicationContext, address, player).also { it.start() }
    }

    fun stop() {
        link?.close()
        link = null
    }

    class Link(private val context: Context, private val address: InetSocketAddress?, val player: Int) {
        val hosting = address == null
        var controllerOpened = false
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        private val discovery = RemoteDiscovery(context)
        private val known = context.getSharedPreferences("remote-controllers", Context.MODE_PRIVATE)
        private val frames = Channel<PadState>(64, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
        @Volatile private var server: SSLServerSocket? = null
        @Volatile private var invites: DatagramSocket? = null
        @Volatile private var socket: SSLSocket? = null
        @Volatile private var held = PadState()
        private var bridge: PadBridge? = null
        private var decision = CompletableDeferred<Boolean>()

        /** A radio that saves power gets packets late, on either side. */
        @Suppress("DEPRECATION")
        private val radio = context.getSystemService(WifiManager::class.java)?.takeIf { DeviceSupport.lowLatencyWifiSafe() }
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DroidDeck:remote-controller")
            ?.apply { setReferenceCounted(false) }
        var verification by mutableStateOf<String?>(null)
            private set
        var connected by mutableStateOf(false)
            private set
        var ready by mutableStateOf(false)
            private set
        var failed by mutableStateOf(false)
            private set
        val code = RemotePairing.code()
        var qr by mutableStateOf<String?>(null)
            private set
        var slot by mutableStateOf<Int?>(null)
            private set

        var waiting by mutableStateOf(false)
            private set

        fun approve(allow: Boolean) { decision.complete(allow) }

        fun send(pad: PadState) {
            held = PadState().also { it.copyFrom(pad) }
            if (connected) frames.trySend(held)
        }

        fun close() {
            scope.cancel()
            invites?.close()
            discovery.close()
            detach()
            runCatching { server?.close() }
            val client = socket
            kotlin.concurrent.thread { runCatching { client?.close() } }
        }

        private fun detach() {
            bridge?.disconnectRemote()
            bridge = null
            slot = null
        }

        fun start() = scope.launch {
            try {
                val tls = RemoteIdentity.context()
                val listener = if (hosting) {
                    (tls.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                        server = this
                        reuseAddress = true
                        needClientAuth = true
                        bind(InetSocketAddress(PORT), 2)
                        ensureActive()
                        discovery.advertise(PORT)
                        qr = LanShare.localAddress()?.let(RemotePairing::qr)
                        launch {
                            try {
                                DatagramSocket(null).use { socket ->
                                    invites = socket
                                    ensureActive()
                                    socket.bind(InetSocketAddress(PORT))
                                    RemotePairing.advertise(code, socket)
                                }
                            } catch (e: java.io.IOException) {
                                if (isActive) Log.w("RemotePad", "Code discovery unavailable", e)
                            }
                        }
                        ready = true
                    }
                } else null
                while (isActive) {
                    try {
                        val peer = (listener?.accept() ?: tls.socketFactory.createSocket()) as SSLSocket
                        peer.use {
                            socket = peer
                            ensureActive()
                            if (address != null) peer.connect(address, 3000)
                            exchange(peer)
                        }
                    } catch (e: Exception) {
                        ensureActive()
                        Log.d("RemotePad", "Connection ended", e)
                        if (!hosting && !ready) throw e
                    } finally {
                        socket = null
                        connected = false
                        runCatching { radio?.takeIf { it.isHeld }?.release() }
                        waiting = false
                        verification = null
                        withContext(NonCancellable + Dispatchers.Main) { detach() }
                    }
                    if (!hosting) delay(1000)
                }
            } catch (e: Exception) {
                if (isActive) {
                    failed = true
                    Log.w("RemotePad", "Connection failed", e)
                }
            } finally {
                server?.close()
                discovery.close()
            }
        }

        private suspend fun exchange(peer: SSLSocket) {
            peer.tcpNoDelay = true
            peer.soTimeout = 4000
            peer.startHandshake()
            val (pin, keys) = RemoteIdentity.identify(peer)
            val key = (if (hosting) "client." else "host.") + pin
            val input = DataInputStream(peer.inputStream.buffered())
            val output = DataOutputStream(peer.outputStream.buffered())
            output.writeInt(RemoteFrame.MAGIC)
            output.flush()
            require(input.readInt() == RemoteFrame.MAGIC)
            val trusted = known.getBoolean(key, false)
            output.writeBoolean(trusted)
            output.flush()
            if (!input.readBoolean() || !trusted) {
                val code = RemotePairing.agree(hosting, input, output, keys)
                peer.soTimeout = 65000
                decision = CompletableDeferred()
                verification = code
                val approved = withTimeoutOrNull(60000) { decision.await() } == true
                verification = null
                if (!approved) {
                    if (!hosting) ready = false
                    throw java.io.IOException("Pairing cancelled")
                }
            }
            waiting = true
            output.writeBoolean(true)
            output.flush()
            require(input.readBoolean())
            currentCoroutineContext().ensureActive()
            known.edit().putBoolean(key, true).apply()
            ready = true
            peer.soTimeout = 1000
            while (frames.tryReceive().isSuccess) Unit
            runCatching { radio?.acquire() }
            connected = true
            waiting = false
            if (hosting) receive(input, output) else transmit(peer, input, output)
        }

        private suspend fun receive(input: DataInputStream, output: DataOutputStream) {
            while (scope.isActive) {
                val frame = RemoteFrame.read(input)
                withContext(Dispatchers.Main) {
                    val current = SessionState.padBridge?.takeIf {
                        SessionState.guestPid > 1 && !SessionState.stopRequested
                    }
                    if (current !== bridge) {
                        detach()
                        bridge = current
                    }
                    slot = current?.remoteInput(player, frame)
                }
                output.writeByte(1)
                output.flush()
            }
        }

        private suspend fun transmit(peer: Socket, input: DataInputStream, output: DataOutputStream) = coroutineScope {
            val reader = launch(Dispatchers.IO) {
                try {
                    while (isActive) require(input.readUnsignedByte() == 1)
                } finally {
                    peer.close()
                }
            }
            try {
                var latest = held
                while (isActive) {
                    latest = withTimeoutOrNull(150) { frames.receive() } ?: latest
                    RemoteFrame.write(output, latest)
                    output.flush()
                }
            } finally {
                reader.cancel()
                peer.close()
            }
        }
    }
}
