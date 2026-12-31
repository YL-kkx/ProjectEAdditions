package com.ylkkx.projecteadditions;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.SidedProxy;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 模组主类。
 *
 * <p><b>版本单一真相源</b>（M-06 修复，2026-12-31）：{@link #VERSION} 必须与
 * {@code gradle.properties} 的 {@code mod_version} 一致——{@code mcmod.info} 用 gradle 的属性展开，
 * 而 FML 的 mod 列表/依赖解析读的是 {@code @Mod(version = ...)} 这里的常量。
 * 两处不一致时，jar 元数据写 1.0.2、mod 列表却显示旧版本，任何
 * {@code required-after:projecteadditions@[x,)} 形式的联动判断都会误判。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
@Mod(modid = ProjectEAdditionsMod.MODID, name = ProjectEAdditionsMod.NAME, version = ProjectEAdditionsMod.VERSION,
        acceptedMinecraftVersions = "[1.12.2]",
        dependencies = "required-after:forge;required-after:projecte;required-after:jei;required-after:mixinbooter")
public class ProjectEAdditionsMod {

    public static final String MODID = "projecteadditions";
    public static final String NAME = "ProjectE Additions";
    /** 与 gradle.properties 的 {@code mod_version} 严格同步（1.0.2 = 阿里规范审核全修）。 */
    public static final String VERSION = "1.0.2";
    public static final Logger LOGGER = LogManager.getLogger(MODID);

    @SidedProxy(clientSide = "com.ylkkx.projecteadditions.ClientProxy",
            serverSide = "com.ylkkx.projecteadditions.CommonProxy")
    public static CommonProxy proxy;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        proxy.preInit(event);
    }
}
