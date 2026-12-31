package com.ylkkx.projecteadditions.core;

/**
 * ProjectE 买入价的精确整数运算（不允许浮点、不允许静默溢出）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class EmcPrice {

    private EmcPrice() {
    }

    public static long cost(long unitPrice, int count) {
        if (unitPrice < 0L || count < 0) {
            throw new IllegalArgumentException("Negative EMC price or count");
        }
        return Math.multiplyExact(unitPrice, (long) count);
    }

    public static long add(long left, long right) {
        return Math.addExact(left, right);
    }
}
