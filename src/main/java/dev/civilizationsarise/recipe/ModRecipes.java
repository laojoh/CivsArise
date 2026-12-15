package dev.civilizationsarise.recipe;

import java.util.function.Supplier;

import dev.civilizationsarise.CivilizationsArise;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModRecipes {
    public static final DeferredRegister<RecipeSerializer<?>> RECIPE_SERIALIZERS =
            DeferredRegister.create(Registries.RECIPE_SERIALIZER, CivilizationsArise.MOD_ID);

    public static final Supplier<RecipeSerializer<BasicNpcRecipe>> BASIC_NPC = RECIPE_SERIALIZERS.register(
            "basic_npc",
            () -> new SimpleCraftingRecipeSerializer<>(BasicNpcRecipe::new));

    private ModRecipes() {}
}
