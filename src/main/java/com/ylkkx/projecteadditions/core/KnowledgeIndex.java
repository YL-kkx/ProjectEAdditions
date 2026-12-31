package com.ylkkx.projecteadditions.core;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 全局唯一的知识快照索引（P-02，2026-12-30 实施）。
 *
 * <p><b>为什么需要按侧隔离：</b>要替换的调用点横跨两侧——服务端 {@code EmcInterfaceHandler}（insert 受理前的
 * {@code hasKnowledge}）与 {@code StageService}（补料前校验），客户端 {@code ProjectEAdditionsPlanner}
 * （候选可购买性、每套成本）与 {@code ProjectEAdditionsRedFilter}（红框豁免）。单机（集成服务器）下
 * <b>服务端线程与客户端渲染线程在同一个 JVM 里</b>，一份静态 {@code HashMap} 会被两线程同时读写。</p>
 *
 * <p><b>为什么不是 {@code ConcurrentHashMap}：</b>换并发容器只解决「结构不炸」，但「清空 + 重建」的
 * 中间态仍会被另一个线程读到——表现是「知识突然全变未知」，配方按钮闪红、接口误判不可购买。
 * 真正要守的不变量是<b>读侧永远看到完整快照</b>，所以这里只做「新快照整体替换」，绝不原地改。
 * 服务端那份用普通 {@code HashMap}（只在服务端主线程读写），客户端那份用 {@code AtomicReference}
 * 整体替换；<b>跨侧不共享任何实例</b>。</p>
 *
 * <p><b>键口径（重要，别改）：</b>key = {@code itemId << 32 | getItemDamage()}，<b>不做 damage 归零</b>。
 * 这是为了与上游 {@code IKnowledgeProvider.hasKnowledge} 的 {@code basicAreStacksEqual}（比较
 * {@code getItemDamage()}、忽略 NBT）逐位对齐：若在这里套 {@code EmcInterfaceLedger.cleanMeta()} 把可损坏
 * 物品的 damage 归零，就会把「知识里只有带损耗的那把」误判成「干净的那把也买得起」，随后被
 * {@code StageService} 的服务端复核拒绝（按钮亮、点了报错）。账本内部仍按净化后的
 * {@code (item, cleanMeta)} 判重——两套键各自服务各自口径，<b>不要合并</b>。</p>
 *
 * <p>线程归属：{@link #server} 只允许服务端主线程调用；{@link #client} 只允许客户端渲染线程调用。
 * 失效入口 {@link #invalidate(boolean)} 任何线程可调，只置位、不触碰任何表结构。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class KnowledgeIndex {

    /** 服务端 owner 表初始容量（R-01：常见服务器在线人数 10–20，取 16 起步避免两次扩容）。 */
    private static final int INITIAL_OWNER_CAPACITY = 16;

    /** 服务端：每个 owner UUID 一份快照，只在服务端主线程读写（R-01：按在线玩家数量级预分配）。 */
    private static final Map<UUID, Snapshot> SERVER = new HashMap<>(INITIAL_OWNER_CAPACITY);
    /** 客户端：整份快照整体替换，读侧永不改结构。 */
    private static final AtomicReference<Snapshot> CLIENT = new AtomicReference<>();

    private static volatile boolean serverDirty = true;
    private static volatile boolean clientDirty = true;
    /**
     * 知识版本号：服务端线程与客户端线程<b>都会</b>在 {@link #build} 里自增（单机整合服同 JVM），
     * 且被红框缓存当失效键读取，故必须是 {@link AtomicLong}——{@code volatile long} 的 {@code ++}
     * 不是原子操作（阿里手册并发规约【强制】：volatile 只保证可见性，不保证原子性）。
     *
     * <p>A-06 修复（2026-12-31）：改为 {@code AtomicLong}；同时 {@link #invalidate(boolean)} 也自增一次，
     * 使「只置 dirty、尚未重建」的窗口里缓存键立刻变化（B-05：否则学到新物品后红框不刷新）。</p>
     */
    private static final AtomicLong REVISION = new AtomicLong();

    private KnowledgeIndex() {
    }

    /** 不可变快照：构造后所有字段只读，可安全跨线程发布。 */
    public static final class Snapshot {

        private final LongOpenHashSet keys;
        private final boolean fullKnowledge;
        private final int knowledgeSize;
        private final UUID owner;

        private Snapshot(LongOpenHashSet keys, boolean fullKnowledge, int knowledgeSize, UUID owner) {
            this.keys = keys;
            this.fullKnowledge = fullKnowledge;
            this.knowledgeSize = knowledgeSize;
            this.owner = owner;
        }
    }

    /** 服务端快照（只允许服务端主线程调用）。 */
    public static Snapshot server(UUID owner, IKnowledgeProvider provider) {
        if (provider == null) {
            return null;
        }
        Snapshot current = SERVER.get(owner);
        int size = sizeOf(provider);
        boolean full = provider.hasFullKnowledge();
        if (current != null && !serverDirty && equalsOwner(current.owner, owner)
                && current.knowledgeSize == size && current.fullKnowledge == full) {
            return current;
        }
        Snapshot fresh = build(provider, owner, size, full);
        SERVER.put(owner, fresh);
        serverDirty = false;
        return fresh;
    }

    /** 客户端快照（只允许客户端渲染线程调用）。 */
    public static Snapshot client(UUID owner, IKnowledgeProvider provider) {
        if (provider == null) {
            return null;
        }
        Snapshot current = CLIENT.get();
        int size = sizeOf(provider);
        boolean full = provider.hasFullKnowledge();
        if (current != null && !clientDirty && current.knowledgeSize == size
                && current.fullKnowledge == full && equalsOwner(current.owner, owner)) {
            return current;
        }
        Snapshot fresh = build(provider, owner, size, full);
        CLIENT.set(fresh);
        clientDirty = false;
        return fresh;
    }

    /**
     * O(1) 判定：全知识直接 true；否则查 {@code LongOpenHashSet}。
     *
     * @param snapshot 可能为 null（provider 缺失），此时保守返回 false
     */
    public static boolean knows(Snapshot snapshot, ItemStack stack) {
        if (snapshot == null || stack == null || stack.isEmpty() || stack.getItem() == null) {
            return false;
        }
        return snapshot.fullKnowledge || snapshot.keys.contains(keyOf(stack));
    }

    /** 当前全局知识版本号（供上层缓存做失效键，例如红框过滤结果）。 */
    public static long revision() {
        return REVISION.get();
    }

    /**
     * 玩家下线时移除其服务端快照（B-11）：否则每个曾连过的 owner 都会在 {@code SERVER} 里留一份
     * 约 N 个 long 的快照；由 {@code StageEvents#onLogout} 调用（只允许服务端主线程）。
     *
     * @param owner 下线玩家 UUID，可为 null（忽略）
     */
    public static void evict(UUID owner) {
        if (owner == null) {
            return;
        }
        // 只删条目，不动 serverDirty：该标记是「全局失效一次」语义，置位会让其他在线玩家
        // 白付一次 O(N) 重建；而条目被删后下次 server() 自然会重建。
        SERVER.remove(owner);
    }

    /**
     * 失效入口：任何线程可调，只置位。
     *
     * @param clientSide true = 同时失效客户端快照（GUI 切换等客户端事件），false = 只失效服务端
     */
    public static void invalidate(boolean clientSide) {
        serverDirty = true;
        if (clientSide) {
            clientDirty = true;
        }
        // B-05：版本号也必须变。否则「dirty 已置位但尚未重建」的窗口里，上层以 revision 为键的缓存
        // （RedFilter）会命中旧结果——学到新物品后红框不消失，直到重开 GUI。
        REVISION.incrementAndGet();
    }

    private static Snapshot build(IKnowledgeProvider provider, UUID owner, int size, boolean full) {
        LongOpenHashSet keys = new LongOpenHashSet(Math.max(16, size));
        if (!full) {
            List<ItemStack> knowledge = provider.getKnowledge();
            if (knowledge != null) {
                for (ItemStack stack : knowledge) {
                    if (stack != null && !stack.isEmpty() && stack.getItem() != null) {
                        keys.add(keyOf(stack));
                    }
                }
            }
        }
        // 重建即视为一次知识版本变更：上层（红框缓存）以 revision 为失效键，重建后必须立刻失效。
        // R-02 只删了快照上无人读取的 revision 字段，这里的自增语义保持不变。
        REVISION.incrementAndGet();
        return new Snapshot(keys, full, size, owner);
    }

    /** 第三方 provider 可能返回 null 列表：用 -1 作哨兵，既能触发重建又不 NPE。 */
    private static int sizeOf(IKnowledgeProvider provider) {
        List<ItemStack> knowledge = provider.getKnowledge();
        return knowledge == null ? -1 : knowledge.size();
    }

    private static boolean equalsOwner(UUID left, UUID right) {
        return left == null ? right == null : left.equals(right);
    }

    static long keyOf(ItemStack stack) {
        return ((long) Item.getIdFromItem(stack.getItem()) << 32) | (stack.getItemDamage() & 0xFFFFFFFFL);
    }
}
