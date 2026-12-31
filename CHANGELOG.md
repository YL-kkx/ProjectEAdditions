# Changelog

## [Unreleased]

## [1.0.2] - 2026-12-31

> 主题：按《阿里巴巴 Java 开发手册》双轨审核（代码 + 方案文档）后**全量修复**。
> **破坏性**：客户端与服务端仍必须同版本（1.0.2）。

### Fixed（资金 / 崩溃 / 正确性）
- **M-01 崩溃**：`StageService#tick` 不再在 `ACTIVE.entrySet()` 迭代中直接 `ACTIVE.remove(...)`
  （同 tick 两个账本结算必抛 `ConcurrentModificationException`）。改为「只读收集待结算 key → 循环外结算」。
- **B-02 / M-09 吞钱**：`EmcInterfaceHandler#extractItem` 的真实扣款路径改用
  `EmcInterfaceService.getProvider(owner)` 严格解析（F-10 写路径铁律），TE 的只读 provider 缓存
  新增「capability 代际号」校验（登录/登出各推进一次），彻底切断「玩家重登 → 旧 capability 自证一致」路径。
  `invalidateProviderCache()` 同时作废 handler 的每 tick EMC 快照（R-12）。
- **M-03 NPE**：`settle()` 的 `player.openContainer.detectAndSendChanges()` 统一走带判空的
  `flushContainer(player)`（原先只有 `stage()` 判了空）。
- **B-05 红框不刷新**：`KnowledgeIndex.invalidate()` 现在同时递增知识版本号；
  `ProjectEAdditionsRedFilter` 的缓存键因此真正随知识变更失效（此前只置 dirty、键不变）。
- **M-07 契约**：`EmcInterfaceLedger#priceCount()` 的契约与实现矛盾（返回值 ≠ `items.size()`）——
  该方法全工程无调用点，第二轮已**直接删除**，不保留"看似正确的空壳 API"。
- **M-06 版本**：`ProjectEAdditionsMod.VERSION` 由 1.0.0 同步为 1.0.2（此前与 `mod_version` 脱节）。
- **R-02 异常类型**：`depositAndLearn` 的 `EmcPrice.cost` 溢出（`ArithmeticException`）不再漏捕。
- **R-03 语义**：`StageService` 的件数/EMC 上限改为前置比较，价格溢出回 `failed` 而非谎报 `insufficient_emc`。
- **R-10 / M-08**：`PacketStage#toBytes` 与 `StageRequest` 对 null 入参做防御；`StageRequest.entries`
  改为不可变只读视图（`entries()`）。

### Changed（口径收敛，行为不变）
- **B-01 全量包停发**：`StageService` 三处无条件 `provider.sync(player)` 全部替换为 8 B `PacketEmcSync`
   + 记分板（新增 `EmcInterfaceService#pushEmc`，TE 派发共用）。补料路径不学新物品，不需要全量知识包。
- **M-02 可观测**：`Gate` 的容器可转移性探测、`EmcInterfaceService` 的两处回滚 catch 全部补日志
  （此前静默吞异常）。
- **M-04 / R-05 / S-07**：41/64/36/16 等魔法值提为具名常量；集合预分配容量。
- **R-06**：`Gate` 的 `List<Object[]>` 回滚记录改为结构化 `StagedSlot`；`RedFilter` 的返回可变性统一为不可变。
- **R-11**：布局签名/指纹改为 `TreeMap#entrySet` 单次遍历（按槽号升序保持确定性）。
- **R-04**：`catch (Throwable)` → `catch (RuntimeException)`（不再吞 `Error`）。
- **R-08 / R-09 / S-06**：统一模组 logger；全部公开类补 `@author`/`@since`；`NbtMode` 改用 `import Locale`。
- **S-03**：`StageService` / `Gate` 的 21 处 lang key 字面量常量化。
- **S-08**：删除 `@Deprecated` 死代码 `EmcInterfaceService#availableCount`。
- **S-09**：`mixins.projecteadditions.json` 的 `minVersion` 0.8.5 → 0.8（对齐 GreedyCraft 拍板值）。

### Added
- `src/test/java` 首个单元测试：`EmcPriceTest`（纯整数运算）+ `StageSettlementIterationTest`
  （M-01 的结构等价回归：旧「迭代中 remove」必抛 CME，新「先收集后结算」不抛）。

### Docs
- `D:\forge\能优化100倍的优化方案.md` 第六轮修订（2026-12-31·阿里规范审核全修）：轨 B 6 条不一致 + 3 条自洽性逐条处置——
  8 B 包体口径累计 11 处、§8 增「1.0.2 状态」列、P-05 2b（价格 memo）/ P-21（并行数组）标「未落地/部分落地」、P-11 补
  「invalidate 递增 revision」修订注、P-19 伪代码初值改 -1、P-27 限定「仅 simulate/展示路径」、§11.4 增 10⁶ 口径脚注 b。
- 构建产物：`build\libs\projecteadditions-1.0.2.jar`（**104 004 B，2026-12-31 09:10:21，第二轮全修后重建**），jar 内 `mcmod.info` version = 1.0.2；
  单测 6/6 通过（`EmcPriceTest` 4 用例、`StageSettlementIterationTest` 2 用例）。
### 补充修订（2026-12-31 第二轮 · 独立重审 r2 全修）

> 范围：`doubao_review_alibaba_spec_r2_20261231.md`（强制 7 / 推荐 8 / 参考 4 + 文档硬伤）与旧双轨报告残留项合并去重后全修。
> 版本号不变（仍 1.0.2），仅补齐上一轮未覆盖的规范项；无行为变更（除 R-07 语义收紧，见下）。

#### Fixed（规范 / 可观测 / 安全）
- **F-01**：`TileEntityEmcInterface#readFromNBT` 的 OwnerUUID 解析 catch 补 `warn`（含坐标与原值），不再静默变「未绑定」。
- **F-02**：`ProjectEAdditionsConfig#parseLong` 的 `NumberFormatException` 补 `warn`，配置写错可见。
- **F-03**：`Fail` / `Decision` / `NbtMode` 三个枚举补逐项注释。
- **F-04**：6 处超 120 字符的行折行（其中两个 mixin 的 `@Inject(method=…)` 描述符改用字符串拼接折行，
  刻意不引入 static 字段——mixin 类里的字段会被合并进目标类）。
- **F-05**：魔法值常量化（哈希种子/乘子 `HASH_SEED`/`HASH_MULTIPLIER`/`SIGNATURE_SEED`/`FINGERPRINT_SEED`、
  `META_FILTER`/`META_IGNORE`、`CLIENT_PLACEHOLDER_SLOTS`、`MAX_ACCUMULATED_COUNT`）。
- **F-06**：`Gate#cosmeticError` / `#tooltipDecision`、`Planner` 候选判定改为具名布尔量，消除长条件串联。
- **F-07**：日志脱敏——新增 `EmcInterfaceService#maskedOwner`，`StageService` 与 `EmcInterfaceService`
  的 8 处日志不再输出完整 UUID / 玩家名（只留前 8 位）。

#### Changed（规范收紧，行为面）
- **R-05**：`emcInterfaceAcceptZeroSell` / `emcInterfaceAllowSellIn` / `emcInterfaceAllowBuyOut` 三个配置字段
  由 `int 0/1` 改为 `boolean`（**cfg 键名与磁盘格式不变**，仍读 0/1；老配置无需改动）。
- **R-07**：`EmcInterfaceHandler#isItemValid` 现在同时要求 `emcInterfaceEnabled && emcInterfaceAllowSellIn`
  （此前恒 `slot==0`，对管道/自动化工具「说能插、实际全拒」）。**语义收紧，属本轮唯一行为变更**；
  `ownerOnly` 仍不进本方法（它依赖 owner 在线，属交易期判定）。
- **R-06**：`PacketStageAck` 编码侧与解码侧 `MAX_SLOTS` 守卫对称（构造期夹取 + `toBytes` 截断并 warn）。
- **C-01**：`PacketStage` 构造器不再持有调用方的可变 List（防御式拷贝）。

#### Removed（死代码，手册「及时清理」）
- `EmcInterfaceLedger#noteProviderKnowledgeSize`、`#priceCount`、`GapPlanner#missing(int[],int[])`、
  `KnowledgeIndex.Snapshot#revision()`、`ProjectEAdditionsPlanner.Result#cost`（全工程 0 调用点，已 grep 确认）。
- 连带：`Result.fail` 字段更名 `failReason`（C-03，避免与类型 `Fail` 仅大小写之差）。

#### Docs
- `README.md`：`jeipe` / `com.ylkkx.jeipe` 模板残留 → 实际 `projecteadditions` / `com.ylkkx.projecteadditions`；
  补版本单一真相源、mixinbooter 硬依赖说明、`emcInterfaceListCap` 默认 0、`emcInterfaceOwnerOnly` 默认取舍（S-05）。
- `D:\forge\emc-interface-design.md`：§8 `listCap` 默认 4096→0（及 §397/§769/§780/§795/§869/§997 的「旧基线」标注）、
  §6.2①/§6.4/§9.6/§10.5 撤销「`getStackInSlot` 零分配」、§9.8 ItemInfo 字段表（删 `sellPrice`、`sample`→`prototype`）、
  §9.8 触发闭环① 删 `onLoad` 建账、§T5 sync 阈值改 `EMC_SYNC_INTERVAL_TICKS`(20)；新增附录 C 修订记录（v4.3）。
- `D:\forge\JEI缺失材料红色渲染支持EMC补料-开发实施文档.md`（v1.3）：决策 6 缓存口径改为「缓存豁免结果 +
  键 `itemId<<32|damage`」、T6 产物名 1.0.2、文件清单去掉不存在的 `KnowledgeKey`。
- 构建：`gradlew build` → `BUILD SUCCESSFUL in 23s`（18 tasks），`reobfJar` 产出无 classifier 的
  `build\libs\projecteadditions-1.0.2.jar`（104 004 B，2026-12-31 09:10:21），单测 `:test` 通过。

## [1.0.1] - 2026-12-31

### Changed（破坏性：客户端与服务端必须同版本）
- `PacketStageAck` 载荷由整 `ItemStack` 改为 `(inventorySlot, entryIndex, count)` 三个 `int`
  （P-10：消除 1 次 `ItemStack` 序列化 + 反序列化，并让 ACK 丢包可按 `entryIndex` 精确回滚）。
  旧的 `PacketStageAck(ItemStack)` 构造与字段已删除，**新旧版本不能混连**。
- `emcInterfaceListCap` 默认值由 `4096` 改为 `0`（0 = 不限暴露槽数，P-05 懒建账本兜底生效）；
  已有 `config/projecteadditions.cfg` 不会被改写，需要时手动调整。
- `PacketEmcSync` 包体由 12 B 收敛为 8 B：去掉与 EMC 语义无关的 `windowId` 字段。

### Added
- 新增网络包 id=3 `PacketEmcSync`（`long emc`，8 B）：交易后只同步 EMC 数值，
  替代上游 `provider.sync(player)` 的 O(N²) 全量知识包（P-01）。
- 新增 `CHANGELOG.md` 发布落点（本文件）。

### Notes
- 本文件是发布落点：任何改动 `PacketStageAck` / `PacketStage` / `PacketSettle` / `PacketEmcSync`
  载荷或语义的提交，都必须在此登记并同步 `gradle.properties` 的 `mod_version`。
- This changelog follows the [KeepAChangelog Convention](https://keepachangelog.com/en/1.1.0/).

## [1.0.0]

### Added
- Extends native JEI + transfers with ProjectE knowledge and EMC.
