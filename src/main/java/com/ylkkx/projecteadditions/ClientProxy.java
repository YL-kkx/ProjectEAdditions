package com.ylkkx.projecteadditions;

import com.ylkkx.projecteadditions.client.ProjectEAdditionsGate;
import com.ylkkx.projecteadditions.client.ProjectEAdditionsRedFilter;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.event.ModelRegistryEvent;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/**
 * 客户端代理：注册模型与客户端事件，并挂载 JEI 侧的缓存托底。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public class ClientProxy extends CommonProxy {

    @Override
    public void preInit(FMLPreInitializationEvent event) {
        super.preInit(event);
        // F-8：Ack 的 discriminator 已改由 ProjectEAdditionsNetwork.init() 在两端注册
        // （旧写法只在这里注册 CLIENT 侧 → 专用服务器 encode 时抛 Undefined discriminator）。
        // 这里不能再注册一次，否则同一个 id 会重复挂 discriminator。
        MinecraftForge.EVENT_BUS.register(ProjectEAdditionsGate.class);
        MinecraftForge.EVENT_BUS.register(ProjectEAdditionsRedFilter.class);
        MinecraftForge.EVENT_BUS.register(this);
    }

    /**
     * Forge 1.12.2 物品图标只走 ItemModelMesher，必须显式注册模型映射，
     * 否则 GUI/快捷栏/手持一律回退 missingno（黑紫）。根因排查见 memory 2026-12-29。
     */
    @SubscribeEvent
    public void onModelRegistry(ModelRegistryEvent event) {
        Item itemBlock = Item.getItemFromBlock(CommonProxy.EMC_INTERFACE);
        // R-04：去除内联全限定类名（S-06 同口径）。
        if (itemBlock == null || itemBlock == Items.AIR) {
            ProjectEAdditionsMod.LOGGER.error("EMC interface ItemBlock not found, cannot register item model");
            return;
        }
        ModelLoader.setCustomModelResourceLocation(itemBlock, 0, new ModelResourceLocation(
                new ResourceLocation(ProjectEAdditionsMod.MODID, "emc_interface"), "inventory"));
    }
}
