package com.ylkkx.projecteadditions.client;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import com.ylkkx.projecteadditions.core.StageRequest;
import com.ylkkx.projecteadditions.net.ProjectEAdditionsNetwork;
import com.ylkkx.projecteadditions.net.PacketSettle;
import com.ylkkx.projecteadditions.net.PacketStage;
import com.ylkkx.projecteadditions.net.PacketStageAck;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.gui.recipes.RecipeLayout;
import mezz.jei.gui.recipes.RecipesGui;
import mezz.jei.transfer.RecipeTransferUtil;
import moze_intel.projecte.api.ProjectEAPI;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 「+」按钮的三条语义判定与补料事务的唯一真相源。
 *
 * 语义1 FILL      : 全部缺口槽都有 EMC 知识，且 1 套的总价 <= 玩家 EMC → 提示「缺料可用转化桌补齐」，按钮可点。
 * 语义2 EMC_SHORT : 全部缺口槽都有 EMC 知识，但 1 套的总价 > 玩家 EMC → 提示「缺失材料，EMC值不足以补齐」，按钮不可点。
 * 语义3 ORIGINAL  : 任一缺口槽无知识 / 无 EMC 价值 / 其它不支持情形 → 完全不接管，交还原版 JEI 的文案与按钮状态。
 *
 * <p><b>线程归属</b>（B-12）：本类的方法分两类——{@code decide}/{@code *Cache} 等判定与缓存只允许在
 * <b>客户端主线程（渲染线程）</b>调用并读写下方的 static 可变字段；{@code @SubscribeEvent} 回包/事件
 * 回调则是 Forge 在主线程派发的，二者同线程，故这些字段不做同步保护。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ProjectEAdditionsGate {

    // ==========================================================================================
    // 区域 1/4 · 判定核心：lang 常量、哈希种子与三条语义枚举
    // ==========================================================================================

    // S-03：lang key 常量化（原来散落在 12 处字符串字面量里）；两处跨类使用的键改为 public 供 TooltipHook 引用。
    public static final String KEY_TOOLTIP_FILL = "projecteadditions.tooltip.fill";
    public static final String KEY_INSUFFICIENT_EMC = "projecteadditions.reason.insufficient_emc";
    private static final String KEY_FAILED = "projecteadditions.reason.failed";
    private static final String KEY_CANCELLED = "projecteadditions.reason.cancelled";
    private static final String KEY_TIMEOUT = "projecteadditions.reason.timeout";
    private static final String KEY_UNSUPPORTED = "projecteadditions.reason.unsupported";

    /** 背包/布局哈希的初始种子（F-05：原散落的 17L）。 */
    private static final long HASH_SEED = 17L;
    /** 哈希乘子（F-05：原散落的 31L）。 */
    private static final long HASH_MULTIPLIER = 31L;

    /** 「+」按钮的三条语义（唯一判定来源，见类注释的语义 1/2/3）。 */
    public enum Decision {
        /** 语义3：任一缺口槽无知识/无 EMC 价值/其它不支持情形 → 完全不接管，交还原版 JEI。 */
        ORIGINAL,
        /** 语义1：全部缺口槽都有知识，且 1 套总价 <= 余额 → 接管为可点，文案「缺料可用转化桌补齐」。 */
        FILL,
        /** 语义2：全部缺口槽都有知识，但 1 套总价 > 余额 → 接管为不可点，文案「缺失材料，EMC 值不足以补齐」。 */
        EMC_SHORT
    }

    // ==========================================================================================
    // 区域 2/4 · 缓存层（状态声明）
    //   四组缓存：①单帧 plan 结果 ②容器可转移结论 ③tooltip 决策（5 tick TTL）④事务态防重入/待办
    //   全部为客户端主线程独占，见类注释「线程归属」；声明顺序即初始化顺序，不得调整。
    // ==========================================================================================

    /**
     * 单帧 plan 结果缓存：键 = 配方指纹 + 背包快照 hash + 玩家当前 EMC。
     * 原版 getTransferRecipeError 在一次 DrawScreen 内会被高频重复调用，没有缓存会在主线程同步重算，
     * 造成红色覆盖层/tooltip 出现延迟。这里同帧命中即直接复用。
     */
    private static long cachedInventoryHash;
    private static long cachedLayoutFingerprint;
    private static long cachedEmc;
    private static ProjectEAdditionsPlanner.Result cachedResult;

    /**
     * 补料后容器是否真能转移：按**布局廉价签名**缓存（P-03：不再为了一次缓存判定先算全量指纹）。
     * 同一 RecipesGui 内换页时 cheapSignature 必变，因此该缓存自动失效，不依赖 GuiOpenEvent。
     */
    private static long cachedContainerSignature;
    private static Boolean cachedContainerVerdict;

    /** tooltip 决策缓存（P-04）：5 tick 或「布局/背包/EMC」变化才重算，避免每帧跑一遍完整 plan。 */
    private static final long TOOLTIP_CACHE_TICKS = 5L;
    private static Decision cachedTooltipDecision = Decision.ORIGINAL;
    private static long cachedTooltipTick = Long.MIN_VALUE;
    private static long cachedTooltipSignature;
    private static long cachedTooltipInventoryHash;
    private static long cachedTooltipEmc;
    /** 客户端 tick 计数（onClientTick 里自增），只用于 tooltip 缓存的 TTL 判定。 */
    private static long clientTicks;

    /**
     * 防重入：isContainerTransferable 内部会调原版 getTransferRecipeError，
     * 该调用同样会被 MixinTransferError 拦回 cosmeticError，此时必须直接放行 original，
     * 否则会在塞料状态下再跑一次规划 → 死循环 / 把"已补料"误判成"无需补齐"。
     */
    private static boolean evaluatingContainer;

    private static Pending pending;
    private static boolean retrying;

    private ProjectEAdditionsGate() {
    }

    // ==========================================================================================
    // 区域 1/4（续）· 判定核心：三条语义的对外入口与唯一判定
    //   tooltipDecision（文案）→ tooltipKeyFor（lang 键）→ decide（唯一判定源）→ cosmeticError（按钮状态）
    // ==========================================================================================

    /**
     * 供 tooltip（MixinRecipeTransferButton 经 ProjectEAdditionsTooltipHook 调用）使用的实时判定。
     *
     * <p>P-04（2026-12-30 实施）：原实现每帧都跑一遍完整 {@code plan()}（含 36 格背包 copy + 全候选比价），
     * 而悬停期间背包几乎不变。改为「事件驱动 + 短周期兜底」：同一布局、背包 hash 与 EMC 都没变时，
     * 5 tick（约 83 ms，人眼不可感知）内复用上一次结论。</p>
     */
    public static Decision tooltipDecision(RecipeLayout layout, EntityPlayer player) {
        if (player == null || layout == null) {
            return Decision.ORIGINAL;
        }
        long signature = ProjectEAdditionsPlanner.cheapSignature(layout);
        long inventory = inventoryHash(player);
        long emc = playerEmc(player);
        // F-06：把 5 个条件拆成具名布尔量，避免长条件串联（手册控制语句规约）。
        boolean cached = cachedTooltipTick != Long.MIN_VALUE;
        boolean fresh = clientTicks - cachedTooltipTick < TOOLTIP_CACHE_TICKS;
        boolean unchanged = signature == cachedTooltipSignature
                && inventory == cachedTooltipInventoryHash
                && emc == cachedTooltipEmc;
        if (cached && fresh && unchanged) {
            return cachedTooltipDecision;
        }
        Decision decision = decide(player.openContainer, layout, player, true);
        cachedTooltipDecision = decision;
        cachedTooltipTick = clientTicks;
        cachedTooltipSignature = signature;
        cachedTooltipInventoryHash = inventory;
        cachedTooltipEmc = emc;
        return decision;
    }

    /** 返回 tooltip 应显示的 lang 键；null 表示不接管，交还原版 JEI。 */
    public static String tooltipKeyFor(RecipeLayout layout, EntityPlayer player) {
        switch (tooltipDecision(layout, player)) {
            case FILL:
                return KEY_TOOLTIP_FILL;
            case EMC_SHORT:
                return KEY_INSUFFICIENT_EMC;
            default:
                return null;
        }
    }

    /**
     * 三条语义的唯一判定入口：cosmeticError（按钮状态）与 tooltipKeyFor（文案）都走这里，
     * 保证"文案说能补"和"按钮能点"永远一致。
     */
    public static Decision decide(Container container, RecipeLayout layout, EntityPlayer player,
                                  boolean useCache) {
        if (!ProjectEAdditionsConfig.enabled || player == null || layout == null || container == null) {
            return Decision.ORIGINAL;
        }
        ProjectEAdditionsPlanner.Result result = useCache
                ? planCached(container, layout, player, false)
                : ProjectEAdditionsPlanner.plan(container, layout, player, false);
        if (result.plan == null) {
            // F-04：单行折行；C-03：字段改名 failReason，避免与类型 Fail 仅大小写之差。
            boolean emcShort = result.failReason == ProjectEAdditionsPlanner.Fail.INSUFFICIENT_EMC;
            return emcShort ? Decision.EMC_SHORT : Decision.ORIGINAL;
        }
        return isContainerTransferable(container, layout, player, result.plan)
                ? Decision.FILL : Decision.ORIGINAL;
    }

    public static IRecipeTransferError cosmeticError(Container container, RecipeLayout layout,
                                                      EntityPlayer player, IRecipeTransferError original) {
        // F-06：3 组条件拆成具名布尔量（7 条件串联不利维护）。
        boolean notNativeUserFacing = original == null
                || original.getType() != IRecipeTransferError.Type.USER_FACING;
        boolean disabled = !ProjectEAdditionsConfig.enabled || player == null;
        boolean gateBusy = pending != null || retrying || evaluatingContainer;
        if (notNativeUserFacing || disabled || gateBusy) {
            return original;
        }
        switch (decide(container, layout, player, true)) {
            case FILL:
                // 这里仍必须是 COSMETIC：HEI 的 RecipeTransferUtil.allowsTransfer 只认 null 与 COSMETIC，
                // 换成 USER_FACING 会让「+」按钮直接变灰不可点，补料链路整条失效。
                // COSMETIC 的文案本来就不会被绘制（ProjectEAdditionsTransferError.showError 对 COSMETIC 直接 return，
                // 悬浮文案由 ProjectEAdditionsTooltipHook 接管为 projecteadditions.tooltip.fill），故不再占用任何 lang key。
                return new ProjectEAdditionsTransferError(IRecipeTransferError.Type.COSMETIC, "");
            case EMC_SHORT:
                return new ProjectEAdditionsTransferError(IRecipeTransferError.Type.USER_FACING,
                        KEY_INSUFFICIENT_EMC);
            default:
                // 缺料但没学知识 / 无 EMC 价值 / 容器本身放不下 → 原样保留原版 USER_FACING。
                return original;
        }
    }

    // ==========================================================================================
    // 区域 3/4 · 容器模拟层：塞料 → 重跑原版 getTransferRecipeError → 精确回滚
    // ==========================================================================================

    /**
     * 临时把待补的料塞进背包，重跑原版 getTransferRecipeError 验证：
     * 如果补完后原版仍报 USER_FACING，说明容器本身（格子布局/尺寸）就不支持该配方，
     * 而非单纯缺料，不能降级成 COSMETIC。结论按配方指纹缓存一次。
     */
    private static boolean isContainerTransferable(Container container, RecipeLayout layout,
                                                   EntityPlayer player, StageRequest plan) {
        // P-03：缓存键用廉价签名（O(候选数) 次 int 运算），不再为命中也先跑一次全量 NBT 指纹。
        long signature = ProjectEAdditionsPlanner.cheapSignature(layout);
        if (signature == cachedContainerSignature && cachedContainerVerdict != null) {
            return cachedContainerVerdict;
        }
        // R-01：已知上界（缺口槽数远小于配方条目数），预分配避免扩容。
        List<StagedSlot> slots = new ArrayList<>(plan.size());
        boolean verdict;
        evaluatingContainer = true;
        try {
            // 塞料必须在 try 内：stageIntoInventory 中途抛异常时，已写入的槽位也要被 finally 还原，
            // 否则暂存物品会凭空留在真实背包里。
            stageIntoInventory(player, plan, slots);
            IRecipeTransferError reevaluated = RecipeTransferUtil.getTransferRecipeError(
                    container, layout, player);
            verdict = reevaluated == null
                    || reevaluated.getType() != IRecipeTransferError.Type.USER_FACING;
        } catch (RuntimeException e) {
            // M-02 修复（2026-12-31）：降级结论必须留痕。其他 mod 的 transfer handler 抛异常时，
            // 现象是「静默不能补料」，没有日志就无从定位（阿里手册异常日志规约：异常不得吞掉）。
            ProjectEAdditionsMod.LOGGER.warn(
                    "ProjectE Additions: container transferability probe failed; treating as non-transferable", e);
            verdict = false;
        } finally {
            evaluatingContainer = false;
            unstageFromInventory(player, slots);
        }
        cachedContainerSignature = signature;
        cachedContainerVerdict = verdict;
        return verdict;
    }

    /**
     * 临时把待补物品塞进玩家背包（仅用于原版 getTransferRecipeError 的二次模拟校验）。
     * 每写入一处就立刻把 [slotIndex, 修改前该槽的stack快照] 追加进 applied（空槽快照为 ItemStack.EMPTY，
     * NonNullList 不接受 null），这样即使中途抛异常，调用方也能精确回滚已改动部分。
     * 调用方必须用 unstageFromInventory 还原。
     */
    private static void stageIntoInventory(EntityPlayer player, StageRequest plan, List<StagedSlot> applied) {
        List<ItemStack> inv = player.inventory.mainInventory;
        outer:
        for (StageRequest.Entry entry : plan.entries()) {
            int remaining = entry.count;
            // 先往已有同类格子堆
            for (int i = 0; i < inv.size() && remaining > 0; i++) {
                ItemStack stack = inv.get(i);
                if (stack != null && !stack.isEmpty()
                        && stack.isItemEqual(entry.stack)
                        && ItemStack.areItemStackTagsEqual(stack, entry.stack)
                        && stack.getCount() < stack.getMaxStackSize()) {
                    int add = Math.min(remaining, stack.getMaxStackSize() - stack.getCount());
                    ItemStack grown = stack.copy();
                    grown.grow(add);
                    inv.set(i, grown);
                    applied.add(new StagedSlot(i, stack.copy()));
                    remaining -= add;
                }
            }
            // 再放真正的空槽
            while (remaining > 0) {
                int slot = -1;
                for (int i = 0; i < inv.size(); i++) {
                    ItemStack stack = inv.get(i);
                    if (stack == null || stack.isEmpty()) {
                        slot = i;
                        break;
                    }
                }
                if (slot < 0) {
                    break outer; // 背包满，不再继续
                }
                int add = Math.min(remaining, entry.stack.getMaxStackSize());
                ItemStack copy = entry.stack.copy();
                copy.setCount(add);
                inv.set(slot, copy);
                // 修改前槽位为空栈快照；NonNullList 空槽必须用 EMPTY，禁止 null
                applied.add(new StagedSlot(slot, ItemStack.EMPTY));
                remaining -= add;
            }
        }
        player.inventory.markDirty();
    }

    /** 按 slotIndex 精确还原 stageIntoInventory 的每一处改动。 */
    private static void unstageFromInventory(EntityPlayer player, List<StagedSlot> applied) {
        List<ItemStack> inv = player.inventory.mainInventory;
        for (int i = applied.size() - 1; i >= 0; i--) {
            StagedSlot staged = applied.get(i);
            inv.set(staged.slot, staged.before);
        }
        player.inventory.markDirty();
    }

    /**
     * 一次「塞料」改动的回滚记录。
     *
     * <p>R-06 修复（2026-12-31）：原来是 {@code List<Object[]>} + 强制类型转换（{@code (Integer) applied.get(i)[0]}），
     * 类型不安全且靠约定防止错位；改为结构化只读小类。</p>
     */
    private static final class StagedSlot {

        private final int slot;
        private final ItemStack before;

        private StagedSlot(int slot, ItemStack before) {
            this.slot = slot;
            this.before = before;
        }
    }

    // ==========================================================================================
    // 区域 2/4（续）· 缓存层（逻辑）：plan 结果缓存、背包快照哈希、EMC 读取
    // ==========================================================================================

    /**
     * 带"配方指纹 + 背包快照 + 玩家 EMC"短路的 plan：同一配方、背包未变、EMC 未变时直接复用上一次结果。
     * 注意只有 ProjectEAdditionsPlanner.plan 本身是纯读（不修改背包）时缓存才安全。
     */
    private static ProjectEAdditionsPlanner.Result planCached(Container container, RecipeLayout layout,
                                                  EntityPlayer player, boolean maxTransfer) {
        long inventoryHash = inventoryHash(player);
        long fingerprint = ProjectEAdditionsPlanner.fingerprint(layout);
        long emc = playerEmc(player);
        if (!maxTransfer && inventoryHash == cachedInventoryHash
                && emc == cachedEmc
                && fingerprint == cachedLayoutFingerprint && cachedResult != null) {
            return cachedResult;
        }
        ProjectEAdditionsPlanner.Result result = ProjectEAdditionsPlanner.plan(container, layout, player, maxTransfer);
        if (!maxTransfer) {
            cachedInventoryHash = inventoryHash;
            cachedEmc = emc;
            cachedLayoutFingerprint = fingerprint;
            cachedResult = result;
        }
        return result;
    }

    /** 玩家当前 EMC 余额；没有 ProjectE 知识能力时返回 -1，天然使缓存失效。 */
    private static long playerEmc(EntityPlayer player) {
        IKnowledgeProvider provider = player.getCapability(ProjectEAPI.KNOWLEDGE_CAPABILITY, null);
        return provider == null ? -1L : provider.getEmc();
    }

    /** 背包内容快照 hash：用于 plan 结果缓存的有效性判定。 */
    private static long inventoryHash(EntityPlayer player) {
        long hash = mix(HASH_SEED, player.openContainer == null ? 0 : player.openContainer.windowId);
        for (ItemStack stack : player.inventory.mainInventory) {
            if (stack == null || stack.isEmpty()) {
                hash = mix(hash, 0);
            } else {
                hash = mix(hash, stack.getItem().getRegistryName() == null
                        ? 0 : stack.getItem().getRegistryName().hashCode());
                hash = mix(hash, stack.getItemDamage());
                hash = mix(hash, stack.getCount());
                // P-03：不再 String.valueOf(getTagCompound()) —— 每帧 36 格递归拼字符串是纯垃圾。
                hash = mix(hash, stack.getTagCompound() == null ? 0 : stack.getTagCompound().hashCode());
            }
        }
        return hash;
    }

    private static long mix(long hash, long value) {
        return HASH_MULTIPLIER * hash + value;
    }

    // ==========================================================================================
    // 区域 4/4 · 事务层：发起请求 / ACK 复原 / 原生重试 / 超时与界面切换取消
    // ==========================================================================================

    public static void onTransferReturn(Container container, RecipeLayout layout, EntityPlayer player,
                                        boolean maxTransfer, boolean nativeResult) {
        if (nativeResult || retrying || pending != null || !ProjectEAdditionsConfig.enabled || player == null) {
            return;
        }
        ProjectEAdditionsPlanner.Result result = planCached(container, layout, player, maxTransfer);
        if (result.plan == null) {
            return;
        }
        String requestId = UUID.randomUUID().toString();
        pending = new Pending(requestId, container, layout, maxTransfer, result.plan);
        ProjectEAdditionsNetwork.CHANNEL.sendToServer(new PacketStage(requestId, container.windowId,
                result.plan.entries()));
    }

    public static void onAck(PacketStageAck ack) {
        Pending current = pending;
        Minecraft minecraft = Minecraft.getMinecraft();
        EntityPlayer player = minecraft.player;
        if (current == null || player == null || !current.requestId.equals(ack.requestId)) {
            return;
        }
        if (!ack.accepted) {
            pending = null;
            feedback(player, ack.reason.isEmpty() ? KEY_FAILED : ack.reason);
            return;
        }
        if (player.openContainer != current.container
                || player.openContainer.windowId != current.container.windowId || ack.slots.isEmpty()) {
            settleAndClear(KEY_FAILED);
            return;
        }
        if (!isCurrentLayout(minecraft, current)) {
            settleAndClear(KEY_CANCELLED);
            return;
        }

        // P-10：ACK 只回 (inventorySlot, entryIndex, count)，这里用**本次请求自己的 plan** 复原栈。
        // I-3：entryIndex 由服务端显式回传，因此不依赖「服务端按 entries 顺序拆槽」的隐式契约。
        StageRequest plan = current.plan;
        if (plan == null || plan.size() == 0) {
            settleAndClear(KEY_FAILED);
            return;
        }
        if (!applyAckSlots(player, plan, ack.slots)) {
            settleAndClear(KEY_FAILED);
            return;
        }
        player.inventory.markDirty();

        IRecipeTransferError error = RecipeTransferUtil.getTransferRecipeError(
                current.container, current.layout, player);
        if (!RecipeTransferUtil.allowsTransfer(error)) {
            settleAndClear(KEY_UNSUPPORTED);
            return;
        }

        boolean transferred = false;
        retrying = true;
        try {
            transferred = RecipeTransferUtil.transferRecipe(current.container, current.layout,
                    player, current.maxTransfer);
        } catch (RuntimeException e) {
            ProjectEAdditionsMod.LOGGER.warn("Native JEI transfer retry failed; staged items stay with the player", e);
        } finally {
            retrying = false;
        }

        ProjectEAdditionsNetwork.CHANNEL.sendToServer(new PacketSettle(current.requestId));
        pending = null;
        if (transferred) {
            GuiScreen screen = minecraft.currentScreen;
            if (screen instanceof RecipesGui) {
                ((RecipesGui) screen).close();
            }
        } else {
            feedback(player, KEY_UNSUPPORTED);
        }
    }

    /**
     * 把服务端 ACK 回传的 {@code (inventorySlot, entryIndex, count)} 逐个落地到玩家背包。
     *
     * <p><b>保守档重构（2026-12-31）</b>：从 {@link #onAck} 原样提取，校验顺序与失败语义不变——
     * 任一槽位下标越界、条目下标越界、count 非正、或 plan 里该条目基栈为空，即<b>整体失败</b>
     * 返回 {@code false}（调用方走 {@code settleAndClear(KEY_FAILED)}；已写入的部分不回滚，
     * 与原实现一致，因为原实现此时同样直接 return）。栈内容按 {@code min(count, maxStackSize)} 限幅。</p>
     *
     * @return {@code true} 表示全部槽位写入完成（{@code markDirty} 由调用方统一做）
     */
    private static boolean applyAckSlots(EntityPlayer player, StageRequest plan,
                                         List<PacketStageAck.Slot> ackSlots) {
        for (PacketStageAck.Slot staged : ackSlots) {
            if (staged.inventorySlot < 0 || staged.inventorySlot >= player.inventory.mainInventory.size()) {
                return false;
            }
            if (staged.entryIndex < 0 || staged.entryIndex >= plan.size() || staged.count <= 0) {
                return false;
            }
            ItemStack base = plan.entries().get(staged.entryIndex).stack;
            if (base == null || base.isEmpty()) {
                return false;
            }
            ItemStack stack = base.copy();
            stack.setCount(Math.min(staged.count, Math.max(1, stack.getMaxStackSize())));
            player.inventory.setInventorySlotContents(staged.inventorySlot, stack);
        }
        return true;
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        // P-04：tooltip 缓存的 TTL 基准。
        clientTicks++;
        if (pending == null || retrying) {
            return;
        }
        Pending current = pending;
        if (!isCurrentLayout(Minecraft.getMinecraft(), current)) {
            settleAndClear(KEY_CANCELLED);
            return;
        }
        current.elapsedTicks++;
        if (current.elapsedTicks >= ProjectEAdditionsConfig.stageTimeoutTicks) {
            settleAndClear(KEY_TIMEOUT);
        }
    }

    @SubscribeEvent
    public static void onGuiOpen(GuiOpenEvent event) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (pending != null && !retrying && minecraft.currentScreen instanceof RecipesGui
                && event.getGui() != minecraft.currentScreen) {
            settleAndClear(KEY_CANCELLED);
        }
        // 切界面时清空缓存：否则新界面背包与 EMC 恰好相同时会错用上一次的判定结果。
        cachedInventoryHash = 0L;
        cachedLayoutFingerprint = 0L;
        cachedEmc = 0L;
        cachedResult = null;
        cachedContainerSignature = 0L;
        cachedContainerVerdict = null;
        cachedTooltipTick = Long.MIN_VALUE;
        // 指纹缓存只作内存回收兜底（换页失效靠 cheapSignature，不依赖本事件）。
        ProjectEAdditionsPlanner.clearFingerprintCache();
    }

    /**
     * 当前 GUI 上是否仍是同一个配方（P-03：identity + 廉价签名两级判定）。
     * 只判 identity 会漏掉「HEI 在同一 RecipesGui 内换页复用 layout 实例」；
     * 只判全量指纹则每 tick 都要付一次 NBT 递归哈希。
     */
    private static boolean isCurrentLayout(Minecraft minecraft, Pending current) {
        if (!(minecraft.currentScreen instanceof RecipesGui)) {
            return false;
        }
        RecipesGui recipesGui = (RecipesGui) minecraft.currentScreen;
        RecipeLayout active = recipesGui.getRecipeLayout(
                current.layout.getPosX() + 1, current.layout.getPosY() + 1);
        return active == current.layout
                && ProjectEAdditionsPlanner.cheapSignature(current.layout) == current.layoutSignature;
    }

    private static void settleAndClear(String reason) {
        Pending current = pending;
        if (current == null) {
            return;
        }
        ProjectEAdditionsNetwork.CHANNEL.sendToServer(new PacketSettle(current.requestId));
        pending = null;
        EntityPlayer player = Minecraft.getMinecraft().player;
        if (player != null) {
            feedback(player, reason);
        }
    }

    private static void feedback(EntityPlayer player, String key) {
        player.sendStatusMessage(new TextComponentTranslation(key), true);
    }

    private static final class Pending {
        private final String requestId;
        private final Container container;
        private final RecipeLayout layout;
        private final long layoutSignature;
        private final boolean maxTransfer;
        /** P-10：本次请求的 plan（ACK 只回 (slot, entryIndex, count)，客户端据此自行复原栈）。 */
        private final StageRequest plan;
        private int elapsedTicks;

        private Pending(String requestId, Container container, RecipeLayout layout, boolean maxTransfer,
                        StageRequest plan) {
            this.requestId = requestId;
            this.container = container;
            this.layout = layout;
            this.layoutSignature = ProjectEAdditionsPlanner.cheapSignature(layout);
            this.maxTransfer = maxTransfer;
            this.plan = plan;
        }
    }
}
