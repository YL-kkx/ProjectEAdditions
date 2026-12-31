package com.ylkkx.projecteadditions.net;

import io.netty.buffer.ByteBuf;
import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.core.StageRequest;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 补料请求包（客户端 → 服务端：requestId + windowId + 条目列表，条目数受 MAX_ENTRIES 约束）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class PacketStage implements IMessage {

    /** 上限契约：一次补料最多 36 个条目（与 StageService 的 36 槽上限、ACK 36 槽同源）。 */
    public static final int MAX_ENTRIES = 36;

    public String requestId = "";
    public int windowId;
    public List<StageRequest.Entry> entries = new ArrayList<>();
    /**
     * P-15：解码校验失败标记。netty IO 线程里 throw 会直接断连/踢人，
     * 因此 fromBytes 只置位、绝不抛异常，由 handler 静默丢弃并记 warn。
     */
    public boolean invalid;

    public PacketStage() {
    }

    public PacketStage(String requestId, int windowId, List<StageRequest.Entry> entries) {
        this.requestId = requestId == null ? "" : requestId;
        this.windowId = windowId;
        // C-01（2026-12-31）：不再直接持有调用方的可变 List——与 StageRequest 的防御式拷贝口径统一，
        // 避免编码线程与调用方同时改动同一集合（ConcurrentModificationException）。
        this.entries = entries == null
                ? new ArrayList<>()
                : new ArrayList<>(entries);
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        requestId = ByteBufUtils.readUTF8String(buf);
        windowId = buf.readInt();
        int size = buf.readInt();
        if (size < 0 || size > MAX_ENTRIES) {
            ProjectEAdditionsMod.LOGGER.warn(
                    "ProjectE Additions stage packet rejected: invalid entry count {} (requestId={})",
                    size, requestId);
            invalid = true;
            entries = Collections.emptyList();
            return;
        }
        entries = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            ItemStack stack = ByteBufUtils.readItemStack(buf);
            entries.add(new StageRequest.Entry(stack, buf.readInt()));
        }
    }

    /**
     * 编码。
     *
     * <p>R-10 修复（2026-12-31）：入口做防御——{@code entries} 为 null 按空列表、单条为 null 或
     * {@code stack} 为 null 时写空栈。否则一旦上游漏判，NPE 会直接发生在 Netty 编码线程上
     * （表现为断连，而不是一条可定位的日志）。</p>
     */
    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, requestId == null ? "" : requestId);
        buf.writeInt(windowId);
        List<StageRequest.Entry> safe = entries == null ? Collections.<StageRequest.Entry>emptyList() : entries;
        buf.writeInt(safe.size());
        for (StageRequest.Entry entry : safe) {
            if (entry == null) {
                ByteBufUtils.writeItemStack(buf, ItemStack.EMPTY);
                buf.writeInt(0);
            } else {
                ByteBufUtils.writeItemStack(buf, entry.stack == null ? ItemStack.EMPTY : entry.stack);
                buf.writeInt(entry.count);
            }
        }
    }
}
