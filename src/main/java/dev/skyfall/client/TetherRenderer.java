package dev.skyfall.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.skyfall.entity.TetherEntity;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

public final class TetherRenderer extends EntityRenderer<TetherEntity> {
    private static final ResourceLocation TEXTURE = ResourceLocation.parse("minecraft:textures/atlas/blocks.png");

    public TetherRenderer(EntityRendererProvider.Context context) { super(context); }

    @Override
    public void render(TetherEntity entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffers, int packedLight) {
        Vec3 start = entity.getOwnerAnchor(partialTick).subtract(entity.position());
        Vec3 end = entity.getTargetAnchor(partialTick).subtract(entity.position());
        Vec3 delta = end.subtract(start);
        float length = (float) delta.length();
        if (length > 0.01F) {
            Vec3 direction = delta.normalize();
            Vec3 side = direction.cross(new Vec3(0, 1, 0));
            if (side.lengthSqr() < 0.001) side = direction.cross(new Vec3(1, 0, 0));
            side = side.normalize().scale(0.055);
            Matrix4f matrix = poseStack.last().pose();
            VertexConsumer line = buffers.getBuffer(RenderType.lines());
            // A twisted double strand reads clearly even with the thin vanilla line renderer.
            int links = Math.max(1, (int) (length * 3));
            for (int i = 0; i < links; i++) {
                float t0 = (float) i / links;
                float t1 = (float) (i + 1) / links;
                float twist0 = (float) Math.sin(t0 * length * 5.5) * 0.025F;
                float twist1 = (float) Math.sin(t1 * length * 5.5) * 0.025F;
                Vec3 p0 = start.add(delta.scale(t0)).add(side.scale(twist0 / 0.055));
                Vec3 p1 = start.add(delta.scale(t1)).add(side.scale(twist1 / 0.055));
                line.addVertex(matrix, (float) p0.x, (float) p0.y, (float) p0.z).setColor(126, 112, 93, 255).setNormal(0, 1, 0);
                line.addVertex(matrix, (float) p1.x, (float) p1.y, (float) p1.z).setColor(185, 164, 130, 255).setNormal(0, 1, 0);
            }
        }
        super.render(entity, entityYaw, partialTick, poseStack, buffers, packedLight);
    }

    @Override
    public ResourceLocation getTextureLocation(TetherEntity entity) { return TEXTURE; }
}
