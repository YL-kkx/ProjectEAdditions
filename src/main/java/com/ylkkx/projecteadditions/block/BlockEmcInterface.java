package com.ylkkx.projecteadditions.block;

import com.ylkkx.projecteadditions.core.NbtMode;
import com.ylkkx.projecteadditions.tile.TileEntityEmcInterface;
import net.minecraft.block.Block;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.MapColor;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyEnum;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.EnumParticleTypes;
import net.minecraft.init.SoundEvents;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.world.World;
import net.minecraftforge.common.util.Constants;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraft.server.MinecraftServer;
import net.minecraft.entity.player.EntityPlayerMP;

import java.util.Random;
import java.util.UUID;

/**
 * EMC 接口方块：把所有者的转化桌知识以 IItemHandler 槽位矩阵暴露给网络侧。
 * 架构与行为见设计文档 §3 / §4 / §7。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public class BlockEmcInterface extends Block {

    /** 模式属性存 BlockState（自动同步客户端，无需网络包）。 */
    public static final PropertyEnum<NbtMode> MODE = PropertyEnum.create("mode", NbtMode.class);
    /** F-05：BlockState meta 的取值（0 = FILTER，1 = IGNORE），原散落在 getStateFromMeta/getMetaFromState。 */
    private static final int META_FILTER = 0;
    private static final int META_IGNORE = 1;

    public BlockEmcInterface() {
        super(Material.IRON, MapColor.IRON);
        setHardness(4.0F);
        setResistance(10.0F);
        setHarvestLevel("pickaxe", 0);
        setSoundType(SoundType.STONE);
    }

    @Override
    protected BlockStateContainer createBlockState() {
        return new BlockStateContainer.Builder(this).add(MODE).build();
    }

    // 属性方块的 meta 转换对必须覆写：默认实现有属性时注册/发包/存档三处都抛 IllegalArgumentException。
    @Override
    public IBlockState getStateFromMeta(int meta) {
        return getDefaultState().withProperty(MODE, meta == META_IGNORE ? NbtMode.IGNORE : NbtMode.FILTER);
    }

    @Override
    public int getMetaFromState(IBlockState state) {
        return state.getValue(MODE) == NbtMode.FILTER ? META_FILTER : META_IGNORE;
    }

    @Override
    public boolean hasTileEntity(IBlockState state) {
        return true;
    }

    @Override
    public TileEntity createTileEntity(World world, IBlockState state) {
        return new TileEntityEmcInterface();
    }

    @Override
    public void onBlockPlacedBy(World world, BlockPos pos, IBlockState state, EntityLivingBase placer,
                                ItemStack stack) {
        super.onBlockPlacedBy(world, pos, state, placer, stack);
        if (world.isRemote) {
            return;
        }
        if (placer instanceof EntityPlayer) {
            TileEntity tile = world.getTileEntity(pos);
            if (tile instanceof TileEntityEmcInterface) {
                // 所有者 = 放置者；非玩家放置（/setblock、结构生成）保持未绑定。
                ((TileEntityEmcInterface) tile).setOwnerUUID(placer.getUniqueID());
            }
        }
    }

    @Override
    public boolean onBlockActivated(World world, BlockPos pos, IBlockState state, EntityPlayer player, EnumHand hand,
                                    EnumFacing facing, float hitX, float hitY, float hitZ) {
        // 该回调双端都会调，服务端处理即可（避免单机同进程聊天提示重复）。
        if (world.isRemote) {
            return true;
        }
        TileEntity tile = world.getTileEntity(pos);
        if (!(tile instanceof TileEntityEmcInterface)) {
            return true;
        }
        UUID owner = ((TileEntityEmcInterface) tile).getOwnerUUID();
        if (owner == null) {
            player.sendStatusMessage(
                    new TextComponentTranslation("projecteadditions.emc_interface.unbound"), false);
            return true;
        }
        String ownerName = owner.toString();
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server != null) {
            EntityPlayerMP online = server.getPlayerList().getPlayerByUUID(owner);
            if (online != null) {
                ownerName = online.getName();
            }
        }
        player.sendStatusMessage(new TextComponentTranslation(
                "projecteadditions.emc_interface.owner", ownerName), false);
        return true;
    }

    /**
     * 模式切换（由潜行 + 贤者之石的 RightClickBlock 监听调用，§7）。
     * 仅所有者可切换；v4.2 A-5 补音效与粒子反馈。
     */
    public void toggleMode(World world, BlockPos pos, IBlockState state, EntityPlayer player) {
        TileEntity tile = world.getTileEntity(pos);
        if (!(tile instanceof TileEntityEmcInterface)) {
            return;
        }
        UUID owner = ((TileEntityEmcInterface) tile).getOwnerUUID();
        if (owner == null) {
            player.sendStatusMessage(
                    new TextComponentTranslation("projecteadditions.emc_interface.unbound"), false);
            return;
        }
        if (!owner.equals(player.getUniqueID())) {
            player.sendStatusMessage(
                    new TextComponentTranslation("projecteadditions.emc_interface.not_owner"), false);
            return;
        }
        NbtMode current = state.getValue(MODE);
        NbtMode next = current == NbtMode.FILTER ? NbtMode.IGNORE : NbtMode.FILTER;
        world.setBlockState(pos, state.withProperty(MODE, next), Constants.BlockFlags.DEFAULT);
        player.sendStatusMessage(new TextComponentTranslation(next == NbtMode.FILTER
                ? "projecteadditions.emc_interface.mode.filtered"
                : "projecteadditions.emc_interface.mode.ignore"), false);

        // v4.2 A-5：可感知反馈（仅服务端调用，客户端自动收包）。
        world.playSound(null, pos, SoundEvents.BLOCK_LEVER_CLICK, SoundCategory.BLOCKS, 0.5F,
                next == NbtMode.FILTER ? 0.8F : 1.2F);
        Random rand = world.rand;
        for (int i = 0; i < 5; i++) {
            double x = pos.getX() + 0.5D + (rand.nextDouble() - 0.5D) * 0.9D;
            double y = pos.getY() + 0.5D + (rand.nextDouble() - 0.5D) * 0.9D;
            double z = pos.getZ() + 0.5D + (rand.nextDouble() - 0.5D) * 0.9D;
            world.spawnParticle(EnumParticleTypes.REDSTONE, x, y, z, 0.0D, 0.0D, 0.0D);
        }
    }
}
