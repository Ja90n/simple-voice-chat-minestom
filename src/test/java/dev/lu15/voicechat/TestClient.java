package dev.lu15.voicechat;

import dev.lu15.voicechat.network.minecraft.Packet;
import dev.lu15.voicechat.network.voice.VoicePacket;
import dev.lu15.voicechat.network.voice.encryption.Secret;
import dev.lu15.voicechat.network.voice.encryption.SecretUtilities;
import dev.lu15.voicechat.network.voice.packets.AuthenticatePacket;
import net.kyori.adventure.key.Key;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerPluginMessageEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.testing.Collector;
import net.minestom.testing.Env;
import net.minestom.testing.TestConnection;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.Arrays;
import java.util.UUID;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A player with a real UDP socket, that speaks the client side of the voice protocol.
 */
final class TestClient implements AutoCloseable {

    private static final int AUTHENTICATION_ACKNOWLEDGED = 0x6;

    final Player player;
    private final Env env;
    private final int port;
    private final TestConnection connection;
    private DatagramSocket socket;

    TestClient(Env env, Instance instance, String name, int port) throws IOException {
        this.env = env;
        this.port = port;
        this.connection = env.createConnection(new GameProfile(UUID.randomUUID(), name));
        this.player = this.connection.connect(instance, Pos.ZERO);
        this.changeAddress();
    }

    static int freeUdpPort() throws IOException {
        try (DatagramSocket socket = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    static void await(String description, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("timed out while waiting for: " + description);
            Thread.sleep(10);
        }
    }

    void changeAddress() throws IOException {
        if (this.socket != null) this.socket.close();
        this.socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        this.socket.setSoTimeout(100);
    }

    Collector<PluginMessagePacket> track() {
        return this.connection.trackIncoming(PluginMessagePacket.class);
    }

    static List<byte[]> messages(Collector<PluginMessagePacket> collector, Key id) {
        return collector.collect().stream()
                .filter(packet -> packet.channel().equals(id.asString()))
                .map(PluginMessagePacket::data)
                .toList();
    }

    <T extends Packet<T>> void sendMessage(T packet) {
        this.env.process().eventHandler().call(new PlayerPluginMessageEvent(
                this.player,
                packet.id().asString(),
                NetworkBuffer.makeArray(packet.serializer(), packet)
        ));
    }

    Secret secret() {
        return SecretUtilities.getSecret(this.player);
    }

    <T extends VoicePacket<T>> void sendVoice(T packet) throws Exception {
        byte[] body = NetworkBuffer.makeArray(buffer -> {
            buffer.write(NetworkBuffer.BYTE, (byte) packet.id());
            buffer.write(packet.serializer(), packet);
        });
        byte[] encrypted = this.secret().encrypt(body);
        byte[] data = NetworkBuffer.makeArray(buffer -> {
            buffer.write(NetworkBuffer.BYTE, (byte) 0xFF);
            buffer.write(NetworkBuffer.UUID, this.player.getUuid());
            buffer.write(NetworkBuffer.BYTE_ARRAY, encrypted);
        });
        this.sendRaw(data);
    }

    void sendRaw(byte[] data) throws IOException {
        this.socket.send(new DatagramPacket(data, data.length, InetAddress.getLoopbackAddress(), this.port));
    }

    boolean receivesVoice(int id) throws Exception {
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < deadline) {
            DatagramPacket packet = new DatagramPacket(new byte[4096], 4096);
            try {
                this.socket.receive(packet);
            } catch (SocketTimeoutException e) {
                continue;
            }
            NetworkBuffer buffer = NetworkBuffer.wrap(Arrays.copyOf(packet.getData(), packet.getLength()), 0, packet.getLength());
            buffer.read(NetworkBuffer.BYTE);
            if (this.secret().decrypt(buffer.read(NetworkBuffer.BYTE_ARRAY))[0] == id) return true;
        }
        return false;
    }

    /**
     * Sends an authentication request, and returns whether the server acknowledged it.
     */
    boolean authenticate() throws Exception {
        // the server may still be opening its socket, so retry like the real client does
        for (int i = 0; i < 3; i++) {
            this.sendVoice(new AuthenticatePacket(this.player.getUuid(), this.secret()));
            if (this.receivesVoice(AUTHENTICATION_ACKNOWLEDGED)) return true;
        }
        return false;
    }

    @Override
    public void close() {
        this.socket.close();
    }

}
