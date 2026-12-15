package dev.civilizationsarise;

import dev.civilizationsarise.command.CivsCommands;
import dev.civilizationsarise.entity.ModEntities;
import dev.civilizationsarise.item.ModItems;
import dev.civilizationsarise.recipe.ModRecipes;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod(CivilizationsArise.MOD_ID)
public final class CivilizationsArise {
    public static final String MOD_ID = "civilizationsarise";

    public CivilizationsArise(IEventBus modEventBus) {
        ModEntities.ENTITY_TYPES.register(modEventBus);
        ModItems.ITEMS.register(modEventBus);
        ModRecipes.RECIPE_SERIALIZERS.register(modEventBus);
        modEventBus.addListener(ModEntities::registerAttributes);
        NeoForge.EVENT_BUS.addListener(CivsCommands::register);
        NeoForge.EVENT_BUS.addListener(dev.civilizationsarise.recipe.BasicNpcRecipe::consumeExtraIngredients);
    }
}
