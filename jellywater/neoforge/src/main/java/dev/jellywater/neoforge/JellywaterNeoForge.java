package dev.jellywater.neoforge;

import dev.jellywater.client.Jellywater;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = Jellywater.ID, dist = Dist.CLIENT)
public final class JellywaterNeoForge {
    public JellywaterNeoForge(final IEventBus bus, final ModContainer mod) {
        bus.addListener(RegisterKeyMappingsEvent.class, event -> event.register(Jellywater.KEY));
        bus.addListener(FMLClientSetupEvent.class, event -> event.enqueueWork(() -> Jellywater.init(FMLPaths.CONFIGDIR.get(), mod.getModInfo().getVersion().toString())));
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> Jellywater.tick());
    }
}
