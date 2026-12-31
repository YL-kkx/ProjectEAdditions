package com.ylkkx.projecteadditions.net;

import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;

/**
 * P-01（2026-12-30 实施 / 2026-12-31 收敛为 8 字节）：轻量 EMC 同步包。
 *
 * <p>为什么不复用上游 {@code provider.sync(player)}：PE 的 {@code KnowledgeImpl$DefaultImpl.sync}
 * 每次都全量 {@code serializeNBT()} 知识列表，客户端 {@code deserializeNBT} 还要跑
 * {@code pruneDuplicateKnowledge()} 的 O(N²) 双层比较（N=8000 时约 0.6 s）。
 * 而客户端只需要一个 long 的 EMC 数字：{@code setEmc(long)} 在 1.12.2 是纯 {@code putfield}，
 * 无发包、无事件、无副作用，客户端直接写是安全的。</p>
 *
 * <p>包体 = 8 B（long），与 N 无关。原设计里附带 4 B 的 {@code windowId}（总计 12 B），
 * 但 EMC 是玩家级全局量、与打开的容器无关（漏斗/AE2 触发的交易根本不需要 GUI），
 * 用它做「容器校验」只会误丢合法数值，故在第五轮修复中删除该字段，包体收敛为 8 B。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class PacketEmcSync implements IMessage {

    public long emc;

    public PacketEmcSync() {
    }

    public PacketEmcSync(long emc) {
        this.emc = emc;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        emc = buf.readLong();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeLong(emc);
    }
}
