package dev.lu15.voicechat;

import dev.lu15.voicechat.event.PlayerCreateGroupEvent;
import dev.lu15.voicechat.event.PlayerJoinGroupEvent;
import dev.lu15.voicechat.event.PlayerLeaveGroupEvent;
import dev.lu15.voicechat.network.minecraft.Group;
import dev.lu15.voicechat.network.minecraft.packets.clientbound.GroupChangedPacket;
import dev.lu15.voicechat.network.minecraft.packets.clientbound.GroupCreatedPacket;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.CreateGroupPacket;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.JoinGroupPacket;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.LeaveGroupPacket;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.UpdateStatePacket;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import net.minestom.testing.Collector;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnvTest
final class GroupTests extends VoiceChatTest {

    private Group create(String password, boolean persistent) {
        Group group = this.voicechat.createManagedGroup("group", Group.Type.NORMAL, password, persistent, false);
        assertNotNull(group);
        return group;
    }

    private static List<GroupChangedPacket> changes(Collector<PluginMessagePacket> packets) {
        return TestClient.messages(packets, GroupChangedPacket.IDENTIFIER).stream()
                .map(data -> GroupChangedPacket.SERIALIZER.read(NetworkBuffer.wrap(data, 0, data.length)))
                .toList();
    }

    @Test
    void playerCanCreateAndLeaveAGroup() throws Exception {
        TestClient client = this.connect("client");
        TestClient observer = this.connect("observer");
        Collector<PluginMessagePacket> packets = client.track();
        Collector<PluginMessagePacket> observed = observer.track();

        client.sendMessage(new CreateGroupPacket("name", null, Group.Type.OPEN));

        Group group = this.voicechat.getManagedGroups().iterator().next();
        assertEquals("name", group.name());
        assertEquals(Group.Type.OPEN, group.type());
        assertEquals(group.id(), state(client).group());
        assertEquals(1, TestClient.messages(observed, GroupCreatedPacket.IDENTIFIER).size());

        client.sendMessage(new LeaveGroupPacket());

        assertNull(state(client).group());
        assertTrue(this.voicechat.getManagedGroups().isEmpty());
        assertEquals(
                List.of(new GroupChangedPacket(group.id(), false), new GroupChangedPacket(null, false)),
                changes(packets)
        );
    }

    @Test
    void groupWithATooLongNameIsNotCreated() throws Exception {
        TestClient client = this.connect("client");

        client.sendMessage(new CreateGroupPacket("a".repeat(25), null, Group.Type.NORMAL));

        assertNull(this.voicechat.createManagedGroup("a".repeat(25), Group.Type.NORMAL, null, false, false));
        assertNull(this.voicechat.createManagedGroup("name", Group.Type.NORMAL, "a".repeat(25), false, false));
        assertTrue(this.voicechat.getManagedGroups().isEmpty());
    }

    @Test
    void wrongPasswordIsRejected() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create("secret", false);
        Collector<PluginMessagePacket> packets = client.track();

        client.sendMessage(new JoinGroupPacket(group.id(), "wrong"));
        client.sendMessage(new JoinGroupPacket(group.id(), null));

        assertNull(state(client).group());
        GroupChangedPacket rejection = new GroupChangedPacket(group.id(), true);
        assertEquals(List.of(rejection, rejection), changes(packets));
    }

    @Test
    void correctPasswordIsAccepted() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create("secret", false);

        client.sendMessage(new JoinGroupPacket(group.id(), "secret"));

        assertEquals(group.id(), state(client).group());
    }

    @Test
    void unknownGroupCannotBeJoined() throws Exception {
        TestClient client = this.connect("client");

        client.sendMessage(new JoinGroupPacket(UUID.randomUUID(), null));

        assertNull(state(client).group());
        assertFalse(this.voicechat.setPlayerManagedGroup(client.player, UUID.randomUUID(), null));
    }

    @Test
    void disabledPlayerCannotJoinAGroup() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create(null, false);
        client.sendMessage(new UpdateStatePacket(true));

        client.sendMessage(new JoinGroupPacket(group.id(), null));

        assertNull(state(client).group());
        assertTrue(state(client).disabled());
    }

    @Test
    void switchingGroupsRemovesTheAbandonedGroup() throws Exception {
        TestClient client = this.connect("client");
        Group first = this.create(null, false);
        Group second = this.create(null, false);
        client.sendMessage(new JoinGroupPacket(first.id(), null));

        client.sendMessage(new JoinGroupPacket(second.id(), null));

        assertEquals(second.id(), state(client).group());
        assertEquals(List.of(second), List.copyOf(this.voicechat.getManagedGroups()));
    }

    @Test
    void groupStaysWhileItHasPlayers() throws Exception {
        TestClient leaver = this.connect("leaver");
        TestClient member = this.connect("member");
        Group group = this.create(null, false);
        leaver.sendMessage(new JoinGroupPacket(group.id(), null));
        member.sendMessage(new JoinGroupPacket(group.id(), null));

        leaver.player.remove();

        assertEquals(List.of(group), List.copyOf(this.voicechat.getManagedGroups()));
        assertEquals(group.id(), state(member).group());
    }

    @Test
    void persistentGroupStaysWhenItIsEmpty() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create(null, true);
        client.sendMessage(new JoinGroupPacket(group.id(), null));

        client.player.remove();

        assertEquals(List.of(group), List.copyOf(this.voicechat.getManagedGroups()));
    }

    @Test
    void removingAGroupRemovesItsPlayers() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create(null, true);
        client.sendMessage(new JoinGroupPacket(group.id(), null));
        Collector<PluginMessagePacket> packets = client.track();

        assertTrue(this.voicechat.removeManagedGroup(group.id()));

        assertNull(state(client).group());
        assertEquals(List.of(new GroupChangedPacket(null, false)), changes(packets));
        assertFalse(this.voicechat.removeManagedGroup(group.id()));
    }

    @Test
    void cancelledCreateEventPreventsTheGroup() throws Exception {
        TestClient client = this.connect("client");
        this.env.process().eventHandler().addListener(PlayerCreateGroupEvent.class, event -> event.setCancelled(true));

        client.sendMessage(new CreateGroupPacket("name", null, Group.Type.NORMAL));

        assertTrue(this.voicechat.getManagedGroups().isEmpty());
        assertNull(state(client).group());
    }

    @Test
    void cancelledJoinEventKeepsThePlayerOut() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create(null, false);
        this.env.process().eventHandler().addListener(PlayerJoinGroupEvent.class, event -> event.setCancelled(true));

        client.sendMessage(new JoinGroupPacket(group.id(), null));

        assertNull(state(client).group());
    }

    @Test
    void cancelledLeaveEventKeepsThePlayerIn() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create(null, false);
        client.sendMessage(new JoinGroupPacket(group.id(), null));
        this.env.process().eventHandler().addListener(PlayerLeaveGroupEvent.class, event -> event.setCancelled(true));

        client.sendMessage(new LeaveGroupPacket());

        assertEquals(group.id(), state(client).group());
    }

    @Test
    void disabledPlayerCanLeaveTheirGroup() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create(null, false);
        client.sendMessage(new JoinGroupPacket(group.id(), null));
        client.sendMessage(new UpdateStatePacket(true));

        client.sendMessage(new LeaveGroupPacket());

        assertNull(state(client).group());
        assertTrue(state(client).disabled());
        assertTrue(this.voicechat.getManagedGroups().isEmpty());
    }

    @Test
    void disabledPlayerCanBeRemovedFromTheirGroup() throws Exception {
        TestClient client = this.connect("client");
        Group group = this.create(null, false);
        client.sendMessage(new JoinGroupPacket(group.id(), null));
        client.sendMessage(new UpdateStatePacket(true));

        assertTrue(this.voicechat.setPlayerManagedGroup(client.player, null, null));

        assertNull(state(client).group());
        assertTrue(state(client).disabled());
    }

    @Test
    void switchingGroupsCallsTheLeaveEventBeforeTheJoinEvent() throws Exception {
        TestClient client = this.connect("client");
        Group first = this.create(null, true);
        Group second = this.create(null, true);
        client.sendMessage(new JoinGroupPacket(first.id(), null));
        List<String> events = new ArrayList<>();
        this.env.process().eventHandler()
                .addListener(PlayerLeaveGroupEvent.class, event -> events.add("leave " + event.getGroup().id()))
                .addListener(PlayerJoinGroupEvent.class, event -> events.add("join " + event.getGroup().id()))
                .addListener(PlayerCreateGroupEvent.class, event -> events.add("create"));

        client.sendMessage(new JoinGroupPacket(second.id(), null));
        client.sendMessage(new JoinGroupPacket(second.id(), null)); // already in this group
        client.sendMessage(new CreateGroupPacket("name", null, Group.Type.NORMAL));

        assertEquals(
                List.of("leave " + first.id(), "join " + second.id(), "leave " + second.id(), "create"),
                events
        );
    }

    @Test
    void cancelledLeaveEventPreventsSwitchingGroups() throws Exception {
        TestClient client = this.connect("client");
        Group first = this.create(null, true);
        Group second = this.create(null, true);
        client.sendMessage(new JoinGroupPacket(first.id(), null));
        this.env.process().eventHandler().addListener(PlayerLeaveGroupEvent.class, event -> event.setCancelled(true));

        client.sendMessage(new JoinGroupPacket(second.id(), null));
        client.sendMessage(new CreateGroupPacket("name", null, Group.Type.NORMAL));

        assertEquals(first.id(), state(client).group());
        assertEquals(2, this.voicechat.getManagedGroups().size());
    }

    @Test
    void groupsCanBeTurnedOff() throws Exception {
        VoiceChat voicechat = VoiceChat.builder("127.0.0.1", TestClient.freeUdpPort()).enable();

        assertNull(voicechat.createManagedGroup("name", Group.Type.NORMAL, null, false, false));
        assertTrue(voicechat.getManagedGroups().isEmpty());
    }

}
