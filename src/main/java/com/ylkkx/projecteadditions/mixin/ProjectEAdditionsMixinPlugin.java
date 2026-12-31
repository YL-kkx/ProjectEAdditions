package com.ylkkx.projecteadditions.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Mixin 开关插件：只在目标 mod（JEI/HEI）实际存在时应用对应 mixin。
 *
 * @author ylkkx
 * @since 1.0.0
 */
public final class ProjectEAdditionsMixinPlugin implements IMixinConfigPlugin {

    /** 需要目标类存在才应用的目标集合；其余 mixin 目标不做探测，保持原行为。 */
    private static final Set<String> GUARDED_TARGETS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "mezz.jei.transfer.RecipeTransferUtil",
            "mezz.jei.transfer.RecipeTransferErrorSlots")));

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        // 拍板 5：mcmod.info 已硬依赖 projecte/jei，缺类场景不存在；此守卫仅为防御，成本为零。
        return !GUARDED_TARGETS.contains(targetClassName) || targetPresent(targetClassName);
    }

    private static boolean targetPresent(String className) {
        ClassLoader loader = ProjectEAdditionsMixinPlugin.class.getClassLoader();
        if (loader == null) {
            loader = ClassLoader.getSystemClassLoader();
        }
        return loader != null && loader.getResource(className.replace('.', '/') + ".class") != null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
