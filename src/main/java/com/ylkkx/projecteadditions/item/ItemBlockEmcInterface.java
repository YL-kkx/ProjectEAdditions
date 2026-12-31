package com.ylkkx.projecteadditions.item;

import net.minecraft.block.Block;
import net.minecraft.item.ItemBlock;

/**
 * EMC 接口的标准 ItemBlock：翻译键与创造栏均委托 Block（§3.4）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public class ItemBlockEmcInterface extends ItemBlock {

    public ItemBlockEmcInterface(Block block) {
        super(block);
    }
}
