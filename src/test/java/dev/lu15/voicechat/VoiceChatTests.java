package dev.lu15.voicechat;

import dev.lu15.voicechat.event.PlayerHandshakeVoiceChatEvent;
import dev.lu15.voicechat.network.minecraft.Category;
import dev.lu15.voicechat.network.minecraft.Group;
import dev.lu15.voicechat.network.minecraft.VoiceState;
import dev.lu15.voicechat.network.minecraft.packets.clientbound.*;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.HandshakePacket;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.UpdateStatePacket;
import dev.lu15.voicechat.network.voice.encryption.Secret;
import dev.lu15.voicechat.network.voice.packets.AuthenticatePacket;
import dev.lu15.voicechat.network.voice.packets.YouHereBroPacket;
import net.kyori.adventure.key.Key;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import net.minestom.testing.Collector;
import net.minestom.testing.Env;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnvTest
final class VoiceChatTests {

    private static final int YEA_IM_HERE = 0xA;

    private final List<TestClient> clients = new ArrayList<>();
    private Env env;
    private Instance instance;
    private int port;
    private VoiceChat voicechat;

    @BeforeEach
    void setup(Env env) throws IOException {
        this.env = env;
        this.instance = env.createFlatInstance();
        this.port = TestClient.freeUdpPort();
        this.voicechat = VoiceChat.builder("127.0.0.1", this.port).groups(true).enable();
    }

    @AfterEach
    void cleanup() {
        this.clients.forEach(TestClient::close);
    }

    private TestClient join(String name) throws Exception {
        TestClient client = new TestClient(this.env, this.instance, name, this.port);
        this.clients.add(client);
        client.sendMessage(new HandshakePacket(VoiceChat.COMPATIBILITY_VERSION));
        client.sendMessage(new UpdateStatePacket(false));
        return client;
    }

    private TestClient connect(String name) throws Exception {
        TestClient client = this.join(name);
        assertTrue(client.authenticate(), "could not connect");
        return client;
    }

    private static VoiceState state(TestClient client) {
        return client.player.getTag(Tags.PLAYER_STATE);
    }

    private static List<VoiceState> states(Collector<PluginMessagePacket> packets) {
        return TestClient.messages(packets, VoiceStateUpdatedPacket.IDENTIFIER).stream()
                .map(data -> VoiceStateUpdatedPacket.SERIALIZER.read(NetworkBuffer.wrap(data, 0, data.length)).state())
                .toList();
    }

    @Test
    void playerCannotKickOthersWithTheirUuid() throws Exception {
        TestClient victim = this.connect("victim");
        TestClient attacker = this.join("attacker");

        attacker.sendVoice(new AuthenticatePacket(victim.player.getUuid(), Secret.generate()));

        // packets are processed in order, so the forged packet has been processed when this one is acknowledged
        assertTrue(attacker.authenticate());
        assertTrue(victim.player.getPlayerConnection().isOnline());
    }

    @Test
    void lostAcknowledgementIsSentAgain() throws Exception {
        TestClient client = this.connect("client");

        assertTrue(client.authenticate());
    }

    @Test
    void addressChangeWithTheSameSecretReplacesTheConnection() throws Exception {
        TestClient client = this.connect("client");
        Object oldAddress = client.player.getTag(Tags.VOICE_CLIENT);

        client.changeAddress();

        assertTrue(client.authenticate());
        assertNotEquals(oldAddress, client.player.getTag(Tags.VOICE_CLIENT));

        // only a single connection times out, the old address has been forgotten
        Secret oldSecret = client.secret();
        Collector<PluginMessagePacket> packets = client.track();
        client.player.setTag(Tags.LAST_KEEP_ALIVE, 0L);
        TestClient.await("new secret", () -> !client.secret().equals(oldSecret));
        Thread.sleep(1500); // connections are checked every second
        assertEquals(1, TestClient.messages(packets, HandshakeAcknowledgePacket.IDENTIFIER).size());
    }

    @Test
    void timeoutReconnectsVoiceWithoutKickingThePlayer() throws Exception {
        TestClient client = this.connect("client");
        TestClient observer = this.connect("observer");
        Secret oldSecret = client.secret();
        Collector<PluginMessagePacket> packets = client.track();
        Collector<PluginMessagePacket> observed = observer.track();

        client.player.setTag(Tags.LAST_KEEP_ALIVE, 0L);
        TestClient.await("new secret", () -> !client.secret().equals(oldSecret));
        TestClient.await("disconnected state", () -> state(client).disconnected());

        assertTrue(client.player.getPlayerConnection().isOnline());
        client.changeAddress();
        assertTrue(client.authenticate());
        assertFalse(state(client).disconnected());
        assertEquals(1, TestClient.messages(packets, HandshakeAcknowledgePacket.IDENTIFIER).size());
        assertEquals(
                List.of(true, false),
                states(observed).stream().filter(s -> s.name().equals("client")).map(VoiceState::disconnected).toList()
        );
    }

    @Test
    void repeatedHandshakeStartsANewConnection() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.voicechat.createManagedGroup("group", Group.Type.NORMAL, null, false, false);
        assertNotNull(group);
        assertTrue(this.voicechat.setPlayerManagedGroup(client.player, group.id(), null));
        Secret oldSecret = client.secret();
        Collector<PluginMessagePacket> packets = client.track();

        client.sendMessage(new HandshakePacket(VoiceChat.COMPATIBILITY_VERSION));

        assertNotEquals(oldSecret, client.secret());
        assertFalse(client.player.hasTag(Tags.VOICE_CLIENT));
        // the client forgets its own group when it joins a world
        assertEquals(1, TestClient.messages(packets, GroupChangedPacket.IDENTIFIER).size());
        client.changeAddress();
        assertTrue(client.authenticate());
        assertEquals(group.id(), state(client).group());
    }

    @Test
    void cancelledHandshakeInvalidatesTheOldSecret() throws Exception {
        TestClient client = this.connect("client");
        this.env.process().eventHandler().addListener(
                PlayerHandshakeVoiceChatEvent.class,
                event -> event.setCancelled(true)
        );

        client.sendMessage(new HandshakePacket(VoiceChat.COMPATIBILITY_VERSION));

        assertNull(client.secret());
    }

    @Test
    void leavingTheServerCleansUpTheVoiceStateAndGroup() throws Exception {
        TestClient client = this.connect("client");
        TestClient observer = this.connect("observer");
        Group group = this.voicechat.createManagedGroup("group", Group.Type.NORMAL, null, false, false);
        assertNotNull(group);
        assertTrue(this.voicechat.setPlayerManagedGroup(client.player, group.id(), null));
        Collector<PluginMessagePacket> packets = observer.track();

        client.player.remove();

        assertTrue(this.voicechat.getManagedGroups().isEmpty());
        List<PluginMessagePacket> received = packets.collect();
        assertTrue(received.stream().anyMatch(p -> p.channel().equals(GroupRemovedPacket.IDENTIFIER.asString())));
        assertTrue(received.stream().anyMatch(p -> p.channel().equals(VoiceStateRemovedPacket.IDENTIFIER.asString())));
    }

    @Test
    void joiningPlayersReceiveEveryCategoryWithItsFullId() throws Exception {
        Category category = new Category("Test", null, null, null, null);
        this.voicechat.addCategory(VoiceChat.key("one"), category);
        this.voicechat.addCategory(VoiceChat.key("two"), category);
        TestClient client = this.connect("client");
        Collector<PluginMessagePacket> packets = client.track();

        client.sendVoice(new YouHereBroPacket());
        assertTrue(client.receivesVoice(YEA_IM_HERE));
        // the voice thread processes this after it has sent the categories
        assertTrue(client.authenticate());

        List<String> ids = TestClient.messages(packets, CategoryAddedPacket.IDENTIFIER).stream()
                .map(data -> CategoryAddedPacket.SERIALIZER.read(NetworkBuffer.wrap(data, 0, data.length)).identifier())
                .toList();
        assertEquals(List.of("voicechat_one", "voicechat_two"), ids);
    }

    @Test
    void invalidCategoryIsRejectedWhenItIsAdded() {
        Category category = new Category("Test", null, null, null, null);

        assertThrows(IllegalArgumentException.class, () ->
                this.voicechat.addCategory(Key.key("voicechat:a_very_long_identifier"), category));
        assertTrue(this.voicechat.getCategories().isEmpty());
    }

    @Test
    void categoriesCanBeChangedWhileTheServerIsRunning() throws Exception {
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                CategoryServer.class.getName()
        ).inheritIO().start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "server did not finish");
            assertEquals(CategoryServer.SUCCESS, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
    }

}
