package me.matl114.events.impl;

import net.minecraft.client.render.model.BakedModel;

import javax.annotation.Nonnull;
import java.util.Objects;

public record ItemModel(@Nonnull BakedModel itemModel) {
    public ItemModel {
        Objects.requireNonNull(itemModel, "itemModel");
    }
}
