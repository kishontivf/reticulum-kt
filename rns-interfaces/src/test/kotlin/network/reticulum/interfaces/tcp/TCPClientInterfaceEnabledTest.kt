package network.reticulum.interfaces.tcp

import network.reticulum.interfaces.framing.HDLC
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.fail
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Tests what [TCPClientInterface] does with its socket while the interface is disabled.
 *
 * A disabled interface keeps its connection. So its reader keeps running, and a connection that
 * is lost while disabled is made again with a reader of its own. Each test talks to a server
 * socket on the loopback address.
 */
class TCPClientInterfaceEnabledTest {

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val accepted = LinkedBlockingQueue<Socket>()
    private val received = LinkedBlockingQueue<ByteArray>()
    private val opened = mutableListOf<Socket>()

    private val iface = TCPClientInterface(
        name = "Relay",
        targetHost = server.inetAddress.hostAddress,
        targetPort = server.localPort,
        connectTimeoutMs = 1_000,
    )

    @AfterEach
    fun cleanup() {
        iface.stop()
        (opened + accepted).forEach { socket -> runCatching { socket.close() } }
        server.close()
    }

    @Test
    @Timeout(10, unit = TimeUnit.SECONDS)
    fun `setEnabled should deliver a packet sent after a switch-off and a switch-on`() {
        // given
        val connection = connect()

        // when
        iface.setEnabled(false)
        iface.setEnabled(true)
        connection.send(PACKET)

        // then
        assertTrue(receives(PACKET), "No packet reached onPacketReceived within $WAIT_MS ms")
    }

    @Test
    @Timeout(10, unit = TimeUnit.SECONDS)
    fun `setEnabled should keep the reader when a packet arrives while the interface is disabled`() {
        // given
        val connection = connect()

        iface.setEnabled(false)
        connection.send(OTHER_PACKET)
        awaitUntil("the reader took the first packet off the socket") { iface.framesReceivedForTest == 1L }

        // when
        iface.setEnabled(true)
        connection.send(PACKET)

        // then
        assertTrue(receives(PACKET), "No packet reached onPacketReceived within $WAIT_MS ms")
    }

    @Test
    @Timeout(20, unit = TimeUnit.SECONDS)
    fun `setEnabled should let packets in over a socket that was reconnected while the interface was disabled`() {
        // given
        val lost = connect()

        iface.setEnabled(false)
        lost.close()

        val reconnected = nextAccepted()

        // The interface is enabled only after the new socket has a reader. The reader shows itself
        // by taking a packet off the socket.
        reconnected.send(OTHER_PACKET)
        awaitUntil("the reader took a packet off the new socket") { iface.framesReceivedForTest == 1L }

        // when
        iface.setEnabled(true)
        reconnected.send(PACKET)

        // then
        assertTrue(receives(PACKET), "No packet reached onPacketReceived within $WAIT_MS ms")
    }

    @Test
    @Timeout(20, unit = TimeUnit.SECONDS)
    fun `onNetworkChanged should open no second socket while the interface is disabled with its socket up`() {
        // given
        connect()
        iface.setEnabled(false)

        // when
        iface.onNetworkChanged()

        // then
        assertNull(
            accepted.poll(NO_RECONNECT_WAIT_MS, TimeUnit.MILLISECONDS),
            "The interface must not open a second socket",
        )
    }

    @Test
    @Timeout(20, unit = TimeUnit.SECONDS)
    fun `start should keep a reconnected socket in use when the reader of the socket it replaced fails`() {
        // given
        val replaced = connect()

        // The first socket's reader is running once a packet has arrived over it.
        replaced.send(OTHER_PACKET)
        awaitUntil("the first socket's reader delivered a packet") { received.isNotEmpty() }

        // The interface is told that its connection is down while the first socket is still open.
        // So the reconnect replaces a socket that still has a reader, and that reader then fails.
        iface.setOnline(false)
        iface.onNetworkChanged()

        val reconnected = nextAccepted()

        // when
        reconnected.send(PACKET)

        // then
        assertTrue(receives(PACKET), "No packet reached onPacketReceived within $WAIT_MS ms")
    }

    @Test
    @Timeout(20, unit = TimeUnit.SECONDS)
    fun `start should close the socket that a reconnect replaces`() {
        // given
        val replaced = connect()

        // when
        // The server ends its side only. The client's socket stays open until the client closes it.
        replaced.shutdownOutput()
        nextAccepted()

        // then
        assertTrue(replaced.isClosedByClient(), "The client must close the socket it replaced")
    }

    /**
     * Starts the interface and waits until it is connected and online.
     *
     * @return the server's end of the connection.
     */
    private fun connect(): Socket {
        thread(isDaemon = true) {
            try {
                while (true) {
                    accepted.put(server.accept())
                }
            } catch (_: IOException) {
                // The server socket was closed at the end of the test.
            }
        }

        iface.onPacketReceived = { data, _ -> received.put(data) }
        iface.start()

        val connection = nextAccepted()

        awaitUntil("the interface is online") { iface.online.value }

        return connection
    }

    private fun nextAccepted(): Socket {
        val socket = accepted.poll(RECONNECT_WAIT_MS, TimeUnit.MILLISECONDS)
            ?: fail("The interface did not connect within $RECONNECT_WAIT_MS ms")

        opened.add(socket)

        return socket
    }

    /**
     * Waits for [packet] to reach `onPacketReceived`. Other packets that arrive first are skipped.
     *
     * @param packet the packet to wait for.
     * @return true when [packet] arrived within [WAIT_MS]. False when it did not.
     */
    private fun receives(packet: ByteArray): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)

        while (true) {
            val remaining = deadline - System.nanoTime()
            val next = received.poll(remaining, TimeUnit.NANOSECONDS) ?: return false

            if (next.contentEquals(packet)) return true
        }
    }

    private fun awaitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)

        while (!condition()) {
            assertTrue(System.nanoTime() < deadline, "Waited $WAIT_MS ms until $what")
            Thread.sleep(POLL_MS)
        }
    }

    private fun Socket.send(packet: ByteArray) {
        getOutputStream().write(HDLC.frame(packet))
        getOutputStream().flush()
    }

    /**
     * Reads this socket until the client closes it, or until no byte arrives for [WAIT_MS].
     *
     * @return true when the client closed the socket. False when it kept the socket open.
     */
    private fun Socket.isClosedByClient(): Boolean {
        soTimeout = WAIT_MS.toInt()

        val input = getInputStream()

        return try {
            while (input.read() != END_OF_STREAM) {
                // The client's bytes are not part of the test. Only the end of the stream is.
            }

            true
        } catch (_: SocketTimeoutException) {
            false
        }
    }

    private companion object {
        /** A packet longer than the 19 byte header, so the HDLC deframer passes it on. */
        val PACKET = ByteArray(32) { index -> index.toByte() }

        /** A packet different from [PACKET]. A test sends it before the packet it waits for. */
        val OTHER_PACKET = ByteArray(32) { index -> (index + 100).toByte() }

        /** How long a test waits for something that happens without a reconnect, in milliseconds. */
        const val WAIT_MS = 3_000L

        /**
         * How long a test waits for a reconnect, in milliseconds.
         *
         * The interface waits [TCPClientInterface.RECONNECT_WAIT_MS] before it reconnects. This
         * leaves 3 seconds more for the connect itself.
         */
        const val RECONNECT_WAIT_MS = TCPClientInterface.RECONNECT_WAIT_MS + 3_000L

        /**
         * How long a test waits to see that no reconnect happens, in milliseconds.
         *
         * A reconnect would open its socket [TCPClientInterface.RECONNECT_WAIT_MS] after it started.
         */
        const val NO_RECONNECT_WAIT_MS = TCPClientInterface.RECONNECT_WAIT_MS + 1_500L

        /** The pause between two looks at a condition, in milliseconds. */
        const val POLL_MS = 10L

        /** What `InputStream.read` returns once the other side has closed the socket. */
        const val END_OF_STREAM = -1
    }
}
