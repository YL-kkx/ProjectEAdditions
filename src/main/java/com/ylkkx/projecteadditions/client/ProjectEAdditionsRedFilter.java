package com.ylkkx.projecteadditions.client;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import com.ylkkx.projecteadditions.core.KnowledgeIndex;
import mezz.jei.api.gui.IGuiIngredient;
import mezz.jei.api.gui.IRecipeLayout;
import moze_intel.projecte.api.ProjectEAPI;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import moze_intel.projecte.api.event.PlayerKnowledgeChangeEvent;
import moze_intel.projecte.utils.EMCHelper;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * JEI「缺失材料」红框的 EMC 补料豁免判定。
 * 只判知识：缺口槽的任一候选只要有 EMC 知识，该槽就不标红；余额、件数、单价一律不参与（拍板 1、2）。
 *
 * <p>2026-12-30 实施：知识索引改为全局 {@link KnowledgeIndex}（P-02，按侧隔离 + 不可变快照），
 * 相关分配与缓存按 P-11 收紧——知识判定的 O(1) 化由快照承担，本类只剩「结果缓存 + 少分配」。</p>
 *
 * <p><b>线程归属</b>（B-12）：本类全部方法只允许在<b>客户端主线程（渲染线程）</b>调用，
 * 也只在该线程读写下面 4 个 static 缓存字段；跨线程访问一律视为 bug，不做同步保护。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ProjectEAdditionsRedFilter {

    /** 上一次过滤结果（按「布局廉价签名 + 知识版本 + 原始槽位集合指纹」缓存，P-11）。 */
    private static long cachedSignature = Long.MIN_VALUE;
    /** 上次命中缓存时的知识版本（{@link KnowledgeIndex#revision()}），知识变更即失效。 */
    private static long cachedKnowledgeRevision = Long.MIN_VALUE;
    /** 上次命中缓存时的原始槽位集合指纹（{@code slots.hashCode()}）。 */
    private static int cachedSlotsHash;
    private static List<Integer> cachedResult;

    private ProjectEAdditionsRedFilter() {
    }

    /**
     * 剔除「有 EMC 知识」的缺口槽，返回仍需标红的槽位索引（升序）。
     *
     * @param slots  原版缺失槽位集合，可为 null（为 null 时按空集合处理）
     * @param layout 当前配方布局，只为取 getGuiIngredients()
     * @param player 客户端玩家，可为 null（保守返回原集合）
     * @return 新集合，永不为 null；调用方直接替换字段，不要原地修改入参
     */
    public static List<Integer> filter(Collection<Integer> slots, IRecipeLayout layout, EntityPlayer player) {
        if (slots == null || slots.isEmpty()) {
            return Collections.emptyList();
        }
        if (!ProjectEAdditionsConfig.enabled
                || !ProjectEAdditionsConfig.emcExemptMissingSlots
                || layout == null || player == null) {
            return immutableCopy(slots);
        }
        IKnowledgeProvider provider = player.getCapability(ProjectEAPI.KNOWLEDGE_CAPABILITY, null);
        if (provider == null) {
            // 无 ProjectE 能力：安全降级，一律不豁免（保持原版全红）。
            return immutableCopy(slots);
        }
        // P-11：同一帧内 `showError` 会被反复调用，按「布局 + 知识版本 + 槽位集合」缓存结果，
        // 命中即零分配返回（不再每帧 3 个 ArrayList + 一次 sort）。
        long signature = ProjectEAdditionsPlanner.cheapSignature(layout);
        long revision = KnowledgeIndex.revision();
        int slotsHash = slots.hashCode();
        List<Integer> cached = cachedResult;
        if (cached != null && cachedSignature == signature
                && cachedKnowledgeRevision == revision && cachedSlotsHash == slotsHash) {
            return cached;
        }
        KnowledgeIndex.Snapshot snapshot = KnowledgeIndex.client(player.getUniqueID(), provider);
        Map<Integer, ? extends IGuiIngredient<ItemStack>> ingredients =
                layout.getItemStacks().getGuiIngredients();
        List<Integer> sorted = new ArrayList<>(slots);
        Collections.sort(sorted);
        List<Integer> kept = new ArrayList<>(sorted.size());
        for (Integer slotIndex : sorted) {
            // 只判知识：有知识即豁免。余额、件数、数量一律不参与（拍板 1、2）。
            if (!fillableByKnowledge(ingredients.get(slotIndex), snapshot)) {
                kept.add(slotIndex);
            }
        }
        cachedSignature = signature;
        cachedKnowledgeRevision = revision;
        cachedSlotsHash = slotsHash;
        // 缓存对外暴露的是**不可变视图**：同一个实例会被 Mixin 直接赋给 error 的 slots 字段并跨帧持有，
        // 若返回可变 List，一旦外部（JEI/其他 mixin）改动，下一帧就会拿着被污染的"缓存"。
        // R-06 修复（2026-12-31）：命中路径与首次计算路径现在返回同一可变性（都不可变），
        // 不再出现「首帧给可变、次帧给不可变」的语义漂移。
        cachedResult = Collections.unmodifiableList(kept);
        if (ProjectEAdditionsMod.LOGGER.isDebugEnabled()) {
            ProjectEAdditionsMod.LOGGER.debug("[peadd] red filter kept={}", cachedResult);
        }
        return cachedResult;
    }

    /** 不可变防御性拷贝：保证所有返回路径的可变性一致（R-06）。 */
    private static List<Integer> immutableCopy(Collection<Integer> slots) {
        return Collections.unmodifiableList(new ArrayList<>(slots));
    }

    /**
     * 该槽能否用 EMC 补齐：任一候选（无 NBT、有 EMC 值）在玩家知识内即可。
     * 与 {@code ProjectEAdditionsPlanner} 的「无 NBT + 有价 + 有知识」单候选口径一致，只是不做件数/余额核算。
     */
    private static boolean fillableByKnowledge(IGuiIngredient<ItemStack> ingredient,
                                               KnowledgeIndex.Snapshot snapshot) {
        if (ingredient == null || !ingredient.isInput()) {
            return false;
        }
        for (ItemStack candidate : ingredient.getAllIngredients()) {
            if (candidate == null || candidate.isEmpty() || candidate.hasTagCompound()) {
                // 带 NBT 的候选不通过 EMC 购买，保守判为不可补。
                continue;
            }
            if (EMCHelper.getEmcValue(candidate) <= 0L || !KnowledgeIndex.knows(snapshot, candidate)) {
                continue;
            }
            return true;
        }
        return false;
    }

    /** 知识变更：单人存档里该事件由集成服务端线程 post，故只置位，不在此处改表。 */
    @SubscribeEvent
    public static void onKnowledgeChange(PlayerKnowledgeChangeEvent event) {
        KnowledgeIndex.invalidate(true);
    }

    /** 界面切换：客户端渲染线程，同样只置位，下一次 filter 时统一重建。 */
    @SubscribeEvent
    public static void onGuiOpen(GuiOpenEvent event) {
        KnowledgeIndex.invalidate(true);
        cachedResult = null;
    }
}
