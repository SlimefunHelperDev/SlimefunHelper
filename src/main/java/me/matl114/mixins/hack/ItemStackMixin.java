package me.matl114.mixins.hack;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.matl114.hacks.modules.combat.SpearEnhance;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.TypedActionResult;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Environment(EnvType.CLIENT)
@Mixin(ItemStack.class)
public abstract class ItemStackMixin {
    // old protocols show a spear as a sword, start using it on the client as a real spear does
    @WrapOperation(
            method = "use",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/item/Item;use(Lnet/minecraft/world/World;Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/util/Hand;)Lnet/minecraft/util/TypedActionResult;"))
    private TypedActionResult<ItemStack> withSimulateSpearUse(
            Item instance,
            World world,
            PlayerEntity user,
            Hand hand,
            Operation<TypedActionResult<ItemStack>> original) {
        TypedActionResult<ItemStack> result = original.call(instance, world, user, hand);
        if (result.getResult() != ActionResult.PASS) {
            return result;
        }
        if (SpearEnhance.INSTANCE.simulateSpearUse((ItemStack) (Object) this, user, hand)) {
            return TypedActionResult.consume(result.getValue());
        }
        return result;
    }
}
