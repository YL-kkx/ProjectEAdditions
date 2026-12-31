package com.ylkkx.projecteadditions.client;

import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import com.ylkkx.projecteadditions.core.EmcPrice;
import com.ylkkx.projecteadditions.core.GapPlanner;
import com.ylkkx.projecteadditions.core.ItemMatch;
import com.ylkkx.projecteadditions.core.KnowledgeIndex;
import com.ylkkx.projecteadditions.core.StageRequest;
import com.ylkkx.projecteadditions.net.PacketStage;
import mezz.jei.api.gui.IGuiIngredient;
import mezz.jei.api.gui.IRecipeLayout;
import mezz.jei.gui.recipes.RecipeLayout;
import moze_intel.projecte.api.ProjectEAPI;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import moze_intel.projecte.utils.EMCHelper;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.WeakHashMap;

/**
 * 分类无关的保守缺口规划；最终能否填充仍由原生 handler 的二次模拟决定。
 *
 * <p><b>线程归属</b>（B-12）：本类全部方法只允许在<b>客户端主线程（渲染线程）</b>调用；
 * {@link #FP_CACHE}、{@link #INVENTORY_BUFFER} 两个 static 可变容器都只在该线程读写，
 * 它们是「同线程复用」而非线程安全结构，任何跨线程使用都是 bug。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ProjectEAdditionsPlanner {

    /** 单次点击最多可重复几次该配方（合成格容量上限，防 maxSets 无界增长）。 */
    private static final int MAX_SETS_PER_CLICK = 64;
    /** 合成格单槽容量上限：一次 QUICK_MOVE 里一个输入槽最多能放多少件。 */
    private static final int MAX_STACK_PER_SLOT = 64;
    /** {@code player.inventory.mainInventory} 的容量（36 主背包 + 4 护甲 + 1 副手），仅用于缓冲预分配。 */
    private static final int MAIN_INVENTORY_CAPACITY = 41;
    /** 哈希乘子（F-05：原散落的 31L）。 */
    private static final long HASH_MULTIPLIER = 31L;
    /** 廉价签名的初始种子（F-05：原散落的 23L）。 */
    private static final long SIGNATURE_SEED = 23L;
    /** 全量指纹的初始种子（F-05：原散落的 17L）。 */
    private static final long FINGERPRINT_SEED = 17L;
    /** 背包件数累加的安全夹取上限（F-05：原内联的 {@code Integer.MAX_VALUE / 2}，防 add 溢出）。 */
    private static final int MAX_ACCUMULATED_COUNT = Integer.MAX_VALUE / 2;

    /** 规划失败类型；{@code null} 结果时由 {@link Result#failReason} 带出，决定用户看到的文案语义。 */
    public enum Fail {
        /** 未失败。 */
        NONE,
        /** 存在「没有任何可购买候选」的缺口槽：充 EMC 也补不齐，交给原版 JEI（语义3）。 */
        NO_KNOWLEDGE,
        /** 全部缺口槽都可购买，只是总价超过余额：语义2 的唯一来源。 */
        INSUFFICIENT_EMC,
        /** 连合法补料请求都构造不出来（配方/容器/上限/溢出）：完全不接管（语义3）。 */
        UNSUPPORTED
    }

    /**
     * 指纹缓存（P-03）：key 用 {@code WeakHashMap} 的身份语义（RecipeLayout 未覆写 equals/hashCode，
     * javap 已核），值 = 内容廉价签名 + 全量指纹。只在客户端渲染线程访问。
     */
    private static final Map<RecipeLayout, FpEntry> FP_CACHE = new WeakHashMap<>();
    /** P-04：背包快照复用缓冲（客户端渲染线程独占，调用方不得跨调用持有）。 */
    private static final List<ItemStack> INVENTORY_BUFFER = new ArrayList<>(MAIN_INVENTORY_CAPACITY);

    /** 规划结果：{@code plan != null} 表示可补料；否则看 {@code failReason} 决定语义 2/3。 */
    public static final class Result {

        public final StageRequest plan;
        /** C-03：原字段名 {@code fail} 与类型 {@link Fail} 仅大小写之差，改名以消歧；R-02：删除只写不读的 {@code cost}。 */
        public final Fail failReason;

        private Result(StageRequest plan, Fail failReason) {
            this.plan = plan;
            this.failReason = failReason;
        }

        private static Result ok(StageRequest plan) {
            return new Result(plan, Fail.NONE);
        }

        private static Result fail(Fail fail) {
            return new Result(null, fail);
        }
    }

    private ProjectEAdditionsPlanner() {
    }

    public static Result plan(Container container, RecipeLayout layout,
                              EntityPlayer player, boolean maxTransfer) {
        if (container == null || layout == null || player == null) {
            return Result.fail(Fail.UNSUPPORTED);
        }
        IKnowledgeProvider provider = player.getCapability(ProjectEAPI.KNOWLEDGE_CAPABILITY, null);
        if (provider == null) {
            return Result.fail(Fail.UNSUPPORTED);
        }
        // P-02：整个 plan 只取一次客户端快照，之后所有 hasKnowledge 判定均为 O(1) 哈希查。
        KnowledgeIndex.Snapshot knowledge = KnowledgeIndex.client(player.getUniqueID(), provider);

        Map<Integer, ? extends IGuiIngredient<ItemStack>> ingredients =
                layout.getItemStacks().getGuiIngredients();
        List<Requirement> requirements = new ArrayList<>(ingredients.size());
        int maxSets = MAX_SETS_PER_CLICK;
        int totalPerSet = 0;
        try {
            for (IGuiIngredient<ItemStack> ingredient : ingredients.values()) {
                ItemStack displayed = displayed(ingredient);
                if (!ingredient.isInput()) {
                    // 输出槽不是需求项，也不参与套数上限：一次 QUICK_MOVE 能产出多少交给原版决定。
                    // （历史上这里用 "输出堆叠上限 / 每套产出" 当套数上限，导致船=1 套、告示牌=5 套。）
                    continue;
                }
                if (displayed == null) {
                    continue;
                }
                List<ItemStack> candidates = new ArrayList<>(ingredient.getAllIngredients().size());
                for (ItemStack candidate : ingredient.getAllIngredients()) {
                    ItemStack single = ItemMatch.single(candidate);
                    if (single != null) {
                        candidates.add(single);
                    }
                }
                if (candidates.isEmpty()) {
                    return Result.fail(Fail.UNSUPPORTED);
                }
                int required = Math.max(1, displayed.getCount());
                // 上限应是"合成格单槽能放多少件"（普通槽 64），而不是该物品自己的堆叠上限：
                // 木板/木棍之类 maxStackSize 就是 64，按自身堆叠算出来的"一格几套"才是真实可重复次数。
                maxSets = Math.min(maxSets,
                        Math.max(1, Math.min(MAX_STACK_PER_SLOT, displayed.getMaxStackSize()) / required));
                requirements.add(new Requirement(candidates, required));
                totalPerSet = Math.addExact(totalPerSet, required);
            }
        } catch (ArithmeticException e) {
            return Result.fail(Fail.UNSUPPORTED);
        }
        if (requirements.isEmpty() || totalPerSet <= 0) {
            return Result.fail(Fail.UNSUPPORTED);
        }

        int sets = 1;
        if (maxTransfer) {
            try {
                sets = Math.min(maxSets, ProjectEAdditionsConfig.maxItemsPerClick / totalPerSet);
                // 按余额夹取：余额 / 每套成本，只买得起几套就买几套，零头留在账户（不预扣、不退款）。
                long costPerSet = costPerSet(requirements, knowledge);
                if (costPerSet > 0L) {
                    long affordable = provider.getEmc() / costPerSet;
                    sets = (int) Math.min(sets, Math.min(affordable, (long) Integer.MAX_VALUE));
                }
            } catch (ArithmeticException e) {
                return Result.fail(Fail.UNSUPPORTED);
            }
            if (sets <= 0) {
                // 配置/余额导致一键最大也凑不出一套：与"EMC 不足"无关，按不支持处理（语义3，走原版）。
                return Result.fail(Fail.UNSUPPORTED);
            }
        }

        // 余额只读一次：同一函数内余额不会变化，也避免"每槽各读一次"引入判定时机差异。
        long balance = provider.getEmc();
        // 失败不提前 return，先记下来、循环结束后统一汇总（否则同一配方多种失败时文案随槽顺序跳变）。
        boolean hardFail = false;   // 存在「没有任何可购买候选」的缺口槽
        boolean overCap = false;    // 单次补料上限触顶
        List<ItemStack> inventory = snapshot(player);
        List<StageRequest.Entry> purchases = new ArrayList<>(requirements.size());
        long totalCost = 0L;
        int totalBuy = 0;
        try {
            for (Requirement requirement : requirements) {
                int required = Math.multiplyExact(requirement.perSet, sets);
                Candidate best = null;
                for (ItemStack candidate : requirement.candidates) {
                    int available = available(inventory, candidate);
                    int missing = GapPlanner.missingOne(required, available);
                    long unitPrice = missing == 0 ? 0L : EMCHelper.getEmcValue(candidate);
                    // ProjectE 的 EMC 知识不区分 NBT：带 NBT 的缺料不通过 EMC 购买。
                    // 判定口径（用户拍板）：同一槽的多个候选里只要有一个可购买就视为该槽"能补齐"，
                    // 跳过不可购买的候选继续比价格；该槽所有候选都不达标时才由下面的 best==null 归为 NO_KNOWLEDGE（语义3，走原版）。
                    // F-06：把 3 个否定条件合成一个具名布尔量。
                    boolean purchasable = !candidate.hasTagCompound() && unitPrice > 0L
                            && KnowledgeIndex.knows(knowledge, candidate);
                    if (missing > 0 && !purchasable) {
                        continue;
                    }
                    long cost = EmcPrice.cost(unitPrice, missing);
                    if (best == null || cost < best.cost
                            || (cost == best.cost && available > best.available)) {
                        best = new Candidate(candidate, available, missing, cost);
                    }
                }
                if (best == null) {
                    // 该槽完全没有可购买候选：本配方无论余额多少都补不齐。
                    // 不扣减快照背包、不累加成本（该槽成本不可知，照常扣减会虚增后续槽的购买量），
                    // 但必须继续扫完剩余槽，否则无法区分「全部可补但余额不足」与「存在不可补槽」。
                    hardFail = true;
                    continue;
                }
                consume(inventory, best.stack, required);
                if (best.missing > 0) {
                    totalBuy = Math.addExact(totalBuy, best.missing);
                    totalCost = EmcPrice.add(totalCost, best.cost);
                    if (totalBuy > ProjectEAdditionsConfig.maxItemsPerClick
                            || totalCost > ProjectEAdditionsConfig.maxEmcPerClick) {
                        // 单次补料上限触顶：属于配置/支持性限制，不能谎报成"EMC 不足"（语义2 只用于真余额不足）。
                        // 结论已必然为 UNSUPPORTED，与后面槽位的失败类型无关，故直接跳出循环、交由末尾统一汇总。
                        overCap = true;
                        break;
                    }
                    purchases.add(new StageRequest.Entry(best.stack.copy(), best.missing));
                }
            }
        } catch (ArithmeticException e) {
            // 数值溢出属于不支持情形，不能伪装成"EMC 不足"。
            return Result.fail(Fail.UNSUPPORTED);
        }
        // 循环结束后统一汇总，优先级固定、与槽遍历顺序无关：
        //   1) UNSUPPORTED      —— 连合法补料请求都构造不出来（上限触顶），最硬；
        //   2) NO_KNOWLEDGE     —— 存在绝对不可购买的缺口槽，「充 EMC 就能补齐」对它是假承诺；
        //   3) INSUFFICIENT_EMC —— 全部缺口槽都可购买、只是总价超过余额（语义2 只用于这种情况）。
        if (overCap) {
            return Result.fail(Fail.UNSUPPORTED);
        }
        if (hardFail) {
            return Result.fail(Fail.NO_KNOWLEDGE);
        }
        if (totalCost > balance) {
            return Result.fail(Fail.INSUFFICIENT_EMC);
        }
        if (purchases.isEmpty() || purchases.size() > PacketStage.MAX_ENTRIES) {
            return Result.fail(Fail.UNSUPPORTED);
        }
        return Result.ok(new StageRequest(purchases));
    }

    /**
     * 每套最低买入成本：每个配料槽取"可购买候选"里的最低 EMC 单价 × 每套需求数，线性求和。
     * 口径与主循环的 best.cost 一致（单位买入价，不含 covalenceLoss / 折扣）。
     * 某槽完全没有可购买候选时按 0 记（该槽缺料时仍由主循环的 best==null 归 NO_KNOWLEDGE，
     * 这里不提前改写语义；若该槽已被背包材料覆盖，则本来也不需要花钱）。
     */
    private static long costPerSet(List<Requirement> requirements, KnowledgeIndex.Snapshot knowledge) {
        long total = 0L;
        for (Requirement requirement : requirements) {
            long minPrice = Long.MAX_VALUE;
            for (ItemStack candidate : requirement.candidates) {
                if (candidate.hasTagCompound()) {
                    continue;
                }
                long price = EMCHelper.getEmcValue(candidate);
                if (price <= 0L || !KnowledgeIndex.knows(knowledge, candidate)) {
                    continue;
                }
                minPrice = Math.min(minPrice, price);
            }
            if (minPrice == Long.MAX_VALUE) {
                continue;
            }
            total = EmcPrice.add(total, EmcPrice.cost(minPrice, requirement.perSet));
        }
        return total;
    }

    /**
     * 布局指纹（P-03，2026-12-30 实施）：「对象 identity + 内容廉价签名」两级缓存。
     *
     * <p>为什么不能只做 identity：HEI 会<b>复用同一个 {@code RecipeLayout} 实例</b>并在同一
     * {@code RecipesGui} 内换页/换配方（内容变、对象不变），且换页<b>不触发 {@code GuiOpenEvent}</b>。
     * 只按 identity 命中就会把上一份内容的指纹返回，连带 {@code planCached} /
     * {@code isContainerTransferable} / {@code isCurrentLayout} 三处拿到过期指纹。</p>
     *
     * <p>为什么不能每帧重算全量指纹：原实现每帧把 36 格 + 每候选的 NBT 转字符串（{@code NBTTagCompound.toString()}
     * 是整棵树的递归拼接）。这里先算 O(候选数) 次 int 运算的 {@link #cheapSignature}，
     * 只有签名真的变了才回落到全量计算。</p>
     *
     * <p>key 语义已核：JEI 4.24.0.1043 与 HEI 4.38.1 的 {@code mezz.jei.gui.recipes.RecipeLayout}
     * <b>都没有覆写 {@code equals/hashCode}</b>（{@code javap} 已核），故 {@code WeakHashMap} 用的是
     * identity 语义，不存在「不同布局被判成同一个 key」的串用风险。</p>
     */
    public static long fingerprint(RecipeLayout layout) {
        if (layout == null) {
            return 0L;
        }
        long signature = cheapSignature(layout);
        FpEntry entry = FP_CACHE.get(layout);
        if (entry != null && entry.signature == signature) {
            return entry.fingerprint;
        }
        long computed = computeFingerprint(layout);
        FP_CACHE.put(layout, new FpEntry(signature, computed));
        return computed;
    }

    /** 指纹缓存条目：内容廉价签名 + 对应的全量指纹。 */
    private static final class FpEntry {
        private final long signature;
        private final long fingerprint;

        private FpEntry(long signature, long fingerprint) {
            this.signature = signature;
            this.fingerprint = fingerprint;
        }
    }

    /** GUI 切换时的内存回收兜底（不作为失效的唯一手段；换页失效靠 cheapSignature）。 */
    public static void clearFingerprintCache() {
        FP_CACHE.clear();
    }

    /**
     * 内容廉价签名：只读「类别 uid + 每槽键 + 是否输入 + 每个候选的 id/meta/count」，
     * <b>不做 NBT 序列化、不建字符串</b>。同一布局换页时必然变化，因此天然承担失效职责。
     */
    public static long cheapSignature(IRecipeLayout layout) {
        if (layout == null) {
            return 0L;
        }
        long signature = mix(SIGNATURE_SEED, layout.getRecipeCategory().getUid());
        Map<Integer, ? extends IGuiIngredient<ItemStack>> ingredients =
                layout.getItemStacks().getGuiIngredients();
        // R-11 修复（2026-12-31）：改为按 key 归一的 entrySet 单次遍历——不再 keySet() + get() 两次查找
        // （阿里手册集合处理：使用 entrySet 遍历 Map 类集合 KV），同时保持按槽号升序的确定性签名。
        Map<Integer, ? extends IGuiIngredient<ItemStack>> sorted = new TreeMap<>(ingredients);
        for (Map.Entry<Integer, ? extends IGuiIngredient<ItemStack>> entry : sorted.entrySet()) {
            IGuiIngredient<ItemStack> ingredient = entry.getValue();
            signature = mix(signature, entry.getKey().longValue());
            signature = mix(signature, ingredient.isInput() ? 1 : 0);
            for (ItemStack stack : ingredient.getAllIngredients()) {
                if (stack == null || stack.isEmpty()) {
                    signature = mix(signature, 0);
                    continue;
                }
                signature = mix(signature, stack.getItem().getRegistryName() == null
                        ? 0 : stack.getItem().getRegistryName().hashCode());
                signature = mix(signature, stack.getItemDamage());
                signature = mix(signature, stack.getCount());
            }
        }
        return signature;
    }

    private static long computeFingerprint(RecipeLayout layout) {
        long hash = mix(FINGERPRINT_SEED, layout.getRecipeCategory().getUid());
        Map<Integer, ? extends IGuiIngredient<ItemStack>> ingredients =
                layout.getItemStacks().getGuiIngredients();
        Map<Integer, ? extends IGuiIngredient<ItemStack>> sorted = new TreeMap<>(ingredients);
        for (Map.Entry<Integer, ? extends IGuiIngredient<ItemStack>> entry : sorted.entrySet()) {
            IGuiIngredient<ItemStack> ingredient = entry.getValue();
            hash = mix(hash, entry.getKey().longValue());
            hash = mix(hash, ingredient.isInput() ? 1 : 0);
            for (ItemStack stack : ingredient.getAllIngredients()) {
                if (stack == null || stack.isEmpty()) {
                    hash = mix(hash, 0);
                } else {
                    hash = mix(hash, stack.getItem().getRegistryName() == null
                            ? 0 : stack.getItem().getRegistryName().hashCode());
                    hash = mix(hash, stack.getItemDamage());
                    hash = mix(hash, stack.getCount());
                    // P-03：不再 String.valueOf(getTagCompound())；NBTBase.hashCode() 已实测
                    // 「11 个叶子标签全部覆写且值参与运算」，可以当指纹用（见方案 §P-03 F-7）。
                    hash = mix(hash, stack.getTagCompound() == null ? 0 : stack.getTagCompound().hashCode());
                }
            }
        }
        return hash;
    }

    private static long mix(long hash, Object value) {
        return HASH_MULTIPLIER * hash + (value == null ? 0 : value.hashCode());
    }

    private static long mix(long hash, long value) {
        return HASH_MULTIPLIER * hash + value;
    }

    private static ItemStack displayed(IGuiIngredient<ItemStack> ingredient) {
        ItemStack displayed = ItemMatch.single(ingredient.getDisplayedIngredient());
        if (displayed != null) {
            ItemStack original = ingredient.getDisplayedIngredient();
            displayed.setCount(Math.max(1, original.getCount()));
            return displayed;
        }
        for (ItemStack candidate : ingredient.getAllIngredients()) {
            if (candidate != null && !candidate.isEmpty()) {
                return candidate.copy();
            }
        }
        return null;
    }

    /** 背包快照：复用缓冲，避免每帧 36 次 {@code ItemStack.copy()} 之外的 ArrayList 分配（P-04）。 */
    private static List<ItemStack> snapshot(EntityPlayer player) {
        List<ItemStack> result = INVENTORY_BUFFER;
        result.clear();
        for (ItemStack stack : player.inventory.mainInventory) {
            result.add(stack == null || stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
        }
        return result;
    }

    private static int available(List<ItemStack> inventory, ItemStack wanted) {
        int count = 0;
        for (ItemStack stack : inventory) {
            if (ItemMatch.same(stack, wanted)) {
                count = Math.min(MAX_ACCUMULATED_COUNT, count + stack.getCount());
            }
        }
        return count;
    }

    private static void consume(List<ItemStack> inventory, ItemStack wanted, int count) {
        int remaining = count;
        for (ItemStack stack : inventory) {
            if (remaining <= 0) {
                return;
            }
            if (ItemMatch.same(stack, wanted)) {
                int used = Math.min(remaining, stack.getCount());
                stack.shrink(used);
                remaining -= used;
            }
        }
    }

    private static final class Requirement {
        private final List<ItemStack> candidates;
        private final int perSet;

        private Requirement(List<ItemStack> candidates, int perSet) {
            this.candidates = candidates;
            this.perSet = perSet;
        }
    }

    private static final class Candidate {
        private final ItemStack stack;
        private final int available;
        private final int missing;
        private final long cost;

        private Candidate(ItemStack stack, int available, int missing, long cost) {
            this.stack = stack;
            this.available = available;
            this.missing = missing;
            this.cost = cost;
        }
    }
}
