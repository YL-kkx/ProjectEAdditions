package com.ylkkx.projecteadditions.core;

import net.minecraft.item.ItemStack;

/**
 * 物品同一性判定与「单件化」工具（count=1 的独立副本）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ItemMatch {

    private ItemMatch() {
    }

    public static ItemStack single(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        ItemStack copy = stack.copy();
        copy.setCount(1);
        return copy;
    }

    public static boolean same(ItemStack left, ItemStack right) {
        return left != null && right != null && !left.isEmpty() && !right.isEmpty()
                && left.isItemEqual(right) && ItemStack.areItemStackTagsEqual(left, right);
    }
}
