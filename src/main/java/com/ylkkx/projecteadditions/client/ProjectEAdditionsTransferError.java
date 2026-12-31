package com.ylkkx.projecteadditions.client;

import mezz.jei.api.gui.IRecipeLayout;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.gui.TooltipRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;

/**
 * IRecipeTransferError 的轻量实现：COSMETIC 不绘制文案，USER_FACING 只携带 lang key。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ProjectEAdditionsTransferError implements IRecipeTransferError {

    private final Type type;
    private final String translationKey;

    public ProjectEAdditionsTransferError(Type type, String translationKey) {
        this.type = type;
        this.translationKey = translationKey;
    }

    @Override
    public Type getType() {
        return type;
    }

    @Override
    public String getSimpleReason() {
        return I18n.format(translationKey);
    }

    @Override
    public void showError(Minecraft minecraft, int mouseX, int mouseY, IRecipeLayout recipeLayout,
                          int recipeX, int recipeY) {
        if (type != Type.COSMETIC) {
            TooltipRenderer.drawHoveringText(minecraft, I18n.format(translationKey), mouseX, mouseY);
        }
    }
}
