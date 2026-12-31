package com.ylkkx.projecteadditions.mixin.client;

import com.ylkkx.projecteadditions.client.ProjectEAdditionsGate;
import mezz.jei.gui.recipes.RecipeLayout;
import mezz.jei.transfer.RecipeTransferUtil;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 拦截 RecipeTransferUtil#transferRecipe，把「缺料但可用 EMC 补齐」的转移接管给补料事务。
 *
 * @author ylkkx
 * @since 1.0.0
 */
@Mixin(value = RecipeTransferUtil.class, remap = false)
public class MixinRecipeTransferUtil {

    // F-04：method 描述符按 120 字符折行（同上，注解值用字符串拼接，避免往目标类注入字段）。
    @Inject(method = "transferRecipe(Lnet/minecraft/inventory/Container;"
                    + "Lmezz/jei/gui/recipes/RecipeLayout;Lnet/minecraft/entity/player/EntityPlayer;Z)Z",
            at = @At("RETURN"), remap = false)
    private static void projecteadditions$afterTransfer(Container container, RecipeLayout layout, EntityPlayer player,
                                     boolean maxTransfer, CallbackInfoReturnable<Boolean> cir) {
        ProjectEAdditionsGate.onTransferReturn(container, layout, player, maxTransfer, cir.getReturnValueZ());
    }
}
