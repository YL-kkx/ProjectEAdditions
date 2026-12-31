package com.ylkkx.projecteadditions.mixin.client;

import com.ylkkx.projecteadditions.client.ProjectEAdditionsTooltipHook;
import mezz.jei.gui.recipes.RecipeLayout;
import mezz.jei.gui.recipes.RecipeTransferButton;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 接管 HEI（modid 仍为 jei）中「+」按钮的唯一 tooltip 渲染入口。
 * RecipeLayout.drawOverlays 全 jar 唯一调用点；RecipeTransferButton 无子类/无批量变体。
 *
 * @author ylkkx
 * @since 1.0.0
 */
@Mixin(value = RecipeTransferButton.class, remap = false)
public class MixinRecipeTransferButton {

    /** HEI 自有字段，发布 jar 未混淆，故 remap = false。 */
    @Shadow(remap = false)
    private RecipeLayout recipeLayout;

    @Inject(method = "drawToolTip(Lnet/minecraft/client/Minecraft;II)V",
            at = @At("HEAD"),
            cancellable = true,
            remap = false)
    private void projecteadditions$overrideTooltip(Minecraft minecraft, int mouseX, int mouseY, CallbackInfo ci) {
        if (ProjectEAdditionsTooltipHook.overrideTooltip((RecipeTransferButton) (Object) this, recipeLayout,
                minecraft, mouseX, mouseY)) {
            ci.cancel();
        }
    }
}
