package com.ylkkx.projecteadditions.mixin.client;

import com.ylkkx.projecteadditions.client.ProjectEAdditionsRedFilter;
import mezz.jei.api.gui.IRecipeLayout;
import mezz.jei.transfer.RecipeTransferErrorSlots;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;

/**
 * 只改「画哪几个红框」，不改转移判定：JEI（整合包 4.24.0.1043 / dev HEI 4.38.1）的 showError 是唯一的原版红框入口。
 * 目标类为内部实现类，字段名为 slots（发布 jar 未混淆，故 remap = false）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
@Mixin(value = RecipeTransferErrorSlots.class, remap = false)
public class MixinRecipeTransferErrorSlots {

    @Shadow(remap = false)
    @Final
    @Mutable
    private Collection<Integer> slots;

    /**
     * 原版（未过滤）槽位集合，首次调用时固定。
     * 4.24 每帧新建 error（等价于每次固定一次）；HEI 的 error 跨帧存活，靠它保证过滤幂等。
     */
    @Unique
    private Collection<Integer> projecteadditions$origSlots;

    @Inject(method = "showError(Lnet/minecraft/client/Minecraft;IILmezz/jei/api/gui/IRecipeLayout;II)V",
            at = @At("HEAD"),
            remap = false)
    private void projecteadditions$filterEmcFillable(Minecraft minecraft, int mouseX, int mouseY,
            IRecipeLayout layout, int recipeX, int recipeY, CallbackInfo ci) {
        // 纯渲染层：不 cancel、不改按钮状态。EMC_SHORT 态根本走不到这里（tooltip 已被 cancel）。
        Collection<Integer> original = this.projecteadditions$origSlots;
        if (original == null) {
            original = this.slots;
            this.projecteadditions$origSlots = original;
        }
        this.slots = ProjectEAdditionsRedFilter.filter(original, layout,
                minecraft == null ? null : minecraft.player);
    }
}
