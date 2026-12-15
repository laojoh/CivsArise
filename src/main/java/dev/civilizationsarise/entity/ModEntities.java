package dev.civilizationsarise.entity;

import java.util.function.Supplier;

import dev.civilizationsarise.CivilizationsArise;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModEntities {
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, CivilizationsArise.MOD_ID);

    public static final Supplier<EntityType<BasicNpc>> BASIC_NPC = ENTITY_TYPES.register("basic_npc", () ->
            EntityType.Builder.of(BasicNpc::new, MobCategory.CREATURE)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(8)
                    .build(CivilizationsArise.MOD_ID + ":basic_npc"));

    private ModEntities() {}

    public static void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(BASIC_NPC.get(), BasicNpc.createAttributes().build());
    }
}
