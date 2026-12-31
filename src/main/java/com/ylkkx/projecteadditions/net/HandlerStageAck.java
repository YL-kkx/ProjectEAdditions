package com.ylkkx.projecteadditions.net;

import com.ylkkx.projecteadditions.client.ProjectEAdditionsGate;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * 客户端 ACK 处理器。
 *
 * <p>F-8（2026-12-30 实施）：discriminator 必须在**两端**都注册（{@code FMLIndexedMessageToMessageCodec.encode}
 * 在发送侧查类型表，查不到直接抛 {@code Undefined discriminator}）。因此本类会由
 * {@code ProjectEAdditionsNetwork.init()} 在两端注册；服务端永远不会真的收到这个包，
 * 这里再加一层 side 守卫，避免服务端误加载客户端类（{@code Minecraft}）时踩 NoClassDefFoundError。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class HandlerStageAck implements IMessageHandler<PacketStageAck, IMessage> {

    @Override
    public IMessage onMessage(PacketStageAck message, MessageContext ctx) {
        if (message.invalid || !ctx.side.isClient()) {
            return null;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        minecraft.addScheduledTask(() -> ProjectEAdditionsGate.onAck(message));
        return null;
    }
}
