package dev.lu15.voicechat;

import dev.lu15.voicechat.network.voice.packets.MicrophonePacket;
import net.minestom.server.coordinate.Pos;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@EnvTest
final class WhisperDistanceTests extends VoiceChatTest {

    @Override
    protected VoiceChat.Builder configure(VoiceChat.Builder builder) {
        return builder.whisperDistance(5);
    }

    @Test
    void whispersAreHeardFromTheConfiguredDistance() throws Exception {
        TestClient speaker = this.connect("speaker");
        TestClient close = this.connect("close", new Pos(4, 0, 0));
        TestClient further = this.connect("further", new Pos(10, 0, 0));

        speaker.sendVoice(new MicrophonePacket(new byte[]{1}, 1, true));
        assertTrue(speaker.authenticate());

        assertEquals(1, close.receivedSounds().size());
        assertEquals(List.of(), further.receivedSounds());
    }

}
