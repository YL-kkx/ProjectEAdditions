package com.ylkkx.projecteadditions.config;

import com.ylkkx.projecteadditions.ProjectEAdditionsMod;
import net.minecraftforge.common.config.Configuration;

import java.io.File;

/**
 * 模组配置项与默认值（Forge Configuration；缺失键按默认值补齐，不写回磁盘）。
 *
 * <p><b>可变状态约定</b>（C-04，2026-12-31）：下列 {@code public static} 字段<b>只允许在
 * {@link #load(File)} 内赋值</b>，其余任何类只读；测试或调试若需改写，必须先过 {@code load()}，
 * 否则默认值与磁盘配置会不一致。</p>
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ProjectEAdditionsConfig {

    public static boolean enabled = true;
    public static int maxItemsPerClick = 576;
    public static long maxEmcPerClick = Long.MAX_VALUE;
    public static int stageTimeoutTicks = 100;
    public static int settleDelayTicks = 20;
    public static int ledgerTtlTicks = 200;

    /** JEI「缺失材料」红框豁免：有 EMC 知识的缺口槽不再标红（与余额、件数无关）。受 enabled 总开关约束。 */
    public static boolean emcExemptMissingSlots = true;

    // EMC 接口方块（emc_interface）配置，见设计文档 §8。
    public static boolean emcInterfaceEnabled = true;
    public static int emcInterfaceItemCountCap = Integer.MAX_VALUE;
    public static int emcInterfaceListCap = 0;
    public static boolean emcInterfaceOwnerOnly = false;
    public static boolean emcInterfaceAutoLearn = true;
    /** R-05：原 int 0/1 开关改为 boolean（cfg 键名与磁盘格式不变，仍读 0/1）。 */
    public static boolean emcInterfaceAcceptZeroSell = true;
    /** R-05：0/1 开关的 boolean 化，语义见 lang 与设计文档 §5.1。 */
    public static boolean emcInterfaceAllowSellIn = true;
    /** R-05：0/1 开关的 boolean 化，语义见设计文档 §5.5。 */
    public static boolean emcInterfaceAllowBuyOut = true;

    private ProjectEAdditionsConfig() {
    }

    public static void load(File file) {
        Configuration cfg = new Configuration(file);
        cfg.load();
        enabled = cfg.get("projecteadditions", "enabled", true,
                "Extend every native JEI transfer entry with ProjectE knowledge").getBoolean();
        maxItemsPerClick = clamp(cfg.get("projecteadditions", "maxItemsPerClick", 576,
                "Maximum staged items per click; 576 = 9 x 64 for shift-transfer").getInt(), 1, 576);
        maxEmcPerClick = parseLong(cfg.get("projecteadditions", "maxEmcPerClick",
                Long.toString(Long.MAX_VALUE), "Maximum EMC charged per click").getString());
        stageTimeoutTicks = clamp(cfg.get("projecteadditions", "stageTimeoutTicks", 100,
                "Client ACK timeout in ticks").getInt(), 20, 1200);
        settleDelayTicks = clamp(cfg.get("projecteadditions", "settleDelayTicks", 20,
                "Delay before ledger release so native JEI packets arrive first (no refund in this path)")
                .getInt(), 2, 200);
        ledgerTtlTicks = clamp(cfg.get("projecteadditions", "ledgerTtlTicks", 200,
                "Server-side forced settlement delay").getInt(), 40, 72000);
        emcExemptMissingSlots = cfg.get("projecteadditions", "emcExemptMissingSlots", true,
                "Exempt JEI missing-item red overlays for slots fillable by EMC "
                        + "(knowledge only; balance and amount are not involved)").getBoolean();
        emcInterfaceEnabled = cfg.get("projecteadditions", "emcInterfaceEnabled", true,
                "Enable EMC operations of the EMC Interface block").getBoolean();
        emcInterfaceItemCountCap = clamp(cfg.get("projecteadditions", "emcInterfaceItemCountCap",
                Integer.MAX_VALUE,
                "Max virtual stack size shown to networks; single extract is still capped by max stack size")
                .getInt(), 1, Integer.MAX_VALUE);
        emcInterfaceListCap = clamp(cfg.get("projecteadditions", "emcInterfaceListCap", 0,
                "Max knowledge slots exposed by the interface; 0 = unlimited (performance risk)").getInt(),
                0, Integer.MAX_VALUE);
        emcInterfaceOwnerOnly = cfg.get("projecteadditions", "emcInterfaceOwnerOnly", false,
                "When true, all container-side trades (IItemHandler) are refused").getBoolean();
        emcInterfaceAutoLearn = cfg.get("projecteadditions", "emcInterfaceAutoLearn", true,
                "Learn new items deposited into the interface").getBoolean();
        emcInterfaceAcceptZeroSell = clamp(cfg.get("projecteadditions", "emcInterfaceAcceptZeroSell", 1,
                "1 = accept items whose sell value is truncated to 0 (EMC value > 0); 0 = reject").getInt(),
                0, 1) != 0;
        emcInterfaceAllowSellIn = clamp(cfg.get("projecteadditions", "emcInterfaceAllowSellIn", 1,
                "1 = allow selling items into the interface (slot 0 insert); 0 = reject").getInt(), 0, 1) != 0;
        emcInterfaceAllowBuyOut = clamp(cfg.get("projecteadditions", "emcInterfaceAllowBuyOut", 1,
                "1 = allow buying items out of the interface (knowledge slot extract); 0 = refuse").getInt(),
                0, 1) != 0;
        if (cfg.hasChanged()) {
            cfg.save();
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long parseLong(String value) {
        try {
            long parsed = Long.parseLong(value);
            return parsed > 0L ? parsed : Long.MAX_VALUE;
        } catch (NumberFormatException e) {
            // F-02：配置写错必须留痕，否则玩家/整合包作者无从发现「为什么不限价」。
            ProjectEAdditionsMod.LOGGER.warn(
                    "ProjectE Additions: maxEmcPerClick='{}' is not a parsable long, falling back to Long.MAX_VALUE",
                    value, e);
            return Long.MAX_VALUE;
        }
    }
}
