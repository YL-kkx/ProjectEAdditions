package com.ylkkx.projecteadditions.client;

import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import mezz.jei.gui.TooltipRenderer;
import mezz.jei.gui.recipes.RecipeLayout;
import mezz.jei.gui.recipes.RecipeTransferButton;
import mezz.jei.util.Translator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;

/**
 * 「+」按钮 tooltip 的接管实现。
 *
 * 放在普通类而不是 mixin 里，是为了让 x/y/width/height/visible/enabled 这些 Minecraft 侧的
 * 字段与方法走正常的 ForgeGradle reobf 流程（mixin 体内直接引用 MC 成员需要 refmap，容易被空 refmap 打死）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ProjectEAdditionsTooltipHook {

    private ProjectEAdditionsTooltipHook() {
    }

    /**
     * @return true 表示本帧已由 ProjectE Additions 接管并绘制，调用方应 cancel 原版绘制。
     */
    public static boolean overrideTooltip(RecipeTransferButton button, RecipeLayout layout,
                                          Minecraft minecraft, int mouseX, int mouseY) {
        if (!ProjectEAdditionsConfig.enabled || minecraft == null || layout == null) {
            return false;
        }
        EntityPlayer player = minecraft.player;
        if (player == null) {
            return false;
        }
        // 复用原版的可见/悬停语义：不可见或鼠标不在按钮矩形内时不接管（与原版 drawToolTip 的守卫一致）。
        if (!button.visible
                || mouseX < button.x || mouseX >= button.x + button.width
                || mouseY < button.y || mouseY >= button.y + button.height) {
            return false;
        }

        ProjectEAdditionsGate.Decision decision = ProjectEAdditionsGate.tooltipDecision(layout, player);
        if (decision == ProjectEAdditionsGate.Decision.ORIGINAL) {
            // 语义3：完全不接管，原版两行文案 + 原版红色缺口槽原样保留。
            return false;
        }
        // 顺手同步按钮可点性：EMC 余额在界面打开后可能变化，否则会出现"提示可补但点不动"。
        button.enabled = decision == ProjectEAdditionsGate.Decision.FILL;

        // S-03：lang key 统一取自 Gate 常量，不再在客户端散落字面量。
        String key = decision == ProjectEAdditionsGate.Decision.FILL
                ? ProjectEAdditionsGate.KEY_TOOLTIP_FILL
                : ProjectEAdditionsGate.KEY_INSUFFICIENT_EMC;
        // 只画 ProjectE Additions 自己的一行文案，不再叠加原版「转移物品」标题行。
        TooltipRenderer.drawHoveringText(minecraft, Translator.translateToLocal(key), mouseX, mouseY);
        return true;
    }
}
