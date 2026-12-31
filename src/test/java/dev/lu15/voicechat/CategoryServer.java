package dev.lu15.voicechat;

import dev.lu15.voicechat.network.minecraft.Category;
import net.minestom.server.MinecraftServer;
import net.minestom.server.registry.RegistryKey;

/**
 * Changes categories on a server that has been started. Runs in its own process, because Minestom never freezes
 * registries inside of tests.
 */
final class CategoryServer {

    static final int SUCCESS = 42;

    private CategoryServer() {}

    public static void main(String[] args) {
        int code = 1;
        try {
            MinecraftServer server = MinecraftServer.init();
            VoiceChat voicechat = VoiceChat.builder("127.0.0.1", TestClient.freeUdpPort()).enable();
            server.start("127.0.0.1", 0);

            RegistryKey<Category> key = voicechat.addCategory(
                    VoiceChat.key("test"),
                    new Category("Test", null, null, null, null)
            );
            if (voicechat.getCategories().size() == 1
                    && voicechat.removeCategory(key)
                    && voicechat.getCategories().isEmpty()) code = SUCCESS;
        } catch (Throwable e) {
            e.printStackTrace();
        }
        System.exit(code);
    }

}
