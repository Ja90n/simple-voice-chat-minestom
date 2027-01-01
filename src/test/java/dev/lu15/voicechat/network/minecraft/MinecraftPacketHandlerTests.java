package dev.lu15.voicechat.network.minecraft;

import dev.lu15.voicechat.network.NetworkTypes;
import net.minestom.server.network.NetworkBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class MinecraftPacketHandlerTests {

    private static final NetworkBuffer.Type<Collection<Integer>> COLLECTION =
            NetworkTypes.IntIndexedCollection(NetworkBuffer.INT);

    @Test
    void clientboundPacketsCannotBeRead() {
        // an empty list of voice states
        assertNull(new MinecraftPacketHandler().read("voicechat:states", new byte[4]));
    }

    @ParameterizedTest
    @ValueSource(ints = {Integer.MAX_VALUE, 2, -1})
    void collectionSizeMustFitInTheBuffer(int size) {
        NetworkBuffer buffer = NetworkBuffer.resizableBuffer();
        buffer.write(NetworkBuffer.INT, size);
        buffer.write(NetworkBuffer.BYTE, (byte) 0);

        assertThrows(IllegalArgumentException.class, () -> COLLECTION.read(buffer));
    }

    @Test
    void collectionSurvivesRoundTrip() {
        NetworkBuffer buffer = NetworkBuffer.resizableBuffer();
        COLLECTION.write(buffer, List.of(1, 2, 3));

        assertEquals(List.of(1, 2, 3), COLLECTION.read(buffer));
    }

}
