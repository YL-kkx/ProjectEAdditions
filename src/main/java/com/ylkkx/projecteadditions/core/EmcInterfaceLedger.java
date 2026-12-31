package com.ylkkx.projecteadditions.core;

import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import moze_intel.projecte.utils.EMCHelper;
import moze_intel.projecte.utils.NBTWhitelist;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * EMC 接口账本：每 TE 一份，只存轻量元数据（ItemInfo = 物品原型 + 双价），永不实体化库存。
 *
 * <p>结构：{@code items} append-only 只保序供槽位索引；{@code index} 为判重索引（append O(1)、重建 O(N)）。
 * 触发闭环见设计文档 §9.8：建账 / 本地 append / 低频失配检测整体重建。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public class EmcInterfaceLedger {

    /** 账本条目 / 判重索引的初始容量（R-05：避免首次 append 前的多次扩容）。 */
    private static final int INITIAL_CAPACITY = 16;

    /**
     * 账本条目：物品原型（净化后的 item + meta）+ 买价 + 共享样本栈。
     *
     * <p>P-20（2026-12-30 实施）：{@code sample} 即「原型」，语义上**不可变**——
     * 任何需要数量的地方都必须 {@code copy()} 后再改 count，禁止就地 setCount。</p>
     */
    public static final class ItemInfo {

        private final Item item;
        private final int meta;
        private final long buyPrice;
        private final ItemStack prototype;

        private ItemInfo(ItemStack clean, long buyPrice) {
            this.item = clean.getItem();
            this.meta = clean.getMetadata();
            this.buyPrice = buyPrice;
            this.prototype = clean;
        }

        /** C-02：对外契约方法补 Javadoc（净化后的条目物品，永不为 null）。 */
        public Item getItem() {
            return item;
        }

        /** C-02：净化后的 metadata（{@code clean()} 已按需归零）。 */
        public int getMeta() {
            return meta;
        }

        /** C-02：单位买价（{@code EMCHelper.getEmcValue} 的计算结果，头寸为 0 表示无价）。 */
        public long getBuyPrice() {
            return buyPrice;
        }

        /** 不可变原型的只读视图：调用方**只能读**，需要改数量请先 {@code copy()}（P-08 / P-20）。 */
        public ItemStack getPrototype() {
            return prototype;
        }
    }

    private final List<ItemInfo> items = new ArrayList<>(INITIAL_CAPACITY);
    /** P-21（2026-12-30 实施）：与 items 平行的买价数组，热路径只读 long，不摸 ItemInfo 对象。 */
    private long[] buyPrices = new long[0];
    /** P-06：只读视图只包一次，避免每槽 {@code getItems()} 都 new 一个 unmodifiableList。 */
    private final List<ItemInfo> itemsView = Collections.unmodifiableList(items);
    private final Long2ObjectMap<ItemInfo> index = new Long2ObjectOpenHashMap<>(INITIAL_CAPACITY);
    private long knownKnowledgeSize;
    private boolean dirty;
    private long minBuyPrice;
    /** 结构版本号：append / rebuild 每次递增，供 handler 判断「槽位数组是否需要重建」（P-20）。 */
    private long revision;

    /**
     * 与 provider 知识集对齐：新增走 append，失配（账本条目在知识中消失）走整体重建。
     *
     * @return 账本内容是否变化
     */
    public boolean syncWith(IKnowledgeProvider provider) {
        if (provider == null) {
            return false;
        }
        List<ItemStack> knowledge = provider.getKnowledge();
        if (knowledge == null) {
            // R-01：getKnowledge() 的上游默认实现不会返回 null，但第三方 provider 可能；
            // 与 KnowledgeIndex#sizeOf 的防御口径保持一致，避免 NPE。
            return false;
        }
        LongOpenHashSet seen = new LongOpenHashSet(Math.max(INITIAL_CAPACITY, knowledge.size()));
        for (ItemStack stack : knowledge) {
            if (stack != null && !stack.isEmpty() && stack.getItem() != null) {
                seen.add(keyOf(Item.getIdFromItem(stack.getItem()), cleanMeta(stack)));
            }
        }
        boolean mismatch = false;
        for (ItemInfo info : items) {
            if (!seen.contains(keyOf(Item.getIdFromItem(info.item), info.meta))) {
                mismatch = true;
                break;
            }
        }
        if (mismatch) {
            rebuild(knowledge);
            return true;
        }
        boolean changed = false;
        for (ItemStack stack : knowledge) {
            if (appendInternal(stack)) {
                changed = true;
            }
        }
        knownKnowledgeSize = knowledge.size();
        return changed;
    }

    /**
     * 本地 append（insert 路径学习成功 / 外部已学）。判重键 = 净化后 (item, itemDamage)，O(1)。
     *
     * @param learned 本次是否真的向 provider 写入了新知识（用于维护 knownKnowledgeSize 闸门基准）
     * @return 是否新增了条目
     */
    public boolean append(ItemStack raw, boolean learned) {
        boolean appended = appendInternal(raw);
        if (learned) {
            knownKnowledgeSize++;
        }
        return appended;
    }

    /** 整体重建（失配 fallback）：清空后按净化去重规约逐条重建。 */
    public void rebuild(IKnowledgeProvider provider) {
        if (provider == null) {
            return;
        }
        rebuild(provider.getKnowledge());
    }

    private void rebuild(List<ItemStack> knowledge) {
        if (knowledge == null) {
            // R-01：同 syncWith，空知识不重建（保持旧账本，避免一次 null 把账本清空）。
            return;
        }
        items.clear();
        index.clear();
        buyPrices = new long[0];
        minBuyPrice = 0L;
        revision++;
        for (ItemStack stack : knowledge) {
            appendInternal(stack);
        }
        knownKnowledgeSize = knowledge.size();
        dirty = true;
    }

    private boolean appendInternal(ItemStack raw) {
        if (raw == null || raw.isEmpty() || raw.getItem() == null) {
            return false;
        }
        // P-09 快路径：已知条目的重复插入不再付 clean() 的深拷贝（ItemMatch.single 会 copy 整棵 NBT 树）。
        // 判重键与 clean() 之后的键完全一致：NBT 不参与键，可损坏物品 damage 归零由 cleanMeta 等价处理。
        long rawKey = keyOf(Item.getIdFromItem(raw.getItem()), cleanMeta(raw));
        if (index.containsKey(rawKey)) {
            return false;
        }
        ItemStack clean = clean(raw);
        if (clean == null) {
            return false;
        }
        long buyPrice = EMCHelper.getEmcValue(clean);
        if (buyPrice <= 0L) {
            // 买价 <= 0 的条目不入账本（防除以零 + 防 minBuyPrice 被 0 污染，§5.5 I3）。
            return false;
        }
        long key = keyOf(Item.getIdFromItem(clean.getItem()), clean.getMetadata());
        if (index.containsKey(key)) {
            return false;
        }
        ItemInfo info = new ItemInfo(clean, buyPrice);
        int position = items.size();
        items.add(info);
        index.put(key, info);
        appendPrice(buyPrice);
        revision++;
        if (isVisible(position) && (minBuyPrice <= 0L || buyPrice < minBuyPrice)) {
            minBuyPrice = buyPrice;
        }
        dirty = true;
        return true;
    }

    /**
     * 账本原型净化规约（§5.4）：copy + count 1 → 白名单外剥 NBT → 可损坏物品 damage 清零。
     */
    public static ItemStack clean(ItemStack stack) {
        ItemStack single = ItemMatch.single(stack);
        if (single == null) {
            return null;
        }
        if (!NBTWhitelist.shouldDupeWithNBT(single)) {
            single.setTagCompound(null);
        }
        if (single.isItemStackDamageable()) {
            single.setItemDamage(0);
        }
        return single;
    }

    private static int cleanMeta(ItemStack stack) {
        return stack.isItemStackDamageable() ? 0 : stack.getItemDamage();
    }

    private static long keyOf(int itemId, int meta) {
        return ((long) itemId << 32) | (meta & 0xFFFFFFFFL);
    }

    private static boolean isVisible(int position) {
        int cap = ProjectEAdditionsConfig.emcInterfaceListCap;
        return cap <= 0 || position < cap;
    }

    /** 价格表追加（P-21）：摊还 O(1)，容量按 1.5 倍增长（物品数最多数万，避免每 append 一次扩容）。 */
    private void appendPrice(long price) {
        int size = items.size();
        if (size > buyPrices.length) {
            int capacity = Math.max(INITIAL_CAPACITY, buyPrices.length + (buyPrices.length >> 1));
            long[] grown = new long[capacity];
            System.arraycopy(buyPrices, 0, grown, 0, buyPrices.length);
            buyPrices = grown;
        }
        buyPrices[size - 1] = price;
    }

    /** 账本索引判重（O(1)）：判重键 = 净化后 (item, itemDamage)；拷贝为零（不调用 clean）。 */
    public boolean contains(ItemStack raw) {
        if (raw == null || raw.isEmpty() || raw.getItem() == null) {
            return false;
        }
        return index.containsKey(keyOf(Item.getIdFromItem(raw.getItem()), cleanMeta(raw)));
    }

    /** 只读视图：外部修改 items 会让 index 与槽位错位。视图实例复用（P-06），不要对它 add/remove。 */
    public List<ItemInfo> getItems() {
        return itemsView;
    }

    /**
     * O(1) 取某槽买价（P-19 / P-21 的并行价格表）。
     *
     * <p>为什么不直接 {@code getItems().get(i).getBuyPrice()}：{@code getItems()} 每次都要走一遍
     * {@code List} 访问器，且让调用点被动持有 {@code ItemInfo} 引用；价格表是纯 {@code long}，
     * 供「每槽算数量」的热路径使用。</p>
     *
     * @param index 槽位下标（0 基，已由调用方做越界检查）
     */
    public long buyPriceAt(int index) {
        return buyPrices[index];
    }

    /** 账本条目数（= 知识槽数；{@code getSlots()} 的第二项来源）。 */
    public int size() {
        return items.size();
    }

    /** 是否有未同步的 EMC 变化（dirty 位，由 TE 的同步节流消费）。 */
    public boolean isDirty() {
        return dirty;
    }

    /** 清 dirty 位；只在真正把变化推给客户端之后调用（避免丢一次同步）。 */
    public void clearDirty() {
        dirty = false;
    }

    /** 上次全 diff 时的 provider 知识条目数（size 闸门基准，见设计文档 §9.8）。 */
    public long knownKnowledgeSize() {
        return knownKnowledgeSize;
    }

    /** 结构版本号（append / rebuild 递增）：handler 据此重建每槽渲染数组（P-20）。 */
    public long revision() {
        return revision;
    }

    /**
     * 可见前缀最小买价（EMC 全局短路用，O(1) 读取）；0 = 无可用条目。
     * 仅在 append / 重建时增量维护，不得在 extract 热路径现算（§6.2 三件套 2 / v4.1 N-7）。
     */
    public long minBuyPrice() {
        return minBuyPrice;
    }
}
