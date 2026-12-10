package dev.skyfall.client;

import dev.skyfall.Skyfall;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

@EventBusSubscriber(modid = Skyfall.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientEvents {
    private ClientEvents() { }

    @SubscribeEvent
    public static void registerLayers(EntityRenderersEvent.RegisterLayerDefinitions event) {
        event.registerLayerDefinition(InterceptorModel.LAYER_LOCATION, InterceptorModel::createBodyLayer);
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(Skyfall.INTERCEPTOR.get(), InterceptorRenderer::new);
        event.registerEntityRenderer(Skyfall.CHAINWARDEN.get(), ChainwardenRenderer::new);
        event.registerEntityRenderer(Skyfall.TETHER.get(), TetherRenderer::new);
    }
}
