package com.ylkkx.projecteadditions.mixin.client;

import com.ylkkx.projecteadditions.client.ProjectEAdditionsGate;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.gui.recipes.RecipeLayout;
import mezz.jei.transfer.RecipeTransferUtil;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 拦截 RecipeTransferUtil#getTransferRecipeError 的返回值，按三条语义替换或保留原版错误。
 *
 * @author ylkkx
 * @since 1.0.0
 */
@Mixin(value = RecipeTransferUtil.class, remap = false)
public class MixinTransferError {

    // F-04：method 描述符按 120 字符折行（注解值本身是编译期常量表达式，无需引入额外字段——
    // 在 mixin 类里加 static 字段会被合并进目标类，故这里只用字符串拼接折行）。
    @Inject(method = "getTransferRecipeError(Lnet/minecraft/inventory/Container;"
                    + "Lmezz/jei/gui/recipes/RecipeLayout;Lnet/minecraft/entity/player/EntityPlayer;)"
                    + "Lmezz/jei/api/recipe/transfer/IRecipeTransferError;",
            at = @At("RETURN"), cancellable = true, remap = false)
    private static void projecteadditions$allowEmcFill(Container container, RecipeLayout layout, EntityPlayer player,
                                    CallbackInfoReturnable<IRecipeTransferError> cir) {
        cir.setReturnValue(ProjectEAdditionsGate.cosmeticError(container, layout, player, cir.getReturnValue()));
    }
}
