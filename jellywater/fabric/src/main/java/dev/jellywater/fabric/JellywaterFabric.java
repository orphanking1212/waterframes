package dev.jellywater.fabric;

import dev.jellywater.client.Jellywater;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;

public final class JellywaterFabric implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        KeyBindingHelper.registerKeyBinding(Jellywater.KEY);
        final FabricLoader loader = FabricLoader.getInstance();
        Jellywater.init(loader.getConfigDir(), loader.getModContainer(Jellywater.ID).orElseThrow().getMetadata().getVersion().getFriendlyString());
        ClientTickEvents.END_CLIENT_TICK.register(client -> Jellywater.tick());
    }
}
