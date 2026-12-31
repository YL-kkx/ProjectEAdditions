package com.ylkkx.projecteadditions.net;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import moze_intel.projecte.api.ProjectEAPI;
import moze_intel.projecte.api.capabilities.IKnowledgeProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * P-01：客户端把轻量包的 EMC 写回自己的 capability。
 *
 * <p>只动数值不动知识：任何真实的「学新物品」仍走服务端 {@code provider.sync(player)} 全量包，
 * 所以客户端不会漂移。写入必须在客户端主线程（{@code addScheduledTask}），
 * 因为 {@code getClientTransmutationProps} 背后的 {@code EntityPlayerSP} capability 只在主线程被其他代码读。</p>
 *
 * <p>第五轮修复（B-11）：包体已去掉 {@code windowId}（EMC 是玩家级全局量，不绑定容器），
 * 不再存在「收到却从未读取」的字段。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class HandlerEmcSync implements IMessageHandler<PacketEmcSync, IMessage> {

    @Override
    public IMessage onMessage(PacketEmcSync message, MessageContext ctx) {
        if (!ctx.side.isClient()) {
            return null;
        }
        final long emc = message.emc;
        Minecraft minecraft = Minecraft.getMinecraft();
        minecraft.addScheduledTask(() -> {
            EntityPlayer player = minecraft.player;
            if (player == null) {
                return;
            }
            IKnowledgeProvider provider = player.getCapability(ProjectEAPI.KNOWLEDGE_CAPABILITY, null);
            if (provider == null) {
                return;
            }
            // 上游 setEmc 是裸字段赋值（javap 已核：仅 putfield），客户端写入安全。
            provider.setEmc(emc);
            if (ProjectEAdditionsMod.LOGGER.isDebugEnabled()) {
                ProjectEAdditionsMod.LOGGER.debug("[peadd] client emc synced to {}", emc);
            }
        });
        return null;
    }
}
