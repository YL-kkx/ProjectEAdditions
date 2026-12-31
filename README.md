# ProjectE Additions

_For Kotlin see [TemplateDevEnvKt](https://github.com/CleanroomMC/TemplateDevEnvKt)_

Minecraft 1.12.2 Forge mod (workspace derived from the MIT-licensed CleanroomMC template).

This workspace runs on **Java 25**, **Gradle 9.7.0** + **[RetroFuturaGradle](https://github.com/GTNewHorizons/RetroFuturaGradle) 2.0.3** + **Forge 14.23.5.2847**.

With **coremod and mixin support** that is easy to configure.

## About ProjectE Additions

`projecteadditions` (ProjectE Additions) extends native JEI recipe transfers with ProjectE knowledge
and EMC, and adds an **EMC Interface** block that exposes the owner's transmutation knowledge to
item-network mods (AE2 / hoppers / pipes) as an `IItemHandler` slot matrix.
Missing recipe ingredients can be settled with EMC when the player already knows the item,
and transfer entries are gated accordingly.

- Mod ID: `projecteadditions`
- Root package: `com.ylkkx.projecteadditions`
- Mod version: `1.0.2`（单一真相源 = `gradle.properties` 的 `mod_version`，`@Mod(version)` 同步）
- Dependencies: `forge`, `projecte` (ProjectE 1.12.2-PE1.4.1), `jei` (JEI 4.24 / HEI 4.38), `mixinbooter`
  - `mixinbooter` 目前是**硬依赖**（`required-after`，同时在 `mcmod.info` 声明），用于保证 mixin 应用顺序；
    `mixins.projecteadditions.json` 的 `minVersion` 为 `0.8`（兼容 GreedyCraft 自带版本）。
    若要发布到自有整合包且该包未提供 mixinbooter 元数据，需按整合包轨单独确认后再改依赖声明。
- 配置项：`config/projecteadditions.cfg`，键名与默认值见设计文档 §8；`emcInterfaceListCap` 默认 `0`（不限）。

### 已知取舍（S-05）

`emcInterfaceOwnerOnly` 默认 `false`：任何能触达该方块的玩家都可以花费**所有者**的 EMC。
这是产品决策（便于多人共享接口），单机/私服如需限制请改为 `true`
（此时所有容器侧交易一律拒绝，只保留所有者本人的手动交互）。

### Instructions:

1. Click `use this template` at the top.
2. Clone the repository that you have created with this template to your local machine.
3. Make sure IDEA is using Java 25 for Gradle before you sync the project. Verify this by going to IDEA's `Settings > Build, Execution, Deployment > Build Tools > Gradle > Gradle JVM`.
4. Open the project folder in IDEA. When prompted, click "Load Gradle Project" as it detects the `build.gradle`, if you weren't prompted, right-click the project's `build.gradle` in IDEA, select `Link Gradle Project`, after completion, hit `Refresh All` in the gradle tab on the right.
5. Run gradle tasks such as `runClient` and `runServer` in the IDEA gradle tab, or use the auto-imported run configurations like `1. Run Client`.

### Notes:
- Dependencies script in [gradle/scripts/dependencies.gradle](gradle/scripts/dependencies.gradle), explanations are commented in the file.
- Publishing script in [gradle/scripts/publishing.gradle](gradle/scripts/publishing.gradle).
- When writing Mixins on IntelliJ, it is advisable to use latest [MinecraftDev Fork for RetroFuturaGradle](https://github.com/eigenraven/MinecraftDev/releases).
