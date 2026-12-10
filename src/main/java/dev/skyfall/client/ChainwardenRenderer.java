package dev.skyfall.client;

import dev.skyfall.entity.ChainwardenEntity;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.resources.ResourceLocation;

public final class ChainwardenRenderer extends MobRenderer<ChainwardenEntity, HumanoidModel<ChainwardenEntity>> {
    private static final ResourceLocation TEXTURE = ResourceLocation.parse("minecraft:textures/entity/zombie/husk.png");

    public ChainwardenRenderer(EntityRendererProvider.Context context) {
        super(context, new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER)), 0.55F);
        addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));
    }

    @Override
    public ResourceLocation getTextureLocation(ChainwardenEntity entity) { return TEXTURE; }
}
