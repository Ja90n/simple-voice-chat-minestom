package dev.lu15.voicechat;

import dev.lu15.voicechat.network.voice.encryption.Secret;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@EnvTest
final class KeepAliveTests extends VoiceChatTest {

    private static final int KEEP_ALIVE = 0x8;

    @Override
    protected VoiceChat.Builder configure(VoiceChat.Builder builder) {
        return builder.keepalive(100);
    }

    @Test
    void keepAlivesAreSentAtTheConfiguredInterval() throws Exception {
        TestClient client = this.connect("client");

        long start = System.nanoTime();
        for (int i = 0; i < 5; i++) assertTrue(client.receivesVoice(KEEP_ALIVE));

        assertTrue(System.nanoTime() - start < 2_000_000_000L);
    }

    @Test
    void connectionTimesOutAfterTenKeepAlives() throws Exception {
        TestClient client = this.connect("client");
        Secret secret = client.secret();

        // clients start a new connection when they receive a new secret
        TestClient.await("new secret", () -> !client.secret().equals(secret));
    }

}
