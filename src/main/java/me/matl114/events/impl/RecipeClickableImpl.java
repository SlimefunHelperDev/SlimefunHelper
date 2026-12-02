package me.matl114.events.impl;

import java.util.List;
import java.util.Optional;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.Ingredient;
import net.minecraft.recipe.RecipeEntry;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.util.Identifier;

public record RecipeClickableImpl(RecipeEntry<?> recipe) implements RecipeClickable {
    public Optional<Identifier> getInternalId() {
        return Optional.of(recipe.id());
    }

    @Override
    public List<Ingredient> getIngredients() {
        return recipe.value().getIngredients();
    }

    @Override
    public ItemStack getResultItem() {
        MinecraftClient client = MinecraftClient.getInstance();
        return client.world == null ? ItemStack.EMPTY : recipe.value().getResult(client.world.getRegistryManager());
    }

    @Override
    public void place(ScreenHandler screenHandler, boolean craftAll) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.interactionManager != null) {
            client.interactionManager.clickRecipe(screenHandler.syncId, recipe, craftAll);
        }
    }
}
