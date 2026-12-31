package com.ylkkx.projecteadditions.server;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import com.ylkkx.projecteadditions.block.BlockEmcInterface;
import moze_intel.projecte.gameObjs.ObjHandler;
import net.minecraft.block.state.IBlockState;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import org.apache.logging.log4j.Logger;

/**
 * 潜行 + 贤者之石右击切换过滤模式（§7）。
 *
 * <p>1.12.2 潜行右击不会走 Block.onBlockActivated（PlayerControllerMP 直接落 ItemStack.onItemUse），
 * 故切换只能经 PlayerInteractEvent.RightClickBlock 拦截；取消事件同时防贤者之石自身转化。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public class EmcInterfaceInteraction {

    /** R-08：统一用模组 logger（带 modid 名），不再 {@code LogManager.getLogger()} 隐式取当前类名。 */
    private static final Logger LOGGER = ProjectEAdditionsMod.LOGGER;

    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        // 该事件双端都会 post（客户端 PlayerControllerMP / 服务端 PlayerInteractionManager），仅服务端处理。
        World world = event.getWorld();
        if (world == null || world.isRemote) {
            return;
        }
        if (!event.getEntityPlayer().isSneaking()) {
            return;
        }
        BlockPos pos = event.getPos();
        IBlockState state = world.getBlockState(pos);
        if (!(state.getBlock() instanceof BlockEmcInterface)) {
            return;
        }
        ItemStack held = event.getItemStack();
        if (held.isEmpty()) {
            return;
        }
        // 方案 A（§7 K9，2026-12-29 二次修正）：直接比对 ObjHandler.philosStone 字段，不走 registry。
        // PE ItemPE 覆写 func_77655_b 加 "pe_" 前缀，真实注册名为 projecte:pe_philosophers_stone；
        // 旧写法按 projecte:philosophers_stone 查询返回 null，比对恒 false 静默失效。
        Item stone = ObjHandler.philosStone;
        if (stone == null) {
            LOGGER.warn("ObjHandler.philosStone 为 null（PE 注册未完成），贤者之石切换模式不可用。");
            return;
        }
        if (held.getItem() != stone) {
            return;
        }
        ((BlockEmcInterface) state.getBlock()).toggleMode(world, pos, state, event.getEntityPlayer());
        // 吞掉事件：贤者之石的 onItemUse 不再执行，天然防触发转化/蓄能。
        event.setCanceled(true);
        event.setCancellationResult(EnumActionResult.SUCCESS);
    }
}
