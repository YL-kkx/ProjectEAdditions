package com.ylkkx.projecteadditions.core;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.net.PacketEmcSync;
import com.ylkkx.projecteadditions.net.ProjectEAdditionsNetwork;
import moze_intel.projecte.api.ProjectEAPI;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import moze_intel.projecte.api.event.PlayerAttemptLearnEvent;
import moze_intel.projecte.utils.EMCHelper;
import moze_intel.projecte.utils.PlayerHelper;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.FMLCommonHandler;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 买卖 / 学习 / 过滤 / 上限的纯逻辑（静态风格对齐 StageService）。
 *
 * <p>硬规约：provider 解析 = 直取在线玩家 capability（离线即无玩家对象 → 离线拒绝），
 * 写操作以「setEmc 后回读生效」为最终判据（§9.7）。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class EmcInterfaceService {

    /**
     * 在线玩家 capability 实例的代际号（M-09 修复，2026-12-31）。
     *
     * <p>玩家下线/重登会重建 {@code EntityPlayerMP} 与挂在它身上的 capability 实例，
     * 而 TE 缓存的 {@code IKnowledgeProvider} 仍指向被丢弃的旧实例——写进旧实例的 EMC 不会跟随存档，
     * 表现为「扣款自证一致但实际没扣」（F-10 吞噬货币路径）。登录/登出各 bump 一次，
     * TE 侧只比一个 {@code volatile long} 就能让缓存失效，无需遍历全图 TE。</p>
     */
    private static final AtomicLong PROVIDER_EPOCH = new AtomicLong();

    private EmcInterfaceService() {
    }

    /** 当前 capability 代际号（只读，O(1)）。 */
    public static long providerEpoch() {
        return PROVIDER_EPOCH.get();
    }

    /** 推进 capability 代际号：玩家登录 / 登出 / 服务器停止时调用（服务端主线程）。 */
    public static void bumpProviderEpoch() {
        PROVIDER_EPOCH.incrementAndGet();
    }

    /**
     * F-07（2026-12-31）：日志脱敏——只保留 owner UUID 前 8 位。
     *
     * <p>阿里手册安全规约【强制】：用户敏感数据不得直接展示。UUID 属唯一标识类信息，
     * 日志一旦外发（服务器公开日志/问题反馈）即可反查到具体玩家，故统一截断。</p>
     */
    public static String maskedOwner(UUID owner) {
        if (owner == null) {
            return "unknown";
        }
        String raw = owner.toString();
        return raw.substring(0, 8) + "...";
    }

    /**
     * 把服务端 EMC 数值推给客户端（P-01 / P-26：8 字节轻量包 + 记分板），
     * 替代「为了一个数字发全量知识包」的 {@code provider.sync(player)}。
     *
     * <p>B-01 修复（2026-12-31）：补料路径（{@code StageService}）与 TE 派发共用本方法，
     * 全量知识包只留给「真的学到新物品」的路径。</p>
     *
     * @param player 目标玩家，可为 null（直接返回）
     * @param emc    服务端权威 EMC 值
     */
    public static void pushEmc(EntityPlayerMP player, long emc) {
        if (player == null) {
            return;
        }
        ProjectEAdditionsNetwork.CHANNEL.sendTo(new PacketEmcSync(emc), player);
        int score = (int) Math.min(emc, (long) Integer.MAX_VALUE);
        if (score < 0) {
            score = 0;
        }
        PlayerHelper.updateScore(player, PlayerHelper.SCOREBOARD_EMC, score);
    }

    /** 在线玩家 capability 直取；未绑定 / 离线 / 服务未启动一律 null（调用方按离线拒绝处理）。 */
    public static IKnowledgeProvider getProvider(UUID owner) {
        EntityPlayerMP player = getOnlinePlayer(owner);
        if (player == null) {
            return null;
        }
        return player.getCapability(ProjectEAPI.KNOWLEDGE_CAPABILITY, null);
    }

    public static EntityPlayerMP getOnlinePlayer(UUID owner) {
        if (owner == null) {
            return null;
        }
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server == null) {
            return null;
        }
        return server.getPlayerList().getPlayerByUUID(owner);
    }

    /** 单件买价（调用方负责 × count）。 */
    public static long buyPrice(ItemStack stack) {
        return EMCHelper.getEmcValue(stack);
    }

    /** 单件卖价（调用方负责 × count）。 */
    public static long sellPrice(ItemStack stack) {
        return EMCHelper.getEmcSellValue(stack);
    }

    /** 第一类零价判定统一入口：包装 doesItemHaveEmc（不可用 getEmcValue==0 代替）。 */
    public static boolean hasEmc(ItemStack stack) {
        return EMCHelper.doesItemHaveEmc(stack);
    }

    /** FILTER = 严格 NBT + 耐久复合判定（1.12.2 耐久不进 NBT，必须叠加 isItemDamaged）。 */
    public static boolean passesFilter(ItemStack stack, NbtMode mode) {
        if (mode == NbtMode.IGNORE) {
            return true;
        }
        return !(stack.hasTagCompound() || stack.isItemDamaged());
    }

    /** 事务扣 EMC：回读校验不符视为不可写并回滚。 */
    public static boolean withdraw(IKnowledgeProvider provider, long cost, UUID owner) {
        if (provider == null || cost < 0L) {
            return false;
        }
        try {
            long before = provider.getEmc();
            if (before < cost) {
                return false;
            }
            long expected = before - cost;
            provider.setEmc(expected);
            if (provider.getEmc() != expected) {
                ProjectEAdditionsMod.LOGGER.warn(
                        "EMC interface: withdraw not applied (readback mismatch), rolling back for {}",
                        maskedOwner(owner));
                restoreQuietly(provider, before, owner);
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            ProjectEAdditionsMod.LOGGER.warn("EMC interface: withdraw failed for {}", maskedOwner(owner), e);
            return false;
        }
    }

    /** 事务加 EMC：回读校验不符视为不可写并回滚。 */
    public static boolean deposit(IKnowledgeProvider provider, long amount, UUID owner) {
        if (provider == null || amount < 0L) {
            return false;
        }
        if (amount == 0L) {
            return true;
        }
        try {
            long before = provider.getEmc();
            long expected = EmcPrice.add(before, amount);
            provider.setEmc(expected);
            if (provider.getEmc() != expected) {
                ProjectEAdditionsMod.LOGGER.warn(
                        "EMC interface: deposit not applied (readback mismatch), rolling back for {}",
                        maskedOwner(owner));
                restoreQuietly(provider, before, owner);
                return false;
            }
            return true;
        } catch (ArithmeticException e) {
            ProjectEAdditionsMod.LOGGER.warn("EMC interface: EMC overflow while depositing for {}",
                    maskedOwner(owner));
            return false;
        } catch (RuntimeException e) {
            ProjectEAdditionsMod.LOGGER.warn("EMC interface: deposit failed for {}", maskedOwner(owner), e);
            return false;
        }
    }

    /**
     * 加 EMC + 学习（§9.7）。addKnowledge 返回值只记日志、不回滚（全知识玩家恒 false）；
     * 异常路径回滚 EMC 增量。调用前 handler 已用账本索引做过 O(1) 判重快路径。
     */
    public static boolean depositAndLearn(IKnowledgeProvider provider, ItemStack stack, UUID owner) {
        if (provider == null || stack == null || stack.isEmpty()) {
            return false;
        }
        long cost;
        try {
            cost = EmcPrice.cost(sellPrice(stack), stack.getCount());
        } catch (IllegalArgumentException | ArithmeticException e) {
            // R-02 修复（2026-12-31）：EmcPrice.cost 的乘法溢出抛 ArithmeticException，
            // 与 IllegalArgumentException 不是同一类型族，只捕后者会漏掉溢出路径。
            ProjectEAdditionsMod.LOGGER.warn("EMC interface: invalid sell price, deposit rejected", e);
            return false;
        }
        if (!deposit(provider, cost, owner)) {
            return false;
        }
        try {
            learn(provider, getOnlinePlayer(owner), stack);
            return true;
        } catch (RuntimeException e) {
            if (cost > 0L) {
                subtractQuietly(provider, cost, owner);
            }
            ProjectEAdditionsMod.LOGGER.warn("EMC interface: learning failed, deposit rolled back", e);
            return false;
        }
    }

    /**
     * 学习：post PlayerAttemptLearnEvent（可取消）→ addKnowledge。
     *
     * @return 是否视为已学习（addKnowledge 返回值在全知识玩家恒 false，不作拒收判据）
     */
    public static boolean learn(IKnowledgeProvider provider, EntityPlayer player, ItemStack stack) {
        if (provider == null || stack == null || stack.isEmpty()) {
            return false;
        }
        if (player != null) {
            PlayerAttemptLearnEvent event = new PlayerAttemptLearnEvent(player, stack);
            MinecraftForge.EVENT_BUS.post(event);
            if (event.isCanceled()) {
                return false;
            }
        }
        boolean added = provider.addKnowledge(stack);
        if (!added) {
            ProjectEAdditionsMod.LOGGER.debug(
                    "EMC interface: addKnowledge returned false (full knowledge or already known); not rolling back");
        }
        return true;
    }

    /**
     * 回滚到指定 EMC（尽力而为）。
     *
     * <p>M-02 修复（2026-12-31）：catch 里必须留痕——回滚失败意味着「钱已经动了但账没对上」，
     * 是资金链上最需要被看见的异常，不能静默（阿里手册异常日志规约：异常不得吞掉）。</p>
     */
    private static void restoreQuietly(IKnowledgeProvider provider, long value, UUID owner) {
        try {
            provider.setEmc(value);
        } catch (RuntimeException e) {
            ProjectEAdditionsMod.LOGGER.warn(
                    "EMC interface: rollback to {} failed for {} (provider not writable)",
                    value, maskedOwner(owner), e);
        }
    }

    private static void subtractQuietly(IKnowledgeProvider provider, long amount, UUID owner) {
        try {
            long current = provider.getEmc();
            provider.setEmc(Math.max(0L, current - amount));
        } catch (RuntimeException e) {
            ProjectEAdditionsMod.LOGGER.warn(
                    "EMC interface: subtract rollback of {} failed for {}", amount, maskedOwner(owner), e);
        }
    }
}
