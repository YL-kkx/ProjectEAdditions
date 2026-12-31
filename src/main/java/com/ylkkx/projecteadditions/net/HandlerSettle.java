package com.ylkkx.projecteadditions.net;

import com.ylkkx.projecteadditions.server.StageService;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * PacketSettle 的服务端处理：把账本标记为可结算。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class HandlerSettle implements IMessageHandler<PacketSettle, IMessage> {

    @Override
    public IMessage onMessage(PacketSettle message, MessageContext ctx) {
        EntityPlayerMP player = ctx.getServerHandler().player;
        player.getServer().addScheduledTask(() -> StageService.requestSettle(player, message.requestId));
        return null;
    }
}
