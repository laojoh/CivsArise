package dev.civilizationsarise.client;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.civilizationsarise.entity.BasicNpc;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Items;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;

public final class BasicNpcRenderer extends MobRenderer<BasicNpc, HumanoidModel<BasicNpc>> {
    private static final ResourceLocation TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/entity/player/wide/steve.png");

    public BasicNpcRenderer(EntityRendererProvider.Context context) {
        super(context, new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER)), 0.35F);
        this.addLayer(new HumanoidArmorLayer<>(this,
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_INNER_ARMOR)),
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)),
                context.getModelManager()));
        this.addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));
    }

    @Override
    public ResourceLocation getTextureLocation(BasicNpc entity) {
        return TEXTURE;
    }

    /** Always show a small ally marker over the local player's Tier IV NPCs. */
    @Override
    protected boolean shouldShowName(BasicNpc entity) {
        return isOwnedTierFour(entity) || super.shouldShowName(entity);
    }

    /** Uses the name tag renderer for a compact marker without changing the NPC model or equipment. */
    @Override
    protected void renderNameTag(BasicNpc entity, Component displayName, PoseStack poseStack,
                                 MultiBufferSource bufferSource, int packedLight, float partialTick) {
        if (isOwnedTierFour(entity)) {
            MutableComponent marker = Component.literal("◆").withStyle(ChatFormatting.AQUA);
            if (entity.hasCustomName()) {
                marker = marker.append(Component.literal(" ")).append(displayName);
            }
            super.renderNameTag(entity, marker, poseStack, bufferSource, packedLight, partialTick);
            return;
        }

        super.renderNameTag(entity, displayName, poseStack, bufferSource, packedLight, partialTick);
    }

    /** Netherite chest armor identifies Tier IV on the client; ownership is synced by TamableAnimal. */
    private boolean isOwnedTierFour(BasicNpc entity) {
        var localPlayer = Minecraft.getInstance().player;
        return localPlayer != null
                && entity.isOwnedBy(localPlayer)
                && entity.getItemBySlot(EquipmentSlot.CHEST).is(Items.NETHERITE_CHESTPLATE);
    }
}
