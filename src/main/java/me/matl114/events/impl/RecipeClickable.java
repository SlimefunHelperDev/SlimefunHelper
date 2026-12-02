package me.matl114.events.impl;

import java.util.List;
import java.util.Optional;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.Ingredient;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.util.Identifier;

public interface RecipeClickable {
    default Optional<Identifier> getInternalId() {
        return Optional.empty();
    }

    public List<Ingredient> getIngredients();

    public ItemStack getResultItem();

    public void place(ScreenHandler screenHandler, boolean craftAll);

    default void place(ScreenHandler screenHandler) {
        place(screenHandler, true);
    }
}
