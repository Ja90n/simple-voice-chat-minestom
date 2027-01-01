package dev.lu15.voicechat;

import dev.lu15.voicechat.api.SoundSelector;
import dev.lu15.voicechat.event.PlayerMicrophoneEvent;
import dev.lu15.voicechat.network.minecraft.Group;
import dev.lu15.voicechat.network.minecraft.VoiceState;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.UpdateStatePacket;
import dev.lu15.voicechat.network.voice.VoicePacket;
import dev.lu15.voicechat.network.voice.packets.GroupSoundPacket;
import dev.lu15.voicechat.network.voice.packets.MicrophonePacket;
import dev.lu15.voicechat.network.voice.packets.PlayerSoundPacket;
import net.minestom.server.coordinate.Pos;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnvTest
final class SoundTests extends VoiceChatTest {

    private static final byte[] AUDIO = {1, 2, 3};
    private static final Pos FAR_AWAY = new Pos(100, 0, 0); // the default distance is 48

    private Group group(Group.Type type, TestClient... members) {
        Group group = this.voicechat.createManagedGroup("group", type, null, false, false);
        assertNotNull(group);
        for (TestClient member : members)
            assertTrue(this.voicechat.setPlayerManagedGroup(member.player, group.id(), null));
        return group;
    }

    private static void assertHearsProximity(TestClient listener, TestClient speaker) throws Exception {
        List<VoicePacket<?>> sounds = listener.receivedSounds();
        assertEquals(1, sounds.size());
        PlayerSoundPacket sound = assertInstanceOf(PlayerSoundPacket.class, sounds.getFirst());
        assertEquals(speaker.player.getUuid(), sound.sender());
        assertArrayEquals(AUDIO, sound.data());
    }

    private static void assertHearsGroup(TestClient listener, TestClient speaker) throws Exception {
        List<VoicePacket<?>> sounds = listener.receivedSounds();
        assertEquals(1, sounds.size());
        GroupSoundPacket sound = assertInstanceOf(GroupSoundPacket.class, sounds.getFirst());
        assertEquals(speaker.player.getUuid(), sound.sender());
        assertArrayEquals(AUDIO, sound.data());
    }

    private static void assertHearsNothing(TestClient listener) throws Exception {
        assertEquals(List.of(), listener.receivedSounds());
    }

    @Test
    void onlyNearbyPlayersHearProximityVoice() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient nearby = this.connect("nearby", new Pos(10, 0, 0));
        TestClient distant = this.connect("distant", FAR_AWAY);

        speaker.speak(AUDIO);

        assertHearsProximity(nearby, speaker);
        assertHearsNothing(distant);
        assertHearsNothing(speaker);
    }

    @Test
    void whisperingIsPassedOnToListeners() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient listener = this.connect("listener");

        speaker.sendVoice(new MicrophonePacket(AUDIO, 7, true));
        assertTrue(speaker.authenticate());

        PlayerSoundPacket sound = assertInstanceOf(PlayerSoundPacket.class, listener.receivedSounds().getFirst());
        assertTrue(sound.whispering());
        assertEquals(7, sound.sequenceNumber());
    }

    @Test
    void whisperingIsOnlyHeardFromHalfTheDistance() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient close = this.connect("close", new Pos(20, 0, 0));
        TestClient further = this.connect("further", new Pos(30, 0, 0));

        speaker.sendVoice(new MicrophonePacket(AUDIO, 1, true));
        assertTrue(speaker.authenticate());

        PlayerSoundPacket sound = assertInstanceOf(PlayerSoundPacket.class, close.receivedSounds().getFirst());
        assertEquals(24, sound.distance());
        assertHearsNothing(further);

        speaker.speak(AUDIO);
        assertHearsProximity(further, speaker);
    }

    @Test
    void playersThatDisabledVoiceChatHearNothing() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient listener = this.connect("listener");
        listener.sendMessage(new UpdateStatePacket(true));

        speaker.speak(AUDIO);

        assertHearsNothing(listener);
    }

    @ParameterizedTest
    @EnumSource(value = Group.Type.class, names = {"NORMAL", "ISOLATED"})
    void closedGroupIsOnlyHeardByItsMembers(Group.Type type) throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient member = this.connect("member", FAR_AWAY);
        TestClient outsider = this.connect("outsider");
        this.group(type, speaker, member);

        speaker.speak(AUDIO);

        assertHearsGroup(member, speaker);
        assertHearsNothing(outsider);
    }

    @Test
    void openGroupIsAlsoHeardByNearbyPlayers() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient member = this.connect("member");
        TestClient nearby = this.connect("nearby");
        TestClient distant = this.connect("distant", FAR_AWAY);
        this.group(Group.Type.OPEN, speaker, member);

        speaker.speak(AUDIO);

        assertHearsGroup(member, speaker);
        assertHearsProximity(nearby, speaker);
        assertHearsNothing(distant);
    }

    @Test
    void onlyIsolatedGroupsBlockProximityVoice() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient normal = this.connect("normal");
        TestClient isolated = this.connect("isolated");
        this.group(Group.Type.NORMAL, normal);
        this.group(Group.Type.ISOLATED, isolated);

        speaker.speak(AUDIO);

        assertHearsProximity(normal, speaker);
        assertHearsNothing(isolated);
    }

    @Test
    void playersInARemovedGroupUseProximityVoice() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient listener = this.connect("listener");
        for (TestClient client : List.of(speaker, listener)) {
            // the voice thread can see this while another thread is removing the group
            client.player.setTag(Tags.PLAYER_STATE, new VoiceState(
                    false, false, client.player.getUuid(), client.player.getUsername(), UUID.randomUUID()));
        }

        speaker.speak(AUDIO);

        assertHearsProximity(listener, speaker);
    }

    @Test
    void cancelledMicrophoneEventMutesThePlayer() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient listener = this.connect("listener");
        this.env.process().eventHandler().addListener(PlayerMicrophoneEvent.class, event -> event.setCancelled(true));

        speaker.speak(AUDIO);

        assertHearsNothing(listener);
    }

    @Test
    void microphoneEventCanChangeTheAudioAndDistance() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient distant = this.connect("distant", FAR_AWAY);
        this.env.process().eventHandler().addListener(PlayerMicrophoneEvent.class, event -> {
            event.setAudio(new byte[]{9});
            event.setSoundSelector(SoundSelector.distance(200));
        });

        speaker.speak(AUDIO);

        PlayerSoundPacket sound = assertInstanceOf(PlayerSoundPacket.class, distant.receivedSounds().getFirst());
        assertArrayEquals(new byte[]{9}, sound.data());
        assertEquals(200, sound.distance());
    }

    @Test
    void playersThatLeftDoNotBreakVoiceForTheRest() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient leaver = this.connect("leaver");
        TestClient listener = this.connect("listener");
        this.group(Group.Type.NORMAL, speaker, leaver, listener);

        leaver.player.remove();
        speaker.speak(AUDIO);

        assertHearsGroup(listener, speaker);
    }

    @Test
    void playerCannotSpeakFromTheAddressOfAnotherPlayer() throws Exception {
        TestClient victim = this.connect("victim");
        TestClient listener = this.connect("listener");
        TestClient attacker = this.connect("attacker");

        victim.sendRaw(attacker.encode(new MicrophonePacket(AUDIO, 1, false)));
        assertTrue(victim.authenticate());

        assertHearsNothing(listener);
    }

}
