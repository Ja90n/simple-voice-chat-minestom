package dev.lu15.voicechat;

import dev.lu15.voicechat.network.minecraft.VoiceState;
import dev.lu15.voicechat.network.minecraft.packets.clientbound.VoiceStateUpdatedPacket;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.HandshakePacket;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.UpdateStatePacket;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import net.minestom.testing.Collector;
import net.minestom.testing.Env;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Starts a voice chat server for every test, which players can connect to.
 */
abstract class VoiceChatTest {

    private final List<TestClient> clients = new ArrayList<>();
    protected Env env;
    private Instance instance;
    protected int port;
    protected VoiceChat voicechat;

    @BeforeEach
    void setup(Env env) throws IOException {
        this.env = env;
        this.instance = env.createFlatInstance();
        this.port = TestClient.freeUdpPort();
        this.voicechat = this.configure(VoiceChat.builder("127.0.0.1", this.port)).enable();
    }

    protected VoiceChat.Builder configure(VoiceChat.Builder builder) {
        return builder.groups(true);
    }

    @AfterEach
    void cleanup() {
        this.clients.forEach(TestClient::close);
    }

    protected TestClient join(String name, Pos position) throws Exception {
        TestClient client = new TestClient(this.env, this.instance, name, position, this.port);
        this.clients.add(client);
        client.sendMessage(new HandshakePacket(VoiceChat.COMPATIBILITY_VERSION));
        client.sendMessage(new UpdateStatePacket(false));
        return client;
    }

    protected TestClient join(String name) throws Exception {
        return this.join(name, Pos.ZERO);
    }

    protected TestClient connect(String name) throws Exception {
        return this.connect(name, Pos.ZERO);
    }

    protected TestClient connect(String name, Pos position) throws Exception {
        TestClient client = this.join(name, position);
        assertTrue(client.authenticate(), "could not connect");
        return client;
    }

    protected static VoiceState state(TestClient client) {
        return client.player.getTag(Tags.PLAYER_STATE);
    }

    protected static List<VoiceState> states(Collector<PluginMessagePacket> packets) {
        return TestClient.messages(packets, VoiceStateUpdatedPacket.IDENTIFIER).stream()
                .map(data -> VoiceStateUpdatedPacket.SERIALIZER.read(NetworkBuffer.wrap(data, 0, data.length)).state())
                .toList();
    }

}
