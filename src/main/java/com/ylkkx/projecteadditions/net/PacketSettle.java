package com.ylkkx.projecteadditions.net;

import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;

/**
 * 结算请求包（客户端 → 服务端，载荷仅 requestId）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class PacketSettle implements IMessage {

    public String requestId = "";

    public PacketSettle() {
    }

    public PacketSettle(String requestId) {
        this.requestId = requestId;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        requestId = ByteBufUtils.readUTF8String(buf);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, requestId);
    }
}
