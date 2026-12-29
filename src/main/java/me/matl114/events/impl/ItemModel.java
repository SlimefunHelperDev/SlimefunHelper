package me.matl114.events.impl;

import java.util.Objects;
import javax.annotation.Nonnull;
import net.minecraft.client.render.model.BakedModel;

public record ItemModel(@Nonnull BakedModel itemModel) {
    public ItemModel {
        Objects.requireNonNull(itemModel, "itemModel");
    }
}
