package dev.lu15.voicechat.network.voice;

import dev.lu15.voicechat.SoundSources;
import dev.lu15.voicechat.Tags;
import dev.lu15.voicechat.VoiceChat;
import dev.lu15.voicechat.event.PlayerJoinVoiceChatEvent;
import dev.lu15.voicechat.event.PlayerMicrophoneEvent;
import dev.lu15.voicechat.network.minecraft.Group;
import dev.lu15.voicechat.network.minecraft.VoiceState;
import dev.lu15.voicechat.network.minecraft.packets.clientbound.VoiceStatesUpdatedPacket;
import dev.lu15.voicechat.network.voice.encryption.SecretUtilities;
import dev.lu15.voicechat.network.voice.packets.*;
import net.minestom.server.entity.Player;
import net.minestom.server.event.Event;
import net.minestom.server.event.EventDispatcher;
import net.minestom.server.event.EventNode;
import net.minestom.server.event.player.PlayerDisconnectEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class VoiceServer {

    private static final @NotNull Logger LOGGER = LoggerFactory.getLogger(VoiceServer.class);

    private final @NotNull VoiceSocket socket = new VoiceSocket();
    private final @NotNull VoicePacketHandler packetHandler = new VoicePacketHandler();
    private final @NotNull BlockingQueue<RawPacket> packetQueue = new LinkedBlockingQueue<>();
    private final @NotNull Map<SocketAddress, Player> connections = new ConcurrentHashMap<>();

    private final @NotNull VoiceChat voiceChat;
    private final @NotNull InetAddress address;
    private final @NotNull GroupManager groupManager;
    private final int port;
    private final int distance;
    private final int whisperDistance;
    private final int keepalive;
    private final @NotNull Consumer<Player> connectHandler;
    private final @NotNull Consumer<Player> timeoutHandler;

    private volatile boolean running;
    private long lastKeepAlive;

    /**
     * @param connectHandler called when a player has authenticated their voice connection
     * @param timeoutHandler called after the voice connection of a player has been removed, because it timed out
     */
    public VoiceServer(@NotNull VoiceChat voiceChat,
                       @NotNull InetAddress address,
                       @NotNull EventNode<Event> eventNode,
                       @NotNull GroupManager groupManager,
                       int port,
                       int distance,
                       int whisperDistance,
                       int keepalive,
                       @NotNull Consumer<Player> connectHandler,
                       @NotNull Consumer<Player> timeoutHandler) {
        this.voiceChat = voiceChat;
        this.address = address;
        this.port = port;
        this.distance = distance;
        this.whisperDistance = whisperDistance;
        this.keepalive = keepalive;
        this.groupManager = groupManager;
        this.connectHandler = connectHandler;
        this.timeoutHandler = timeoutHandler;
        eventNode.addListener(
                PlayerDisconnectEvent.class, event -> this.disconnect(event.getPlayer())
        );
    }

    /**
     * Forgets the voice connection of a player, they will have to authenticate again.
     */
    public void disconnect(@NotNull Player player) {
        player.removeTag(Tags.VOICE_READY);
        SocketAddress address = player.getAndSetTag(Tags.VOICE_CLIENT, null);
        if (address != null) this.connections.remove(address, player);
    }

    public void start() {
        this.running = true;
        Thread.ofVirtual().name("voice-server-entrypoint").start(this::entrypoint);
        Thread.ofVirtual().name("voice-processor").start(this::processor);
    }

    public void stop() {
        this.running = false;
    }

    private void entrypoint() {
        try {
            this.socket.open(this.address, this.port);

            while (!this.socket.closed() || !this.running) {
                try {
                    RawPacket packet = this.socket.read();
                    this.packetQueue.put(packet);
                } catch (IOException e) {
                    // we ignore this exception because it's most
                    // likely to be caused by the client sending
                    // an invalid packet.
                    LOGGER.debug("failed to read raw packet", e);
                } catch (InterruptedException e) {
                    // wait interrupted, ignore
                    LOGGER.debug("interrupted while waiting for packet queue", e);
                }
            }

            LOGGER.debug("voice server closed");
        } catch (SocketException e) {
            LOGGER.error("failed to open voice socket", e);
        } finally {
            this.running = false;
        }
    }

    private void processor() {
        while (this.running) {
            try {
                long keepAliveTime = System.currentTimeMillis();
                if (keepAliveTime - this.lastKeepAlive > this.keepalive) {
                    this.checkKeepAlives();
                    this.lastKeepAlive = keepAliveTime;
                }

                RawPacket rawPacket = this.packetQueue.poll(10, TimeUnit.MILLISECONDS);
                if (rawPacket == null) continue;

                VoicePacketHandler.ReceivedPacket received = this.packetHandler.read(rawPacket);
                if (received == null) continue;

                Player player = received.sender();
                VoicePacket<?> packet = received.packet();

                if (System.currentTimeMillis() - rawPacket.timestamp() > packet.ttl()) {
                    LOGGER.error("dropping expired voice packet: {}", packet);
                    continue;
                }

                if (packet instanceof AuthenticatePacket auth) {
                    // players can only authenticate themselves
                    if (!auth.player().equals(player.getUuid())) {
                        LOGGER.warn("received authentication packet for {} from {}", auth.player(), player.getUsername());
                        continue;
                    }
                    this.handle(player, auth, rawPacket.address());
                    continue;
                }

                SocketAddress address = rawPacket.address();
                if (!player.equals(this.connections.get(address))) {
                    LOGGER.warn("received voice packet from unknown address: {}", address);
                    continue;
                }

                switch (packet) {
                    case YouHereBroPacket p -> this.handle(player, p);
                    case MicrophonePacket p -> this.handle(player, p);
                    case KeepAlivePacket p -> this.handle(player, p);
                    case PingPacket p -> this.handle(player, p);
                    default -> throw new IllegalStateException("unexpected packet: " + packet);
                }
            } catch (InterruptedException ignored) {
                // wait interrupted, ignore
            } catch (Exception e) {
                // we ignore this exception because it's most
                // likely to be caused by the client sending
                // an invalid packet.
                LOGGER.debug("failed to read voice packet", e);
            }
        }
    }

    public <T extends VoicePacket<T>> void write(@NotNull Player player, @NotNull T packet) {
        try {
            this.write0(player, packet);
        } catch (IOException e) {
            // we ignore this exception because it's most
            // likely to be caused by the client disconnecting.
            LOGGER.debug("failed to write voice packet", e);
        }
    }

    private <T extends VoicePacket<T>> void write0(@NotNull Player player, @NotNull T packet) throws IOException {
        SocketAddress address = this.retrieveSocketAddress(player);
        if (address == null) return;

        this.socket.write(this.packetHandler.write(player, packet), address);
    }

    private @Nullable SocketAddress retrieveSocketAddress(@NotNull Player player) {
        if (!player.hasTag(Tags.VOICE_CLIENT)) return null;
        return player.getTag(Tags.VOICE_CLIENT);
    }

    private void checkKeepAlives() {
        long time = System.currentTimeMillis();

        this.connections.forEach((address, player) -> {
            if (time - player.getTag(Tags.LAST_KEEP_ALIVE) > this.keepalive * 10L) { // clients use the same timeout
                LOGGER.info("voice connection of player {} timed out", player.getUsername());
                this.connections.remove(address, player);
                this.disconnect(player);
                this.timeoutHandler.accept(player);
            } else this.write(player, new KeepAlivePacket());
        });
    }

    private void handle(@NotNull Player player, @NotNull AuthenticatePacket packet, @NotNull SocketAddress address) {
        Player connected = this.connections.get(address);
        if (connected != null && !connected.equals(player)) {
            LOGGER.warn("received authentication packet from {}, but {} is already used by {}",
                    player.getUsername(), address, connected.getUsername());
            return;
        }

        if (!packet.secret().equals(SecretUtilities.getSecret(player))) {
            LOGGER.warn("received invalid secret from {}", player.getUsername());
            return;
        }

        player.setTag(Tags.LAST_KEEP_ALIVE, System.currentTimeMillis());
        if (connected == null) {
            this.disconnect(player); // the address of the player might have changed
            player.setTag(Tags.VOICE_CLIENT, address);
            this.connections.put(address, player);
            this.connectHandler.accept(player);
        }

        // clients keep authenticating until they receive an acknowledgement, which can get lost
        this.write(player, new AuthenticationAcknowledgedPacket());
    }

    private void handle(@NotNull Player player, @NotNull YouHereBroPacket ignored) {
        this.write(player, new KeepAlivePacket());
        this.write(player, new YeaImHerePacket());

        // clients repeat this packet until they receive the response, which can get lost
        if (player.getAndSetTag(Tags.VOICE_READY, true) != null) return;

        Set<VoiceState> states = this.connections.values().stream()
                .filter(p -> !p.equals(player))
                .filter(p -> p.hasTag(Tags.PLAYER_STATE))
                .map(p -> p.getTag(Tags.PLAYER_STATE))
                .collect(Collectors.toSet());
        this.voiceChat.sendPacket(player, new VoiceStatesUpdatedPacket(states));

        // this is the packet that is sent when the client is ready to receive voice packets
        // this means they are successfully connected to the voice server
        LOGGER.debug("player {} connected to voice chat", player.getUsername());

        EventDispatcher.call(new PlayerJoinVoiceChatEvent(player));
    }

    private void handle(@NotNull Player player, @NotNull MicrophonePacket packet) {
        PlayerMicrophoneEvent event = new PlayerMicrophoneEvent(
                player,
                packet.data(),
                packet.whispering() ? this.whisperDistance : this.distance
        );
        VoiceState state = player.getTag(Tags.PLAYER_STATE);
        if (state == null) return;

        // the group can be removed by another thread, the player isn't in a group anymore when that happens
        Group group = state.group() != null ? this.groupManager.getGroup(state.group()) : null;
        if (group == null) {
            EventDispatcher.callCancellable(
                    event, () -> {
                        PlayerSoundPacket soundPacket = new PlayerSoundPacket(
                                player.getUuid(), // the channel is the sender's UUID
                                player.getUuid(),
                                event.getAudio(),
                                packet.sequenceNumber(),
                                event.getSoundSelector().distance(),
                                packet.whispering(),
                                SoundSources.PROXIMITY
                        );

                        event.getSoundSelector().canHear(player).stream().filter(p -> {
                            if (p.equals(player)) return false;
                            if (this.isIsolated(p)) return false;
                            return !p.hasTag(Tags.PLAYER_STATE) || !p.getTag(Tags.PLAYER_STATE).disabled();
                        }).forEach(p -> this.write(p, soundPacket));
                    }
            );
        } else {
            switch (group.type()) {
                case NORMAL, ISOLATED -> {
                    EventDispatcher.callCancellable(
                            event, () -> {
                                GroupSoundPacket soundPacket = new GroupSoundPacket(
                                        player.getUuid(), // the channel is the sender's UUID
                                        player.getUuid(),
                                        event.getAudio(),
                                        packet.sequenceNumber(),
                                        SoundSources.GROUP
                                );
                                this.playersIn(group).stream().filter(p -> {
                                    if (p.equals(player)) return false;
                                    return !p.hasTag(Tags.PLAYER_STATE) || !p.getTag(Tags.PLAYER_STATE).disabled();
                                }).forEach(p -> this.write(p, soundPacket));
                            }
                    );
                }
                case OPEN -> {
                    EventDispatcher.callCancellable(
                            event, () -> {
                                PlayerSoundPacket soundPacketPlayer = new PlayerSoundPacket(
                                        player.getUuid(), // the channel is the sender's UUID
                                        player.getUuid(),
                                        event.getAudio(),
                                        packet.sequenceNumber(),
                                        event.getSoundSelector().distance(),
                                        packet.whispering(),
                                        SoundSources.PROXIMITY
                                );
                                GroupSoundPacket soundPacketGroup = new GroupSoundPacket(
                                        player.getUuid(), // the channel is the sender's UUID
                                        player.getUuid(),
                                        event.getAudio(),
                                        packet.sequenceNumber(),
                                        SoundSources.GROUP
                                );

                                List<Player> groupPlayers = this.playersIn(group).stream().filter(p -> {
                                    if (p.equals(player)) return false;
                                    return !p.hasTag(Tags.PLAYER_STATE) || !p.getTag(Tags.PLAYER_STATE).disabled();
                                }).toList();
                                List<Player> players = event.getSoundSelector().canHear(player).stream().filter(p -> {
                                    if (p.equals(player)) return false;
                                    if (groupPlayers.contains(p)) return false;
                                    if (this.isIsolated(p)) return false;
                                    return !p.hasTag(Tags.PLAYER_STATE) || !p.getTag(Tags.PLAYER_STATE).disabled();
                                }).toList();
                                groupPlayers.forEach(p -> this.write(p, soundPacketGroup));
                                players.forEach(p -> this.write(p, soundPacketPlayer));
                            }
                    );
                }
            }
        }
    }

    private boolean isIsolated(@NotNull Player player) {
        VoiceState state = player.getTag(Tags.PLAYER_STATE);
        if (state == null || state.group() == null) return false;

        Group group = this.groupManager.getGroup(state.group());
        return group != null && group.type() == Group.Type.ISOLATED;
    }

    private @NotNull List<Player> playersIn(@NotNull Group group) {
        List<Player> players = this.groupManager.getPlayers(group);
        return players != null ? players : List.of();
    }

    private void handle(@NotNull Player player, @NotNull KeepAlivePacket ignored) {
        player.setTag(Tags.LAST_KEEP_ALIVE, System.currentTimeMillis());
    }

    private void handle(@NotNull Player ignored, @NotNull PingPacket packet) {
        LOGGER.debug("received ping packet: {}", packet);
        // todo: handle pings
    }

}
