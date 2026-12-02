package me.matl114.hacks.utils.recipes;

import java.util.List;
import java.util.Optional;
import me.matl114.hacks.RecipeTasks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.Ingredient;
import net.minecraft.recipe.RecipeEntry;
import net.minecraft.recipe.RecipeType;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.util.Identifier;

public record NetworkRecipe(
        RecipeEntry<?> entry, RecipeType<?> type, ItemStack workType, ItemStack output, RecipeIngredient[] ingredient)
        implements WrapRecipe {
    public static NetworkRecipe of(
            RecipeEntry<?> entry, RecipeType<?> type, RegistryWrapper.WrapperLookup registryLookup) {
        var recipe = entry.value();
        return new NetworkRecipe(
                entry,
                type,
                RecipeTasks.getVanillaRecipeTypeIcon(
                        Registries.RECIPE_TYPE.getId(type).toString()),
                recipe.getResult(registryLookup),
                RecipeTasks.transfer3x3RecipeDisplay(
                        recipe,
                        recipe.getIngredients().stream()
                                .map(ingredient -> new RecipeIngredient(ingredient.getMatchingStacks()))
                                .toArray(RecipeIngredient[]::new)));
    }

    @Override
    public String recipeType() {
        return Registries.RECIPE_TYPE.getId(type).toString();
    }

    @Override
    public String recipeId() {
        return entry.id().toString();
    }

    @Override
    public void place(ScreenHandler screenHandler, boolean craftAll) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.interactionManager != null) {
            client.interactionManager.clickRecipe(screenHandler.syncId, entry, craftAll);
        }
    }

    @Override
    public List<Ingredient> getIngredients() {
        return entry.value().getIngredients();
    }

    @Override
    public Optional<Identifier> getInternalId() {
        return Optional.ofNullable(entry.id());
    }
}
