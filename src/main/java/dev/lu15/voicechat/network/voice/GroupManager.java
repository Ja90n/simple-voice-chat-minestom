package dev.lu15.voicechat.network.voice;

import dev.lu15.voicechat.network.minecraft.Group;
import net.minestom.server.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * Keeps track of all groups and their players.
 * This is used by both the Minecraft threads and the voice thread, so every method is synchronized and only copies are returned.
 */
public class GroupManager {

    private final @NotNull Map<UUID, Group> groups = new HashMap<>();
    private final @NotNull Map<Player, UUID> playerGroups = new HashMap<>();
    private final @NotNull Map<UUID, ArrayList<Player>> groupPlayers = new HashMap<>();
    private final @NotNull Map<UUID, String> groupPassword = new HashMap<>();

    @Nullable
    public synchronized Group getGroup(Player player) {
        UUID groupId = this.playerGroups.get(player);
        return groupId != null ? this.groups.get(groupId) : null;
    }

    @Nullable
    public synchronized Group getGroup(UUID group) {
        return this.groups.get(group);
    }

    public synchronized Collection<Group> getGroups() {
        return List.copyOf(this.groups.values());
    }

    @Nullable
    public synchronized List<Player> getPlayers(Group group) {
        return getPlayers(group.id());
    }

    @Nullable
    public synchronized List<Player> getPlayers(UUID group) {
        List<Player> players = this.groupPlayers.get(group);
        return players != null ? List.copyOf(players) : null;
    }

    public synchronized boolean hasGroup(UUID group) {
        return this.groups.containsKey(group);
    }

    public synchronized boolean hasGroup(Group group) {
        return this.groups.containsKey(group.id());
    }

    @Nullable
    public synchronized String getPassword(Group group) {
        return this.groupPassword.get(group.id());
    }

    @Nullable
    public synchronized String getPassword(UUID group) {
        return this.groupPassword.get(group);
    }

    public synchronized void createGroup(Group group, @Nullable String password) {
        this.groupPassword.put(group.id(), password);
        this.groups.put(group.id(), group);
        this.groupPlayers.putIfAbsent(group.id(), new ArrayList<>());
    }

    public synchronized boolean setGroup(Player player, Group group) {
        return setGroup(player, group.id());
    }

    /**
     * Moves a player to a group.
     *
     * @return false if the group does not exist (anymore), in which case the player stays in their current group
     */
    public synchronized boolean setGroup(Player player, UUID group) {
        ArrayList<Player> players = this.groupPlayers.get(group);
        if (players == null) return false;

        leaveGroup(player);
        if (!players.contains(player)) {
            players.add(player);
        }
        this.playerGroups.put(player, group);
        return true;
    }

    public synchronized void leaveGroup(Player player) {
        UUID groupId = this.playerGroups.remove(player);
        if (groupId != null) {
            ArrayList<Player> playersInGroup = this.groupPlayers.get(groupId);
            if (playersInGroup != null) {
                playersInGroup.remove(player);
            }
        }
    }

    /**
     * Removes a group if it is not persistent and does not have any players.
     *
     * @return whether the group has been removed
     */
    public synchronized boolean removeGroupIfAbandoned(UUID groupId) {
        Group group = this.groups.get(groupId);
        if (group == null || group.persistent()) return false;

        List<Player> players = this.groupPlayers.get(groupId);
        if (players != null && !players.isEmpty()) return false;

        removeGroup(groupId);
        return true;
    }

    public synchronized void removeGroup(Group group) {
        removeGroup(group.id());
    }

    public synchronized void removeGroup(UUID groupId) {
        if (!this.groups.containsKey(groupId)) {
            return;
        }

        List<Player> players = this.groupPlayers.get(groupId);
        if (players != null) {
            for (Player player : new ArrayList<>(players)) {
                if (Objects.equals(this.playerGroups.get(player), groupId)) {
                    this.playerGroups.remove(player);
                }
            }
        }

        this.groupPlayers.remove(groupId);
        this.groups.remove(groupId);
        this.groupPassword.remove(groupId);
    }
}
