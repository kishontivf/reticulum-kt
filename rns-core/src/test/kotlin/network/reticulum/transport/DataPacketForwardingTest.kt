package network.reticulum.transport

import network.reticulum.common.DestinationType
import network.reticulum.common.HeaderType
import network.reticulum.common.InterfaceMode
import network.reticulum.common.PacketType
import network.reticulum.common.RnsConstants
import network.reticulum.common.TransportType
import network.reticulum.common.toKey
import network.reticulum.identity.Identity
import network.reticulum.packet.Packet
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Checks which data packets for another node [Transport] passes on.
 *
 * Python forwards a data packet only from the general transport block of `Transport.inbound`
 * (`Transport.py:1404-1510`). That block runs while transport is enabled, or for a local client of
 * a shared instance. It forwards only a packet whose transport id is this node. Python's DATA
 * dispatch (`Transport.py:2082-2160`) only delivers locally.
 *
 * Every test puts a path in the path table and feeds a packet into [Transport.inbound]. Then it
 * reads what [Transport] sent on the path's interface.
 */
class DataPacketForwardingTest {

    @TempDir
    lateinit var storage: File

    private val transportIdentity = Identity.create()
    private val senderSide = ForwardingFakeInterface(name = "forwardSender0", fill = 0x51)
    private val receiverSide = ForwardingFakeInterface(name = "forwardReceiver0", fill = 0x52)
    private val sharedInstanceServer = ForwardingFakeInterface(
        name = "forwardServer0",
        fill = 0x53,
        isLocalSharedInstance = true,
    )
    private val localClient = ForwardingFakeInterface(
        name = "forwardClient0",
        fill = 0x54,
        parentInterface = sharedInstanceServer,
    )

    @AfterEach
    fun stop() {
        Transport.deregisterInterface(senderSide)
        Transport.deregisterInterface(receiverSide)
        Transport.deregisterInterface(localClient)
        Transport.pathTable.clear()
        Transport.stop()
        Transport.transportEnabled = false
        Transport.setCachePath(DEFAULT_FORWARDING_CACHE_PATH)
        Transport.setStoragePath(DEFAULT_FORWARDING_STORAGE_PATH)
    }

    @Test
    fun `inbound should not forward a plain data packet for another node when transport is disabled`() {
        // given
        start(enableTransport = false)
        installPath(hops = 1, through = receiverSide)

        // when
        Transport.inbound(plainDataPacket(), senderSide)

        // then
        assertTrue(receiverSide.sentDataPackets().isEmpty())
    }

    @Test
    fun `inbound should not forward a plain data packet for another node when transport is enabled`() {
        // given
        start(enableTransport = true)
        installPath(hops = 1, through = receiverSide)

        // when
        Transport.inbound(plainDataPacket(), senderSide)

        // then
        assertTrue(receiverSide.sentDataPackets().isEmpty())
    }

    @Test
    fun `inbound should make no reverse entry for a plain data packet for another node`() {
        // given
        start(enableTransport = true)
        installPath(hops = 1, through = receiverSide)

        // when
        Transport.inbound(plainDataPacket(), senderSide)

        // then
        assertTrue(Transport.reverseTable.isEmpty())
    }

    @Test
    fun `inbound should forward a data packet that names this node as its transport when transport is enabled`() {
        // given
        start(enableTransport = true)
        installPath(hops = 1, through = receiverSide)

        // when
        Transport.inbound(dataPacketThroughThisNode(), senderSide)

        // then
        val forwarded = receiverSide.sentDataPackets().single()

        assertEquals(HeaderType.HEADER_1, forwarded.headerType)
        assertArrayEquals(DESTINATION_HASH, forwarded.destinationHash)
        assertArrayEquals(PAYLOAD, forwarded.data)
    }

    @Test
    fun `inbound should not forward a data packet that names this node as its transport when transport is disabled`() {
        // given
        start(enableTransport = false)
        installPath(hops = 1, through = receiverSide)

        // when
        Transport.inbound(dataPacketThroughThisNode(), senderSide)

        // then
        assertTrue(receiverSide.sentDataPackets().isEmpty())
    }

    @Test
    fun `inbound should forward a plain data packet to a local client of a shared instance when transport is disabled`() {
        // given
        start(enableTransport = false)
        Transport.registerInterface(localClient)
        installPath(hops = 0, through = localClient)

        // when
        Transport.inbound(plainDataPacket(), senderSide)

        // then
        val forwarded = localClient.sentDataPackets().single()

        assertEquals(HeaderType.HEADER_1, forwarded.headerType)
        assertArrayEquals(DESTINATION_HASH, forwarded.destinationHash)
        assertArrayEquals(PAYLOAD, forwarded.data)
    }

    /**
     * Starts [Transport] with its files in a temporary directory, and registers the two interfaces.
     *
     * [Transport] is a singleton that every test in this module shares. It keeps its cache and its
     * path table under the home directory unless it is told another place.
     *
     * @param enableTransport true when this node relays packets for other nodes.
     */
    private fun start(enableTransport: Boolean) {
        Transport.stop()
        Transport.pathTable.clear()
        Transport.setCachePath(File(storage, "cache").path)
        Transport.setStoragePath(File(storage, "storage").path)
        Transport.start(transportIdentity = transportIdentity, enableTransport = enableTransport)
        Transport.registerInterface(senderSide)
        Transport.registerInterface(receiverSide)
    }

    /**
     * Puts a path to [DESTINATION_HASH] in the path table.
     *
     * @param hops how many hops away the destination is. 1 is a destination heard directly. 0 is a
     *   destination behind a local client of a shared instance.
     * @param through the interface the path leaves by.
     */
    private fun installPath(hops: Int, through: ForwardingFakeInterface) {
        val now = System.currentTimeMillis()

        Transport.pathTable[DESTINATION_HASH.toKey()] = PathEntry(
            timestamp = now,
            nextHop = DESTINATION_HASH,
            hops = hops,
            expires = now + TransportConstants.PATHFINDER_E,
            randomBlobs = mutableListOf(),
            receivingInterfaceHash = through.hash,
            announcePacketHash = ByteArray(RnsConstants.TRUNCATED_HASH_BYTES) { 0x5C },
        )
    }

    /**
     * Builds a data packet for [DESTINATION_HASH] with one address and no transport id.
     *
     * A node sends this form when the destination is one hop away, or when it has no path.
     *
     * @return the packet's bytes.
     */
    private fun plainDataPacket(): ByteArray =
        Packet.createRaw(
            destinationHash = DESTINATION_HASH,
            data = PAYLOAD,
            packetType = PacketType.DATA,
            destinationType = DestinationType.SINGLE,
            createReceipt = false,
        ).pack()

    /**
     * Builds a data packet for [DESTINATION_HASH] that names this node as the transport to pass it on.
     *
     * A node sends this form when its path to the destination runs through this node.
     *
     * @return the packet's bytes.
     */
    private fun dataPacketThroughThisNode(): ByteArray =
        Packet.createRaw(
            destinationHash = DESTINATION_HASH,
            data = PAYLOAD,
            packetType = PacketType.DATA,
            destinationType = DestinationType.SINGLE,
            transportType = TransportType.TRANSPORT,
            headerType = HeaderType.HEADER_2,
            transportId = transportIdentity.hash,
            createReceipt = false,
        ).pack()
}

/**
 * An interface that keeps what [Transport] sends on it.
 *
 * @param name the interface's name.
 * @param fill the byte that every position of the interface's hash holds.
 * @param isLocalSharedInstance true for the server interface of a shared instance.
 * @param parentInterface the server interface that made this one, or null. [Transport] treats an
 *   interface made by a shared instance's server as a local client.
 */
private class ForwardingFakeInterface(
    override val name: String,
    fill: Int,
    override val isLocalSharedInstance: Boolean = false,
    override val parentInterface: InterfaceRef? = null,
) : InterfaceRef {

    private val sent = mutableListOf<ByteArray>()

    override val hash: ByteArray = ByteArray(RnsConstants.TRUNCATED_HASH_BYTES) { fill.toByte() }
    override val canSend: Boolean = true
    override val canReceive: Boolean = true
    override val online: Boolean = true
    override val mode: InterfaceMode = InterfaceMode.FULL
    override var tunnelId: ByteArray? = null
    override var wantsTunnel: Boolean = false

    override fun send(data: ByteArray) {
        synchronized(sent) { sent += data.copyOf() }
    }

    /**
     * Reads the data packets [Transport] sent on this interface.
     *
     * It leaves out announces and path requests, which a node with transport enabled sends by itself.
     *
     * @return the data packets for [DESTINATION_HASH], oldest first.
     */
    fun sentDataPackets(): List<Packet> =
        synchronized(sent) { sent.toList() }
            .mapNotNull(Packet::unpack)
            .filter { packet ->
                packet.packetType == PacketType.DATA && packet.destinationHash.contentEquals(DESTINATION_HASH)
            }
}

/** The destination on another node that the test packets are for. */
private val DESTINATION_HASH = ByteArray(RnsConstants.TRUNCATED_HASH_BYTES) { 0x5A }

/** The data the test packets carry. A packet for a single destination is not decrypted on the way. */
private val PAYLOAD = ByteArray(32) { 0x5B }

/** Where [Transport] keeps its cache when no test has moved it. */
private val DEFAULT_FORWARDING_CACHE_PATH = System.getProperty("user.home") + "/.reticulum/cache"

/** Where [Transport] keeps its path table when no test has moved it. */
private val DEFAULT_FORWARDING_STORAGE_PATH = System.getProperty("user.home") + "/.reticulum/storage"
