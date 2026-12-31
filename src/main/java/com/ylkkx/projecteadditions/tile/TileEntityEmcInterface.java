package com.ylkkx.projecteadditions.tile;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.block.BlockEmcInterface;
import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import com.ylkkx.projecteadditions.core.EmcInterfaceLedger;
import com.ylkkx.projecteadditions.core.EmcInterfaceService;
import com.ylkkx.projecteadditions.core.NbtMode;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.items.CapabilityItemHandler;

import java.util.List;
import java.util.UUID;

/**
 * EMC 接口的 TileEntity。
 * 唯一持久化信息 = 所有者 UUID（模式存 BlockState，账本不落盘，每次加载按知识重建）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public class TileEntityEmcInterface extends TileEntity {

    private static final String NBT_OWNER = "OwnerUUID";
    /** 每 8 个失配窗口（约 1600 tick）强制一次全 diff，兜底「同尺寸换项」。 */
    private static final int FORCE_FULL_DIFF_WINDOWS = 8;
    /** P-16：EMC 轻量包的统一节流间隔（20 tick ≈ 1 s）。 */
    private static final long EMC_SYNC_INTERVAL_TICKS = 20L;

    private UUID owner;

    private final EmcInterfaceLedger ledger = new EmcInterfaceLedger();
    private final EmcInterfaceHandler handler = new EmcInterfaceHandler(this);

    private IKnowledgeProvider cachedProvider;
    /**
     * M-09（2026-12-31）：缓存 provider 所属的 capability 代际号。
     * 玩家下线/重登会重建 {@code EntityPlayerMP} 与其 capability，旧实例上的 EMC 写入不会跟随存档，
     * 因此只比一个 volatile long 就能让缓存立刻失效（见 {@link EmcInterfaceService#providerEpoch()}）。
     */
    private long cachedProviderEpoch = Long.MIN_VALUE;
    private long lastMismatchCheck;
    private int mismatchWindows;
    private boolean pendingRebuild;
    /** P-18：全量知识包与 EMC 轻量包合并成一个调度器，只留一个「下次允许同步」的时刻。 */
    private long nextSyncTick;
    private boolean emcDirty;
    private boolean ledgerBuilt;

    @Override
    public void readFromNBT(NBTTagCompound compound) {
        super.readFromNBT(compound);
        owner = null;
        if (compound.hasKey(NBT_OWNER)) {
            String raw = compound.getString(NBT_OWNER);
            try {
                owner = UUID.fromString(raw);
            } catch (IllegalArgumentException e) {
                // F-01（2026-12-31）：存档里的 OwnerUUID 损坏必须留痕，否则接口静默变「未绑定」，
                // 玩家与日志都无线索（阿里手册异常日志规约：异常不得吞掉）。
                owner = null;
                ProjectEAdditionsMod.LOGGER.warn(
                        "ProjectE Additions: invalid OwnerUUID '{}' on EMC interface at {}, interface left unbound",
                        raw, getPos(), e);
            }
        }
    }

    @Override
    public NBTTagCompound writeToNBT(NBTTagCompound compound) {
        super.writeToNBT(compound);
        if (owner != null) {
            compound.setString(NBT_OWNER, owner.toString());
        }
        return compound;
    }

    /**
     * P-05（2026-12-30 实施）：<b>不再在 onLoad 建账</b>。
     *
     * <p>旧实现每次区块加载就 {@code ledger.syncWith(provider)}：N 次 {@code ItemStack.copy()} +
     * 2N 次 {@code EMCHelper}（每次都 {@code new SimpleStack}），E 台接口同时加载就是 E × 这份开销，
     * 体感是「区块加载瞬间顿一下」。账本改为纯懒建，入口见 {@link #checkMismatchWindow()} 与
     * {@code getCapability}。</p>
     *
     * <p><b>功能对等（B-3）：</b>删掉 onLoad 建账后，必须存在一条「不交易也能建账」的钩子——
     * 否则「区块在主人离线时加载 → 主人上线 → 尚未交易」窗口里 {@code getSlots()} 只会返回 1，
     * AE2 / 漏斗看不到任何知识槽（功能回退）。这个钩子就是 {@code checkMismatchWindow()} 开头的懒建。</p>
     */
    @Override
    public void onLoad() {
        // 客户端绝不触碰 provider（直取链依赖服务端 PlayerList）。
        World world = getWorld();
        if (world == null || world.isRemote) {
            return;
        }
        long now = world.getTotalWorldTime();
        lastMismatchCheck = now;
        nextSyncTick = now;
    }

    @Override
    public void onChunkUnload() {
        super.onChunkUnload();
        invalidateProviderCache();
    }

    @Override
    public void invalidate() {
        super.invalidate();
        invalidateProviderCache();
    }

    private void invalidateProviderCache() {
        cachedProvider = null;
        cachedProviderEpoch = Long.MIN_VALUE;
        pendingRebuild = false;
        // R-12：provider 换了，handler 里「每 tick 一次的 EMC 快照」也必须作废，
        // 否则新 provider 的第一帧会读到上一个已下线玩家的余额。
        handler.dropEmcCache();
    }

    /**
     * §9.4 补充：模式只改 BlockState 属性，方块类不变，TE 必须存活；
     * Forge 对非原版 TE 的默认实现是 oldState != newState，会把属性变更也当成"需要重建 TE"，
     * 导致 owner / 账本全丢（实测：切一次蓝就永久失去 owner）。
     */
    @Override
    public boolean shouldRefresh(World world, BlockPos pos, IBlockState oldState, IBlockState newState) {
        return oldState.getBlock() != newState.getBlock();
    }

    /** C-02：当前绑定的所有者 UUID；null = 未绑定（首次放置/存档被清）。 */
    public UUID getOwnerUUID() {
        return owner;
    }

    /** 重新绑定所有者；同时作废 provider 缓存、账本标记与 handler 的 EMC 快照。 */
    public void setOwnerUUID(UUID owner) {
        this.owner = owner;
        this.cachedProvider = null;
        this.pendingRebuild = false;
        this.ledgerBuilt = false;
        markDirty();
    }

    /** 模式存在方块状态里，TE 只负责读取。 */
    public NbtMode getMode() {
        World world = getWorld();
        if (world == null) {
            return NbtMode.FILTER;
        }
        IBlockState state = world.getBlockState(getPos());
        if (!(state.getBlock() instanceof BlockEmcInterface)) {
            return NbtMode.FILTER;
        }
        return state.getValue(BlockEmcInterface.MODE);
    }

    /** C-02：账本实例（构造期注入 handler，生命周期与本 TE 相同）。 */
    public EmcInterfaceLedger getLedger() {
        return ledger;
    }

    /**
     * 只读路径的 provider（只读缓存，onChunkUnload / invalidate / <b>玩家登录态变化</b> 失效）。
     *
     * <p><b>M-09 / B-02（2026-12-31 修复）</b>：本缓存<b>只供读</b>（{@code getStackInSlot}、
     * 数量计算、失配检测窗口）。真实扣款路径必须走 {@link EmcInterfaceService#getProvider(UUID)}
     * 严格解析（F-10 写路径铁律），否则玩家重登后旧 capability 会成为「自证一致的吞钱黑洞」。</p>
     *
     * <p>每次调用只多一次 volatile 读（{@link EmcInterfaceService#providerEpoch()}），
     * 登录态变化由 {@code StageEvents} 的登录/登出钩子推进代际号，不需要遍历全图 TE。</p>
     */
    public IKnowledgeProvider getProviderReadOnly() {
        if (cachedProvider != null && cachedProviderEpoch != EmcInterfaceService.providerEpoch()) {
            invalidateProviderCache();
        }
        IKnowledgeProvider provider = cachedProvider;
        if (provider == null) {
            provider = EmcInterfaceService.getProvider(owner);
            cachedProvider = provider;
            cachedProviderEpoch = EmcInterfaceService.providerEpoch();
        }
        return provider;
    }

    /**
     * 失配检测窗口（§9.8③）：差值法判定，只置 pendingRebuild 标记，绝不在此变更账本结构。
     * owner 未绑定 / provider 解析为 null 时跳过本轮且不刷新窗口（防离线期窗口空转）。
     *
     * <p>B-3（2026-12-30 实施）：本方法同时是 <b>懒建账的唯一非交易入口</b>。
     * {@code getSlots()} 每 tick 被外部机器调用，因此这里补上
     * 「{@code !ledgerBuilt && provider != null → ensureLedgerBuilt}」，
     * 保证 onLoad 不建账之后，AE2 / 漏斗仍能看到完整的知识槽集合。</p>
     */
    public void checkMismatchWindow() {
        World world = getWorld();
        if (world == null || world.isRemote) {
            return;
        }
        if (!ledgerBuilt) {
            // 懒建：必须先于 TTL 闸门，否则区块长时间无交易时窗口会一直挡住建账。
            IKnowledgeProvider initial = getProviderReadOnly();
            if (initial == null) {
                return;
            }
            ensureLedgerBuilt(initial);
            return;
        }
        long now = world.getTotalWorldTime();
        if (now - lastMismatchCheck < ProjectEAdditionsConfig.ledgerTtlTicks) {
            return;
        }
        IKnowledgeProvider provider = getProviderReadOnly();
        if (provider == null) {
            return;
        }
        lastMismatchCheck = now;
        mismatchWindows++;
        if (mismatchWindows >= FORCE_FULL_DIFF_WINDOWS) {
            // 强制全 diff 兜底「同尺寸换项」。
            mismatchWindows = 0;
            pendingRebuild = true;
            return;
        }
        // O(1) size 闸门：基准是上次记录的 provider 条目数，不是账本条目数。
        // R-01：上游默认实现不返回 null，但第三方 provider 可能；null 时本轮跳过判定（不 NPE、不误判重建）。
        List<ItemStack> knowledge = provider.getKnowledge();
        if (knowledge != null && knowledge.size() != ledger.knownKnowledgeSize()) {
            pendingRebuild = true;
        }
    }

    /**
     * 待重建的实际执行点（只允许在交易边界调用：slot==0 且 simulate==false 的 insert、
     * simulate==false 的 extract），执行后清标记、刷窗口时间、清 dirty。
     */
    public void ensureLedger(IKnowledgeProvider provider) {
        if (!pendingRebuild || provider == null) {
            return;
        }
        pendingRebuild = false;
        ledger.rebuild(provider);
        ledger.clearDirty();
        ledgerBuilt = true;
        World world = getWorld();
        if (world != null) {
            lastMismatchCheck = world.getTotalWorldTime();
        }
    }

    /**
     * 首次建账（§9.8① 的「首次 capability 访问」入口）：onLoad 时所有者离线（无 provider）会漏建，
     * 这里在一次能力访问/交易里补建，之后不再触发。
     */
    public void ensureLedgerBuilt(IKnowledgeProvider provider) {
        World world = getWorld();
        if (provider == null || world == null || world.isRemote || ledgerBuilt) {
            return;
        }
        ledger.syncWith(provider);
        ledger.clearDirty();
        ledgerBuilt = true;
        lastMismatchCheck = world.getTotalWorldTime();
    }

    /**
     * 知识结构变化后的同步入口（保留原方法名，handler 调用点不变）。
     *
     * <p>P-01 / P-18（2026-12-30 实施）：与 {@link #syncEmcIfDue} 合并到同一个调度器
     * {@link #dispatchSync}，只维护一个 {@code nextSyncTick}，杜绝
     * 「一次交易连发两个全量包」与「漏斗高频抽全量包」。</p>
     */
    public void syncIfDue(IKnowledgeProvider provider) {
        dispatchSync(provider);
    }

    /** 交易成功且 provider EMC 已变更时调用（insert/extract 成功路径各一处）。 */
    public void markEmcChanged() {
        this.emcDirty = true;
    }

    /** 与 {@link #syncIfDue} 共用同一个调度器（P-18：三个计时器合并为一个）。 */
    public void syncEmcIfDue(IKnowledgeProvider provider) {
        dispatchSync(provider);
    }

    /**
     * 统一派发：知识真的变了（{@code ledger.isDirty()}）才发上游全量 {@code provider.sync}
     * ——那是唯一 O(N²) 的路径，且只有「学到新物品 / 账本重建」时才需要；
     * EMC 数值永远只走 <b>8 字节</b>的 {@link PacketEmcSync}（P-01；B-04 修正旧注释的「12 字节」口径）；
     * 记分板在服务端保留刷新（P-13：long → int 饱和截断，绝不经过 float）。
     */
    private void dispatchSync(IKnowledgeProvider provider) {
        if (provider == null) {
            return;
        }
        World world = getWorld();
        if (world == null || world.isRemote) {
            return;
        }
        boolean knowledgeDirty = ledger.isDirty();
        if (!emcDirty && !knowledgeDirty) {
            return;
        }
        long now = world.getTotalWorldTime();
        if (now < nextSyncTick) {
            return;
        }
        nextSyncTick = now + EMC_SYNC_INTERVAL_TICKS;
        emcDirty = false;
        EntityPlayerMP player = EmcInterfaceService.getOnlinePlayer(owner);
        if (player == null) {
            return;
        }
        if (knowledgeDirty) {
            ledger.clearDirty();
            provider.sync(player);
        }
        // B-11：provider.getEmc() 是 capability 跨界调用，这里只取一次，包体与记分板共用同一快照值。
        // B-01：与 StageService 共用 pushEmc（8 字节包 + 记分板），杜绝两处各写一份。
        EmcInterfaceService.pushEmc(player, provider.getEmc());
    }

    @Override
    public boolean hasCapability(Capability<?> capability, EnumFacing facing) {
        if (capability == CapabilityItemHandler.ITEM_HANDLER_CAPABILITY) {
            return true;
        }
        return super.hasCapability(capability, facing);
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> T getCapability(Capability<T> capability, EnumFacing facing) {
        if (capability == CapabilityItemHandler.ITEM_HANDLER_CAPABILITY) {
            // 任意 side 返回同一个 handler：漏斗上拉/推入与 AE 存储总线的 side 各不相同（§6.3）。
            World world = getWorld();
            if (world != null && !world.isRemote) {
                // 「服务端首次 capability 访问」也是建账入口（onLoad 时所有者可能还在离线）。
                ensureLedgerBuilt(getProviderReadOnly());
            }
            return (T) handler;
        }
        return super.getCapability(capability, facing);
    }
}
