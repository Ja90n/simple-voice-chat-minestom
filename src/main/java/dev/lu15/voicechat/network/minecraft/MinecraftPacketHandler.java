package dev.lu15.voicechat.network.minecraft;

import dev.lu15.voicechat.VoiceChat;
import dev.lu15.voicechat.network.minecraft.packets.serverbound.*;
import net.kyori.adventure.key.Key;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

public final class MinecraftPacketHandler {

    private final @NotNull Map<Key, NetworkBuffer.Type<Packet<?>>> serializers = new HashMap<>();

    public MinecraftPacketHandler() {
        // only serverbound packets are registered, because clients must not be able to make
        // the server read clientbound packets. writing uses the serializer of the packet itself
        this.register(HandshakePacket.IDENTIFIER, HandshakePacket.SERIALIZER);
        this.register(UpdateStatePacket.IDENTIFIER, UpdateStatePacket.SERIALIZER);
        this.register(JoinGroupPacket.IDENTIFIER, JoinGroupPacket.SERIALIZER);
        this.register(LeaveGroupPacket.IDENTIFIER, LeaveGroupPacket.SERIALIZER);
        this.register(CreateGroupPacket.IDENTIFIER, CreateGroupPacket.SERIALIZER);
    }

    @SuppressWarnings("unchecked")
    public <T extends Packet<T>> void register(@NotNull Key id, @NotNull NetworkBuffer.Type<T> serializer) {
        if (!id.namespace().equals(VoiceChat.NAMESPACE))
            throw new IllegalArgumentException("id with incorrect namespace used");
        this.serializers.put(id, (NetworkBuffer.Type<Packet<?>>) serializer);
    }

    public @Nullable Packet<?> read(@NotNull String identifier, byte[] data) {
        Key key = Key.key(identifier);
        NetworkBuffer.Type<Packet<?>> serializer = this.serializers.get(key);
        if (serializer == null) return null;

        NetworkBuffer buffer = NetworkBuffer.wrap(data, 0, data.length);
        return serializer.read(buffer);
    }

    public <T extends Packet<T>> @NotNull PluginMessagePacket write(@NotNull T packet) {
        NetworkBuffer.Type<T> serializer = packet.serializer();
        NetworkBuffer buffer = NetworkBuffer.resizableBuffer();
        buffer.write(serializer, packet);

        byte[] data = new byte[(int) buffer.writeIndex()];
        buffer.copyTo(0, data, 0, data.length);

        return new PluginMessagePacket(packet.id().asString(), data);
    }

}
