package com.ylkkx.projecteadditions;

import com.ylkkx.projecteadditions.block.BlockEmcInterface;
import com.ylkkx.projecteadditions.config.ProjectEAdditionsConfig;
import com.ylkkx.projecteadditions.item.ItemBlockEmcInterface;
import com.ylkkx.projecteadditions.net.ProjectEAdditionsNetwork;
import com.ylkkx.projecteadditions.server.EmcInterfaceInteraction;
import com.ylkkx.projecteadditions.tile.TileEntityEmcInterface;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.common.registry.GameRegistry;

/**
 * 通用代理：注册方块、物品与配置读取（客户端代理继承本类）。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public class CommonProxy {

    public static final BlockEmcInterface EMC_INTERFACE = new BlockEmcInterface();

    public void preInit(FMLPreInitializationEvent event) {
        ProjectEAdditionsConfig.load(event.getSuggestedConfigurationFile());
        ProjectEAdditionsNetwork.init();

        EMC_INTERFACE.setRegistryName(new ResourceLocation(ProjectEAdditionsMod.MODID, "emc_interface"));
        EMC_INTERFACE.setTranslationKey("emc_interface");
        EMC_INTERFACE.setCreativeTab(CreativeTabs.BUILDING_BLOCKS);
        ForgeRegistries.BLOCKS.register(EMC_INTERFACE);

        ItemBlockEmcInterface itemBlock = new ItemBlockEmcInterface(EMC_INTERFACE);
        itemBlock.setRegistryName(EMC_INTERFACE.getRegistryName());
        ForgeRegistries.ITEMS.register(itemBlock);

        GameRegistry.registerTileEntity(TileEntityEmcInterface.class,
                new ResourceLocation(ProjectEAdditionsMod.MODID, "tile_entity_emc_interface"));

        // 潜行 + 贤者之石切换过滤模式的监听器（server 包，§7）。
        // R-04：去除内联全限定类名（S-06 同口径）。
        MinecraftForge.EVENT_BUS.register(new EmcInterfaceInteraction());
    }
}
