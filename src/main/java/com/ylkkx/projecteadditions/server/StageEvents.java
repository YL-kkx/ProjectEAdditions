package com.ylkkx.projecteadditions.server;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.core.EmcInterfaceService;
import com.ylkkx.projecteadditions.core.KnowledgeIndex;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/**
 * Forge 事件订阅：服务端 tick 驱动结算；玩家登录/登出推进 capability 代际号。
 *
 * @author ylkkx
 * @since 1.0.0
 */
@Mod.EventBusSubscriber(modid = ProjectEAdditionsMod.MODID)
public final class StageEvents {

    private StageEvents() {
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            StageService.tick(FMLCommonHandler.instance().getMinecraftServerInstance());
        }
    }

    /**
     * 玩家登录：推进 capability 代际号（M-09）。
     *
     * <p>{@code EntityPlayerMP} 与挂在它身上的 {@code IKnowledgeProvider} 是登录时新建的实例，
     * 与上一次会话的对象不是同一个。TE 的只读 provider 缓存必须能感知这次换代，
     * 否则会用上一局的旧 capability 做扣款判定（{@code withdraw} 回读自证一致、实际没扣）。
     * 推进一个 {@code AtomicLong} 是 O(1) 的，不需要遍历全图 TE。</p>
     */
    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        EmcInterfaceService.bumpProviderEpoch();
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.player instanceof EntityPlayerMP) {
            StageService.settleImmediately((EntityPlayerMP) event.player);
        }
        // M-09：下线同样推进代际号——此后任何 TE 的只读缓存都会在下一次访问时自动失效。
        EmcInterfaceService.bumpProviderEpoch();
        // B-11：清掉该玩家的服务端知识快照，避免 SERVER 表随「曾连过的玩家数」无限增长。
        KnowledgeIndex.evict(event.player == null ? null : event.player.getUniqueID());
    }
}
