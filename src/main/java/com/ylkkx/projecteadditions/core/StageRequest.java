package com.ylkkx.projecteadditions.core;

import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一次补料请求（条目列表）。
 *
 * <p><b>M-08 修复（2026-12-31）</b>：集合字段改为 {@code private final} + 不可变只读视图，
 * 构造器对入参做防御性拷贝并容忍 {@code null}（阿里手册集合处理 / OOP 规约：不对外暴露可变集合、
 * 不在构造器直接持有外部引用）。{@link #entries()} 永不返回 {@code null}。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class StageRequest {

    private final List<Entry> entries;

    /** 空请求。 */
    public StageRequest() {
        this.entries = Collections.emptyList();
    }

    /**
     * @param entries 条目列表，可为 {@code null}（按空列表处理）；内部会拷贝，之后外部改动不影响本对象
     */
    public StageRequest(List<Entry> entries) {
        if (entries == null || entries.isEmpty()) {
            this.entries = Collections.emptyList();
            return;
        }
        this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
    }

    /** 不可变条目视图，永不为 {@code null}。 */
    public List<Entry> entries() {
        return entries;
    }

    /** 条目数（等价于 {@code entries().size()}，供调用点少取一次视图）。 */
    public int size() {
        return entries.size();
    }

    /** 单条补料条目：物品原型（调用方负责 copy 后再改数量）+ 件数。 */
    public static final class Entry {

        /** 物品原型；解码失败时为 {@code ItemStack.EMPTY}，调用方仍需判空。 */
        public final ItemStack stack;
        /** 需求件数，<= 0 视为非法（由服务端 {@code StageService} 拒绝）。 */
        public final int count;

        public Entry(ItemStack stack, int count) {
            this.stack = stack == null ? ItemStack.EMPTY : stack;
            this.count = count;
        }
    }
}
