package com.ylkkx.projecteadditions.server;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import com.ylkkx.projecteadditions.core.EmcInterfaceService;
import com.ylkkx.projecteadditions.core.EmcPrice;
import com.ylkkx.projecteadditions.core.ItemMatch;
import com.ylkkx.projecteadditions.core.KnowledgeIndex;
import com.ylkkx.projecteadditions.core.StageRequest;
import com.ylkkx.projecteadditions.net.ProjectEAdditionsNetwork;
import com.ylkkx.projecteadditions.net.PacketStage;
import com.ylkkx.projecteadditions.net.PacketStageAck;
import moze_intel.projecte.api.ProjectEAPI;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import moze_intel.projecte.utils.EMCHelper;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 补料与结算的服务端事务：受理判定、扣款、入包、ACK 回执与账本生命周期。
 *
 * <p><b>线程归属（R-08，2026-12-31）</b>：{@link #ACTIVE}、{@link #REQUEST_IDS}、{@link #currentTick}
 * 三个 static 可变状态<b>只允许服务端主线程</b>读写——入口要么来自 {@code ServerTickEvent}
 * （{@code StageEvents#onServerTick} → {@link #tick()}），要么来自网络 handler 的
 * {@code ctx.getServerHandler().player.mcServer.addScheduledTask(...)}（{@link #stage} / {@link #requestSettle}）。
 * 因此 {@code currentTick} 刻意不加 {@code volatile}、集合也不做同步；若将来新增跨线程入口，
 * 必须先把这里改成 {@code AtomicLong} / 并发集合并复查 {@link #tick()} 的「先快照后结算」结构。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class StageService {

    /** P-16：魔法值常量化。requestId 去重缓存的容量（LRU，超过即淘汰最旧）。 */
    private static final int MAX_REQUEST_IDS_CACHE = 256;
    /** requestId 长度上限（客户端 UUID 为 36，留足余量）。 */
    private static final int MAX_REQUEST_ID_LENGTH = 64;

    // S-03：lang key 常量化（原来 8 处字符串字面量散落在判定分支里，改文案必须逐处搜）。
    private static final String REASON_DISABLED = "projecteadditions.reason.disabled";
    private static final String REASON_DUPLICATE = "projecteadditions.reason.duplicate";
    private static final String REASON_BUSY = "projecteadditions.reason.busy";
    private static final String REASON_FAILED = "projecteadditions.reason.failed";
    private static final String REASON_NO_KNOWLEDGE = "projecteadditions.reason.no_knowledge";
    private static final String REASON_INSUFFICIENT_EMC = "projecteadditions.reason.insufficient_emc";
    private static final String REASON_NO_SPACE = "projecteadditions.reason.no_space";

    /** R-01：按在线玩家数量级预分配，避免首次插入即扩容。 */
    private static final Map<UUID, Ledger> ACTIVE = new HashMap<>(16);
    private static final Map<String, Boolean> REQUEST_IDS =
            new LinkedHashMap<String, Boolean>(MAX_REQUEST_IDS_CACHE, 0.75F, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_REQUEST_IDS_CACHE;
                }
            };

    private static long currentTick;

    private StageService() {
    }

    /**
     * 补料受理入口（事务编排）。
     *
     * <p><b>保守档重构（2026-12-31）</b>：原 124 行单方法按三段职责拆为
     * {@link #validateRequest} → {@link #priceAndSplit} → {@link #commitStage}，
     * <b>行为零变更</b>：六个 deny 分支的先后顺序、理由码、日志、事务语义与原实现逐行等价。
     * 唯一的"位置搬动"是 {@code provider} 取值与 null 判定仍留在本编排方法内，且仍位于
     * 六道校验<b>之后</b>（原实现即如此）。</p>
     *
     * @param player 发起玩家（服务端主线程）
     * @param packet 客户端 {@code PacketStage}
     */
    public static void stage(EntityPlayerMP player, PacketStage packet) {
        if (!validateRequest(player, packet)) {
            return;
        }
        IKnowledgeProvider provider = player.getCapability(ProjectEAPI.KNOWLEDGE_CAPABILITY, null);
        if (provider == null) {
            deny(player, packet.requestId, REASON_NO_KNOWLEDGE);
            return;
        }
        StagingPlan plan = priceAndSplit(player, packet, provider);
        if (plan == null) {
            return;
        }
        commitStage(player, packet.requestId, provider, plan);
    }

    /**
     * 第一段：前置校验（6 个 deny 分支，顺序与理由码是外部契约，不得调整）。
     *
     * <p>顺序：总开关 → requestId 合法性 → 该玩家已有账本(busy) → requestId 去重 →
     * 打开的容器/窗口一致性 → entries 合法性。注意 {@link #acquire} 的去重登记在本段内完成，
     * 且必须在 busy 判定<b>之后</b>、容器判定<b>之前</b>——与原实现保持一致。</p>
     *
     * @return {@code true} 表示六道校验全部通过，可继续计价；{@code false} 表示已向客户端发出 deny
     */
    private static boolean validateRequest(EntityPlayerMP player, PacketStage packet) {
        String requestId = packet.requestId;
        if (!ProjectEAdditionsConfig.enabled) {
            deny(player, requestId, REASON_DISABLED);
            return false;
        }
        if (requestId == null || requestId.isEmpty() || requestId.length() > MAX_REQUEST_ID_LENGTH) {
            deny(player, requestId, REASON_DUPLICATE);
            return false;
        }
        if (ACTIVE.containsKey(player.getUniqueID())) {
            deny(player, requestId, REASON_BUSY);
            return false;
        }
        if (!acquire(player.getUniqueID(), requestId)) {
            deny(player, requestId, REASON_DUPLICATE);
            return false;
        }
        if (player.openContainer == null || player.openContainer.windowId != packet.windowId) {
            deny(player, requestId, REASON_FAILED);
            return false;
        }
        if (packet.entries == null || packet.entries.isEmpty()
                || packet.entries.size() > PacketStage.MAX_ENTRIES) {
            deny(player, requestId, REASON_FAILED);
            return false;
        }
        return true;
    }

    /**
     * 第二段：计价与拆槽。逐条目做「知识校验 → 单价 → 溢出防护 → maxItems/maxEmc 上限 → 拆槽」，
     * 任一分支不通过即发 deny 并返回 {@code null}（此时未扣款、未写背包，天然无副作用）。
     *
     * @param provider 知识能力（由 {@link #stage} 统一取得后传入，避免重复 capability 查找）
     * @return 通过后的暂存计划；{@code null} 表示已 deny
     */
    private static StagingPlan priceAndSplit(EntityPlayerMP player, PacketStage packet,
                                             IKnowledgeProvider provider) {
        String requestId = packet.requestId;
        // P-02：一次建快照，之后每个条目的 hasKnowledge 都是 O(1)（原来每条 O(N) 线性扫）。
        KnowledgeIndex.Snapshot knowledge = KnowledgeIndex.server(player.getUniqueID(), provider);

        // P-10：两个平行列表——stagedStacks 是要写进背包的真实栈，stagedSlots 是要回给客户端的瘦身描述。
        // R-01：上界已知（每 entry 至少拆 1 槽，最多 entries.size() 槽），按此预分配。
        int slotBudget = packet.entries.size();
        List<ItemStack> stagedStacks = new ArrayList<>(slotBudget);
        List<PacketStageAck.Slot> stagedSlots = new ArrayList<>(slotBudget);
        Set<Integer> reservedSlots = new HashSet<>(slotBudget * 2);
        long totalCost = 0L;
        int totalItems = 0;
        for (int entryIndex = 0; entryIndex < packet.entries.size(); entryIndex++) {
            StageRequest.Entry entry = packet.entries.get(entryIndex);
            if (entry == null || entry.count <= 0) {
                deny(player, requestId, REASON_FAILED);
                return null;
            }
            // R-03 修复（2026-12-31）：件数上限改用前置比较，不再靠 Math.addExact 抛异常做流程控制
            // （阿里手册控制语句/异常规约：异常不用于流程控制）。
            if (entry.count > ProjectEAdditionsConfig.maxItemsPerClick - totalItems) {
                deny(player, requestId, REASON_FAILED);
                return null;
            }
            totalItems += entry.count;
            ItemStack single = ItemMatch.single(entry.stack);
            if (single == null || !KnowledgeIndex.knows(knowledge, single)) {
                deny(player, requestId, REASON_NO_KNOWLEDGE);
                return null;
            }
            long unitPrice = EMCHelper.getEmcValue(single);
            if (unitPrice <= 0L) {
                deny(player, requestId, REASON_NO_KNOWLEDGE);
                return null;
            }
            long unitCost;
            try {
                unitCost = EmcPrice.cost(unitPrice, entry.count);
            } catch (ArithmeticException overflow) {
                // 单价 × 件数溢出属于「请求非法」，不是「余额不足」，理由码必须区分（R-03 语义修正）。
                ProjectEAdditionsMod.LOGGER.warn("ProjectE Additions staging rejected: price overflow for {}",
                        EmcInterfaceService.maskedOwner(player.getUniqueID()));
                deny(player, requestId, REASON_FAILED);
                return null;
            }
            if (unitCost > ProjectEAdditionsConfig.maxEmcPerClick - totalCost) {
                deny(player, requestId, REASON_INSUFFICIENT_EMC);
                return null;
            }
            totalCost += unitCost;

            int remaining = entry.count;
            while (remaining > 0) {
                int inventorySlot = findEmptySlot(player, reservedSlots);
                if (inventorySlot < 0) {
                    deny(player, requestId, REASON_NO_SPACE);
                    return null;
                }
                int amount = Math.min(remaining, Math.max(1, single.getMaxStackSize()));
                ItemStack staged = single.copy();
                staged.setCount(amount);
                stagedStacks.add(staged);
                // I-3 顺序契约：entryIndex 显式回传，客户端据此复原 stack，不依赖隐式的 entries 顺序。
                stagedSlots.add(new PacketStageAck.Slot(inventorySlot, entryIndex, amount));
                reservedSlots.add(inventorySlot);
                remaining -= amount;
            }
        }
        return new StagingPlan(stagedStacks, stagedSlots, totalCost);
    }

    /**
     * 第三段：提交。余额终检 → 扣款 + 写背包（同一 try，异常时精确回滚退槽/退 EMC/推 8B 数值包）→
     * 建账本 → 记账分板 → 下发 ACK。
     *
     * <p>回滚语义（不得改动）：先按 {@code stagedSlots} 把刚写入的槽位清空（槽位此前必为空、且已
     * {@code reservedSlots} 占位，故清空是精确还原），再 {@code setEmc(oldEmc)}，再推数值包。</p>
     *
     * @param requestId 客户端请求 id（用于 ACK 与账本）
     * @param provider  知识能力（写路径，已在编排方法内严格取得）
     * @param plan      {@link #priceAndSplit} 的产物
     */
    private static void commitStage(EntityPlayerMP player, String requestId,
                                    IKnowledgeProvider provider, StagingPlan plan) {
        final long oldEmc = provider.getEmc();
        if (plan.totalCost <= 0L || oldEmc < plan.totalCost) {
            deny(player, requestId, REASON_INSUFFICIENT_EMC);
            return;
        }

        try {
            provider.setEmc(oldEmc - plan.totalCost);
            for (int i = 0; i < plan.stacks.size(); i++) {
                player.inventory.setInventorySlotContents(plan.slots.get(i).inventorySlot, plan.stacks.get(i));
            }
        } catch (RuntimeException e) {
            for (PacketStageAck.Slot slot : plan.slots) {
                player.inventory.setInventorySlotContents(slot.inventorySlot, ItemStack.EMPTY);
            }
            provider.setEmc(oldEmc);
            // B-01 修复（2026-12-31）：这条路径不产生新知识，EMC 回滚只需要数值包。
            EmcInterfaceService.pushEmc(player, oldEmc);
            ProjectEAdditionsMod.LOGGER.warn("Could not stage ProjectE items; rolled back", e);
            deny(player, requestId, REASON_FAILED);
            return;
        }

        Ledger ledger = new Ledger(requestId, currentTick);
        ACTIVE.put(player.getUniqueID(), ledger);
        // B-01 修复（2026-12-31）：P-01/P-26 要求「全量知识包彻底停发，EMC 值只走 8 字节 PacketEmcSync」。
        // 本路径知识集合未变化（stage 前已判定 knows），故只发数值包 + 刷新记分板。
        EmcInterfaceService.pushEmc(player, provider.getEmc());
        player.inventory.markDirty();
        flushContainer(player);

        // F-14 时序硬约束：stagedSlots 只含不可变原语，可以直接复用（不再有重复 copy）。
        // 若今后把栈数据重新塞回 ACK，必须保证 toBytes 发生在任何后续 mutate 之前。
        ProjectEAdditionsNetwork.CHANNEL.sendTo(new PacketStageAck(requestId, true, "", plan.slots), player);
    }

    /**
     * 计价与拆槽的中间产物（纯数据，不持有 provider / 不改任何外部状态）。
     *
     * <p>保守档重构新增：只用于把 {@link #priceAndSplit} 的产出交给 {@link #commitStage}，
     * 避免用 3 个平行出参或可变静态字段传值。</p>
     */
    private static final class StagingPlan {

        /** 待写入背包的真实栈，与 {@link #slots} 按下标一一对应。 */
        private final List<ItemStack> stacks;
        /** 回给客户端的瘦身描述（{@code (inventorySlot, entryIndex, count)}）。 */
        private final List<PacketStageAck.Slot> slots;
        /** 本次请求总价。 */
        private final long totalCost;

        private StagingPlan(List<ItemStack> stacks, List<PacketStageAck.Slot> slots, long totalCost) {
            this.stacks = stacks;
            this.slots = slots;
            this.totalCost = totalCost;
        }
    }

    public static void requestSettle(EntityPlayerMP player, String requestId) {
        Ledger ledger = ACTIVE.get(player.getUniqueID());
        if (ledger != null && ledger.requestId.equals(requestId) && ledger.settleAtTick < 0L) {
            ledger.settleAtTick = currentTick + ProjectEAdditionsConfig.settleDelayTicks;
        }
    }

    /**
     * 每 tick 结算调度。
     *
     * <p>P-12（2026-12-30）：先判空提前退出——99% 的 tick 根本没有待结算账本，因此<b>只在真的有
     * 待结算项时</b>才分配一次 {@code due} 列表。</p>
     *
     * <p><b>M-01 修复（2026-12-31）</b>：原实现在 {@code ACTIVE.entrySet()} 上直接迭代，而
     * {@link #settle} 内部会 {@code ACTIVE.remove(...)}（结构性修改 → {@code modCount++}），
     * 同一 tick 只要有两个账本进入结算，第二次 {@code hasNext()} 就抛
     * {@code ConcurrentModificationException}（阿里手册集合处理【强制】：不要在 foreach 里 remove）。
     * 现在改为「只读迭代收集 key → 循环外逐个结算」，迭代与修改彻底分离。</p>
     */
    public static void tick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        currentTick++;
        if (ACTIVE.isEmpty()) {
            return;
        }
        List<UUID> due = null;
        for (Map.Entry<UUID, Ledger> entry : ACTIVE.entrySet()) {
            Ledger ledger = entry.getValue();
            if (ledger == null) {
                continue;
            }
            boolean requested = ledger.settleAtTick >= 0L && currentTick >= ledger.settleAtTick;
            boolean expired = currentTick - ledger.createdTick >= ProjectEAdditionsConfig.ledgerTtlTicks;
            if (!requested && !expired) {
                continue;
            }
            if (due == null) {
                due = new ArrayList<>(2);
            }
            due.add(entry.getKey());
        }
        if (due == null) {
            return;
        }
        for (UUID playerId : due) {
            Ledger ledger = ACTIVE.get(playerId);
            if (ledger == null) {
                continue;
            }
            EntityPlayerMP player = server.getPlayerList().getPlayerByUUID(playerId);
            if (player == null) {
                // 玩家不在线：账本留到 TTL 过期后再结算（保持原有语义）。
                continue;
            }
            try {
                settle(player, ledger);
            } catch (RuntimeException e) {
                // R-04：只兜 RuntimeException，不吞 Error（OutOfMemory 等应上抛，不能假装结算成功）。
                ACTIVE.remove(playerId, ledger);
                ProjectEAdditionsMod.LOGGER.error("ProjectE Additions settlement failed; ledger dropped", e);
            }
        }
    }

    public static void settleImmediately(EntityPlayerMP player) {
        Ledger ledger = ACTIVE.get(player.getUniqueID());
        if (ledger != null) {
            settle(player, ledger);
        }
    }

    /**
     * 结算只负责释放账本。
     * 取消"买了但没被合成消耗就退款"（用户拍板）：扣款成功且材料已放入玩家背包后，这些材料即归玩家所有，
     * 后续合成消耗多少、剩下多少一律不退 EMC，由玩家自行处置。
     * 未扣款 / 扣款后异常的情况在 stage() 内同步还原 EMC，不依赖这里。
     */
    private static void settle(EntityPlayerMP player, Ledger ledger) {
        if (!ACTIVE.remove(player.getUniqueID(), ledger)) {
            return;
        }
        IKnowledgeProvider provider = player.getCapability(ProjectEAPI.KNOWLEDGE_CAPABILITY, null);
        if (provider != null) {
            // 扣款已在 stage() 完成，这里只把权威数值推给客户端（B-01：EMC 只走 8 字节包）。
            EmcInterfaceService.pushEmc(player, provider.getEmc());
        }
        player.inventory.markDirty();
        flushContainer(player);
    }

    /**
     * 容器变更下发（M-03）：{@code openContainer} 在登出/关屏路径可能为 null，
     * 原实现直接 {@code player.openContainer.detectAndSendChanges()} 属级联 NPE 风险，
     * 且 {@link #stage} 里已判过空、{@link #settle} 里没判——口径必须统一。
     */
    private static void flushContainer(EntityPlayerMP player) {
        if (player.openContainer != null) {
            player.openContainer.detectAndSendChanges();
        }
    }

    private static int findEmptySlot(EntityPlayerMP player, Set<Integer> reserved) {
        for (int i = 0; i < player.inventory.mainInventory.size(); i++) {
            ItemStack stack = player.inventory.mainInventory.get(i);
            if (!reserved.contains(i) && (stack == null || stack.isEmpty())) {
                return i;
            }
        }
        return -1;
    }

    private static boolean acquire(UUID playerId, String requestId) {
        String key = playerId.toString() + ':' + requestId;
        if (REQUEST_IDS.containsKey(key)) {
            return false;
        }
        REQUEST_IDS.put(key, Boolean.TRUE);
        return true;
    }

    private static void deny(EntityPlayerMP player, String requestId, String reason) {
        String safeId = requestId == null ? "" : requestId;
        ProjectEAdditionsNetwork.CHANNEL.sendTo(new PacketStageAck(safeId, false, reason,
                Collections.emptyList()), player);
    }

    private static final class Ledger {
        private final String requestId;
        private final long createdTick;
        private long settleAtTick = -1L;

        private Ledger(String requestId, long createdTick) {
            this.requestId = requestId;
            this.createdTick = createdTick;
        }
    }
}
