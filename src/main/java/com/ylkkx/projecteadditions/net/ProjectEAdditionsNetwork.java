package com.ylkkx.projecteadditions.net;

import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

/**
 * 网络通道与包 id 注册（stage / stageAck / settle / emcSync 四包，两端同时注册）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ProjectEAdditionsNetwork {

    /** 包 id 分配（全局唯一、两端必须一致）：0 = Stage、1 = StageAck、2 = Settle、3 = EmcSync。 */
    public static final int ID_STAGE = 0;
    public static final int ID_STAGE_ACK = 1;
    public static final int ID_SETTLE = 2;
    public static final int ID_EMC_SYNC = 3;

    public static SimpleNetworkWrapper CHANNEL;

    private ProjectEAdditionsNetwork() {
    }

    /**
     * 注册所有 discriminated 消息。
     *
     * <p>F-8（2026-12-30 实施）：{@code SimpleNetworkWrapper.registerMessage} 的 {@code recvSide} 只决定
     * handler 在哪个线程/侧执行，discriminator 本身是**进程级**注册（{@code addDiscriminator} 无条件执行）。
     * 而 {@code FMLIndexedMessageToMessageCodec.encode} 在**发送侧**查类型表 → 因此
     * <b>每个 id 必须在两端都注册</b>，否则专用服务器发 ACK 时直接抛 {@code Undefined discriminator}。
     * 旧写法把 Ack 只注册在客户端代理里，属于潜伏缺陷（单机同 JVM 测不出来）。</p>
     */
    public static void init() {
        if (CHANNEL != null) {
            return;
        }
        CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel("projecteadditions:main");
        CHANNEL.registerMessage(HandlerStage.class, PacketStage.class, ID_STAGE, Side.SERVER);
        CHANNEL.registerMessage(HandlerSettle.class, PacketSettle.class, ID_SETTLE, Side.SERVER);
        // 两端都注册：服务端只负责 encode（发送），客户端负责 decode + 落地到渲染线程。
        CHANNEL.registerMessage(HandlerStageAck.class, PacketStageAck.class, ID_STAGE_ACK, Side.CLIENT);
        CHANNEL.registerMessage(HandlerEmcSync.class, PacketEmcSync.class, ID_EMC_SYNC, Side.CLIENT);
    }
}
