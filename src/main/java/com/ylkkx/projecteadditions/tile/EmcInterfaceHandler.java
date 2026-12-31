package com.ylkkx.projecteadditions.tile;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import com.ylkkx.projecteadditions.core.EmcInterfaceLedger;
import com.ylkkx.projecteadditions.core.EmcInterfaceService;
import com.ylkkx.projecteadditions.core.EmcPrice;
import com.ylkkx.projecteadditions.core.KnowledgeIndex;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 接口对外交易面（IItemHandler）。
 *
 * <p>槽位协议：slot0 = 唯一卖入口（insert 受理 / extract 恒空）；slot≥1 = 知识槽（只出）。</p>
 *
 * <p>硬规约：受理判定由同一无副作用纯函数一次算出，simulate 只控制副作用提交（否则漏斗空槽分支
 * 丢弃返回值会导致物品蒸发）；账本重建只在 slot==0 且 simulate==false 的 insert、与
 * simulate==false 的 extract 上执行。</p>
 *
 * <p><b>线程归属（R-12）</b>：本类的可变缓存（{@code renderCache} / {@code slotCountCache} /
 * {@code cacheEpoch} / {@code emcEpoch} / {@code emcValueCached}）<b>只允许服务端主线程</b>读写。
 * 客户端侧所有入口（{@code getSlots} / {@code getStackInSlot} / {@code insertItem} /
 * {@code extractItem}）都有 {@code world.isRemote} 守卫，返回空视图且不触碰缓存；
 * 因此这里刻意不加锁——任何跨线程调用都是 bug，必须靠本注释约束而不是靠 {@code synchronized} 掩盖。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public class EmcInterfaceHandler implements IItemHandler {

    /** 客户端/未上世界时的占位槽数：恒 1（F-05：原内联的 {@code return 1}）。 */
    private static final int CLIENT_PLACEHOLDER_SLOTS = 1;

    private final TileEntityEmcInterface te;
    private final EmcInterfaceLedger ledger;

    /**
     * P-20（2026-12-30 实施）：每槽常驻渲染栈 + 数量数组，杜绝「每槽 new ItemStack」。
     *
     * <p>P-08 联动：这些对象只在本 handler 内被改 count（**不再就地改账本共享原型**），
     * 对外一律 {@code copy()} 返回，调用方拿到的永远是独立栈。数组长度与
     * {@code ledger} 的结构版本绑定：{@code revision} 或 {@code size} 变化即整组重建。</p>
     */
    private ItemStack[] renderCache;
    private int[] renderCount;
    private int renderSize;
    private long renderRevision = Long.MIN_VALUE;

    /**
     * P-19（2026-12-30 实施）：「每槽可买数量」缓存 + 全局预算门。
     *
     * <p>{@code cacheEpoch} 初值必须 {@code -1}（数组默认 0 会与 epoch=0 巧合同槽命中，§P-19 第三轮 G-4）；
     * {@code emcEpoch} 只在「这一 tick 取到的 EMC 与上次不同」时自增，<b>从不清数组</b>。
     * {@code (int)} 截断是有意的位宽取舍：回绕时只会产生一次陈旧报价，下一次 EMC 变化即自愈。</p>
     */
    private int[] slotCountCache;
    private int[] cacheEpoch;
    private long emcEpoch;
    private long lastSeenEmc = -1L;
    private long emcWorldTime = Long.MIN_VALUE;
    private long emcValueCached;

    public EmcInterfaceHandler(TileEntityEmcInterface te) {
        this.te = te;
        this.ledger = te.getLedger();
    }

    @Override
    public int getSlots() {
        World world = te.getWorld();
        if (world == null || world.isRemote) {
            // 客户端守卫：一律空账本视图，绝不触碰 provider。
            return CLIENT_PLACEHOLDER_SLOTS;
        }
        te.checkMismatchWindow();
        return CLIENT_PLACEHOLDER_SLOTS + visibleCount();
    }

    /** 账本可见知识槽数（listCap<=0 = 不限）。超出部分不经容器交易。 */
    private int visibleCount() {
        int known = ledger.size();
        int cap = ProjectEAdditionsConfig.emcInterfaceListCap;
        return cap <= 0 ? known : Math.min(known, cap);
    }

    @Nonnull
    @Override
    public ItemStack getStackInSlot(int slot) {
        World world = te.getWorld();
        if (world == null || world.isRemote || slot <= 0) {
            return ItemStack.EMPTY;
        }
        ensureRenderCache();
        int index = slot - 1;
        if (index < 0 || index >= renderSize || index >= visibleCount()) {
            return ItemStack.EMPTY;
        }
        IKnowledgeProvider provider = te.getProviderReadOnly();
        if (provider == null) {
            // provider 为 null（未绑定/离线/服务未启动）时不得现算数量。
            return ItemStack.EMPTY;
        }
        // 数量懒显示：P-19 的 available() 内含「全局预算门 + epoch 缓存」。
        int count = available(slot, provider);
        // P-08：只在**本 handler 私有的**渲染栈上改 count，再 copy 出去。
        ItemStack view = renderCache[index];
        if (renderCount[index] != count) {
            view.setCount(count);
            renderCount[index] = count;
        }
        return view.copy();
    }

    @Nonnull
    @Override
    public ItemStack insertItem(int slot, @Nonnull ItemStack stack, boolean simulate) {
        if (slot != 0 || stack.isEmpty()) {
            return stack;
        }
        World world = te.getWorld();
        if (world == null || world.isRemote) {
            return stack;
        }
        if (ProjectEAdditionsConfig.emcInterfaceOwnerOnly
                || !ProjectEAdditionsConfig.emcInterfaceEnabled
                || !ProjectEAdditionsConfig.emcInterfaceAllowSellIn) {
            return stack;
        }
        UUID owner = te.getOwnerUUID();
        if (owner == null) {
            return stack;
        }
        IKnowledgeProvider provider = EmcInterfaceService.getProvider(owner);
        if (provider == null) {
            // 所有者离线 = 拒绝一切交易。
            return stack;
        }
        // 第一类零价（未注册/无 EMC 值）一律拒收。
        if (!EmcInterfaceService.hasEmc(stack)) {
            return stack;
        }
        long sellPrice = EmcInterfaceService.sellPrice(stack);
        // 第二类零价（EMC>0 但差价截断为 0）走配置键。
        if (sellPrice <= 0L && !ProjectEAdditionsConfig.emcInterfaceAcceptZeroSell) {
            return stack;
        }
        if (!EmcInterfaceService.passesFilter(stack, te.getMode())) {
            return stack;
        }
        long cost;
        try {
            cost = EmcPrice.cost(sellPrice, stack.getCount());
        } catch (RuntimeException e) {
            ProjectEAdditionsMod.LOGGER.warn("EMC interface: insert rejected, price overflow", e);
            return stack;
        }
        if (simulate) {
            return ItemStack.EMPTY;
        }

        // 重建执行点：slot==0 且 simulate==false。
        te.ensureLedger(provider);
        te.ensureLedgerBuilt(provider);

        // P-02 第 5 个调用点（2026-12-31 补）：与 StageService 同款快照，O(1) 判知识。
        // 快照构建是 O(N)，因此只在写路径（simulate==false、已过建账）执行，不进 simulate 热路径。
        KnowledgeIndex.Snapshot knowledge = KnowledgeIndex.server(owner, provider);
        boolean learnNeeded = ProjectEAdditionsConfig.emcInterfaceAutoLearn
                && !ledger.contains(stack)
                && !KnowledgeIndex.knows(knowledge, stack);
        boolean learned = false;
        try {
            if (learnNeeded) {
                if (!EmcInterfaceService.depositAndLearn(provider, stack, owner)) {
                    return stack;
                }
                learned = true;
            } else if (!EmcInterfaceService.deposit(provider, cost, owner)) {
                return stack;
            }
        } catch (RuntimeException e) {
            ProjectEAdditionsMod.LOGGER.warn("EMC interface: insert failed, rolled back", e);
            return stack;
        }
        ledger.append(stack, learned);
        te.markEmcChanged();
        te.syncIfDue(provider);
        te.syncEmcIfDue(provider);
        return ItemStack.EMPTY;
    }

    @Nonnull
    @Override
    public ItemStack extractItem(int slot, int amount, boolean simulate) {
        if (slot <= 0 || amount <= 0) {
            return ItemStack.EMPTY;
        }
        World world = te.getWorld();
        if (world == null || world.isRemote) {
            return ItemStack.EMPTY;
        }
        if (ProjectEAdditionsConfig.emcInterfaceOwnerOnly
                || !ProjectEAdditionsConfig.emcInterfaceEnabled
                || !ProjectEAdditionsConfig.emcInterfaceAllowBuyOut) {
            return ItemStack.EMPTY;
        }
        // P-27（2026-12-30 实施）：复用 TE 的 provider 缓存，而不是每槽一次
        // EmcInterfaceService.getProvider → PlayerList.getPlayerByUUID。漏斗/AE2 每 tick 逐槽调用本方法，
        // 旧写法把「一次 UUID 粗查」放大成 S 次；缓存随 owner 变更 / 区块卸载 / 玩家登录态变化失效。
        //
        // B-02 / M-09（2026-12-31 修复，F-10 写路径铁律）：上面的缓存**只用于读**（数量计算/展示）。
        // 真实扣款（simulate==false）必须严格解析 provider——缓存实例在玩家重登后会指向已被丢弃的
        // capability，扣款自证一致却不会落进存档，属「吞噬货币」路径。
        UUID owner = te.getOwnerUUID();
        if (owner == null) {
            return ItemStack.EMPTY;
        }
        IKnowledgeProvider provider = te.getProviderReadOnly();
        if (provider == null) {
            return ItemStack.EMPTY;
        }
        if (!simulate) {
            // 重建执行点：仅 simulate==false 的 extract，且必须用严格解析出的写 provider。
            provider = EmcInterfaceService.getProvider(owner);
            if (provider == null) {
                // 所有者这一刻不在线 = 拒绝交易（与 P-27 的「离线拒绝」口径一致）。
                return ItemStack.EMPTY;
            }
            te.ensureLedger(provider);
            te.ensureLedgerBuilt(provider);
        }
        ensureRenderCache();
        int index = slot - 1;
        if (index < 0 || index >= renderSize || index >= visibleCount()) {
            return ItemStack.EMPTY;
        }
        EmcInterfaceLedger.ItemInfo info = ledger.getItems().get(index);
        long unitPrice = info.getBuyPrice();
        if (unitPrice <= 0L) {
            return ItemStack.EMPTY;
        }
        // P-19：全局预算门在 available() 内部、取 items 之前；数量只由 emc / price 决定，门不参与计算。
        long affordable = available(slot, provider);
        if (affordable <= 0L) {
            return ItemStack.EMPTY;
        }
        long maxStack = info.getPrototype().getMaxStackSize();
        int count = (int) Math.min(Math.min((long) amount, affordable), maxStack);
        if (count <= 0) {
            return ItemStack.EMPTY;
        }
        long cost;
        try {
            cost = EmcPrice.cost(unitPrice, count);
        } catch (RuntimeException e) {
            ProjectEAdditionsMod.LOGGER.warn("EMC interface: extract rejected, price overflow", e);
            return ItemStack.EMPTY;
        }
        // P-20：simulate 与真实抽取共用同一份 renderCache，语义都是「本槽有多少货」，不返回 EMPTY。
        ItemStack result = renderCache[index].copy();
        result.setCount(count);
        if (simulate) {
            return result;
        }
        if (!EmcInterfaceService.withdraw(provider, cost, owner)) {
            return ItemStack.EMPTY;
        }
        te.markEmcChanged();
        te.syncIfDue(provider);
        te.syncEmcIfDue(provider);
        return result;
    }


    /** 按账本结构版本对齐每槽渲染栈（O(N) 仅在 append/rebuild 后发生一次）。 */
    private void ensureRenderCache() {
        long revision = ledger.revision();
        int size = ledger.size();
        if (renderCache != null && renderRevision == revision && renderSize == size) {
            return;
        }
        List<EmcInterfaceLedger.ItemInfo> items = ledger.getItems();
        ItemStack[] cache = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            ItemStack prototype = items.get(i).getPrototype();
            ItemStack copy = prototype.copy();
            copy.setCount(1);
            cache[i] = copy;
        }
        renderCache = cache;
        renderCount = new int[size];
        // P-19：容量/结构变化后缓存作废；cacheEpoch 必须以 -1 填充（0 会与 epoch 初值巧合同槽命中）。
        slotCountCache = new int[size];
        cacheEpoch = new int[size];
        Arrays.fill(cacheEpoch, -1);
        renderSize = size;
        renderRevision = revision;
    }

    /**
     * 该槽「此刻最多能买几件」（P-19）。
     *
     * <p>顺序是硬约束：先取 EMC（每 tick 只查一次 provider）、再判全局门、再看越界、最后才碰价格表。
     * 全局门只表示「一个都买不起」，<b>不参与数量计算</b>（否则 {@code emc - minPrice} 会系统性少算，F-2）。</p>
     *
     * @param slot     1 基槽位（slot 0 = 卖入口，恒返回 0）
     * @param provider 非空（调用方已判）
     */
    private int available(int slot, IKnowledgeProvider provider) {
        long emc = cachedEmc(provider);
        if (lastSeenEmc != emc) {
            lastSeenEmc = emc;
            emcEpoch++;
        }
        long minPrice = ledger.minBuyPrice();
        if (minPrice > 0L && emc < minPrice) {
            return 0;
        }
        if (slot <= 0 || slot > renderSize) {
            // S-4：方法自带越界保护，不依赖调用点。
            return 0;
        }
        int index = slot - 1;
        if (cacheEpoch[index] == (int) emcEpoch) {
            return slotCountCache[index];
        }
        long price = ledger.buyPriceAt(index);
        if (price <= 0L) {
            return 0;
        }
        int count = (int) Math.min(emc / price, (long) ProjectEAdditionsConfig.emcInterfaceItemCountCap);
        slotCountCache[index] = count;
        cacheEpoch[index] = (int) emcEpoch;
        return count;
    }

    /** 每 tick 只向 provider 要一次 EMC（P-19 配套③：不缓存每槽结果之外的任何东西）。 */
    private long cachedEmc(IKnowledgeProvider provider) {
        World world = te.getWorld();
        long now = world == null ? 0L : world.getTotalWorldTime();
        if (now != emcWorldTime) {
            emcWorldTime = now;
            emcValueCached = provider.getEmc();
        }
        return emcValueCached;
    }

    /**
     * 作废「每 tick 一次的 EMC 快照」（R-12）。
     *
     * <p>provider 实例换了（owner 变更 / 区块卸载 / 玩家登录态变化）之后，旧快照属于旧 capability，
     * 不清就会在新 provider 的第一帧报出上一个玩家的余额。由
     * {@code TileEntityEmcInterface#invalidateProviderCache()} 统一调用。</p>
     */
    void dropEmcCache() {
        emcWorldTime = Long.MIN_VALUE;
        emcValueCached = 0L;
        lastSeenEmc = -1L;
        emcEpoch++;
    }

    @Override
    public int getSlotLimit(int slot) {
        return ProjectEAdditionsConfig.emcInterfaceItemCountCap;
    }

    @Override
    public boolean isItemValid(int slot, @Nonnull ItemStack stack) {
        // 仅卖入口可插入；知识槽不可插入（漏斗占位判定走 canItemStacksStack，本方法是管道/自动化判定方）。
        // R-07（2026-12-31）：把总开关与「允许卖入」并入本判定，否则本方法对自动化工具宣称可插入、
        // 而 insertItem 会整体拒收，形成「说能插、实际全拒」的语义不一致。
        // ownerOnly 依赖 owner 在线，属交易期判定，不放进本方法。
        return slot == 0
                && ProjectEAdditionsConfig.emcInterfaceEnabled
                && ProjectEAdditionsConfig.emcInterfaceAllowSellIn;
    }
}
