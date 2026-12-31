package com.ylkkx.projecteadditions.net;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.server.StageService;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import java.util.Collections;

/**
 * PacketStage 的服务端处理：切到服务端主线程执行补料事务。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class HandlerStage implements IMessageHandler<PacketStage, IMessage> {

    @Override
    public IMessage onMessage(PacketStage message, MessageContext ctx) {
        if (message.invalid) {
            // P-15：解码失败包静默丢弃（fromBytes 已记 warn），绝不在网络线程抛异常。
            return null;
        }
        EntityPlayerMP player = ctx.getServerHandler().player;
        final String requestId = message.requestId;
        player.getServer().addScheduledTask(() -> {
            try {
                StageService.stage(player, message);
            } catch (RuntimeException t) {
                // R-04：只兜 RuntimeException。原先把 Error（OOM/StackOverflow）也一并吞掉并回 ACK，
                // 会让真正的致命错误表现为「补料失败」，反而掩盖问题。
                ProjectEAdditionsMod.LOGGER.error("ProjectE Additions staging task failed", t);
                ProjectEAdditionsNetwork.CHANNEL.sendTo(new PacketStageAck(requestId, false,
                        "projecteadditions.reason.failed", Collections.emptyList()), player);
            }
        });
        return null;
    }
}
