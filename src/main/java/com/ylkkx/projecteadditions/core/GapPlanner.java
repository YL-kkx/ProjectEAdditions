package com.ylkkx.projecteadditions.core;

/**
 * 与 Minecraft 无关的缺口计算。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class GapPlanner {

    private GapPlanner() {
    }

    /**
     * 单槽缺口：{@code max(0, required - available)}。
     *
     * <p>P-14（2026-12-30 实施）：热路径（每帧、每候选）只需要一个 int，调用方不应为此分配
     * {@code int[2]} 两个数组。</p>
     *
     * <p>R-02（2026-12-31）：原批量 API {@code missing(int[], int[])} 全工程无调用点，已删除
     * （阿里手册「及时清理不再使用的代码段」）；需要批量时按 {@code int[]} 循环调本方法即可。</p>
     */
    public static int missingOne(int required, int available) {
        return Math.max(0, required - available);
    }
}
