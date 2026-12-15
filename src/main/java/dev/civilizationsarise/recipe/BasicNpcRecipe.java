package dev.civilizationsarise.recipe;

import dev.civilizationsarise.item.ModItems;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

public final class BasicNpcRecipe extends CustomRecipe {
    private static final int[] REQUIRED_COUNTS = {0, 5, 0, 5, 10, 5, 0, 10, 0};
    private static final net.minecraft.world.item.Item[] REQUIRED_ITEMS = {
            null, Items.PORKCHOP, null, Items.CHICKEN, Items.BONE, Items.BEEF, null, Items.LEATHER, null
    };

    public BasicNpcRecipe(CraftingBookCategory category) {
        super(category);
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        if (input.width() != 3 || input.height() != 3) {
            return false;
        }

        return has(input, 1, Items.PORKCHOP, 5)
                && has(input, 3, Items.CHICKEN, 5)
                && has(input, 4, Items.BONE, 10)
                && has(input, 5, Items.BEEF, 5)
                && has(input, 7, Items.LEATHER, 10)
                && empty(input, 0)
                && empty(input, 2)
                && empty(input, 6)
                && empty(input, 8);
    }

    private static boolean has(CraftingInput input, int slot, net.minecraft.world.item.Item item, int count) {
        ItemStack stack = input.getItem(slot);
        return stack.is(item) && stack.getCount() >= count;
    }

    private static boolean empty(CraftingInput input, int slot) {
        return input.getItem(slot).isEmpty();
    }

    @Override
    public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) {
        return new ItemStack(ModItems.BASIC_NPC_SPAWN_EGG.get());
    }

    @Override
    public ItemStack getResultItem(HolderLookup.Provider registries) {
        return new ItemStack(ModItems.BASIC_NPC_SPAWN_EGG.get());
    }

    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return width >= 3 && height >= 3;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return ModRecipes.BASIC_NPC.get();
    }

    /** Vanilla removes one item from each occupied slot, so remove the remaining recipe amount here. */
    public static void consumeExtraIngredients(PlayerEvent.ItemCraftedEvent event) {
        if (!event.getCrafting().is(ModItems.BASIC_NPC_SPAWN_EGG.get())) {
            return;
        }

        Container inventory = event.getInventory();
        if (inventory.getContainerSize() != 9) {
            return;
        }

        for (int slot = 0; slot < REQUIRED_COUNTS.length; slot++) {
            int extraCount = REQUIRED_COUNTS[slot] - 1;
            if (extraCount <= 0) {
                continue;
            }
            ItemStack stack = inventory.getItem(slot);
            // The event runs after vanilla has consumed one item from each occupied slot.
            // Validate every slot before mutating so another recipe producing this item cannot
            // accidentally consume unrelated ingredients.
            if (!stack.is(REQUIRED_ITEMS[slot]) || stack.getCount() < extraCount) {
                return;
            }
        }

        for (int slot = 0; slot < REQUIRED_COUNTS.length; slot++) {
            int extraCount = REQUIRED_COUNTS[slot] - 1;
            if (extraCount > 0) {
                inventory.getItem(slot).shrink(extraCount);
            }
        }
        inventory.setChanged();
    }
}
