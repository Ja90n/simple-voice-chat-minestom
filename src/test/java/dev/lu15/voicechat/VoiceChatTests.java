package dev.lu15.voicechat;

import dev.lu15.voicechat.event.PlayerHandshakeVoiceChatEvent;
import dev.lu15.voicechat.event.PlayerJoinVoiceChatEvent;
import dev.lu15.voicechat.network.minecraft.Category;
import dev.lu15.voicechat.network.minecraft.Group;
import dev.lu15.voicechat.network.minecraft.VoiceState;
import dev.lu15.voicechat.network.minecraft.packets.clientbound.*;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.HandshakePacket;
import dev.lu15.voicechat.network.voice.encryption.Secret;
import dev.lu15.voicechat.network.voice.encryption.SecretUtilities;
import dev.lu15.voicechat.network.voice.packets.AuthenticatePacket;
import dev.lu15.voicechat.network.voice.packets.KeepAlivePacket;
import dev.lu15.voicechat.network.voice.packets.YouHereBroPacket;
import net.kyori.adventure.key.Key;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import net.minestom.server.registry.RegistryKey;
import net.minestom.testing.Collector;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@EnvTest
final class VoiceChatTests extends VoiceChatTest {

    private static final int AUTHENTICATION_ACKNOWLEDGED = 0x6;
    private static final int KEEP_ALIVE = 0x8;
    private static final int YEA_IM_HERE = 0xA;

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
    void handshakeSendsTheConfiguredSettings() throws Exception {
        this.voicechat.createManagedGroup("group", Group.Type.NORMAL, null, true, false);
        TestClient client = this.connect("client");
        Collector<PluginMessagePacket> packets = client.track();

        client.sendMessage(new HandshakePacket(VoiceChat.COMPATIBILITY_VERSION));

        List<PluginMessagePacket> received = packets.collect();
        byte[] data = received.stream()
                .filter(packet -> packet.channel().equals(HandshakeAcknowledgePacket.IDENTIFIER.asString()))
                .findFirst().orElseThrow().data();
        assertEquals(
                new HandshakeAcknowledgePacket(client.secret(), this.port, client.player.getUuid(), Codec.VOIP,
                        1024, 48, 1000, true, "", false),
                HandshakeAcknowledgePacket.SERIALIZER.read(NetworkBuffer.wrap(data, 0, data.length))
        );
        assertTrue(received.stream().anyMatch(p -> p.channel().equals(GroupCreatedPacket.IDENTIFIER.asString())));
    }

    @Test
    void incompatibleClientDoesNotReceiveASecret() throws Exception {
        TestClient client = this.join("client");
        SecretUtilities.setSecret(client.player, null);

        client.sendMessage(new HandshakePacket(VoiceChat.COMPATIBILITY_VERSION - 1));

        assertNull(client.secret());
    }

    @Test
    void wrongSecretIsNotAcknowledged() throws Exception {
        this.connect("other"); // makes sure that the server is ready
        TestClient client = this.join("client");

        client.sendVoice(new AuthenticatePacket(client.player.getUuid(), Secret.generate()));

        assertFalse(client.receivesVoice(AUTHENTICATION_ACKNOWLEDGED));
        assertFalse(client.player.hasTag(Tags.VOICE_CLIENT));
        assertTrue(client.player.getPlayerConnection().isOnline());
    }

    @Test
    void invalidPacketsAreIgnored() throws Exception {
        TestClient client = this.connect("client");

        client.sendRaw(new byte[0]);
        client.sendRaw(new byte[]{1, 2, 3});
        byte[] tampered = client.encode(new KeepAlivePacket());
        tampered[tampered.length - 1] ^= 1;
        client.sendRaw(tampered);

        assertTrue(client.authenticate());
    }

    @Test
    void keepAlivesAreExchanged() throws Exception {
        TestClient client = this.connect("client");
        long old = System.currentTimeMillis() - 5000;
        client.player.setTag(Tags.LAST_KEEP_ALIVE, old);

        assertTrue(client.receivesVoice(KEEP_ALIVE));
        client.sendVoice(new KeepAlivePacket());

        TestClient.await("keepalive", () -> client.player.getTag(Tags.LAST_KEEP_ALIVE) > old);
    }

    @Test
    void connectingPlayerReceivesTheStatesOfOthers() throws Exception {
        TestClient other = this.connect("other");
        TestClient client = this.connect("client");
        Collector<PluginMessagePacket> packets = client.track();

        client.sendVoice(new YouHereBroPacket());
        assertTrue(client.receivesVoice(YEA_IM_HERE));
        assertTrue(client.authenticate());

        byte[] data = TestClient.messages(packets, VoiceStatesUpdatedPacket.IDENTIFIER).getFirst();
        assertEquals(
                List.of(state(other)),
                VoiceStatesUpdatedPacket.SERIALIZER.read(NetworkBuffer.wrap(data, 0, data.length)).states()
        );
    }

    @Test
    void joinEventIsCalledOncePerConnection() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        this.env.process().eventHandler().addListener(PlayerJoinVoiceChatEvent.class, event -> calls.incrementAndGet());
        TestClient client = this.connect("client");

        // clients repeat this until they receive a response, which can get lost
        for (int i = 0; i < 2; i++) {
            client.sendVoice(new YouHereBroPacket());
            assertTrue(client.receivesVoice(YEA_IM_HERE));
        }
        assertTrue(client.authenticate());
        assertEquals(1, calls.get());

        client.sendMessage(new HandshakePacket(VoiceChat.COMPATIBILITY_VERSION));
        client.changeAddress();
        assertTrue(client.authenticate());
        client.sendVoice(new YouHereBroPacket());
        assertTrue(client.receivesVoice(YEA_IM_HERE));
        assertTrue(client.authenticate());
        assertEquals(2, calls.get());
    }

    @Test
    void connectedPlayersReceiveCategoryChanges() throws Exception {
        TestClient client = this.connect("client");
        TestClient unconnected = this.join("unconnected");
        Collector<PluginMessagePacket> packets = client.track();
        Collector<PluginMessagePacket> ignored = unconnected.track();
        Category category = new Category("Test", null, null, null, null);

        RegistryKey<Category> key = this.voicechat.addCategory(VoiceChat.key("test"), category);
        this.voicechat.addCategory(VoiceChat.key("test"), category); // replaces the previous category
        assertEquals(1, this.voicechat.getCategories().size());
        assertTrue(this.voicechat.removeCategory(key));
        assertFalse(this.voicechat.removeCategory(key));

        String add = CategoryAddedPacket.IDENTIFIER.asString();
        String remove = CategoryRemovedPacket.IDENTIFIER.asString();
        assertEquals(
                List.of(add, remove, add, remove),
                packets.collect().stream().map(PluginMessagePacket::channel).toList()
        );
        assertEquals(List.of(), ignored.collect());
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
                states(observed).stream().filter(s -> s.uuid().equals(client.player.getUuid())).map(VoiceState::disconnected).toList()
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
