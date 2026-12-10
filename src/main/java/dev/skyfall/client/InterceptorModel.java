package dev.skyfall.client;

import dev.skyfall.entity.InterceptorEntity;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.resources.ResourceLocation;

/** Humanoid flight armor layered over the Interceptor's Elytra-equipped rig. */
public final class InterceptorModel extends HumanoidModel<InterceptorEntity> {
    public static final ModelLayerLocation LAYER_LOCATION = new ModelLayerLocation(
            ResourceLocation.fromNamespaceAndPath("skyfall", "interceptor"), "main");

    public InterceptorModel(net.minecraft.client.model.geom.ModelPart root) {
        super(root);
    }

    public static LayerDefinition createBodyLayer() {
        MeshDefinition mesh = HumanoidModel.createMesh(CubeDeformation.NONE, 0.0F);
        PartDefinition root = mesh.getRoot();

        root.getChild("head").addOrReplaceChild("flight_visor",
                CubeListBuilder.create().texOffs(0, 32).addBox(-4.0F, -3.2F, -4.55F, 8.0F, 2.0F, 1.0F),
                PartPose.ZERO);
        root.getChild("head").addOrReplaceChild("signal_crest",
                CubeListBuilder.create().texOffs(18, 32).addBox(-1.0F, -9.0F, -1.0F, 2.0F, 3.0F, 2.0F),
                PartPose.ZERO);
        root.getChild("body").addOrReplaceChild("chest_rig",
                CubeListBuilder.create().texOffs(24, 32).addBox(-4.25F, -1.0F, -2.6F, 8.5F, 7.0F, 1.0F),
                PartPose.ZERO);
        root.getChild("body").addOrReplaceChild("flight_pack",
                CubeListBuilder.create().texOffs(44, 32).addBox(-3.0F, -1.0F, 2.0F, 6.0F, 7.0F, 2.0F),
                PartPose.ZERO);
        root.getChild("right_arm").addOrReplaceChild("right_shoulder_guard",
                CubeListBuilder.create().texOffs(0, 40).addBox(-3.5F, -2.0F, -2.5F, 4.0F, 3.0F, 5.0F),
                PartPose.ZERO);
        root.getChild("left_arm").addOrReplaceChild("left_shoulder_guard",
                CubeListBuilder.create().texOffs(18, 40).addBox(-0.5F, -2.0F, -2.5F, 4.0F, 3.0F, 5.0F),
                PartPose.ZERO);

        return LayerDefinition.create(mesh, 64, 64);
    }
}
