package dev.lu15.voicechat.network;

import dev.lu15.voicechat.Codec;
import dev.lu15.voicechat.network.minecraft.Category;
import dev.lu15.voicechat.network.minecraft.Group;
import dev.lu15.voicechat.network.minecraft.Packet;
import dev.lu15.voicechat.network.minecraft.VoiceState;
import dev.lu15.voicechat.network.minecraft.packets.clientbound.*;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.*;
import dev.lu15.voicechat.network.voice.VoicePacket;
import dev.lu15.voicechat.network.voice.encryption.Secret;
import dev.lu15.voicechat.network.voice.packets.*;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.network.NetworkBuffer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every packet has to be the same after it has been written and read.
 */
final class PacketSerializationTests {

    private static final UUID ID = new UUID(1, 2);
    private static final UUID OTHER_ID = new UUID(3, 4);
    private static final byte[] AUDIO = {1, 2, 3};
    private static final VoiceState STATE = new VoiceState(true, false, ID, "name", OTHER_ID);
    private static final VoiceState STATE_WITHOUT_GROUP = new VoiceState(false, true, ID, "name", null);

    static Stream<Packet<?>> minecraftPackets() {
        return Stream.of(
                new HandshakePacket(20),
                new UpdateStatePacket(true),
                new CreateGroupPacket("name", "password", Group.Type.ISOLATED),
                new CreateGroupPacket("name", null, Group.Type.NORMAL),
                new JoinGroupPacket(ID, "password"),
                new JoinGroupPacket(ID, null),
                new LeaveGroupPacket(),
                new HandshakeAcknowledgePacket(Secret.generate(), 1, ID, Codec.VOIP, 2, 3, 4, true, "host", false),
                new VoiceStateUpdatedPacket(STATE),
                new VoiceStateRemovedPacket(ID),
                new VoiceStatesUpdatedPacket(List.of(STATE, STATE_WITHOUT_GROUP)),
                new GroupCreatedPacket(new Group(ID, "name", true, false, true, Group.Type.OPEN)),
                new GroupChangedPacket(ID, true),
                new GroupChangedPacket(null, false),
                new GroupRemovedPacket(ID),
                new CategoryAddedPacket("id", new Category("name", "key", "description", "key", null)),
                new CategoryRemovedPacket("id")
        );
    }

    static Stream<VoicePacket<?>> voicePackets() {
        return Stream.of(
                new MicrophonePacket(AUDIO, 5, true),
                new PlayerSoundPacket(ID, OTHER_ID, AUDIO, 5, 6, true, "category"),
                new PlayerSoundPacket(ID, OTHER_ID, AUDIO, 5, 6, false, null),
                new GroupSoundPacket(ID, OTHER_ID, AUDIO, 5, "category"),
                new GroupSoundPacket(ID, OTHER_ID, AUDIO, 5, null),
                new PositionedSoundPacket(ID, OTHER_ID, new Pos(1, 2, 3), AUDIO, 5, 6, "category"),
                new AuthenticatePacket(ID, Secret.generate()),
                new AuthenticationAcknowledgedPacket(),
                new PingPacket(ID, 5),
                new KeepAlivePacket(),
                new YouHereBroPacket(),
                new YeaImHerePacket()
        );
    }

    @ParameterizedTest
    @MethodSource("minecraftPackets")
    <T extends Packet<T>> void minecraftPacketSurvivesRoundTrip(T packet) {
        assertEquals(packet, roundTrip(packet.serializer(), packet));
    }

    @ParameterizedTest
    @MethodSource("voicePackets")
    <T extends VoicePacket<T>> void voicePacketSurvivesRoundTrip(T packet) throws Exception {
        T result = roundTrip(packet.serializer(), packet);

        // arrays inside of records are compared by identity, so compare the components
        for (var component : packet.getClass().getRecordComponents()) {
            assertArrayEquals(
                    new Object[]{component.getAccessor().invoke(packet)},
                    new Object[]{component.getAccessor().invoke(result)},
                    component.getName()
            );
        }
    }

    private static <T> T roundTrip(NetworkBuffer.Type<T> serializer, T value) {
        byte[] data = NetworkBuffer.makeArray(serializer, value);
        NetworkBuffer buffer = NetworkBuffer.wrap(data, 0, data.length);
        T result = serializer.read(buffer);
        assertEquals(0, buffer.readableBytes(), "not everything has been read");
        return result;
    }

}
