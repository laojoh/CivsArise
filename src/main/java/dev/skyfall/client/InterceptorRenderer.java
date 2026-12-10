package dev.skyfall.client;

import dev.skyfall.entity.InterceptorEntity;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.ElytraLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.resources.ResourceLocation;

public final class InterceptorRenderer extends MobRenderer<InterceptorEntity, InterceptorModel> {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath("skyfall", "textures/entity/interceptor.png");

    public InterceptorRenderer(EntityRendererProvider.Context context) {
        super(context, new InterceptorModel(context.bakeLayer(InterceptorModel.LAYER_LOCATION)), 0.65F);
        addLayer(new ElytraLayer<>(this, context.getModelSet()));
        addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));
    }

    @Override
    public ResourceLocation getTextureLocation(InterceptorEntity entity) { return TEXTURE; }
}
