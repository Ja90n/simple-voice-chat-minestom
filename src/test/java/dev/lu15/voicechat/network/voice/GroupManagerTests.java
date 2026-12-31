package dev.lu15.voicechat.network.voice;

import dev.lu15.voicechat.network.minecraft.Group;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.testing.Env;
import net.minestom.testing.EnvTest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@EnvTest
final class GroupManagerTests {

    private final GroupManager manager = new GroupManager();

    private Group createGroup() {
        Group group = new Group(UUID.randomUUID(), "group", false, false, false, Group.Type.NORMAL);
        this.manager.createGroup(group, null);
        return group;
    }

    @Test
    void playersCanLeaveWhileTheGroupIsBeingRead(Env env) {
        Instance instance = env.createFlatInstance();
        Player first = env.createPlayer(instance, Pos.ZERO);
        Player second = env.createPlayer(instance, Pos.ZERO);
        Group group = this.createGroup();
        this.manager.setGroup(first, group);
        this.manager.setGroup(second, group);

        List<Player> players = this.manager.getPlayers(group);
        this.manager.leaveGroup(first);

        assertEquals(List.of(first, second), players);
        assertEquals(List.of(second), this.manager.getPlayers(group));
    }

    @Test
    void groupsCanBeRemovedWhileTheyAreBeingRead() {
        Group group = this.createGroup();

        Collection<Group> groups = this.manager.getGroups();
        this.manager.removeGroup(group);

        assertEquals(1, groups.size());
        assertTrue(this.manager.getGroups().isEmpty());
    }

    @Test
    void joiningAnUnknownGroupKeepsTheCurrentGroup(Env env) {
        Player player = env.createPlayer(env.createFlatInstance(), Pos.ZERO);
        Group group = this.createGroup();
        this.manager.setGroup(player, group);

        this.manager.setGroup(player, UUID.randomUUID());

        assertEquals(group, this.manager.getGroup(player));
        assertEquals(List.of(player), this.manager.getPlayers(group));
    }

    @Test
    void groupsCanBeReadByAnotherThreadWhileTheyChange() throws Exception {
        AtomicBoolean running = new AtomicBoolean(true);
        Thread writer = Thread.ofPlatform().start(() -> {
            while (running.get()) {
                List<Group> created = new ArrayList<>();
                for (int i = 0; i < 50; i++) created.add(this.createGroup());
                created.forEach(this.manager::removeGroup);
            }
        });

        try {
            assertDoesNotThrow(() -> {
                long end = System.nanoTime() + 1_000_000_000L;
                while (System.nanoTime() < end) this.manager.getGroups();
            });
        } finally {
            running.set(false);
            writer.join();
        }
    }

}
