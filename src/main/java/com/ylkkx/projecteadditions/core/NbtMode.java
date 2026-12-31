package com.ylkkx.projecteadditions.core;

import net.minecraft.util.IStringSerializable;

import java.util.Locale;

/**
 * 接口的 NBT 过滤模式。FILTER = 红（过滤开，默认），IGNORE = 蓝（过滤关）。
 * 序列化值小写，直接对应 blockstates 的 mode=filter / mode=ignore。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public enum NbtMode implements IStringSerializable {

    /** 过滤开（红）：带 NBT / 有耐久的物品不进知识槽。 */
    FILTER,
    /** 过滤关（蓝）：仅剥离 NBT 后按「无 NBT 原件」匹配，不再因 NBT 拒收。 */
    IGNORE;

    @Override
    public String getName() {
        // S-06：import java.util.Locale，不再内联全限定类名。
        return name().toLowerCase(Locale.ROOT);
    }
}
