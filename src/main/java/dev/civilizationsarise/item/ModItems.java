package dev.civilizationsarise.item;

import java.util.function.Supplier;

import dev.civilizationsarise.CivilizationsArise;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModItems {
    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(Registries.ITEM, CivilizationsArise.MOD_ID);

    public static final Supplier<Item> BASIC_NPC_SPAWN_EGG = ITEMS.register(
            "basic_npc_spawn_egg",
            () -> new BasicNpcSpawnEggItem(new Item.Properties().stacksTo(16)));

    private ModItems() {}
}
