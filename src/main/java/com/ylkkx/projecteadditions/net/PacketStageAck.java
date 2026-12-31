package com.ylkkx.projecteadditions.net;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 补料 ACK（P-10，2026-12-30 实施：瘦身）。
 *
 * <p><b>旧协议</b>：回传完整 {@code ItemStack}（含 NBT），36 槽最多 1.4–18 KB；而这些栈本来就是客户端
 * 在 {@code PacketStage} 里刚发上来的，服务端再回一遍纯属浪费。</p>
 *
 * <p><b>新协议</b>：每个槽只回 {@code (inventorySlot, entryIndex, count)} —— 客户端拿
 * {@code pending.plan.entries[entryIndex].stack} 自己复原，包体与 NBT 体积无关。</p>
 *
 * <p><b>顺序契约（I-3）</b>：服务端严格按 {@code entries} 顺序、以 {@code max(1, maxStackSize)} 逐条拆槽写入
 * （{@code StageService#stage}），每拆一份就记下它来自哪个 {@code entryIndex}；客户端**不需要**按顺序猜，
 * 因为 {@code entryIndex} 是显式回传的。这样即使服务端以后改了拆分策略（排序、过滤、合并），
 * 只要继续正确填 {@code entryIndex}，客户端无需同步修改。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class PacketStageAck implements IMessage {

    /** 一次 ACK 最多回 36 个槽（与 StageService 的 36 槽上限同源）。 */
    public static final int MAX_SLOTS = 36;

    public String requestId = "";
    public boolean accepted;
    public String reason = "";
    public List<Slot> slots = new ArrayList<>();
    /** P-15：解码校验失败标记，fromBytes 只置位不抛异常。 */
    public boolean invalid;

    public PacketStageAck() {
    }

    public PacketStageAck(String requestId, boolean accepted, String reason, List<Slot> slots) {
        this.requestId = requestId == null ? "" : requestId;
        this.accepted = accepted;
        this.reason = reason == null ? "" : reason;
        // R-06：构造期就把槽数夹到协议上限，保证「编码侧不可能写出解码侧会拒收的包」。
        this.slots = slots == null ? Collections.emptyList() : capSlots(slots);
    }

    /**
     * R-06（2026-12-31）：编码侧与解码侧的 {@link #MAX_SLOTS} 守卫必须对称。
     * 原来只有 {@link #fromBytes} 校验，服务端若传入超过 36 个槽，客户端会整包判 invalid 丢弃，
     * 现象是「补料成功但客户端不落地」，极难定位。
     */
    private static List<Slot> capSlots(List<Slot> slots) {
        if (slots.size() <= MAX_SLOTS) {
            return slots;
        }
        ProjectEAdditionsMod.LOGGER.warn("ProjectE Additions ACK slot list truncated: {} > {}", slots.size(), MAX_SLOTS);
        return new ArrayList<>(slots.subList(0, MAX_SLOTS));
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        requestId = ByteBufUtils.readUTF8String(buf);
        accepted = buf.readBoolean();
        reason = ByteBufUtils.readUTF8String(buf);
        int size = buf.readInt();
        if (size < 0 || size > MAX_SLOTS) {
            ProjectEAdditionsMod.LOGGER.warn(
                    "ProjectE Additions ACK rejected: invalid slot count {} (requestId={})", size, requestId);
            invalid = true;
            slots = Collections.emptyList();
            return;
        }
        slots = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            slots.add(new Slot(buf.readInt(), buf.readInt(), buf.readInt()));
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, requestId);
        buf.writeBoolean(accepted);
        ByteBufUtils.writeUTF8String(buf, reason);
        // R-06：即使 slots 被外部（公开字段）改成超限集合，这里也截断，绝不让对端收到必被拒收的包。
        int size = Math.min(slots.size(), MAX_SLOTS);
        if (slots.size() > MAX_SLOTS) {
            ProjectEAdditionsMod.LOGGER.warn(
                    "ProjectE Additions ACK encode: slots {} exceeds {}, only first {} are sent",
                    slots.size(), MAX_SLOTS, size);
        }
        buf.writeInt(size);
        for (int i = 0; i < size; i++) {
            Slot slot = slots.get(i);
            buf.writeInt(slot.inventorySlot);
            buf.writeInt(slot.entryIndex);
            buf.writeInt(slot.count);
        }
    }

    /** 单个已写入槽位：写进了哪个背包槽、来自 plan 的第几个条目、放了多少件。 */
    public static final class Slot {
        public final int inventorySlot;
        public final int entryIndex;
        public final int count;

        public Slot(int inventorySlot, int entryIndex, int count) {
            this.inventorySlot = inventorySlot;
            this.entryIndex = entryIndex;
            this.count = count;
        }
    }
}
