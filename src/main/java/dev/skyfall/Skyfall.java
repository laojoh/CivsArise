package dev.skyfall;
import dev.skyfall.entity.InterceptorEntity;
import dev.skyfall.entity.ChainwardenEntity;
import dev.skyfall.entity.TetherEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.DeferredRegister;
import java.util.function.Supplier;

@Mod(Skyfall.MOD_ID)
public final class Skyfall {
 public static final String MOD_ID = "skyfall";
 private static final DeferredRegister<EntityType<?>> ENTITY_TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, MOD_ID);
 public static final Supplier<EntityType<InterceptorEntity>> INTERCEPTOR = ENTITY_TYPES.register("interceptor", () ->
  EntityType.Builder.of(InterceptorEntity::new, MobCategory.MONSTER).sized(0.85F,1.9F).clientTrackingRange(12).updateInterval(1).build(MOD_ID + ":interceptor"));
 public static final Supplier<EntityType<ChainwardenEntity>> CHAINWARDEN = ENTITY_TYPES.register("chainwarden", () ->
  EntityType.Builder.of(ChainwardenEntity::new, MobCategory.MONSTER).sized(0.8F,2.0F).clientTrackingRange(16).updateInterval(1).build(MOD_ID + ":chainwarden"));
 public static final Supplier<EntityType<TetherEntity>> TETHER = ENTITY_TYPES.register("tether", () ->
  EntityType.Builder.of(TetherEntity::new, MobCategory.MISC).sized(1.25F,8.0F).clientTrackingRange(16).updateInterval(1).noSave().build(MOD_ID + ":tether"));
 public Skyfall(IEventBus bus) { ENTITY_TYPES.register(bus); bus.addListener(Skyfall::createEntityAttributes); NeoForge.EVENT_BUS.addListener(dev.skyfall.entity.ChainwardenEntity::onLivingDamage); }
 private static void createEntityAttributes(EntityAttributeCreationEvent event) {
  event.put(INTERCEPTOR.get(), InterceptorEntity.createAttributes().build());
  event.put(CHAINWARDEN.get(), ChainwardenEntity.createAttributes().build());
 }
}
