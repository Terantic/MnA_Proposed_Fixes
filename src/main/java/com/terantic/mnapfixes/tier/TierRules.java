package com.terantic.mnapfixes.tier;

import java.util.Map;

import com.mna.api.items.ITieredItem;
import com.mna.api.recipes.IMARecipe;

import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.Level;

import net.minecraftforge.registries.ForgeRegistries;

// Fixes MnA's 'Requires Tier X' tooltip.  MnA takes the tier from the first recipe after sorting every recipe
// that makes the item, but its comparator calls a recipe of any other type "equal" to every tier, and the recipe
// list comes in a different order each launch, so the tier shown can change from launch to launch (MagiChem's
// many recipes for MnA items make it common).  This uses the lowest tier among MnA's own recipes instead.
public final class TierRules {

    private TierRules() {}

    // Does this come from 'mna:'?  True when the recipe's serializer (its JSON "type") is in the mna namespace:
    // only those recipes set a tier.
    private static boolean isMnaType(Recipe<?> recipe) {
        ResourceLocation serializerId = ForgeRegistries.RECIPE_SERIALIZERS.getKey(recipe.getSerializer());
        return serializerId != null && serializerId.getNamespace().equals("mna");
    }

    // MnA's filter for a stack with one enchantment: a recipe must make exactly that enchantment at that level.
    private static boolean sameSingleEnchantment(Map<Enchantment, Integer> wanted, ItemStack result) {
        Map<Enchantment, Integer> made = EnchantmentHelper.getEnchantments(result);
        return made.size() == 1 && made.equals(wanted);
    }

    // This makes it so the lowest MnA tier wins.  0 when only other recipes make it.  TIER_NO_RECIPE if none.
    // When the item's own mod ships recipes for it (the recipe ID's namespace matches the item's), only those
    // count, so another mod's recipe for an MnA item can't change the tier MnA gives it.
    public static int resolve(Level level, ItemStack stack) {
        RegistryAccess access = level.registryAccess();
        Map<Enchantment, Integer> enchantments = EnchantmentHelper.getEnchantments(stack);
        ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String itemMod = itemId == null ? "" : itemId.getNamespace();
        boolean anyRecipe = false;
        boolean anyOwnRecipe = false;
        int lowest = Integer.MAX_VALUE;
        int lowestOwn = Integer.MAX_VALUE;

        for (Recipe<?> recipe : level.getRecipeManager().getRecipes()) {
            ItemStack result = recipe.getResultItem(access);
            if (result == null || result.getItem() != stack.getItem()) {
                continue;
            }
            if (enchantments.size() == 1 && !sameSingleEnchantment(enchantments, result)) {
                continue;
            }
            boolean own = recipe.getId().getNamespace().equals(itemMod);
            anyRecipe = true;
            if (own) {
                anyOwnRecipe = true;
            }
            if (isMnaType(recipe) && recipe instanceof IMARecipe maRecipe) {
                lowest = Math.min(lowest, maRecipe.getTier());
                if (own) {
                    lowestOwn = Math.min(lowestOwn, maRecipe.getTier());
                }
            }
        }

        if (!anyRecipe) {
            return ITieredItem.TIER_NO_RECIPE;
        }
        int chosen = anyOwnRecipe ? lowestOwn : lowest;
        return chosen == Integer.MAX_VALUE ? 0 : chosen;
    }

    // The same caching as MnA's ITieredItem.getTier: enchanted stacks are worked out every time, everything
    // else once per item (MnA's own cached tier).
    public static int getTier(ITieredItem<?> item, Level level, ItemStack stack) {
        if (!EnchantmentHelper.getEnchantments(stack).isEmpty()) {
            return resolve(level, stack);
        }
        if (item.getCachedTier() == ITieredItem.TIER_NOT_CHECKED) {
            item.setCachedTier(resolve(level, stack));
        }
        return item.getCachedTier();
    }
}
