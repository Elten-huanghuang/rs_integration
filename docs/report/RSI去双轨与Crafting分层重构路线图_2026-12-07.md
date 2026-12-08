# RS Integration 去双轨与 `crafting/` 分层重构路线图（V2 · 红队审定版）

- **制定日期**：2026-12-07（V2 经独立源码级红队审计修订）
- **阶段 1 提交基线**：`master` 的 `8636b91a`。下文源码反例以该提交为基准；后续工作经验证后记入第九节。
  - `f2e636db`：冻结第三方消费者公开契约（T6）
  - `276ce3b1`：下沉 `ProductionTarget` / `CanonicalNbt` 并消除 `crafting/model/` 回指
  - `0819a067`：按职责拆分 `CraftPacketUtils` 并移除无用入口
  - `4dd13122`：将配方静态解析与库存辅助从旧求解器剥离（`CraftingResolver` 主源码调用方收敛至 12 个）
  - `6540bc16`：分离合成计划界面（`plan/client/`）与共享网络协议
  - `8636b91a`：建立 `CraftingLayerBoundaryGuardTest` 源码边界棘轮守卫并接入 `fastTest`
- **核心目标**：
  1. **彻底退役多代并存架构**：在满足全部入口与能力退场门槛后，拔除旧规划轨（`CraftingResolver` 体系）与对外扁平同步直跑路径，收敛为“**唯一规划引擎 + 唯一图执行引擎**”。
  2. **按职责类群建立清晰边界**：用类群允许依赖矩阵、物理端别隔离与编译后依赖基线验收。包名只用于定位源码。
  3. **克制合并同类横向能力、倒置 `crafting → mods` 依赖**：消除核心层对 `mods.*` 的硬编码，同时避免提前过度抽象或为旧轨返工。
  4. **严守对外契约与物理专服安全**：`api/` 冻结体积与源码/二进制/行为兼容；用真实发布包物理专服验证与差分回放作为切流签收依据。

---

## 一、长期架构约束（V2 审定红线）

1. **单一架构原则（刀口对准回退）**：
   - 规划侧只保留**唯一纯图规划引擎（`crafting/planning/`）+ 有界动态特化/状态闭包**；执行侧只保留**唯一图调度引擎（含内部同步工作台节点执行器）**。
   - **每个能力切片验收通过后，立即撤销该入口与能力的旧轨回退资格**。共享分支只保留仍待迁移的调用方，清零后删除并收紧守卫。
2. **按职责验收依赖**：
   - 五层图用于沟通，按第二节矩阵验收类群。保留稳定执行类的包名；依赖账本的接口归执行侧。
3. **Forge 物理端别是独立硬红线**：
   - 物理端独立于业务分层。公共协议和服务端用例不得直接引用客户端类型；公共网络注册只有端别桥这一处受控入口，桥的公共签名和初始化路径不得加载客户端类。保留包 ID、方向、注册与原有编解码格式。`DistExecutor` 门控和集成服通过都不能代替实际发布包的物理专服验收。
4. **依赖倒置与克制 SPI（`mods/* → crafting/*`）**：
   - 严禁核心新增对具体模组实现的依赖，规则覆盖 `crafting/`、`ModType`、通用辅助和反射配置。具体模组由装配入口通过注册点接入；
   - 只抽象已被多个真实实现证明的薄扩展点，不为单一实现造通用框架，也不把非确定性世界状态塞进纯规划器内核。
5. **对外契约真兼容（T6）**：
   - `api/` 冻结体积与公开签名；`compileApismokeJava` 仅证明当前源码可编译，涉及公共消费者路径的切流还须验证**基于旧发布版编译的消费者二进制兼容 + 真实业务行为兼容**。
6. **守卫棘轮与 CI 防扩容**：
   - `CraftingLayerBoundaryGuardTest` 检查显式源码引用。编译后按类归组，检查直接依赖与强连通分量（SCC），并报告跨组违规路径。反射、注册配置和端别桥单列清单。CI 比较基准分支的违规边与豁免明细，拒绝新增条目；迁移路径时应识别同一类，避免改包名掩盖新增依赖。

---

## 二、职责类群与允许依赖矩阵（替代“按 22 个目录硬塞五层”）

### 2.1 五层概念沟通图

```mermaid
flowchart TD
    L5["表现与客户端呈现<br/>Screen / Render / Popovers / ClientTracker"]
    L4["应用编排与服务端适配<br/>规划与执行用例 / 请求协调 / 目录采集 / 公开消费者用例"]
    L3P["规划内核<br/>纯图搜索 / 有界状态闭包 / 槽位约束"]
    L3E["执行运行时<br/>DAG 调度 / 负载均衡 / 账本恢复 / Delegate 家族 / 外部机器执行适配"]
    L2["领域描述与共享协议<br/>CraftPlanGraph 数据 / 共享约束与结果值 / 协议 DTO 与编解码"]
    L1["纯工具<br/>数量 / 规范化 / 纯配方与资源转换"]

    L5 --> L2
    L4 --> L3P
    L4 --> L3E
    L4 --> L2
    L3P --> L2
    L3E --> L2
    L2 --> L1
    L3P --> L1
    L3E --> L1
```

### 2.2 允许依赖矩阵

表中只列跨类群的编译依赖。同组依赖仍需遵守端别规则；编译箭头不表示发包或补料回调的运行方向。

| 调用方 | 允许依赖 | 明确禁止 |
|---|---|---|
| **L1 纯工具** | Java 与该工具必需的稳定基础类型 | 世界查询、网络会话、注册生命周期、应用与引擎 |
| **L2 领域描述** | L1；同组的材料身份、图节点、端口、分配与约束值 | DTO/codec、调度器、delegate、服务端用例、客户端 |
| **L2 共享协议** | L1、L2 中所需的共享值；公共编解码设施 | 规划、执行、世界查询、`CraftPlanGraph` 投影作业、客户端处理 |
| **L3a 规划内核** | L1、L2 领域描述；冻结的配方、库存和请求约束 | L3b、L4、预览 DTO、世界/存储访问和依赖主线程的模组 API |
| **L3b 执行运行时** | L1、L2 领域描述；本组调度、账本、机器与存储端口 | L3a、L4、发包与 UI；不得直接调用消费者用例或具体模组实现 |
| **L4 应用、采集与传输** | L1/L2、L3a、L3b；负责快照、引擎装配、计划投影与网络收发 | 应用用例直接引用 L5；共享注册直接执行业务或客户端处理 |
| **L5 客户端** | L1/L2；客户端传输入口和客户端适配 | 直接调用服务端用例、账本、机器或规划实现 |
| **具体模组适配与装配入口** | 各能力所属层定义的注册点、端口与值；服务端和客户端分别装配 | 核心回指具体模组；通过 `ModType`、反射或通用工具间接回指 |

`CraftPlanGraph` 是内部执行描述，客户端只收独立投影。`endpoint/`、`recipe/` 同样按职责判定：纯值和纯转换可下沉，实际存储访问、世界采集与模组调用留在相应适配侧。`api/` 维持现有契约与装配出口，内部扩展点不借此扩大公开 API。

### 2.3 现存混包类群的归属与拆解原则

| 现存包 / 热点 | 源码实测混杂点 | V2 审定归属与处理原则 |
|---|---|---|
| `crafting/` 根包 + `RecipeIndex` | `RecipeIndex` 与 `ImmutableRecipeGraphProjector` 双向依赖（删旧求解器不会自动断开） | 目录采集、分片调度、代际发布归**服务端适配（L4）**，规划内核（L3a）只消费已发布的不可变图；根包稳定核心执行类（`AsyncCraftChain`、`ExtractionLedger` 等）保持原位，按类群归**执行运行时（L3b）** |
| `crafting/graph/` | 混放图数据（`CraftPlanGraph`、端口、分配、修订值）与执行运行时（`DagScheduler`、`ConcurrentNodeExecutor`、`MaterialBroker`、并发策略） | 图数据与纯值对象归**共享模型（L2）**；调度器、Broker 与并发执行归**执行运行时（L3b）**，不强制把整包 `graph/` 归为 L2 |
| `crafting/batch/` | `IBatchDelegate` 依赖 `ExtractionLedger`；`ParallelCraftGroup` 依赖 `AbstractBatchDelegate`、操作上下文、缓冲与物料计划 | **Delegate 家族整体归执行运行时（L3b）**，仅极少数纯能力值可放低层（绝不把 `IBatchDelegate` 塞进 `model/` 藏匿依赖）；应用编排、会话、发包入口留**应用层（L4）** |
| `crafting/plan/` & `tree/` | `PlanResponse` 与编解码仍依赖 `tree.IngredientKey`；`PlanGraphView` 自带图投影；`ParallelPlanEstimator` 直接依赖执行策略 | 下沉 `IngredientKey` 至共享模型；`plan/` 顶层仅留纯 DTO/codec 与共享约束（如 `RecipeChoice`）；投影与估算移至**服务端应用侧（L4）**；UI 全部收口在 `plan/client/` 与 `tree/`（L5） |
| `crafting/progress/`、`monitor/`、`availability/` | `CraftProgressTracker` 是客户端状态（且被 `build.gradle:798` `verifyReleaseJar` 硬编码）；`MonitorMaterialsRequest` 是服务端入口；`MonitorMaterialsResponse` 在公共注册中带客户端字节码；`availability/` 含世界/库存查询 | 三者均按**纯数据与 codec（L2） / 服务端用例（L4） / 客户端状态与呈现（L5）**划清类群；迁移 `CraftProgressTracker` 时必须同步更新 `verifyReleaseJar` |
| `crafting/external/` & `ConsumerCraftingRuntime` | 既是上层公开消费者用例，又被 `AsyncCraftChain` 反向引用 `ExternalIntegrationRuntime` | 必须拆开**公开消费者用例（L4）**与**外部机器执行适配（L3b）**，避免执行核心反向依赖上层消费者运行时 |

---

## 三、运行中补料与执行交互契约（G2）

规划与执行能够并列解耦的前提是把“运行中缺料补算”立为正式契约：

1. **所有权边界**：
   - `CraftPlanGraph` 是规划产出、执行消费的共享执行描述；调度器、账本、机器租约不随图进入规划内核；`PlanResponse` 不作为规划内核返回值；`CraftNode` / `InputDemand` 携带的 Minecraft 类型须逐项审计后台线程安全性（不能仅凭 `record` 或 `List.copyOf` 推定安全）。
   - 执行侧（`AsyncCraftChain`）不得直接调用 L4 单例或旧求解器，而是通过**执行侧定义的窄端口或显式请求/结果消息**发起补料需求：
     `执行发出补料需求 → L4 协调器采集受保护快照并调用唯一规划器 → 执行侧重新准入并原子追加子图`。
2. **必须保留的两阶段语义**：
   - 补料请求必须绑定 `taskId`、`nodeId`、重试轮次、配方代际、有效端点、材料锁、强制配方、未完配方排除集及本轮真实缺口。L4 汇总当前库存前，执行侧须给出任务余料和受保护份额；搜索只看扣除保护份额后的可用量，并保留来源归属。后台不得持有执行账户或读取实时库存。
   - 材料锁沿用现有配方级键和服务端候选校验，冻结为可供搜索的约束；候选收窄必须在求解前生效，预览确认与补料不得放宽。D7 的槽位变体绑定是另一条约束，两条同时满足。
   - 结果返回后，执行侧重新检查轮次、代际、取消、重复、当前排除集和库存，校验新增依赖无环。占料、余料转移与子图发布必须作为一次准入完成；失败时不得留下占料、半张子图或可被其他节点领取的产物。库存或绑定失效可等待或重算；预算耗尽与确认缺料分别报告。
3. **硬性并发验收用例（缺失任一项不得切流）**：
   - **双节点竞争**：两个节点基于同一快照各自看到库存里最后一份铜，两份补料规划各自均合法，但执行准入**只能放行一份**，另一份必须重算或等待，**规划成功绝不能代替占料成功**；
   - **取消/过期迟到**：任务取消、节点完成或进入下一轮次后迟到的补料结果必须被静默丢弃，不得写入账本或追加孤儿节点。

---

## 四、横向同类能力合并裁决（U1–U5 · V2 定案）

| 编号 | 裁决 | V2 精确范围与约束 | 阶段安排 |
|---|---|---|---|
| **U1. 动态 NBT 统一管理** | **强烈赞成** | 统一为一套清晰命名，严禁摇摆：① **输出特化器**（`RecipeOutputNbtSpecializer`：基于冻结库存/需求产出带具体 NBT 的候选节点）；② **冻结输入谓词**（`CustomNbtMatcher`：拔刀剑等非精确/非部分 NBT 匹配）；运行时不可预测继续用轻量 `runtimeNbt` 标记。**硬约束**：冻结后的匹配器与特化器必须确定、可重放，严禁捕获世界或 live `ItemStack`。 | 第 3 阶段（随首个跨两步动态配方切片落地） |
| **U2. 动态目标配方（附魔升级等）** | **裁剪并后移** | **先只统一“按目标提供候选”这一入口**，保留 Ars Nouveau、Goety、Wizards Reborn 各自规则实现；**不要提前造公共附魔升级计算框架**，待至少两个真实实现证明等级、NBT 继承和输入语义一致后再提公共辅助。**禁止在第 2 阶段给即将删除的 `CandidateEngine`/`StepExecutor` 适配新接口**。 | 第 3 阶段（与 U1 同步随切片推进） |
| **U3. 预览告警与前置检查** | **强烈赞成** | 复用现有注册生命周期按类型查找检查器（**不再往 `ModType` 堆回调字段**），返回结构化结果严格区分 **信息提示 / 预览阻断 / 执行准入**；对同一机器绑定做检查且**发料前复核**；魔力成本独立于告警，**先切断 `MagicResourceCostCatalog → PlanWarnings`**。 | 第 2 阶段 |
| **U4. 虚拟配方目录** | **强烈赞成** | 统一“采集注册”与“按 ID 回查”的一致性，明确规定重复 ID、可见代际、重载失效与单来源失败隔离语义。**性能铁律：必须保留 `RecipeIndex` 的分片采集机制，严禁退化成主线程同步 `collectAll()`**。 | 第 2 阶段 |
| **U5. 通用资源凭据 SPI** | **取消 SPI，改为解耦拆分** | **不造通用凭据 SPI**；针对 `InkFluidSupport`（20+ 处反向耦合）直接拆清三件事：① 复用 `FluidTokenItem` 抽公共流体身份与 wire codec；② 铁魔法墨水存取适配留在 `mods/ironsspellbooks/`；③ 客户端图标渲染独立委托。**先锁死现有包格式与毫桶（mB）单位**；待未来真有第二种虚拟凭据证明共性再讨论 SPI。 | 第 2 阶段 |

---

## 五、彻底退役 `CraftingResolver` 的技术门槛与删除阻断清单

> **核心原则**：严禁拿“覆盖率 90%+”或“零直接引用”当删除依据；必须以**全部旧轨调用入口 + 全部能力切片的行为等价签收**作为退役门槛。

### 5.1 强制删除阻断清单（基线：10 个调用方与 2 个旧轨内部协作者）

| 入口类别 | 具体文件 / 方法 | 切流要求与防踩坑红线 |
|---|---|---|
| **公开消费者（高危，必须独立切流）** | `ConsumerCraftingRuntime.resolveTyped`（L1308 两条实调用） | 独立验证检查、提交、过期、取消、诊断与二进制/行为兼容 |
| **同步直跑入口（禁止偷换语义）** | `mods/forbidden/FaCraftPacket`（L268）、`crafting/MaterialAccess`（L202） | **严禁把同步补齐偷换成“已入队”**：`FaCraftPacket` 须改为补齐完成后继续并**重验祭坛**；`MaterialAccess` 须把缺料提升到**外层 DAG / 补料轮**，禁止在发料调用栈里再开一条执行链 |
| **绕路图规划入口** | `FtbQuestSubmissionPlanner`、`BrewMaterialPlan`、`ApothSpawnerUpgradeService`、`DebugCommand` | 统一改接 L4 用例入口，核实产物、缺料、取消与提示语义等价 |
| **运行中补料入口** | `AsyncCraftChain.startSupplementalSearch` → `CraftingResolver.startSupplementalGraph` | 落地第三节补料正式契约并通过双节点竞争与迟到取消验收 |
| **主预览与执行前复验** | `CraftPlanningApplicationService`、`CraftExecutionRequestService` | 按能力切片逐条拔除回退分支，覆盖直接执行和已确认预览执行 |
| **旧轨内部协作者** | `HybridBranchPlanning`、`StepExecutor` | 属于调用白名单，不是业务入口。将仍有用的行为验收到统一实现后，删除旧轨专用逻辑 |

### 5.2 必须攻克的能力切片（撤回过度简化假设）

1. **动态配方有界状态闭包（取代“单次请求注入”）**：
   - 反例：背包无 II 级装备，配方 A 造带特定 NBT 的 II 级，配方 B 用 II 级造 III 级。只按最终目标注入 B 或只按初始库存实例化 B 都会错判。
   - 方案：参考现有 `bindSmithingStates` 的队列传播思路，支持有界的按需特化或状态闭包。以配方身份和冻结的输入绑定区分变体，同配方多个合法绑定必须并存；只展开与本次需求可达的状态，限制展开节点数、状态数与耗时，取消或代际变化时丢弃局部结果，不写回全局目录。
   - 区分“精确产物 / 约束成立 / 未知产物”。严格匹配不得用未知产物兑现；有界搜索超限不得缓存成缺料。主线程分片读取世界与规定 `SERVER_MAIN` 的外部 API，后台只用冻结值推导；确实无法冻结的行为明确标注能力限制，不以隐式同步求解兜底。覆盖 D1 Ars、D2 Goety、D3 WR、D4 剩余运行时 NBT、D5 Biomancy/精华熏炉、D8 主线程外部 API。
2. **D7 单变体机器槽位约束（必须在求解器内回溯）**：
   - 反例：单槽需 4 件同变体，库存有 A×2、B×2，且另有配方可造 A×2。混用是错，在 `PurePlanGraphAdapter` 事后拒绝也是错。
   - 方案：在搜索选源阶段引入可回溯的槽位变体绑定，绑定粒度按机器真实语义区分（单次 / 整批 / 共享缓冲，多独立槽不得被单一全局开关绑死），且**执行期发料前必须复核机器实际槽位**。
3. **G1 外部扩展库存（共享预算与来源份额）**：
   - 反例：两个各显示可供 10 件的报价共享同一预算余额，合并后不能当虚拟库存 20。
   - 方案：复用 `RegisteredMaterialSources` 已有的报价快照、共享预算与来源份额模型，将来源份额贯通至规划预留与执行撤销。
4. **G3 混合 NBT 的 `CompoundIngredient`（全链路贯穿）**：
   - 支路匹配模式必须贯穿 **索引 → 搜索 → 适配 → 扣料** 全链路，防止 `精确 NBT 的 A OR 忽略 NBT 的 B` 在后半段被放宽导致误扣。
5. **G4 / G5 耐久变换与可复用催化剂（建模状态与互斥）**：
   - 必须建模变换后的状态、耐久用尽（仅剩 3 次耐久的工具不能承诺 4 次）与催化剂归还及并发互斥（同一催化剂可串行复用，不可同时借给两台并行机器）；同时补齐 Miner's Delight 铜锅、Iron's Spellbooks 静态配方投影。
6. **D6 非确定性终端配方（保留三种独立产品语义）**：
   - 严禁拍成一个“终端直出”按钮：明确区分 **PMMO（选择数量 = 尝试次数）**、**目标产量重试（`TargetNodeProduction` 按实际产量重试）**、**手动仪式（仅副作用）**各自的数量、完成、取消语义；终端动作可接在纯图算出的材料前缀后由同一图引擎执行，无保底产物绝不作为下游的保证供给。

---

## 六、物理专服端别隔离高风险清单（专项排雷）

1. **公共网络注册引用带客户端字节码的包类**：
   - `BatchCraftNetworkHandler.register` 在公共注册中绑定 `MonitorMaterialsResponse::handle`，而该处理方法直接引用 `Minecraft` 与 `CraftProgressScreen`；`MonitorNavigationResultPacket` 存在类似桥接。这是已定位的依赖风险，尚不等同于专服崩溃复现。
   - 改法：保留双端 DTO、codec、包 ID、方向与注册不变，把客户端处理剥入独立 `client/` 类，通过端别受保护的桥调用。
2. **公共类签名、静态初始化与扫描入口**：
   - 逐项排查父类、字段/返回类型、`::new`、注册回调、common mixin 与事件订阅器。
   - RS 监控切忌整包迁移：`MonitorMaterialCodec` 被 RS 包编解码复用，`MonitorExecution` 绑定 `InkFluidRenderer`，`RsiMonitorTask` 构造点位于客户端 Screen mixin。
   - 迁移 `CraftProgressTracker` 时必须同步更新 `build.gradle:798` 中 `verifyReleaseJar` 的硬编码路径。
3. **专服验收标准**：
   - 使用实际构建出的发布包启动物理专服，在满足必需依赖的前提下分别覆盖可选模组缺席与参与。触发包注册、预览确认、监控打开/导航与编解码，并用真实客户端验证收包与渲染。开发环境的 `runGameTestServer` 继续保留，用于回归；它不替代发布包验收。

---

## 七、修订版 4 阶段执行路线（换交付物，不换大节奏）

### 第 1 阶段（✅ 已完成基础止血，补强边界基线）
- ✅ 已完成提交：`f2e636db`、`276ce3b1`、`0819a067`、`4dd13122`、`6540bc16`、`8636b91a`。
- ◐ **第 1.5 步（代码已落地，联机和固定整合包回放待验收）**：
  1. 排查并修复上述专服高风险点（`MonitorMaterialsResponse` / `MonitorNavigationResultPacket` 客户端处理分离）；
  2. 补齐**编译后字节码依赖与强连通分量（SCC）基线** + `ModType` 反射类名清单校验，配合 CI 对比基准分支，防止源码守卫盲区与白名单扩容；
  3. 解耦 `PlanResponse → tree.IngredientKey` 与 `MagicResourceCostCatalog → PlanWarnings`，收集固定整合包回放的主线程耗时、请求延迟和搜索规模基线，在第 3 阶段切流前确定可接受上限。

### 第 2 阶段（归并入口与行为契约 + 独立横向收口 U3/U4/U5）
- **横向收口（不为旧规划器新增 SPI 实现）**：
  - 落地 **U3**（结构化告警与前置检查注册，不往 `ModType` 堆回调，发料前复核绑定）；
  - 落地 **U4**（分片式虚拟配方目录注册表，保住 `RecipeIndex` 分片采集性能，明确 ID/代际/单源失败语义）；
  - 落地 **U5 裁剪版**（复用 `FluidTokenItem` 拆出公共流体身份与 wire codec + 客户端图标委托，不做通用凭据 SPI，锁死包格式与 mB 单位）。
- **入口归并与行为契约落地**：
  - 将 `FtbQuestSubmissionPlanner`、`BrewMaterialPlan`、`ApothSpawnerUpgradeService`、`DebugCommand` 接至 L4 统一用例；
  - 改造 `FaCraftPacket`（补齐完成后继续并重验祭坛），梳理 `MaterialAccess` 的同步调用方，建立由外层 DAG 接管的路径；依赖 G2 补料契约的调用方在第 3.5 切片退出旧轨。在同步依赖被替换且验证之前，保留这类调用的旧语义；
  - 拆开 `AsyncCraftChain` 对 `ExternalIntegrationRuntime` 的反向引用，整理 `graph/` 数据 vs 运行时与 `plan/` DTO vs 投影估算的类群归属；
  - 收紧守卫测试，划掉已切流入口与对应 `crafting → mods` 反向依赖。

### 第 3 阶段（迁移 U1/U2、G1–G5 与 D1–D8，按能力关闭回退）
- **按完整能力切片推进**：投影 → 求解 → 预览确认 → 扣料 → 实际产物 → 差分回放验收。每次针对明确的入口和能力撤回旧回退资格；如果一条分支仍服务未迁移能力，先缩窄路由，最后一个调用方退出后删除分支。超预算、快照过期或确认缺料均不得触发已迁能力的旧轨回退。
  - **切片 3.1**：U1（输出特化 + 冻结输入谓词）+ U2（按目标提供候选入口）+ **首个跨两步动态 NBT 配方**（证明有界状态闭包可行）；
  - **切片 3.2**：D7（求解器内可回溯机器单变体槽位绑定 + 发料前复核）；
  - **切片 3.3**：G1（外部扩展库存共享预算与来源份额贯通预留/撤销）+ G3（混合 NBT `CompoundIngredient` 全链路贯穿）；
  - **切片 3.4**：G4/G5（耐久变换状态与催化剂并发互斥 + 铜锅/铁魔法静态补投影）+ D6（保留三种独立语义的终端直出与纯图材料前缀衔接）；
  - **切片 3.5**：完成 G2 材料锁与 `AsyncCraftChain` 运行中补料（双节点竞争、迟到取消），关闭仍依赖同步补料的 `MaterialAccess` 旧路径；
  - **切片 3.6**：按能力分别收编剩余 D1–D5/D8，保留各自退役证据；D8 验证 `SERVER_MAIN` 回调和取消/重载，D5 验证机器状态变化后的执行准入；
  - **切片 3.7**：独立签收公开消费者 `ConsumerCraftingRuntime.resolveTyped`。已支持的能力可提前切流；最终删除该回退前须通过源码、旧二进制与行为三项兼容验收。

### 第 4 阶段（门槛全部签收后删旧轨与封口）
- **准入条件**：第五节 10 个旧轨调用方均已退出，2 个内部协作者中仍被需要的行为已有归属；各能力切片通过行为验收，生产路由无旧轨回退。边界和专服验证已在前序阶段开始执行。
- **交付物**：
  1. 整体删除 `CraftingResolver`、`ResolutionContext`、`CandidateEngine`、`HybridBranchPlanning`、`PurePlanAdapter` 及 `StepExecutor` 中仅服务旧轨的入口与逻辑；
  2. 清理切片迁移期暂留的隐形双轨与过渡胶水（不得留死壳）：
     - `mods/wizardsreborn/WRBatchDelegate` 中为尚未切流公开消费者暂留的旧多轮自升级分支（`selectLegacyIteratorInput`、`supplyNextIteratorLevel` 及相关旧多轮计数状态）；
     - `CraftPlanningApplicationService` / `CraftExecutionRequestService` / `CraftPlanDecisionRules` 中专为双轨分流与旧回退存在的判定分支及不再需要的回退探测胶水；
     - 无法冻结的任意 KubeJS 脚本变换（切片 3.4 暂留兼容路径）按 V2 第 5.2 节收口为保守消耗 1 份或明确能力限制，不以此保留旧求解器；
  3. 将 `FlatCraftExecutor` 收窄为 DAG 图引擎内部的同步工作台节点执行器（并收口 `completeImmediateMaterials` 残留的 `executeCraftingSteps` 同步入口）；
  4. 清除路线图涉及的架构违规豁免，验证跨类群无环，并核查主代码总量与超大核心类行数实打实回落。受控端别桥按正式规则检查，不作为临时豁免；完成最终发布验收。

---

## 八、通用签收门禁（拒绝“全绿即放行”）

1. **差分回放与业务契约定性**：
   - 优先复用 `PackTypedPlanningReplay`、规划性质测试与账本/补料测试。每个入口与能力记录基准用例、新结果及差异结论；比较可行性、失败分类、受锁变体、来源归属、产量下界与账本守恒。允许合法的拓扑差异；覆盖取消、重载、部分执行和重复回调。旧轨差分使用切流前保留的基准或测试工具，无需保留生产开关。
   - 在固定整合包、输入与环境下比较主线程快照单 tick 尾时延、后台求解延迟、展开状态上限和超限情况，并验证取消与重载不发布过期结果。超过预设预算时须修正后再切流；配方覆盖率不是性能指标。
2. **契约与物理专服实测**：
   - `gradlew.bat fastTest`、`gradlew.bat check`（含 `compileApismokeJava`、源码守卫与字节码依赖基线）0 失败；
   - 实际发布包 `jarJar verifyReleaseJar` 校验通过，并用真实发布包跑物理专服（可选模组缺席与参与两种路径）+ 真实客户端收包验证；
   - 公开消费者切流须将针对旧发布版编译的消费者原包装入新发布环境运行，不重新编译；同时验证检查、提交、过期、取消和诊断。
3. **进度闭环**：每完成一个阶段或切片，在本文档末尾记录提交号、入口与能力范围、已撤销或仍保留的回退资格、守卫变化、回放/专服环境与结果。待执行的门禁标记为待验收，不计入已通过的记录。

---

## 九、阶段执行与验收记录

### 第 1 阶段（2026-12-07，已完成基础止血与源码守卫建制）
- **提交链**：`f2e636db`（T6 冻结 API）→ `276ce3b1`（`crafting/model/` 零回指）→ `0819a067`（拆分 `CraftPacketUtils`）→ `4dd13122`（剥离 `CraftingResolver` 寄生静态工具）→ `6540bc16`（分离 `plan/client/` UI 与共享协议）→ `8636b91a`（落地 `CraftingLayerBoundaryGuardTest` 并接入 `fastTest`）。
- **守卫当前基线**：
  - `CraftingResolver` 主源码调用白名单锁定为 **12 个文件**（`DebugCommand`、`AsyncCraftChain`、`HybridBranchPlanning`、`MaterialAccess`、`StepExecutor`、`ConsumerCraftingRuntime`、`CraftExecutionRequestService`、`CraftPlanningApplicationService`、`FtbQuestSubmissionPlanner`、`BrewMaterialPlan`、`ApothSpawnerUpgradeService`、`FaCraftPacket`）；
  - `crafting/model/` 对其他 `crafting/` 包 0 依赖；`crafting/planning/` 对 `batch/` 与客户端 0 依赖；`crafting/plan/server/` 与 `plan/` 顶层协议对客户端 0 依赖；
  - `crafting → mods` 反向依赖按文件逐条锁定基线：**73 个文件、233 个文件—目标对**。
- **验收证据**：定向回归全过；`fastTest` 270 项全过；`check` 4,353 项（7 项按条件跳过，0 失败，含 `compileApismokeJava` 与 `CraftingLayerBoundaryGuardTest`）；离线专服 9 项 GameTest 全过；发布包校验与基准编译均通过；公开 API、网络编号/方向/编解码与语言键保持不变。
- **V2 审定补充动作**：经红队源码审计，第 1 阶段结束后须先执行 **第 1.5 步**（专服包桥接排雷 + 字节码依赖/SCC 基线 + 切断 `PlanResponse → tree.IngredientKey` 与 `MagicResourceCostCatalog → PlanWarnings`），再正式进入第 2 阶段。

### 第 1.5 步执行与验收记录（2026-12-07）

从 `8636b91a` 开始，以下三笔提交均在 `master` 上。现有规划和执行路径未切流，旧求解回退仍原样保留；本步未推进第 2 阶段。

| 提交 | 执行结果 |
| --- | --- |
| `4ced9d54` | 隔离合成监控与进度回包的客户端处理。物理客户端在启动时绑定处理器，公共注册和包只排队分发；专服不会绑定或链接这些客户端类。通用与 RS 监控 DTO、`MonitorMaterialCodec` 及 `CraftProgressTracker` 发布校验路径保留。逐项核对 30 条注册和 10 个改动包：包 ID、方向、类型及编解码保持不变。 |
| `045135c7` | `IngredientKey` 下沉到 `crafting/model/`，协议、投影、界面和测试切换到共享键，身份比较和编码保持原样。魔力费用目录归到 `magic/`，费用读取不再经 `PlanWarnings`；Botania/MythicBotany 与 Goety 金额原样沿用。无基准源码引用旧包名。 |
| `c4827841` | 字节码守卫纳入 `fastTest` 与 `check`，检查受保护类签名、常量池、泛型和回调句柄；同时锁定强连通分量内的边和 `ModType` 的反射类名。两条约束写入本地 `AGENTS.md`，同步进版本库的 `CONTRIBUTING.md`。 |

- **边界快照**：`crafting → mods` 仍为 **73 个文件、233 个文件—目标对**，本步新增 0 对；`CraftingResolver` 白名单仍为 **12 个文件**。`crafting/model/` 对其他合成包 0 源码及字节码依赖；受检公共包、规划和服务端对客户端类 0 直接字节码依赖。
- **SCC 基线**：按 `crafting/` 根包和各级子包建图，忽略包内自边。现有 **1 个非平凡强连通分量**，覆盖 **19 个包、103 条有环边**。以确切边做棘轮，即使分量数量不变，加入一条新环边也会失败。
- **反射基线**：`ModType` 及嵌套类保留 **8 个现存类名或包名前缀字符串**（6 个类名、2 个包前缀），锁定具体字符串。发布 JAR 也已通过端别、SCC 和反射守卫；用副本注入客户端方法描述符、新循环边和反射字符串，三项均被拒绝。

| 验收 | 结果 |
| --- | --- |
| 定向测试 | 第一笔 43 项、第二笔 123 项、守卫定向 8 项，均通过。 |
| `gradlew.bat fastTest check --offline --console=plain` | `fastTest` 273 项全过；`check` 4,356 项，7 项按条件跳过、0 失败、0 错误。两套任务均执行 8 项守卫；`compileApismokeJava` 已通过校验。 |
| `gradlew.bat runGameTestServer --offline -x downloadAssets -x extractNatives --console=plain` | Forge 开发环境专服 9 项必需 GameTest 全过，正常停服。 |
| `gradlew.bat jarJar verifyReleaseJar --offline` | 校验通过：`build/libs/rs_integration-1.6.2.jar`。公开 API、API 冒烟源码、网络 ID 和语言资源无差异。 |
| 发布 JAR 物理专服启动 | Forge 1.20.1-47.4.13，分别使用只装 RSI、同时装 Refined Storage 1.12.4 两种配置，均进入 `Done` 并正常停服，RS 配置确认注册其后端。RSI 单模组环境另有两个共振容器的战利品表解析告警，不阻断启动，对应资源未在本轮修改。启动日志：`build/stage15-release-server/boot-rsi-only.log`、`boot-with-rs.log`。 |
| `gradlew.bat -PrunMalumNativeTests=true compileBenchmarkJava --offline` | 编译通过；编译时沿用本地 Lodestone 依赖副本，随后移除。 |

**待验收**：实际发布环境中的客户端登录、预览确认、通用/RS 监控打开与导航，以及收包渲染仍需联机复验；物理专服启动和编解码测试不替代此项。固定整合包「神秘启旅」历史路径 `D:/gtl/versions/神秘启旅` 在本机不存在，尚未收集对应主线程尾时延、请求延迟和搜索规模。守卫已有版本库内固定清单，CI 对基准分支的独立比较未执行。以上待验收项不计入已通过记录。

### 第 2A 批执行与验收记录（2026-12-07）

从 `master` 的 `c4827841` 开始，按 U5 → U3 → U4 提交。未切换旧规划入口，未推进 U1/U2。公开 API、`ModType`、网络包 ID、方向和编解码格式以及语言键保持原样。

| 提交 | 落地内容 | `crafting → mods` 文件 / 依赖对 | SCC 内环边 |
| --- | --- | ---: | ---: |
| `c4827841` | 第 1.5 步基线 | 73 / 233 | 103 |
| `5a081cd7` | U5 裁剪版：公用流体身份和 wire codec 收口到流体层；铁魔法保留墨水存取；物理客户端装配流体图标委托。不引入资源凭据 SPI。 | 40 / 183 | 103 |
| `e13792ac` | U3：按机器类型装配结构化告警、候选检查与资源合计；预览区分提示和阻断。发料前仍由所选机器 Delegate 复核实际绑定并给出执行准入；魔力费用目录保持独立。 | 38 / 148 | 102 |
| `c0a30c3a` | U4：通过启动装配注册虚拟配方目录；`RecipeIndex` 继续分片采集，按 ID 回查仅看已发布的有效代际；保留机器私有配方的按需回查与专属客户端展示。 | 37 / 123 | 102 |

- `crafting → mods` 共减少 **110 对（47.2%）**；三步均无新增依赖对。SCC 仍为 **1 个非平凡分量、19 个包**，只删除了 `plan → endpoint` **1 条环边**，没有新增环边，也没有达到显著压缩环边的目标。旧求解器白名单仍为 12 个文件，`ModType` 反射清单仍为 8 条。
- U4 目录以原版 ID 为先；虚拟目录按注册时声明的优先级排序，同优先级按来源 ID 排序，取第一个成功采集该配方 ID 的来源。来源失败时丢弃其暂存结果，继续处理其他来源。采集与合入均保留分片；整代发布绑定配方管理器与 `revision`，重载清空发布结果并拒绝旧会话迟到发布。

| 验收 | 结果 |
| --- | --- |
| 定向回归 | U5 **96 项**、U3 **48 项**、U4 **151 项**通过。覆盖旧流体 wire 字节与 mB 语义、退款与监控收包，所选绑定、提示/阻断与候选状态，目录分片、ID 冲突、代际发布、重载及单源失败隔离。日志：`build/stage2a-u5-tests.log`、`build/stage2a-u3-tests.log`、`build/stage2a-u4-tests.log`。 |
| `fastTest`、`check`（离线） | `fastTest` **275 项全过**；全量发现 **4,359 项**，7 项按条件跳过，0 失败、0 错误。两任务各执行 8 项架构守卫；`compileApismokeJava` 通过。 |
| 离线专服 GameTest | **9 项必需测试全过**，正常保存并停服。与全量、发布包任务共用日志 `build/stage2a-final-gradle.log`。 |
| `jarJar verifyReleaseJar --offline` | 通过；发布包 `build/libs/rs_integration-1.6.2.jar`。 |
| 真实发布包物理专服 | Forge 1.20.1-47.4.13；单 RSI 与 RSI + Refined Storage 1.12.4 两套均进入 `Done`，分别确认目录发布 1,434 / 1,819 条索引记录，随后正常停服。RS 配置确认注册其后端。单 RSI 仍有两条既有共振容器战利品表解析错误，未阻断启动。日志：`build/stage15-release-server/boot-stage2a-rsi-only.log`、`boot-stage2a-with-rs.log`。 |
| `compileBenchmarkJava` | 使用本地 Lodestone 依赖副本并带 `-PrunMalumNativeTests=true` 离线编译通过，随后移除临时依赖。日志：`build/stage2a-benchmark.log`。 |

**待验收**：实际发布客户端联机复验流体图标和 mB 显示、各模组提示/阻断、虚拟配方（包括 JEI 特殊炼药）预览确认、通用与 RS 监控打开及导航；两套最小专服不能代表实际整合包。固定整合包「神秘启旅」历史路径 `D:/gtl/versions/神秘启旅` 在本机不存在，未做主线程单 tick 尾时延、预览请求延迟和搜索规模的固定场景对比。以上两项不计入已通过门禁。

### 第 2B 批执行与验收记录（2026-12-07）

从 `master` 的 `c0a30c3a` 开始。本批只调整规划入口、保留同步补料契约、剪断编译依赖；不推进 U1/U2、G1–G5 或 D1–D8。公开 API、`ModType` 反射名、网络包编号、方向、编解码格式与语言文件均保持原样。

| 提交 | 落地内容 | 旧求解白名单 | `crafting → mods` 文件 / 依赖对 | 非平凡 SCC / 包 / 环边 |
| --- | --- | ---: | ---: | ---: |
| `c0a30c3a` | 第 2A 批基线 | 12 | 37 / 123 | 1 / 19 / 102 |
| `e0cb09c9` | FTB Quests、Goety 酿造、Apoth 刷怪笼和 DebugCommand 改接 L4；兼容路由保留原预算、材料锁、指定配方、部分计划和诊断信息。 | 8 | 37 / 123 | 1 / 19 / 102 |
| `765c4773` | 祭坛使用 L4 同步补齐；完成后核对绑定、保护、祭坛实体、仪式、主槽与现货，再准备仪式。取料不再触发内联补料。 | 7 | 37 / 123 | 1 / 19 / 102 |
| `abbfd2aa` | 外部机器并行能力改由执行委托提供；投影、并行估算、服务端材料汇总、发布、订阅处理移出共享协议；写回抑制、恢复账本与槽位消费描述归位。 | 7 | 36 / 121 | 1 / 15 / 68 |

- 棘轮均无新增项：去除 5 个旧求解调用文件、估算器对 Embers 的 2 个反向依赖对和 34 条 SCC 环边；`external`、`endpoint`、`recovery`、`consumption` 已脱离大环。`plan → batch`、`plan → plan.server` 两条边已消失并由源码、字节码共同禁止。仍有共享值/匹配等既有依赖，未把剩余 68 条记为已解决。`ModType` 反射清单仍为 8 条。
- `graph/` 按类群解释：`CraftPlanGraph`、`CraftNode`、端口、分配等是 L2 领域描述；`DagScheduler`、`ConcurrentNodeExecutor`、`MaterialBroker`、并发策略是 L3b 执行运行时。本批未搬迁稳定运行时类，协议只接收投影；旧求解器只暴露已结算根及待展开槽位的进度快照。
- 剩余 7 个旧求解器白名单（相对主源码根包）：`crafting/AsyncCraftChain.java`、`crafting/HybridBranchPlanning.java`、`crafting/MaterialAccess.java`、`crafting/StepExecutor.java`、`crafting/batch/ConsumerCraftingRuntime.java`、`crafting/batch/CraftExecutionRequestService.java`、`crafting/batch/CraftPlanningApplicationService.java`。

**同步补料调用方及退场条件**：以下 42 个文件直接调用 `ensureMaterialAvailable`。是否同步补料取决于账本与配置：任务账户只从已分配材料预留，缺口交外层；非任务账本（包括委托私有账本）及无账本调用，在允许自动合成且存在候选端点时继续原工作台同步兼容路径。祭坛包已独立改接 L4 并用 `reserveAvailable` 只预留现货。第 3.5 切片逐个检查各调用分支，等材料锁、端点和受保护份额贯通、原子重新准入通过，且覆盖双节点竞争与取消后的迟到结果后，才移除仍被依赖的同步行为。

- 核心：`crafting/batch/GenericBatchDelegate.java`。
- `mods/aether/`：`AetherFurnaceBatchDelegate.java`。
- `mods/aetherworks/`：`AetherworksMetalFormerBatchDelegate.java`。
- `mods/apotheosis/`：`ApotheosisFletchingBatchDelegate.java`、`ApotheosisGemCuttingBatchDelegate.java`。
- `mods/apprenticecodex/`：`ApprenticeCodexEssenceSmokerBatchDelegate.java`。
- `mods/avaritia/`：`CraftingTableBatchDelegate.java`。
- `mods/bd/`：`BdFurnaceBatchDelegate.java`。
- `mods/biomancy/`：`BiomancyBatchDelegate.java`。
- `mods/botania/`：`BotanicalBreweryBatchDelegate.java`、`MythicBotanyManaInfuserBatchDelegate.java`。
- `mods/common/`：`ReflectiveMenuBatchDelegate.java`。
- `mods/crabbersdelight/`：`CrabTrapBatchDelegate.java`。
- `mods/crockpot/`：`BirdcageBatchDelegate.java`、`CrockPotBatchDelegate.java`。
- `mods/cthulhucreatures/`：`FleshAltarBatchDelegate.java`。
- `mods/distantworlds/`：`LithumAltarBatchDelegate.java`。
- `mods/eidolon/`：`EidolonBatchDelegate.java`。
- `mods/embers/`：`EmbersFluidBatchDelegate.java`、`EmbersStamperBatchDelegate.java`。
- `mods/farmersdelight/`：`CuttingBoardBatchDelegate.java`、`SkilletBatchDelegate.java`。
- `mods/farmersrespite/`：`kettle/FRKettleBatchDelegate.java`。
- `mods/forbidden/`：`FaBatchDelegate.java`。
- `mods/goety/`：`GoetyBatchDelegate.java`。
- `mods/ironfurnaces/`：`IronFurnacesBatchDelegate.java`。
- `mods/ironsspellbooks/`：`IronAlchemistBatchDelegate.java`、`IronSpellBooksBatchDelegate.java`。
- `mods/malum/`：`MalumBatchDelegate.java`、`MalumRunicWorkbenchBatchDelegate.java`。
- `mods/touhoulittlemaid/`：`TlmAltarBatchDelegate.java`。
- `mods/untileternity/`：`EndCraftingBatchDelegate.java`。
- `mods/vanilla/`：`VanillaMachineBatchDelegate.java`。
- `mods/wishingfountain/`：`WishingFountainBatchDelegate.java`。
- `mods/wizardsreborn/`：`WRAlchemyBatchDelegate.java`、`WRBatchDelegate.java`。
- `mods/youkaishomecoming/`：`cooking/CookingPotBatchDelegate.java`、`cuisine/CuisineBoardBatchDelegate.java`、`ferment/FermentationTankBatchDelegate.java`、`kettle/KettleBatchDelegate.java`、`moka/MokaPotBatchDelegate.java`、`steamer/SteamerBatchDelegate.java`。

| 验收 | 结果 |
| --- | --- |
| 定向回归 | 入口初测 72 项、祭坛 26 项、最终定向组 258 项，额外入口契约 1 项，均通过。覆盖现有 FTB Quests 请求、托管材料与提交回归，Goety 多层材料计划、缺料、材料偏好与协议，业务兼容路由以及 Debug 诊断字段和已知配方步骤，祭坛同步补齐后拆除、外部执行和公开消费者、投影、估算与账本恢复。 |
| `fastTest`、`check`（离线） | 提交后全绿：`fastTest` 275 项通过，全量 4,361 项（7 项按条件跳过，0 失败、0 错误）；两套任务各通过 8 项架构守卫，`compileApismokeJava` 通过。 |
| 离线专服 GameTest | 9 项必需测试全过，正常保存并停服。 |
| 发布包校验与物理专服 | `jarJar verifyReleaseJar --offline` 通过。Forge 1.20.1-47.4.13 上真实发布包分别以单 RSI 和 RSI + Refined Storage 1.12.4 启动，两套均进入 `Done`、发布配方目录（1,434 / 1,819 条）并正常停服；后一套注册了 RS 后端。单 RSI 仍记录两条既有共振容器战利品表解析错误，未阻断启动。 |
| 基准源码 | 使用本地 Lodestone 副本，`gradlew.bat -PrunMalumNativeTests=true compileBenchmarkJava --offline --console=plain` 通过，临时依赖已清理。 |

日志：`build/stage2b-final-targeted.log`、`build/stage2b-entry-contract.log`、`build/stage2b-committed-check.log`、`build/stage2b-verified-gates.log`、`build/stage2b-release-summary.log`、`build/stage2b-benchmark.log`；最终发布包为 `build/libs/rs_integration-1.6.2.jar`。

**待验收**：两套最小专服不包含可选模组真实交互，仍需用客户端联机验证任务提交、酿造继续、Apoth 刷怪笼实机升级/取消、禁止与奥秘祭坛及监控界面；Debug 的 Brigadier 命令需由实际在线玩家走一遍（现有自动测试验证的是其诊断用例）。未运行固定整合包「神秘启旅」的性能对比，本机缺少历史路径 `D:/gtl/versions/神秘启旅`。第 3.5 切片的补料退场不计入本批已通过范围。

### 第 3 阶段 · 切片 3.1 执行与验收记录（2026-12-07）

从 `master` 的 `abbfd2aa` 开始。本切片打通 Goety 动态附魔仪式的纯图路线。公开 API、`ModType` 反射清单、网络包编号、方向、编解码和语言资源均未改动；未给 `CandidateEngine` 或 `StepExecutor` 接入新 SPI。

| 提交 | 落地内容 | `crafting → mods` 文件 / 依赖对 | 旧求解白名单 | 非平凡 SCC / 包 / 环边 |
| --- | --- | ---: | ---: | ---: |
| `abbfd2aa` | 第 2B 批基线 | 36 / 121 | 7 | 1 / 15 / 68 |
| `fe52c468` | U1：注册冻结 NBT 输入谓词与输出特化，SlashBlade 与 Enigmatic Legacy 经所属模组装配；建立请求级动态状态闭包。 | 34 / 118 | 7 | 1 / 15 / 68 |
| `1523af6c` | 裁剪版 U2：只增加按目标提供冻结候选的薄入口，Goety 首先接入。预览、确认和直接执行使用精确绑定的多级纯图。 | 34 / 116 | 7 | 1 / 15 / 68 |
| `48004d6d` | 注释清理：逐一扫描 `crafting/batch/` 的 85 个主源码文件（修改 22 个），并复查同包测试、基准及本切片涉及的规划和模组文件。删除复述和失效说明，保留扣料、退款、端别和兼容契约并改用中文；无代码变动。 | 34 / 116 | 7 | 1 / 15 / 68 |

- **状态闭包**：主线程冻结 Goety 目标及候选、可用库存与绑定；后台根据需求展开可达前驱，以配方身份加冻结输入区分同 ID 的多个等级。同一请求的候选不写回全局目录。闭包设检查节点 200,000、状态 8,192 及最多 2 秒的预算，并受外层截止时间约束；主线程绑定和投影检查使用独立的工作量与耗时上限。这些是停止条件，不是尾时延实测。精确需求不能由未知产物兑现；搜索超限与缺料分开，取消或代际失效不发布局部候选。
- **回退范围**：当目标配方被 Goety 动态提供者认领时，`CraftPlanningApplicationService` 的预览以及 `CraftExecutionRequestService` 的直执行、中间材料准备和已展示计划确认，不再回退 `CraftingResolver`。超限报告复杂度，过期或库存/绑定变化拒绝执行或提示刷新，已确认缺料按缺料处理。Ars、WR、未迁能力切片以及公开消费者原路由继续保留；未迁移的上层目标通过旧轨间接使用 Goety 仪式的情况不属于本次退役。旧求解白名单仍是第 2B 批列出的 7 个文件，反射清单仍为 8 条。字节码实测 SCC 仍有 68 条环边，无新增。

**差分回放（受控库存夹具）**：对同一 Goety 锋利 III 目标和相同库存，测试直接比较现存旧求解器与新纯图，从空白书、I 级书、II 级书分别起步。旧轨用于测试对照，生产路由没有保留用于切回的开关。

| 起步库存 | 新旧路线结论 | 新图执行与核算回放 |
| --- | --- | --- |
| 1 本空白书、3 个铁锭，无中间级 | 都可行；I → II → III，含终端共 3 次 | 精确扣取空白书和 3 个铁锭；每级产物通过精确 NBT 核验，无库存余量。 |
| 1 本 I 级书、1 本空白书、2 个铁锭 | 都优先复用 I 级书；含终端共 2 次 | I 级书与 2 个铁锭被消耗，空白书保留。 |
| 1 本 II 级书、1 本空白书、1 个铁锭 | 都直接复用 II 级书；只执行终端 | II 级书与 1 个铁锭被消耗，空白书保留。 |
| 对上述三组移除铁锭 | 都判缺料；纯图明确返回 `MISSING_INPUTS` | 不启动执行。 |

三组的初始物料分配均与旧轨一致。新图通过 `MaterialBroker` 逐节点预留、扣料、结算并核对实际发布的模拟产物和余额。另有回归验证确认图使用记录的精确终端产物、错级附魔书不被祭坛委托领取、同配方多级绑定并存、未知产物不能满足严格需求、超限不会污染后续搜索或进入旧轨、取消和代际变化不发布结果，以及锻造的动态状态传播。这组差分不代表真实祭坛或客户端联机实测。

| 验收 | 结果 |
| --- | --- |
| 定向回归 | 纯图、Goety、锻造、方案确认及路由共 93 项通过。最后一处测试注释清理后，单独重跑 `DelegatePreparationContractTest`，9 项通过。 |
| `gradlew.bat fastTest check --offline --console=plain` | `fastTest` 277 项通过；全量发现 4,368 项，7 项按条件跳过，0 失败、0 错误。两个任务均含 8 项架构守卫，`compileApismokeJava` 通过。 |
| `gradlew.bat runGameTestServer --offline -x downloadAssets -x extractNatives --console=plain` | 9 项必需 GameTest 全过，正常停服。 |
| `gradlew.bat jarJar verifyReleaseJar --offline` | 通过，发布包为 `build/libs/rs_integration-1.6.2.jar`。 |
| 真实发布包物理专服 | Forge 1.20.1-47.4.13。单 RSI 与 RSI + Refined Storage 1.12.4 均进入 `Done`，配方目录分别发布 1,434 / 1,819 条记录，随后正常停服。后一套确认注册 RS 后端。 |
| `compileBenchmarkJava` | 用本地 Lodestone 副本和 `-PrunMalumNativeTests=true` 离线编译通过；注释清理后复查通过，已移除临时依赖。 |

日志：`build/stage31-replay.log`、`build/stage31-comment-contract.log`、`build/stage31-committed-fast-check.log`、`build/stage31-committed-gametest.log`、`build/stage31-committed-release.log`、`build/stage31-committed-release-summary.log`、`build/stage31-benchmark.log`。

**仍待签收**：用实际发布客户端和 Goety 祭坛验证预览、确认、多级发料与实际产物，以及取消或库存变动后的行为。两套物理专服仅证明最小配置能正常启动，不包含 Goety 实机。固定整合包「神秘启旅」的历史路径 `D:/gtl/versions/神秘启旅` 在本机不存在，未执行该环境下的 `PackTypedPlanningReplay`，也未对比主线程快照单刻尾时延、后台求解延迟和展开规模；夹具差分与自动测试不代替这两部分门禁。

### 第 3 阶段 · 切片 3.2 执行与验收记录（2026-12-07）

从 `master` 的 `48004d6d` 开始。D7 以配方输入槽位为单位冻结约束：纯规划选源时绑定物品与精确 NBT，用已有库存和可生产的同变体补齐，失败时恢复库存与轨迹、尝试下一变体。执行图携带锁定身份，账本和机器发料均按该身份核对。没有改动 `api/`、网络包编号、方向、编解码、语言键、`ModType`、公开消费者或旧求解内部。

| 提交 | 落地内容 | `crafting → mods` 文件 / 依赖对 | 旧求解白名单 | 非平凡 SCC / 包 / 环边 |
| --- | --- | ---: | ---: | ---: |
| `48004d6d` | 切片 3.1 后基线 | 34 / 116 | 7 | 1 / 15 / 68 |
| `43275558` | 按槽位建立变体搜索分支与回溯，保留执行图供料身份。 | 34 / 116 | 7 | 1 / 15 / 68 |
| `f1682da0` | 注册首批机器语义，切换预览、确认和直接执行；预留和提取核对精确身份，发料前复核机器和槽位，增加对照及守恒回归；清理相关英文注释。 | 34 / 116 | 7 | 1 / 15 / 68 |

守卫 8 项通过。反射字符串仍为 8 条，实扫字节码为 68 条环边，本切片没有扩容，也没有可独立删除的旧求解调用文件或环边。旧轨盘点中，`DirectMaterialAllocator.allocateScaledSingleVariant` 限制单槽只能使用一种库存变体，无法以生产补齐；`StepExecutor.ensureSingleVariantMachineInput` 和 `CraftingResolver.resolveMachineGraphForScaledSpecsWithTypes` 在旧机器路径约束选料。新图按声明的槽位建模，普通需求不增加变体搜索分支。

| 粒度 | 已登记或验证的范围 |
| --- | --- |
| 单次 | 原版营火配方，一次操作写入一个实际空位，不同操作可各选变体。仅包含由原版机器处理器接管的配方。 |
| 整批 | 在纯图回放里验证同一批不能靠换变体凑齐；本轮没有给未核实的真实机器挂上整批标记。 |
| 共享缓冲 | 原版熔炉、高炉及烟熏炉配方按同质节点发料；下一次独立装载可换变体。兼容炉委托仍复核真实槽位：BD 网格炉使用既有插入模拟和未发料恢复；Iron Furnaces 工厂只使用空闲通道，普通铁炉退回闲置物料后再次确认原方块实体与空输入、输出槽。 |
| 保持原路由 | 独立备料允许只做可行的一部分，继续使用既有兼容入口；必须主线程解析的上下文、命中外部库存报价的 G1 路径、尚未声明的可选模组机器及公开消费者保留各自路由。 |

对已登记且可冻结的物理配方，预览和直接执行不会因 D7 单变体要求进入旧求解；确认执行复用已展示的完整图。缺料、超预算、取消、配方代际失效都不触发旧求解。锁定材料先收窄再绑定。图里的确切变体在任务库存、网络及玩家库存提取时不能降级成按配方或物品类型匹配；已经取错的实物按原来源退回，不用于发料。

| 反例或业务契约 | 本轮回放与结果 |
| --- | --- |
| 槽需 A 或 B 同变体 ×4，库存 A×2 + B×2 | 无槽位约束时对照可以直接混取；D7 禁止混用。能制作 A×2 时绑定 A 并补齐；A 缺原料而 B 可补造时退回 A 分支并绑定 B；两边都不可补造时为缺料，原库存未动。 |
| 独立槽、材料锁及 NBT | 两个槽分别绑定 A 与 B；其中固定 NBT 的槽不会被同物品的竞争 NBT 兑现。图回放和紧凑扣料保留实际身份及来源。 |
| 单次、整批及共享缓冲 | 单次与共享缓冲可用两个同质节点完成两次作业；整批禁止拆成两种变体。库存成品不能抵扣此次点选的机器作业次数。 |
| 发料时目标槽已被占用 | 专服实际熔炉通过委托包装层拒绝发料，槽内材料和输出不变；账本已扣的 4 件精确材料只退一次、NBT 不变。另一项专服用例在库存预留后换入同物品不同 NBT，确认提交失败且替代品未被扣取。网络端点夹具同时验证精确提取失败不走模糊匹配，以及异常返回的实际变体被原样退回。 |
| 预算、取消与代际变化 | 搜索上限单独返回且缺料清单为空，冻结目标路由返回复杂度失败；后台已完成、尚未交接的 D7 预览在取消或配方换代后不会发布。 |

| 门禁 | 结果 |
| --- | --- |
| 定向回归 | 129 项通过，覆盖纯规划、图适配、扣料、冻结目标路由、账本端点及架构守卫。 |
| `fastTest`、`check`（离线） | `fastTest` 281 项全过；全量 4,376 项，按条件跳过 7 项，0 失败、0 错误。两套均含 8 项架构守卫，`compileApismokeJava` 通过。 |
| 离线专服 GameTest | 11 项必需用例全过，专服正常结束。 |
| `jarJar verifyReleaseJar --offline` 与真实发布包专服 | 发布包校验通过。Forge 1.20.1-47.4.13 上的单 RSI 和 RSI + Refined Storage 1.12.4 均进入 `Done`，分别发布 1,434 / 1,819 条配方目录条目后正常停服；后一套确认注册 RS 后端。 |
| `compileBenchmarkJava` | 使用本地 Lodestone 副本与 `-PrunMalumNativeTests=true` 离线编译通过，已移除临时依赖。 |

日志：`build/stage32-final-targeted.log`、`build/stage32-acceptance.log`、`build/stage32-cycles.txt`、`build/stage32-release-summary.log`、`build/stage32-benchmark.log`。发布包为 `build/libs/rs_integration-1.6.2.jar`。

**仍待实机验收**：发布客户端联机预览、确认和实际派发至高炉、烟熏炉、营火，以及 BD 网格炉、Iron Furnaces 等可选实体执行，不由两套最小专服启动验收代替。未找到本机固定整合包路径 `D:/gtl/versions/神秘启旅`，未运行该包的性能回放；上述对照是可复现的业务夹具与真实熔炉 GameTest，不是整合包性能数据。

### 第 3 阶段 · 切片 3.3 执行与验收记录

从 `master` 的 `f1682da0` 开始，按 G3 → G1 拆成两笔独立提交：

| 提交 | 签收范围 |
| --- | --- |
| `a109be5b` | G3：混合配料按分支冻结匹配模式，贯通投影、生产者查找、回溯、图适配和实物扣取。单模式配料沿用同模式表示和快速路径。 |
| `55fa5384` | G1：主线程冻结外部报价，纯规划搜索和回溯共用额度，材料轨迹分别记录实物及外部来源份额；预览、确认、任务准入与撤销沿用同一份额。 |

**回退资格**：可投影的混合 `CompoundIngredient` 不再因分支模式不同掉出纯图覆盖；普通纯图主链不再仅因命中外部报价进入 `CraftingResolver`。报价关联的实际缺料、搜索超限、确认报价变化、取消或配方代际失效不授权旧求解。真正命中未投影能力的覆盖缺口、仍需主线程读取的配方、待迁的耐久和催化剂、既有材料锁路由、独立部分备料、G2 运行中补料及公开消费者分别保留自己的兼容入口。本轮未迁移剩余动态配方或 D6 终端语义，未改公开 API、包 ID、方向、编解码或语言键。顺手清理了本轮触及位置的重复英文注释，保留对资源转移和回滚有意义的约束说明。

| 对照用例 | 新结果与契约判断 |
| --- | --- |
| G3 精确 A 或普通 B：分别只给无标签 A、精确 A、B | 原投影因混合模式拒绝该配料，须交兼容路由。现纯图分别得到缺料、分配精确 A、分配 B；账本拒绝无标签 A，未发生误扣。 |
| G3 嵌套 PARTIAL / SLASHBLADE 与 ANY、递归生产精确 A | 部分 NBT 接受含额外标签的合法物品；普通分支不受其他分支约束；SlashBlade 保留阈值并拒绝不符变体。能递归制作精确 A；执行图保留分支谓词与实际分配身份，D7 绑定仍选择单一实物变体。 |
| G1 两种报价各宣称可供 10，共用余额 10 | 对照既有 `StockSnapshot.covers`：6+6 为缺料，6+4 恰好用满 10；图中保留 6 和 4 两笔来源份额，没有虚增为 20 件。报价 6 和可制作 4 能合并兑现同一需求；宽松槽优先用报价给下一个单选槽留足实物。 |
| G1 分支失败、搜索超限、取消与代际变化 | 已消耗额度的分支失败后回滚，下一分支能完整使用 10；搜索超限没有缺料轨迹。普通纯报价预览在发布前取消或换代时不发布，也不交旧求解队列。 |
| G1 确认、执行准入及撤销 | 普通配方预览携带来源和数量，确认复用纯图；单价上调即使余额仍足，也返回原 `QUOTE_CHANGED`。第二笔份额保留失败时，第一笔只释放一次且未扣实物。已成交的外购实物按现有退款规则归还，不重复释放已成交额度。 |

| 守卫指标 | `f1682da0` → G3 → G1 |
| --- | --- |
| `LEGACY_RESOLVER_CALLERS` | 7 → 7 → 7；改的是调用点内部路由，仍服务其他能力的文件保留。 |
| `LEGACY_MOD_LINKS` | 34 个文件、116 对 → 相同 → 相同。 |
| 字节码 SCC | 1 个非平凡分量、15 包、68 条环边 → 相同 → 相同。最终编译字节码逐边比较无增减，未扩充基线。 |
| `ModType` 反射字符串 | 8 → 8 → 8。 |

| 门禁 | 结果 |
| --- | --- |
| 定向回归 | 252 项通过，含 G3 分支/扣取、G1 共享余额/回溯/重定价/撤销/代际、图适配及架构守卫。 |
| `fastTest check --offline --console=plain` | 快测 281 项全过；全量 4,387 项，7 项按条件跳过，0 失败、0 错误；两套均含 8 项架构守卫，`compileApismokeJava` 通过。 |
| 离线专服 GameTest | 11 项必需用例全部通过，专服正常结束。 |
| 发布包及真实专服 | `jarJar verifyReleaseJar --offline` 通过。Forge 1.20.1-47.4.13 单 RSI、RSI + Refined Storage 1.12.4 均启动至 `Done` 并正常停服，分别发布 1,434 / 1,819 条目录条目，后者确认加载 RS 后端。 |
| 基准编译 | 使用临时本地 Lodestone 依赖，`-PrunMalumNativeTests=true compileBenchmarkJava --offline` 通过。 |

日志：`build/stage33-directed.log`、`build/stage33-check.log`、`build/stage33-cycles.txt`、`build/stage33-gametest.log`、`build/stage33-release.log`、`build/stage33-release-summary.log`、`build/stage33-benchmark.log`。

**仍待实机验收**：在装有真实外部报价提供方的整合包中联机核对费用界面、涨价时刷新、发料失败和取消后的物品与份额；两套最小发布专服仅证明启动、目录发布与停服。本地未找到固定整合包路径 `D:/gtl/versions/神秘启旅`，没有整合包性能回放。本节差分以可复现业务夹具和既有配额契约为对照。

### 第 3 阶段 · 切片 3.4 执行与验收记录（2026-12-07）

从 `master` 的 `55fa5384` 开始，按 G4 → G5 → D6 独立提交。公开 API、`ModType`、网络包编号、方向、编解码和语言键未改；本轮未切换 G2、剩余动态配方或公开消费者。删除改动范围内无用的英文注释，保留耐久、生命周期和结算约束并用中文说明。

| 提交 | 范围 |
| --- | --- |
| `fc07813a` | G4：主线程冻结确定性的单次输入变换，纯规划按次扣减和回溯耐久；执行图持有精确身份，下一步只领取实际归还的磨损工具。 |
| `e0f57712` | G5：按节点和实物份额借还催化剂，图调度与机器并发都遵守借用上限；投影铜锅镜像和铁魔法确定性静态配方，同步更新回放工具。 |
| `7292373a` | D6：由配方处理器声明尝试次数、实际产量或纯副作用，预览、确认和直接执行衔接纯图材料前缀；未激活的终端不进入保证生产者索引。独立备料仍遵循自动合成开关且不执行终端。 |

**撤销的回退资格**：已冻结的确定性输入变换在目标可投影、无其他兼容条件时，使用纯图结果处理覆盖完整的缺料和搜索超限；可复用催化剂单独触发的 `TYPED_CATALYST_REQUIRED` 已移除。已声明的 D6 终端预览、确认和直执行，首轮材料前缀不因终端本身无保底产物而转旧递归。其缺料、复杂度超限、请求取消或快照过期，不被用作回退授权。

**仍保留的兼容范围**：无法冻结的脚本变换、真实目录覆盖缺口、既有材料锁或主线程上下文兼容条件与未迁移切片继续走各自路由。D6 按实际产量重试时，后续轮次若要运行中补料，沿用既有实现，留给 3.5 切片处理。未改变公开消费者入口及行为。旧轨用于对照的测试仍在，生产代码没有保留本轮切回开关。

| 差分或业务契约 | 对照与结果 |
| --- | --- |
| G4：剩 3 次的工具，请求 4 次 | 以实际剩余耐久为上限：库存孤立工具只支持 3 次，第 4 次判缺料；允许补造时，仅多造一把新工具，完成第 4 次，且准确留下磨损后的新工具。失败分支回滚耐久与库存，再选分支；跨配方执行图引用同一把工具的实际磨损返回。执行夹具验证耗尽后无归还、无额外产物。 |
| G5：催化剂借还和并发 | 现货 1 枚以及上游先造 1 枚各能供两个节点串行复用；1 枚仅有 1 个节点可同时就绪，2 枚才允许两个节点并发。同一操作的两个重叠槽不能重复借同一件。确认测试消费已展示的纯图，容量和外部报价回归通过。 |
| G5：补齐静态投影 | 铜锅镜像回放以转换后的成品为目标，保留铜锅机器和替换后的容器数量，普通碗无法代替铜杯；铁魔法三类工作站的静态样本都进入纯规划、形成正确的机器执行节点，既有装瓶回放继续核对 mB 数量和流体身份。随机卷轴回收没有加入保证供给。 |
| D6：固定尝试次数（PMMO） | 回放点选 3 次，图首轮安排 3 次；随机落空仍完成安排的尝试，不追加目标产量重试。结算夹具验证开始前取消后不再派发。 |
| D6：按实际产量重试（农夫乐事概率砧板） | 回放点选 3 件，节点按真实收益推进 `TargetNodeProduction`；未达目标则重试，到上限后失败且不虚构产物；待重试时取消不再准入或补料。 |
| D6：纯副作用（召唤祭坛、Goety 手动仪式、鹦鹉喂食、许愿池） | 图无物品主产物与产量重试目标，按各委托原有完成条件工作。夹具验证成功结算不虚构物品、开始前取消不再派发；召唤祭坛既有回归覆盖发料、准备完成、取消回收及不激活祭坛。 |
| D6：跨两步材料前缀与目录隔离 | 三种模式各自用纯图两步补齐终端材料，图保留不同的数量与结算约束。目录回归确认三种带终端标记的配方均不进入纯图生产者索引，下游不能把名义产物当作保证供给。 |

| 守卫指标 | `55fa5384` → G4 → G5 → D6 |
| --- | --- |
| `LEGACY_RESOLVER_CALLERS` | 始终 7 个文件。退役的是文件内的特定分支，文件仍服务未迁场景。 |
| `LEGACY_MOD_LINKS` | 始终 34 个文件、116 对。铜锅复用既有适配，没有新增反向依赖。 |
| `CYCLIC_PACKAGE_EDGES` | 始终 1 个非平凡强连通分量、15 个包、68 条环边；最终编译字节码逐边对照无增减。 |
| `ModType` 反射类名 | 始终 8 条。 |

| 验收 | 结果 |
| --- | --- |
| 定向回归 | G4 110 项、G5 244 项、D6 初轮 271 项通过。最终重跑 178 项，包括上述反例、规划性质测试和 8 项架构守卫。 |
| `gradlew.bat fastTest check --offline --console=plain` | 快测 281 项通过；全量 4,403 项，按条件跳过 7 项，0 失败、0 错误。两套任务各通过 8 项架构守卫，`compileApismokeJava` 通过。 |
| 离线专服 GameTest | `gradlew.bat runGameTestServer --offline -x downloadAssets -x extractNatives --console=plain` 通过：11 项必需用例全过，正常保存并停服。 |
| 发布包校验与真实物理专服 | `gradlew.bat jarJar verifyReleaseJar --offline` 通过。使用 `build/libs/rs_integration-1.6.2.jar` 在 Forge 1.20.1-47.4.13 验证单 RSI 与 RSI + Refined Storage 1.12.4；均到达 `Done`，发布 1,434 / 1,819 条配方目录条目并正常停服，后一套确认注册 RS 后端。 |
| 基准源码 | 同步修改 G5 路由的基准调用点，使用本地 Lodestone 副本跑通 `gradlew.bat -PrunMalumNativeTests=true compileBenchmarkJava --offline --console=plain`；临时依赖已清理。 |

日志：`build/stage34-g4-test-final.log`、`build/stage34-g5-final.log`、`build/stage34-d6-targeted.log`、`build/stage34-regressions-final.log`、`build/stage34-check.log`、`build/stage34-cycles.txt`、`build/stage34-links.txt`、`build/stage34-gametest.log`、`build/stage34-release.log`、`build/stage34-release-summary.log`、`build/stage34-benchmark.log`。

**仍待实机验收**：两套最小专服只验证发行包启动、配方目录发布和停服。可选模组的发布客户端联机、铜锅与铁魔法真实工作站确认/发料、PMMO 与各副作用终端的真实完成/取消，以及砧板混用不同剩余耐久工具的表现，还需整合包验收。砧板前缀目前按保守耐久下界选择实物工具，可能拒绝仅靠多个不同剩余耐久工具恰好凑齐的请求。固定路径 `D:/gtl/versions/神秘启旅` 在本机不存在，本轮采用业务契约与受控夹具回放，未执行该整合包的 `PackTypedPlanningReplay` 或性能对比。

### 第 3 阶段 · 切片 3.5 执行与验收记录（2026-12-07）

从 `master` 的 `7292373a` 开始；本轮仅处理 G2。公开 API、网络 ID/方向/编解码、语言键和 `ModType` 反射清单均未改动。

| 提交 | 落地内容 | 旧求解白名单 | `crafting → mods` 文件 / 依赖对 | 非平凡 SCC / 包 / 环边 |
| --- | --- | ---: | ---: | ---: |
| `7292373a` | 切片 3.4 基线 | 7 | 34 / 116 | 1 / 15 / 68 |
| `98c70e49` | G2a：服务端校验并冻结配方级材料锁；锁定后再按 D7 粒度搜索。撤销 `MATERIAL_LOCK` 旧回退。 | 7 | 34 / 116 | 1 / 15 / 68 |
| `fbc71017` | G2b：运行时只通过补料端口请求 L4；冻结库存及约束，返回后重新准入。移除 `AsyncCraftChain` 白名单。 | 6 | 34 / 116 | 1 / 15 / 68 |
| `da51eef6` | G2c：任务取料只领取已持有材料；独立同步入口由 L4 纯规划后执行普通工作台前缀。移除 `MaterialAccess` 白名单。 | 5 | 34 / 116 | 1 / 15 / 68 |

实扫的 68 条环边与基线一致，反射类名及包前缀仍为 8 条。剩余白名单：`crafting/HybridBranchPlanning.java`、`crafting/StepExecutor.java`、`crafting/batch/ConsumerCraftingRuntime.java`、`crafting/batch/CraftExecutionRequestService.java`、`crafting/batch/CraftPlanningApplicationService.java`。其他尚未迁移的原路由保持；`ConsumerCraftingRuntime.resolveTyped` 未切流。取料及重试不会因为材料锁、补料预算失败或确认缺料而重新调用旧求解。同步的 `FlatCraftExecutor.executeCraftingSteps` 仍由 L4 的 `completeImmediateMaterials` 调用，用于本轮工作台补齐和 `FaCraftPacket` 祭坛继续前的同步准备，留第 4 阶段收口。

**调用方核查**：与第 2B 批逐文件比较，42 个生产文件共 58 个直接调用点，均传入账本变量，无字面 `null` 调用。下表逐类记录真正传入的账本；自建账本由当前委托的 `materialAccess().newLedger()` 建立，共享账本保留来路。任务注入的账本只领取账户已分配材料，缺料不会扫描公共库存并再规划；独立启动的非任务账本仍先查现货，启用自动合成且存在候选端点时才尝试同步工作台补齐。无账本兼容分支仍可用，源码当前没有单独的生产入口以字面 `null` 调用。逐调用参数、行号和来源记录在 `build/stage35-material-access-ledgers.txt`。

| 调用方（相对主源码根包） | 点数 | 传入账本与路径 |
| --- | ---: | --- |
| `crafting/batch/GenericBatchDelegate` | 1 | 自建 `ledger`；外层已准备的输入走备料入口。 |
| `mods/aether/AetherFurnaceBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/aetherworks/AetherworksMetalFormerBatchDelegate` | 1 | 自建 `ledger`。 |
| `mods/apotheosis/ApotheosisFletchingBatchDelegate` | 1 | 自建 `privateLedger`。 |
| `mods/apotheosis/ApotheosisGemCuttingBatchDelegate` | 1 | 自建 `privateLedger`。 |
| `mods/apprenticecodex/ApprenticeCodexEssenceSmokerBatchDelegate` | 1 | 自建 `privateLedger`；精华熏炉投影留 3.6。 |
| `mods/avaritia/CraftingTableBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/bd/BdFurnaceBatchDelegate` | 1 | 自建 `ledger`。 |
| `mods/biomancy/BiomancyBatchDelegate` | 2 | 主料自建 `ledger`；营养膏尝试使用同一取料上下文的 `fuelLedger`，显式传当前端点。任务不再从该调用内启动补造；燃料计入图和现场补给仍须随 Biomancy 切片验收。 |
| `mods/botania/BotanicalBreweryBatchDelegate` | 1 | 自建 `ledger`。 |
| `mods/botania/MythicBotanyManaInfuserBatchDelegate` | 1 | 自建 `ledger`，按注入器位置选端点。 |
| `mods/common/ReflectiveMenuBatchDelegate` | 1 | 自建 `privateLedger`；继承此路径的委托沿用相同取料约束。 |
| `mods/crabbersdelight/CrabTrapBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/crockpot/BirdcageBatchDelegate` | 1 | 自建 `ledger`，领取一份饲料。 |
| `mods/crockpot/CrockPotBatchDelegate` | 2 | 自建 `ledger`；两种配料路径使用同一账本变量。 |
| `mods/cthulhucreatures/FleshAltarBatchDelegate` | 1 | 自建 `privateLedger`。 |
| `mods/distantworlds/LithumAltarBatchDelegate` | 1 | 自建 `ledger`。 |
| `mods/eidolon/EidolonBatchDelegate` | 3 | 调用均传 `ledger`，覆盖其仪式和独立材料路径。 |
| `mods/embers/EmbersFluidBatchDelegate` | 1 | 自建 `ledger`；按实际材料数量请求。 |
| `mods/embers/EmbersStamperBatchDelegate` | 1 | 自建 `ledger`。 |
| `mods/farmersdelight/CuttingBoardBatchDelegate` | 1 | 单次自建 `local`，设置端点及工具预留后取料；已准备的图输入走 `startPreparedOperation`。 |
| `mods/farmersdelight/SkilletBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/farmersrespite/kettle/FRKettleBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/forbidden/FaBatchDelegate` | 2 | 自建 `ledger` 分别取主料和辅料；与 `FaCraftPacket` 独立手动入口分开。 |
| `mods/goety/GoetyBatchDelegate` | 4 | 调用均传 `ledger`，包含常规材料和激活材料。 |
| `mods/ironfurnaces/IronFurnacesBatchDelegate` | 1 | `activeLedger` 是单次自建账本或调用方共享账本；后者不在委托内提交。 |
| `mods/ironsspellbooks/IronAlchemistBatchDelegate` | 1 | 自建 `privateLedger`。 |
| `mods/ironsspellbooks/IronSpellBooksBatchDelegate` | 1 | 自建 `privateLedger`。 |
| `mods/malum/MalumBatchDelegate` | 3 | 同一 `ledger` 处理中心材料、辅料和灵质。 |
| `mods/malum/MalumRunicWorkbenchBatchDelegate` | 1 | 自建 `ledger`。 |
| `mods/touhoulittlemaid/TlmAltarBatchDelegate` | 1 | 配方材料取自 `ledger`；能量补充另有 `reservePowerTopUp`，不计作本接口调用。 |
| `mods/untileternity/EndCraftingBatchDelegate` | 1 | 自建 `ownLedger`。 |
| `mods/vanilla/VanillaMachineBatchDelegate` | 3 | 各处 `activeLedger` 根据模式选择自建 `ledger` 或 `sharedLedger`。 |
| `mods/wishingfountain/WishingFountainBatchDelegate` | 1 | `targetLedger` 为独立启动传入的自建账本；已准备节点直接传材料。 |
| `mods/wizardsreborn/WRAlchemyBatchDelegate` | 1 | 自建 `ledger`；剩余动态配方留 3.6。 |
| `mods/wizardsreborn/WRBatchDelegate` | 5 | 五类路径传入 `ledger`；剩余动态配方留 3.6。 |
| `mods/youkaishomecoming/cooking/CookingPotBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/youkaishomecoming/cuisine/CuisineBoardBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/youkaishomecoming/ferment/FermentationTankBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/youkaishomecoming/kettle/KettleBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/youkaishomecoming/moka/MokaPotBatchDelegate` | 1 | 单次自建 `ledger`。 |
| `mods/youkaishomecoming/steamer/SteamerBatchDelegate` | 1 | 单次自建 `ledger`。 |

**行为契约对照**：

- 锁定橡木的整批槽：桦木库存不能兑现；纯图分配与 D7 绑定保持橡木。规划预览、确认和直接执行入口自动回放同一个锁：以原木补造橡木板，移除原木后仅有桦木板时判缺料，执行未启动，旧路由未被调用。运行中补料使用实际协调器与后台队列回放：保护的 4 份橡木及公共桦木都不能兑现缺口，必须使用指定生产者；排除未完成生产者后报缺料，不借用保护材料、不放宽锁。
- 最后一份纸的双节点竞争夹具：两份快照各自都算出可行，第一份准入转移一次余料，第二份返回等待，未生成第二份 broker 材料。另测迟到取消、旧轮及换代、运行时搜索超限和确实缺料的分类、补料子图重定位与重复节点拒绝。实物账本用例在存储提取过程中使准入失效，已取物品退回，账户无新增材料。
- 已报价份额用与采集相同的配方和代际复核。任务已有现货致原份额无法成立时返回 `QUOTE_CHANGED`，不会默默改用任务库存。外部 API 的既有定义只允许释放未使用的预留；已经提交的付费材料退还实物，不能通过现有 API 反向退货币或能量。未声称对任意第三方付费源提供跨回调的货币事务。
- 任务账本、独立私有账本、无账本三分支由合同测试覆盖；真实 RS GameTest 由原木经木板到木棍，验证同步调用返回前已补齐、私有账本仅预留、提交才精确扣 4 根木棍。

| 验收 | 结果 |
| --- | --- |
| 定向回归 | 最终定向 152 项通过，覆盖实物提取中途失效、双节点竞用、迟到及换代、补料队列锁与未完配方排除、报价上下文和账本分类；G2a 单独 97 项及新增的预览/确认/直接执行回归 1 项通过。 |
| `fastTest check --offline --console=plain` | 快测 281 项通过；全量 4,411 项（7 项按条件跳过），0 失败、0 错误。两套任务各通过全部 8 项架构守卫，`compileApismokeJava` 通过（Gradle 判定输入未变）。 |
| 离线专服 GameTest | 按要求排除 `downloadAssets` 和 `extractNatives`，12 项必需用例全部通过，服务器正常保存并停服。 |
| 发布包与物理专服 | `jarJar verifyReleaseJar --offline` 通过。用 `build/libs/rs_integration-1.6.2.jar` 在 Forge 1.20.1-47.4.13 启动单 RSI 和 RSI + Refined Storage 1.12.4，两套均到 `Done`、发布 1,434 / 1,819 条目录条目并正常停服；后一套已注册 RS 后端。单 RSI 仍出现先前已有的两张共振容器战利品表解析错误。 |
| 基准编译 | 使用本地 Lodestone 副本跑通 `gradlew.bat -PrunMalumNativeTests=true compileBenchmarkJava --offline --console=plain`，已清理临时依赖。 |

日志：`build/stage35-g2a-entry.log`、`build/stage35-targeted.log`、`build/stage35-check.log`、`build/stage35-gametest.log`、`build/stage35-jar.log`、`build/stage35-release-summary.log`、`build/stage35-benchmark.log`、`build/stage35-links.txt`、`build/stage35-cycles.txt`。

**仍待实机验收**：两套最小专服验证的是发布包启动与目录生命周期。需要在整合包联机走锁定变体的预览、确认和直接执行，复现真实机器并发抢末份库存、重试时切换绑定，以及 Biomancy 营养膏和其他可选模组私有账本。双节点用例使用受控账户夹具，真实提取及退款另由账本测试覆盖。固定整合包路径 `D:/gtl/versions/神秘启旅` 不在本机；本轮的对照数据来自契约回放，未跑该整合包的 `PackTypedPlanningReplay` 或性能对比。对已经提交的外部付费材料，现有冻结 API 无撤回付款能力，不能把实物退款记为外部余额回滚。


### 第 3 阶段 · 切片 3.6 执行与验收记录（2026-12-07，部分验收，未签收）

本地执行基点 `da51eef6`，共三个独立中文提交：

| 提交 | 实际落地 | 尚缺的退役证据 |
|---|---|---|
| `e55e3912` D1 / D3 | Ars 与 WR 注册到 `DynamicTargetRecipeProvider`，请求内冻结候选与前一级精确 NBT。Ars 按配方身份保存各级候选，WR 同配方 ID 的多级绑定并存，执行图明确每个节点消耗哪一级书和产出哪一级书。主预览与直接执行的特化路径不再走旧求解；未经本次改造的公开消费者仍保留原契约。 | Ars 单测覆盖空白书逐级升级、复用中间级、缺料、冻结上限及基础护甲 NBT；WR 单测覆盖多级输入绑定与发料图。Ars 护甲完整跨阶链、WR 原生奥术迭代器、确认后真实扣料与实际成品仍需装模组实机验收。 |
| `6c3bf2fa` D4 / D5 | 锻造纹饰用原版 `assemble` 验证成品，冻结匹配的模板、底材与添加物；Malum 可证明的中央输入 NBT 通过 U1 特化。ApprenticeCodex 施法者工作台、冷却机和女仆祭坛不可预测身份沿用动态声明，严格下游需求不能把未知产物视作精确供给。已审计的 Aetherworks 金属成型、Embers 熔炼/混合/沸腾/印模和 ERE 炼金终端使用纯图材料前缀，机器槽位及物理准备仍交由执行委托复核。 | Biomancy 只增加了补营养前的机器类型复核，仍未冻结营养膏和备用燃料的来源与数量；精华熏炉仍保留旧路径，待按每炉最多八份冻结并在发料时逐炉消耗催化剂。需要覆盖 8/9 件、关闭输入缓冲、预览后占槽或换机、部分发料失败后原样返还。未取得按模组分类的真实扣料与退款守恒证据。 |
| `d704d063` D8 | 复用 `RecipeIndex.BuildSession` 的 tick 分片采集；`SERVER_MAIN` 冷缓存只能在真实服务端线程采集，后台纯求解只读冻结图。后台 claim、availability 不进入第三方回调；旧代际采集结果不入缓存。已能无损重放的确定性主物品配方走冻结根，预览确认复用已校验图，不再走对应旧分支。 | 主链尚未覆盖带流体端口、非递归材料、非保证产物、动态主产物及独立副产物目标的 `SERVER_MAIN` 声明；这些不能从本轮物品回放推定等价。测试已覆盖代际变化时拒绝旧投影，尚缺真实第三方模组的取消/重载端到端回放。 |

差分证据按业务契约记录。D1/D3 原先依赖兼容分支临时择级，本轮纯图可从空白书逐级展开，并复用库存中的合法中间级；缺精确前级或供应时不会放宽 NBT。D4 以带 `owner:1` 的原料应产出同标签成品为对照：`owner:2` 无法兑现该需求，无输入标签时保留冻结的配方默认标签；未知产物对 `EXACT`、`PARTIAL` 均不提供保证。D8 冷缓存分别从规划线程和被标记为非服务端的线程调用，第三方回调数均为 0；服务端冻结后后台能求解，采集中切换代际会拒绝结果并重新采集。D5 的印模恢复测试通过，不能据此宣称其它机器的真实退款同样通过。没有对应整合包回放输入，本轮未运行 `PackTypedPlanningReplay`；基准编译通过不计作回放。

| 守卫或核心文件 | 起点 → 本轮 |
|---|---:|
| 旧求解生产调用白名单 | 5 → 5 |
| `crafting → mods` 文件 / 依赖对 | 34 / 116 → 34 / 110 |
| 字节码 SCC / 分量内包 / 环边 | 1 / 15 / 68 → 1 / 15 / 68 |
| `ModType` 反射类名 | 8 → 8 |
| `PureRecipePlanner` | 3641 → 3641 |
| `CraftPlanningApplicationService` | 2891 → 2799 |
| `CraftExecutionRequestService` | 1254 → 1254 |
| `AsyncCraftChain` | 4492 → 4492 |
| `ExtractionLedger` | 2797 → 2797 |

`LEGACY_MOD_LINKS` 删除六对：`CraftPlanningApplicationService` 与 `RecipeAvailabilityChecker` 各删 Ars、WR 两对；`CraftExecutionRequestService` 删除 Ars 一对，`RecipeAvailabilityChecker` 另删 Goety 动态仪式实现一对。旧求解白名单保留 `HybridBranchPlanning`、`StepExecutor`、`ConsumerCraftingRuntime`、`CraftPlanningApplicationService` 与 `CraftExecutionRequestService`。公开消费者留 3.7 独立验收，旧轨协作者随对应路线关闭再移除。

主链与 L4 兼容入口旧求解清账（行号以 `d704d063` 为准）：

| 文件与行号 | 当前触发条件 | 退出条件 |
|---|---|---|
| `CraftPlanningApplicationService:169` `planMaterials` | FTB / Goety 等业务入口传入物品需求和超时，走 L4 兼容用例 | 用冻结根覆盖同一材料需求，保留取消及各自诊断。 |
| `CraftPlanningApplicationService:179` `planScaledMaterials` | 尺寸缩放、配方覆盖、材料锁的业务图请求 | 用同等锁与强制配方的纯图材料入口替换，逐个入口验收。 |
| `CraftPlanningApplicationService:191` `planImmediateMaterials` | 手动仪式同步准备材料，仅允许同栈工作台补齐 | 纯图前缀和内部同步工作台执行联合验收，复核仪式后再继续。 |
| `CraftPlanningApplicationService:200,209` | 调试用候选轨迹与材料链追踪 | 纯图提供等价的过滤原因与材料链诊断后拔除。 |
| `CraftPlanningApplicationService:903` `startCompatiblePreview`（调用点 1846） | 预览路由仍选择 typed 时，用旧分片回调输出进度。包含尚无法冻结的上下文、投影缺口及未签收路径 | 逐能力消掉 typed 路由；不可冻结的任意 KubeJS 脚本须明确报告能力限制，不可冒充缺料。 |
| `CraftExecutionRequestService:308,312` `tryPrepareIntermediateMaterials` | 未迁终端选择“只备料”，按实体机器/普通配方分两种旧求解 | 覆盖确定终端的纯图前缀，保证只提交依赖节点，不运行终端。 |
| `CraftExecutionRequestService:812` | 未迁实体机器/虚拟配方无可复用的确认图，且纯图路径未接管；仍包含 Biomancy、精华熏炉及其余物理约束 | 补齐冻结配比、执行准入、绑定变化和退款守恒测试后按机型撤销。 |
| `CraftExecutionRequestService:901` | 工作台启用跨机器自动合成且无强制配方、材料锁或额外偏好，直接执行无可复用预览 | 普通工作台与跨机器候选由同一纯图入口给出，并核对真实扣料。 |
| `CraftExecutionRequestService:968` | 一般工作台自动补料，前序路径未提交执行 | 纯图覆盖确认、直接执行、欠缺与无供给，用明确诊断代替兼容绕路。 |
| `CraftExecutionRequestService:1081` | 旧锻造执行入口仍需要补模板、底材或添加物且未被纯路径接管 | 验收冻结锻造图的实际产物标签、显式底材、锁和扣料后移除。 |

门禁结果：

- 三笔定向回归通过（`build/stage36-target1.log`、`stage36-target2.log`、`stage36-target3.log`）。`fastTest check --offline --console=plain` 成功：快测 281 项、全量 4415 项（7 项条件跳过），0 失败；包含 8 项架构守卫和 `compileApismokeJava`。
- 离线专服 GameTest 12 项全部通过；`jarJar verifyReleaseJar --offline` 成功。发布包在 Forge 1.20.1 / 47.4.13 下分别以单 RSI、RSI + Refined Storage 1.12.4 进入 `Done`，目录代际发布后执行 `stop`，两者退出码均为 0。见 `build/stage36-release-summary.log`。
- 借用本地 Lodestone 编译依赖运行 `-PrunMalumNativeTests=true compileBenchmarkJava --offline` 成功；临时借入的文件已清理。未更改公开 API、协议 ID/方向/编解码或语言键。

**切片 3.6 尚不能签收。** 优先补 Biomancy 的营养与实际供料账本、精华熏炉的跨炉次材料布局，补齐 D8 剩余声明和装模组行为回放；通过逐项验收后才能撤销对应剩余回退。两套空载专服启动通过只证明端别与装载，不替代这些验收。

### 第 3 阶段 · 切片 3.6b 执行与验收记录（2026-12-07，部分验收，未签收）

基点为 `d704d063`，本地 `master` 落地三笔独立提交：

| 提交 | 已切流或已验证 | 尚缺门槛 |
|---|---|---|
| `22002e04` D5 | 精华熏炉的材料前缀改用冻结纯图；每炉最多 8 件，8 件用 1 枚催化剂、9 件用 2 枚，并拆为独立发料图节点，绕过常规输入缓冲。启动前复核绑定、方块实体和槽位；定向测试覆盖占槽前置拒绝、部分装料失败后保留标签、无法找回时不虚报退款。Biomancy 同栈启动失败时，先恢复原营养计量与燃料槽，再通过原账本退回营养膏和备用燃料；已发生制作的营养不重复退还。 | Biomancy 未冻结机器内营养及外部燃料的可用来源与数量，仍保留旧规划。还需装模组回放两类机器的换机、占槽、关闭输入缓冲和原标签的真实退款。Biomancy 的同栈回滚测试不覆盖已启动后跨 tick 的结算。 |
| `d7ce969b` D8 | 支持冻结 `SERVER_MAIN` 非递归物品端口和独立必出物品副产物。回放断言：存在可生产配方也不能递归补非递归端口；有现货能满足；独立副产物以声明数量作为目标；冻结后的后台第三方回调为 0。冷缓存端别及旧代际结果不得进入缓存的既有回归通过。 | 流体端口、非保证产物、动态主产物尚未切流；独立副产物尚缺确认后真实扣料及产物交付。流体需要同一个端点的冻结 mB、确认复验和任务账户发料对账，不能把原生流体和物品凭据加算。非保证与动态产物需用对应终端契约处理，不能作为严格下游的保证供给。 |
| `4578045a` L4 与主链 | `planImmediateMaterials` 与内部同步工作台共用纯图材料前缀；手动仪式在同步备料后仍复核祭坛再继续。普通工作台无锁、无网络的直接请求也优先走纯图；移除一个重复旧规划分支，保留覆盖缺口所需的兼容路径。工作台代际过期直接报告取消，避免用同一份旧图重试。不可冻结的 KubeJS 结果回调或输入变换报告 `unsupported_recipe`，不计作缺料或保证供给。 | 其余兼容入口未全面迁移；不得以删除白名单代替切流。 |

对照上一节的清账表，以下位置以 `4578045a` 为准：

| 当前入口 | 未退出的调用及完成条件 |
|---|---|
| `CraftPlanningApplicationService:168,178` | `planMaterials`、`planScaledMaterials` 仍调用旧求解。FTB 的自定义匹配不得放宽为物品列表；Goety 要保留部分计划、锁与强制配方；Apoth 要保留缺料图和完成回调。 |
| `CraftPlanningApplicationService:187` | `planImmediateMaterials` 已退出旧求解。同步工作台回放和手动祭坛补齐后复核的契约测试通过。 |
| `CraftPlanningApplicationService:197,206` | 候选轨迹与材料链诊断仍走旧求解；退出前需输出真实候选过滤原因和材料链。 |
| `CraftPlanningApplicationService:863,900,1842` | `startCompatiblePreview` 仍承接未迁移上下文与投影覆盖缺口；任意不可冻结的 KubeJS 脚本路径已单独关闭兼容回退。 |
| `CraftExecutionRequestService:310,314` | 未迁终端的「只备料」仍有两路旧求解；纯图需要可回放的部分分配，且只能提交依赖节点，不能把展示轨迹当作扣料依据。 |
| `CraftExecutionRequestService:822` | 尚未迁移的机器和虚拟配方仍可用旧规划；已切流的精华熏炉和确定性外部物品终端不因自身能力回退。 |
| `CraftExecutionRequestService:901` | 普通工作台优先走冻结图；跨机器投影未覆盖、结果未能安全重放，或其他仍需兼容的工作台请求保留一个旧入口。 |
| `CraftExecutionRequestService:1014` | 旧锻造补料仍保留；退出前需比较实际底材、材料锁、成品 NBT 与实物扣取。 |

差分采用同一业务契约：无锁工作台优先消费现成白桦木板；锁定橡木板后，不能扣白桦木板，必须从橡木原木补造；撤掉橡木原木后无执行图、无回退。精华熏炉按物理炉次而非连续比例进行对账；Biomancy 仅在同栈操作失败且成功恢复物理状态时退款。D8 非递归材料只能使用现成供给。未运行整合包差分回放；基准编译不计作回放。公开消费者 `ConsumerCraftingRuntime.resolveTyped` 留待 3.7。

| 指标 | `d704d063` → `4578045a` |
|---|---:|
| 旧求解器生产调用文件 | 5 → 5 |
| `crafting → mods` 文件 / 依赖对 | 34 / 110 → 34 / 110 |
| 字节码 SCC / 分量内包 / 环边 | 1 / 15 / 68 → 1 / 15 / 68 |
| `ModType` 反射类名 | 8 → 8 |
| `PureRecipePlanner` 行数 | 3641 → 3641 |
| `CraftPlanningApplicationService` 行数 | 2799 → 2791 |
| `CraftExecutionRequestService` 行数 | 1254 → 1186 |
| `AsyncCraftChain` 行数 | 4492 → 4492 |
| `ExtractionLedger` 行数 | 2797 → 2797 |

三项守卫基线均未扩容。仍在使用旧接口的文件为 `HybridBranchPlanning`、`StepExecutor`、`ConsumerCraftingRuntime`、`CraftPlanningApplicationService` 与 `CraftExecutionRequestService`。公开 API、包 ID、方向、编解码和语言键未更改。

验收：

- D5、D8、L4 及合并工作台路径的定向回归通过（`build/stage36b-{d5-target,d8-target,l4-target,workbench-target}.log`）。
- `fastTest check --offline --console=plain` 通过：快测 281 项，全量 4425 项（7 项条件跳过），0 失败；包括 `compileApismokeJava` 与 8 项架构守卫。
- 离线 `runGameTestServer` 12 项全部通过；`jarJar verifyReleaseJar --offline` 通过。
- 最终发布包在 Forge 47.4.13 的两套物理专服（单 RSI、RSI + Refined Storage 1.12.4）均进入 `Done`，目录发布后正常停服，退出码均为 0。见 `build/stage36b-final-release-summary.log`；仅证明装载和端别。
- `-PrunMalumNativeTests=true compileBenchmarkJava --offline` 通过；临时借用的 Lodestone 文件已清理。见 `build/stage36b-final-benchmark.log`。

**切片 3.6 与补做的 3.6b 均未签收。** 优先补 Biomancy 冻结营养供给与装模组扣退料证据，再补 D8 剩余声明与确认回放，最后按表移除主链残余兼容入口。五个旧求解调用文件仍须保留守卫约束。

### 第 3 阶段 · 切片 3.6c 执行与验收记录（2026-12-07，部分验收，未签收）

基点 `4578045a`，本地 `master` 上三笔独立提交：

| 提交 | 本轮改动与差分回放 |
|---|---|
| `7adc7303` D5 | Biomancy 发料前用已分配的真实输入副本模拟槽位布局，计算本轮营养消耗；原先用空槽计算的路径可能低估消化成本。按机器剩余容量计算能整件吸收的燃料量，备用燃料按精确 NBT 预留；燃料从槽内确认取回后才由原账本退款。定向回放覆盖模拟不写原槽、容量不足、同栈失败营养膏与备用燃料退回以及已转化营养不重复退款。 |
| `ae4f666c` D8 | `SERVER_MAIN` 冻结声明里的动态身份不再以请求的 NBT 填充为保证产物；无保底产物也不能满足严格递归需求。测试验证后台搜索零新增检查回调、旧代际冻结失效；用独立必出副产物为纯图根回放，按材料流从背包账本扣出原标签材料，验证真实物品发至委托槽，主产物不能代替副产物完成批次，副产物两次收取后保留标签且不重复收取。此回放直接接通图适配、账本与机器委托，未覆盖客户端确认包至任务提交的完整链路。 |
| `df9ac70a` L4/主链 | 启用自动合成且正向直接执行、显式指定底材的原版升级型锻造复用冻结纯图入口。先在原配料槽位上验证锁，再精确绑定底材，以原版组装计算成品。回放验证冲突锁拒绝、无目标变体时判缺料、账本只扣实际选中的底材及模板和添加物、另一件同物品但不同 NBT 的底材未被扣、组装产物继承所扣底材标签。原版镶饰继续沿用上轮独立路径。 |

对照 3.6b 清账表，仍需完成：

| 当前生产入口 | 未切流的触发和退出条件 |
|---|---|
| `BiomancyRSModule:52` | 仍拒绝纯图投影。发料期营养计算不能替代规划快照：机器现有营养只属于绑定机器，外部营养膏与备用燃料须按实物来源由任务预留。需把冻结营养、燃料与选择出的机器绑定在同一份发料计划中，再做真机换机、占槽及部分发料失败回放。 |
| `ExternalRecipeHandler:325` | 流体端口仍未接入冻结根：现有可用性判断读默认流体端点，与执行的显式端点未统一；需用同端点冻结 mB、按原生流体身份与物品凭据去重，确认复验及发料按任务和节点份额对账。非保证/动态主产物尚未按各自 D6/U1 终端契约切流；本轮只封住严格下游错误。独立副产物尚待真实确认包与完整交付回放。 |
| `CraftPlanningApplicationService:168,178` | `planMaterials`、`planScaledMaterials` 仍兼容。FTB 的任务谓词需冻结对实物及候选产物的匹配，不能用 `getItems()` 代替；Goety 的部分图须保留锁与强制配方；Apoth 须保留缺料图和完成回调。 |
| `CraftPlanningApplicationService:187` | `planImmediateMaterials` 在 3.6b 已退出旧求解，本轮未改。 |
| `CraftPlanningApplicationService:197,206` | 候选轨迹和材料链诊断仍依赖旧求解。退出需要纯图提供真实的候选拒绝原因及失败材料链。 |
| `CraftPlanningApplicationService:863,900,1842` | 兼容预览仍承接上下文和投影覆盖缺口，包含未冻结的 Biomancy 与 D8 终端；不可冻结 KubeJS 的明确不支持路径仍保留。 |
| `CraftExecutionRequestService:310,314` | 未迁终端的「只备料」仍有两路旧求解。需用权威材料流生成可回放的部分分配；只提交依赖节点，不能执行终端或从展示轨迹推导扣料。 |
| `CraftExecutionRequestService:816,895` | 机器/虚拟终端或跨机器工作台请求未获可用冻结执行图时仍可达兼容分支；须覆盖上述 D5/D8 及可重放性后再删。 |
| `CraftExecutionRequestService:1014` | 锻造旧入口仅缩窄；仍覆盖未指定底材、带第三方语义的包装配方、关闭自动合成与明确走兼容执行的请求。先验证这些请求的实际底材、材料锁和产物标签，再退出。 |

| 指标 | `4578045a` → `df9ac70a` |
|---|---:|
| 旧求解器生产调用文件 | 5 → 5 |
| `crafting → mods` 文件 / 依赖对 | 34 / 110 → 34 / 110 |
| 字节码 SCC / 分量内包 / 环边 | 1 / 15 / 68 → 1 / 15 / 68 |
| `ModType` 反射类名 | 8 → 8 |
| `PureRecipePlanner` 行数 | 3641 → 3641 |
| `CraftPlanningApplicationService` 行数 | 2791 → 2791 |
| `CraftExecutionRequestService` 行数 | 1186 → 1185 |
| `AsyncCraftChain` 行数 | 4492 → 4492 |
| `ExtractionLedger` 行数 | 2797 → 2797 |

基线无扩容。旧调用仍为 `HybridBranchPlanning`、`StepExecutor`、`ConsumerCraftingRuntime`、`CraftPlanningApplicationService`、`CraftExecutionRequestService`；后两者仍有生产调用，未从白名单删项。公开消费者留待 3.7。公开 API、网络包与语言键未改。

验收：

- 已覆盖的定向回归全部通过：`build/stage36c-{d5,d8,l4}-target.log`。
- `fastTest check --offline --console=plain` 通过，快测 281 项、全量 4430 项（7 项条件跳过），0 失败；包含 `compileApismokeJava` 和 8 项架构守卫。见 `build/stage36c-fast-check.log`。
- 离线专服 GameTest 12 项全部通过，`jarJar verifyReleaseJar --offline` 通过。见 `build/stage36c-gametest.log`、`build/stage36c-release.log`。
- Forge 47.4.13 上，发布包单 RSI 与 RSI + Refined Storage 1.12.4 均进入 `Done`、发布配方目录，并经 `stop` 正常退出（退出码 0）。见 `build/stage36c-release-server-summary.log`。这两套未装 Biomancy 和第三方外部 API 测试模组。
- `-PrunMalumNativeTests=true compileBenchmarkJava --offline` 通过（Gradle 判定编译产物为最新）；临时借入的 Lodestone 已清理。未运行整合包差分回放。

**3.6 未签收。** 待完成 Biomancy 冻结供给与实机退款、D8 剩余声明及确认对账、L4 与主链逐项退役证据。守卫白名单未达到 3。

### 第 3 阶段 · 切片 3.6d 执行与验收记录（2026-12-07，进行中）

`6355f292`（D5 发料侧）：Biomancy 在发料前冻结同一台已绑定机器的营养值、容量与槽内燃料，并在需要时从当前材料账户冻结营养膏和备用燃料的精确物品身份、数量及营养值。先计算整件燃料方案，再用账本预留实物；提交账本前后检查绑定、槽位及营养状态。启动未完成且同栈状态能恢复时按原账本退款；无法恢复时，仅退仍未交给机器的份额。已转化且已用于加工的营养不会再次退款。

差分回放覆盖：机器内营养不跨机共享；现存营养抵扣外部实物需求；首选燃料无法同时满足容量和本轮需求时尝试备用组合；燃料变体保留原 NBT；营养下降或燃料槽变化拒绝原方案；同栈失败后真实账本只退一次；机器无法恢复时只退未交付的份额。多炉次用例验证冻结计算本身，不代表终端纯图已经消费该计划。

| 验证 | `6355f292` 结果 |
|---|---|
| Biomancy 定向回归与边界守卫 | 20 项通过，见 `build/stage36d-biomancy-final-targeted.log`。 |
| 离线快测、全量检查与 API 冒烟编译 | 快测 281 项，全量 4437 项（7 项条件跳过），0 失败；包含 8 项架构守卫。见 `build/stage36d-check.log`。 |
| 专服 GameTest 与发布包校验 | 12 项 GameTest 通过；`jarJar verifyReleaseJar --offline` 通过。见 `build/stage36d-gametest.log`、`build/stage36d-release.log`。 |
| Forge 1.20.1-47.4.13 发布包启动 | 单 RSI、RSI + Refined Storage 1.12.4，以及额外的 RSI + Biomancy 2.8.19.0 / GeckoLib 均进入 `Done`、发布配方目录并用 `stop` 正常停服。见 `build/stage36d-release-server-summary.log`。不计作真机预览、确认、发料回放。 |
| 基准编译 | `-PrunMalumNativeTests=true compileBenchmarkJava --offline` 通过（任务为最新），已清理临时 Lodestone。见 `build/stage36d-benchmark.log`。 |

相对 `df9ac70a`，守卫基线未扩容或缩减：旧求解器生产调用文件 5 个，模组反向依赖 110 对，字节码强连通分量 1 个、15 包、68 条环边，`ModType` 反射类名 8 个。五个核心文件行数维持 3641 / 2791 / 1185 / 4492 / 2797（顺序同上节）。公开 API、网络协议和语言键没有修改。

**本里程碑未签收。** 当前冻结点在物理发料，不在规划快照；仍须把同一绑定机器的营养和外部燃料份额写入请求局部纯图，并补齐确认与实际发料回放后才能撤销 `BiomancyRSModule` 的纯图拒绝。D8 的显式端点流体冻结、非保证/动态主产物终端及独立副产物确认链尚未完成；第 3.6c 节的主链和 L4 清账表仍有效。固定整合包路径不在本机，未运行整合包联机回放。3.6e、3.7 和第 4 阶段尚未推进。

#### 3.6d 增量验收：Biomancy 确定性终端与 D8 显式端点流体

| 提交 | 退场证据 |
|---|---|
| `03784363` | 图记录冻结机器及炉次前驱；同机后炉等前炉成功，异机不串行。覆盖拓扑、补料重定位和备料剪枝，43 项定向通过，见 `build/stage36d-machine-order-target.log`。 |
| `ef7f52d7` | BioForge、Bio Lab、静态 Digester 点选终端在主线程冻结绑定机器、现存营养和实物燃料；同一份库存先划拨燃料再规划主料。确认沿用缓存执行图；定向 53 项通过，见 `build/stage36d-biomancy-frozen-replay.log`。保留全局目录的上下文供给限制，避免把某一台机器的营养算作其他机器的库存。 |
| `c1653a0a` | `SERVER_MAIN` 确定性物品目标的流体端口支持冻结纯图。只读取已选端点，原生快照取代同端点的兼容凭据；规划和账本都按精确流体 ID、NBT 和 mB 计数。用例验证原生与凭据各报 1000 mB 时只计划 1000 mB，降至 999 mB 时复读可见且准入不扣料，成功准入只扣一次、取消只退一次。图把单次输入端口变体与份额交给节点，节点不能领取另一节点的变体或数量。 |

`c1653a0a` 定向 80 项通过（含 8 项架构守卫，见 `build/stage36d-native-fluid-target.log`）；`fastTest check --offline --console=plain` 通过（快测 281 项；全量 4441 项、7 项跳过、0 失败；API 冒烟编译通过，见 `build/stage36d-native-fluid-check.log`）。守卫基线仍为旧调用文件 5 个、模组反向依赖 110 对、SCC 1 个 / 15 包 / 68 环边、`ModType` 反射 8 个。未用早期发布包启动结果替代当前版本验证。

**3.6d 仍未签收。** Biomancy 确定性终端已进入规划快照，仍需机器确认后换机 / 占槽 / 部分发料失败的完整退款回放；尚未验证先占首选燃料导致主料不足时能否改用备用方案。D8 流体回放已贯穿纯图、精确账本和节点份额，仍须验证完整确认链、非保证与动态主产物终端语义、独立必出副产物交付。3.6e、3.7 和第 4 阶段未推进。

#### 3.6d 最后一笔：D8 冻结端口与终端产出

`5edc109f` 将 `SERVER_MAIN` 的非递归材料和精确流体输入冻结为终端端口。按次数执行的配方不生成产量目标；动态主产物的展示标签不作为保证产物；可独立选择的必出副产物按指定身份入图。定向回放确认后台不会再次回调第三方声明、非递归材料不能从上游制造、精确流体保留 mB 与标签。与前序的副产物回放合看，已验证图、账本、委托和交付，仍缺确认包至任务提交的同一次端到端回放。

该提交的定向 21 项、快测与全量检查、12 项离线专服 GameTest、发布包校验及基准编译均通过。Forge 47.4.13 下单 RSI、RSI + Refined Storage 1.12.4 和 RSI + Biomancy 2.8.19.0 均进入 `Done`、发布配方目录并正常停服。见 `build/stage36d-terminal-target.log`、`build/stage36d-terminal-final-check.log`、`build/stage36d-terminal-gametest.log`、`build/stage36d-terminal-release.log`、`build/stage36d-terminal-release-server-summary.log` 和 `build/stage36d-terminal-benchmark.log`。服务器启动未覆盖 Biomancy 换机、占槽或退款回放。

### 第 3 阶段 · 切片 3.6e 执行与验收记录（2026-12-08）

| 3.6c 清账项 | 退出方式与回放结果 |
|---|---|
| `planMaterials` / `planScaledMaterials` | `140aa109` 切到冻结纯图。FTB 在库存、报价与确定性产物上运行任务谓词，失败的 NBT 不能匹配；覆盖可合成正确 NBT 的递归情形。Goety 保留缺料树与可行材料流的区分；`5ac375a3` 补测同时指定材料锁和生产配方时，缺指定配方原料不能改走有库存的替代品。Apoth 缺料图继续显示未完成需求，实际补料仅提交完整可重放的图，成功后用最新库存继续应用升级。 |
| 候选轨迹、材料链诊断 | `8b843798` 依据冻结产物、配料约束、配方选择及当前绑定给出候选原因；材料链使用纯图求解证据，失败轨迹仅供调试展示。 |
| `tryPrepareIntermediateMaterials` 的两路旧求解 | `8b843798` 用纯图的成功材料流生成可重放的部分分配。测试验证缺一项终端需求时仍可提交独立依赖，终端配方不能作为依赖候选，交付只包含实际生产的净产物，终端根上的现货不被预留。已有专用动态或冻结终端前缀仍按各自完整前缀准入，未扩展为部分交付。 |
| 锻造旧补料 | `5ac375a3` 清除最后的递归入口，原版升级型锻造先校验材料锁，再核对显式底材或由成品标签收窄底材。定向用例覆盖未给底材、显式底材与成品标签冲突、库存只够错误变体、锁住不同底材类型、真实组装继承选中底材标签。第三方包装配方仍按自身声明构图，实际机器扣取和交付待复验。 |
| 主预览与直接执行的兼容路由 | `5ac375a3` 移除 `startCompatiblePreview`、工作台跨机器与实体/虚拟终端的旧求解调用。预览、确认和直接执行使用冻结图或其材料前缀；缓存失效不会重新按未经确认的计划执行。不可冻结的脚本和不受支持的投影报告 `unsupported_recipe`，搜索复杂度、超时和机器绑定不足沿用各自的诊断。旧轨只留作基准对照与尚待 3.7 的公开消费者。 |

`planImmediateMaterials` 已在 3.6b 退出旧求解，本轮未改其同步语义。3.6e 未修改 `ConsumerCraftingRuntime`、公开 API、网络协议、语言键或 `ModType`。

| 指标 | `5edc109f` → `5ac375a3` |
|---|---:|
| 旧求解器生产调用文件 | 5 → 3 |
| `crafting → mods` 文件 / 依赖对 | 34 / 110 → 34 / 109 |
| 字节码 SCC / 分量内包 / 环边 | 1 / 15 / 68 → 1 / 15 / 68 |
| `ModType` 反射类名 | 8 → 8 |
| `PureRecipePlanner` 行数 | 3641 → 3638 |
| `CraftPlanningApplicationService` 行数 | 2790 → 2466 |
| `CraftExecutionRequestService` 行数 | 1185 → 664 |
| `AsyncCraftChain` 行数 | 4485 → 4485 |
| `ExtractionLedger` 行数 | 2797 → 2797 |

当前白名单为 `crafting/HybridBranchPlanning.java`、`crafting/StepExecutor.java` 和 `crafting/batch/ConsumerCraftingRuntime.java`。反向依赖减少的是执行服务到 `FarmersDelightRecipeHandler` 的一对；8 项守卫均通过，基线没有扩容。

| 验收 | 结果 |
|---|---|
| 定向回放 | L4 59 项，部分备料与诊断 105 项，主链 93 项，均 0 失败。见 `build/stage36e-l4-target.log`、`build/stage36e-prep-diagnostics-target.log`、`build/stage36e-main-final-target.log`。新增的 Goety 组合用例在全量检查中通过。 |
| `fastTest check --offline --console=plain` | 快测 281 项；全量 4447 项，7 项条件跳过，0 失败。`compileApismokeJava` 和 8 项架构守卫通过。见 `build/stage36e-fast-check-final.log`、`build/stage36e-guard-stats-final.log`。 |
| 离线专服 GameTest | 12 / 12 通过。见 `build/stage36e-gametest.log`。 |
| `jarJar verifyReleaseJar --offline` | 通过。见 `build/stage36e-release.log`；发布包散列见 `build/stage36e-release-sha256.txt`。 |
| Forge 1.20.1-47.4.13 发布包启动 | 单 RSI 与 RSI + Refined Storage 1.12.4 两套均进入 `Done`、发布配方目录、经 `stop` 正常退出（退出码 0）。见 `build/stage36e-release-server-summary.log`。 |
| 基准编译 | `ef0ed6f7` 修复迁移后的差分基准导入；`-PrunMalumNativeTests=true compileBenchmarkJava --offline --console=plain` 实际编译通过，临时 Lodestone 已清理。见 `build/stage36e-benchmark-final.log`。未运行整合包差分回放。 |

**3.6e 主链退役及自动化门禁通过。** 以下实机证据仍待补：Biomancy 真机在确认后换机或占槽的拒绝与退款、燃料占用首选主料时改选备用方案；D8 独立必出副产物从确认包到实际交付的一次完整回放；带模组的 Apoth 刷怪笼完成回调、第三方包装锻造的实际扣取，以及客户端联机与整合包回放。发布包启动结果不代替这些回放。切片 3.7 的公开消费者迁移与第 4 阶段清场保留为后续工作。

### 第 3 阶段 · 切片 3.7 执行与验收记录（2026-12-08）

本地 `master` 从 `ef0ed6f7` 快进至 `10ba5c24`。`a58c1557` 将公开消费者切到冻结纯图；`0570cd23` 补齐消费者回归；`52a1012b`、`89d89de8` 整合 3.6e 主链和基准修复；`6998f123` 用真实熔炉验证运行中取消；`8e998af0` 保留报价失效诊断；`10ba5c24` 删除已消除的模组反向依赖豁免。

`ConsumerCraftingRuntime.resolveTyped` 在服务端按页分片采集请求与库存，后台仅求解冻结值；提交沿用执行图，并复验代际、绑定、库存与来源报价。公开消费者已撤销 `CraftingResolver` 回退。超限、缺料、报价变更与租约过期保留相应状态，不另开旧规划。公开 API、网络协议与语言键未改。

| 对照 | 回放结果 |
|---|---|
| 锁定橡木板的工作台订单 | 可从一根橡木原木补料，交付 4 根木棍，保留白桦木板；重复提交返回原订单；超数量与缺料分别报告；过期计划拒绝提交。已完成订单拒绝取消。 |
| 实际发料后的取消 | 原工作台夹具可能同刻完成。改用真实绑定熔炉，确认带 NBT 的原料入槽后取消；原料按原标签退回一次，无铁锭交付，重复取消返回原收据。另验收不同 NBT 变体不能混占单个熔炉输入槽。 |
| 外部来源报价 | 共用余额 4 时不能支付总价 5；余额 5 可生成计划；涨价即使仍能支付，也在任何预留前返回 `PLAN_STALE`，详细原因 `QUOTE_CHANGED`。 |

| 验收 | 结果 |
|---|---|
| 源码和架构 | `fastTest check --offline --console=plain` 通过：快测 281 项，全量 4447 项（7 项条件跳过），0 失败；包含 `compileApismokeJava` 和 8 项架构守卫。 |
| 旧二进制 | 未重编译 `5edc109f` 保存的测试类：25 项消费者/API 测试、13 项旧 GameTest 在新实现上通过，并核对旧类散列。另以 3.6e 已校验发行包为唯一 RSI 编译依赖构建并重映射 `rsi_api_smoke`，原样装入新、旧物理专服对照：均接受 2 个配方、2 台机器注册，选定诊断 34 条且无差异；可选配方解析/投影的既有诊断仍在。 |
| 专服与发布包 | 当前源码离线专服 GameTest 15 / 15；`jarJar verifyReleaseJar --offline` 通过。Forge 1.20.1-47.4.13 上，单 RSI、RSI + Refined Storage 1.12.4，以及另装旧消费者的配置均进入 `Done`、发布目录并正常停服（退出码 0）；实装发布包散列一致。 |
| 基准 | `-PrunMalumNativeTests=true compileBenchmarkJava --offline --console=plain` 通过。未运行固定整合包的 `PackTypedPlanningReplay` 或尾时延对比。 |

守卫实测：旧求解调用文件 **3 → 2**，仅余 `crafting/HybridBranchPlanning.java` 和 `crafting/StepExecutor.java`；`crafting → mods` **34 文件 / 109 对 → 34 文件 / 108 对**，删除消费者到 `FarmersDelightRecipeHandler` 的豁免；字节码 SCC 仍为 **1 个 / 15 包 / 68 条环边**，`ModType` 反射类名 8 条。五个核心类行数保持 3638 / 2466 / 664 / 4485 / 2797，`ConsumerCraftingRuntime` 从 3178 降为 2844 行。

验收包和日志保存在 `build/stage37-merge/`。公开消费者切流已通过上述门禁并合入本地主线；真实客户端联机、在物理专服上由玩家调用旧冒烟包命令、固定整合包性能回放和 3.6e 已列的模组实机项仍待验收。第 4 阶段尚未开始。

### 第 4 阶段（2026-12-08）

本次从本地 `master` 的 `10ba5c24` 开始。三笔提交按以下顺序落地。第三笔是记录所在提交，以 `git log -1 --format=%h -- <此路径>` 取得实际提交号。

| 提交 | 交付物 |
| --- | --- |
| `ef80e152` 删除旧规划轨与孤儿协作者，迁移纯图回归和基准 | 删除旧轨本体、只服务旧轨的协作者、内部测试及差分执行驱动；纯图保留诊断、回归和可编译的基准。 |
| `6d2592c2` 拆除迁移双轨并统一同步工作台图节点执行 | 奥术迭代器单节点单级、删除旧分流与探测胶水；手动祭坛使用同一工作台 DAG；补料流程归应用层，取料只预留现货或领用已分配份额。 |
| 本提交：封口合成架构守卫并记录终局验收 | 永久防回流、精确更新反向引用及 SCC 基线、补齐物理端别与同步执行入口的字节码约束。 |

删除 `CraftingResolver`、`ResolutionContext`、`CandidateEngine`、`HybridBranchPlanning`、`PurePlanAdapter`、`StepExecutor`。伴生删除：`ActiveRootRecipe`、`CompatibilityProfile`、`FixedScoreDemands`、`FrozenRecipeBranch`、`InventoryCandidateLookup`、`NonProductiveTagConversionGuard`、`PlanningCallbackException`、`PlanningStack`、`PreviewMaterialProfile`、`RecipeCycleGuard`、`RecipeInputRepair`、`SpellScrollSelection`、`StockStacks`。预览限流仍有生产入口，保留 `PreviewRateLimiter`；活跃的恢复分类收至 `planning`，缺料拓扑投影归 `MissingPlanPreviewSteps`；饱和乘法复用 `SaturatingLongMath`。

深宽图、材料不足与搜索预算、预览编解码、概率产出、耗材耐久等由现有纯图回归和同包 `@Nested` 组覆盖。切割板回归覆盖多生产者缺料时的强制配方、磨损工具实物数量、终端不可破坏工具、库存已足时仍可展示真实候选及其耐久角色。纯图库存已经满足时不重复生产；旧求解器针对强制材料选择的绕过现货规则与卷轴候选打分属于旧轨内部策略。生产中的墨水回收仍要求目标对应的卷轴和墨水语义。流体容器的拆份、缺料及容器归还覆盖转到实际工作节点。旧差分 `PackTypedPlanningReplay` 及其确认工具退役，保留 `DeepPlanningBenchmark` 与 `PackPlanningReplay` 的纯图回放。

删除 WR 的 `selectLegacyIteratorInput`、`supplyNextIteratorLevel`、隐含多轮状态和双语死键；启动前校验冻结目标要求的精确前级。删除 `PlannerAction`、`RouteReason`、`RouteDecision`、`CheckedRecipeBranches`、废弃探测计时、短分支借窗和死预算选项。被动覆盖证据只用于区别目前不可冻结的能力、真实缺料、绑定和预算；目录不冻结任意 KubeJS 脚本变换，入口明确拒绝该能力。预览重验与续算只使用纯图。`FlatCraftExecutor` 仅执行已分配材料的工作台节点切片；祭坛同步调用完成 DAG 结算后再预留并复核，预算不足立即中止，不创建独立任务进度，也不重复交付已结算的物品。删除受影响位置过期的英文说明，运行中的约束用中文保留；两份语言文件均为 2,497 键、键集完全一致，活跃键和公开 API、协议编号、方向及 codec 均保持不变。

| 指标 | 起点 `1f3284c2` | 峰值 `7292373a` | 终局 |
| --- | ---: | ---: | ---: |
| `src/main/java` Java 文件 / 行 | 1,980 / 293,832 | 2,016 / 296,530 | 2,010 / 290,935 |
| `crafting/` Java 文件 / 行 | 405 / 100,433 | 435 / 101,699 | 424 / 95,206 |
| `AsyncCraftChain` | 4,375 | 4,402 | 4,416 |
| `PureRecipePlanner` | 3,381 | 3,641 | 3,637 |
| `ConsumerCraftingRuntime` | 3,177 | 3,178 | 2,844 |
| `CraftPlanningApplicationService` | 2,830 | 2,887 | 2,451 |
| `CraftExecutionRequestService` | 1,177 | 1,254 | 664 |
| `ExtractionLedger` | 2,683 | 2,773 | 2,660 |
| `crafting → mods` 实际文件 / 引用对 | 71 / 230 | 34 / 116 | 28 / 87 |
| 字节码 SCC 分量 / 包 / 环边 | 1 / 18 / 102 | 1 / 15 / 68 | 1 / 15 / 66 |
| `ModType` 反射类名与包名前缀 | 8 | 8 | 8 |

历史源码已离线重新编译，三点以同一源码规则、字节码扫描和物理行口径计算（`build/stage4-final-audit.log`）。相对第 4 阶段准入基线 `10ba5c24`，删反向依赖 21 对、净少 6 个引用文件；删两条消失的环边（根包到 `availability`、`fluid`），SCC 包数未变。终态守卫拒绝新增引用与失效豁免，扫描全部 Java 源集和主字节码中的退役名称；工作台执行器只能由图链和同组批执行访问，相关运行时不回指规划或应用编排。受控客户端桥的安装和分发须先检查物理端别，安装调用方须标注客户端类。保留的包级 SCC 含混包既有边；例如现有执行链与进度发布之间仍有依赖，本轮没有通过改包名消除。`AsyncCraftChain` 也未为了降低行数搬迁稳定逻辑。

**验收证据（Forge 1.20.1-47.4.13，JDK 17）：**

- 定向回归 154 项通过（WR、同步前缀、主预览/确认/执行、公开消费者、字节码守卫；`build/stage4-targeted.log`）。同步前缀覆盖结算预算不足时中止、已交付产物不重发。
- `gradlew.bat fastTest check --offline --console=plain`：通过。`fastTest` 272 项，`test` 4,266 项（0 失败、7 项按构建配置跳过），含 `compileApismokeJava`、终局架构守卫和配套检查（`build/stage4-fast-check-final.log`）。
- `gradlew.bat runGameTestServer --offline -x downloadAssets -x extractNatives --console=plain`：15/15；真实 RS 磁盘同 tick 收到两节点前缀产物，独立账本随后预留并精确提取四根木棍（`build/stage4-game-final.log`）。
- `gradlew.bat jarJar verifyReleaseJar --offline`：通过（`build/stage4-release.log`），实际启动的 `rs_integration-1.6.2.jar` SHA-256 为 `a99b5f266c30b2c5f13d59f279d767c8617f6593251ff11c3c3a993091a73f1c`。
- `gradlew.bat -PrunMalumNativeTests=true compileBenchmarkJava --offline --console=plain`：通过（`build/stage4-benchmark.log`），验收用 Lodestone 临时副本已移除。

| 物理专服组合 | 到达 `Done` | 目录发布：物品 / 条目 / 纯配方 | 停服 |
| --- | ---: | ---: | --- |
| 单 RSI | 14.796 秒 | 794 / 1,434 / 1,407 | 保存并以 0 退出 |
| RSI + Refined Storage 1.12.4 | 12.994 秒 | 1,106 / 1,819 / 1,790 | 保存并以 0 退出 |
| RSI + RS + 旧消费者原包、Farmers Delight 1.3.3、Iron Furnaces 4.1.8 | 12.400 秒 | 1,307 / 2,171 / 1,996 | 保存并以 0 退出 |

专服启动日志在 `build/stage4-physical/`，装载文件和校验和见 `build/stage4-physical-summary.log`。旧消费者原包未重新编译，SHA-256 为 `efcd01e5523795318ea3b2f90bd1ec7dafb7b0fd13f526872333a78aef426cc5`；其处理器已认领农夫乐事配方，部分配方仍出现与 3.7 同样的投影告警。最小组合未装铁魔法，旧消费者包中的对应配方也仍有解析告警。物理启动验证不等于玩家调用消费者命令或所有配方可规划。

**全路线自动化治理收官。** 第 4 阶段规定的自动化与物理专服门禁均通过。附加的创造之心离线回放和下列装模组实机问题另列，不从自动化结果外推。

**创造之心额外回放**：本机 PCL 的「神秘启旅」实例有真实配方脚本和较早的 RS 磁盘快照，未启动游戏、未写入存档。目标 `avaritia:kjs/enigmaticlegacy_enigmatic_item` 识别 81 槽、14 类输入、266 个磁盘库存键。磁盘场景 `TIME_LIMIT`（23 步部分图，不能确认）；固定补料 `SEARCH_LIMIT`（65,537 个状态），均未证明目标可行。全情景回放另在火之碎片保证产出探针触及 `SEARCH_LIMIT`。报告中的预算停止不等于确定缺料。日志为 `build/stage4-heart-saved_disks.log`、`build/stage4-heart-fixed_restock.log`、`build/stage4-heart-of-creation.log`。

用终局回放驱动加载 `10ba5c24` 的编译产物，在相同快照、模式和预算下复跑两个目标场景：磁盘仍为 `TIME_LIMIT`，部分图仍为 23 步、220 次操作及同一组 8 个缺口示例；固定补料仍为 `SEARCH_LIMIT`、65,537 个状态及 25,104 次回溯。这两个停止现象在清场前可复现。单次运行耗时有波动，这不是性能签收。对照日志为 `build/stage4-heart-before-saved_disks.log`、`build/stage4-heart-before-fixed_restock.log`。

**实机复验清单**：在另机的当前「创造之心」存档复验足量库存下完整预览、确认、执行和耗时；真实客户端联机验证计划、进度及监控收包；由玩家在发布专服运行旧消费者命令，记录检查、提交、过期、取消及诊断；回放 WR 真机单级投料、连续升级和退款、Biomancy 确认后换机或占槽、备用燃料、D8 独立副产物实际交付、Apoth 完成回调和第三方锻造实际扣料；在固定整合包回放铁魔法、铜锅及混合磨损工具等此前人工项。

### 收官结构抛光记录（2026-12-08）

以配方漏投影回归验收提交 `8aaf7e8d` 为基线。以下三笔按顺序落在本地 `master`。第三笔是本记录所在的提交，可用 `git log -1 --format=%h -- <此报告路径>` 查看提交号。

| 提交 | 交付物 |
| --- | --- |
| `4c92c72c` 重构合成共享值与配方入口，收紧包环守卫 | 将内部 `OutputKind` 下沉至 `crafting/model`，将 `VirtualExchangeRecipe` 下沉至 `crafting/recipe`，同时移除字节码扫描发现的其余回边；`plan` 顶层与 `recipe` 脱离大环。 |
| `c0ce1f13` 通过配方阶段门禁注册历史阶段兼容 | 核心使用默认放行的阶段门禁，由 History Stages 在模组装配时注册；六处调用保留原有拒绝与提示行为。 |
| 本提交：拆薄 JEI 配方布局混入并记录收官验收 | 布局与命中、绘制与提示、点击分发、状态协调及 JEI 兼容细节移至 `mods/jei/client`。保留五个注入的目标、位置、签名与取消行为，配置及客户端归属不变。 |

| 指标 | 基线 | 收官 |
| --- | ---: | ---: |
| `crafting` 字节码非平凡 SCC 分量 / 包 / 环边 | 1 / 15 / 66 | 1 / 13 / 51 |
| `LEGACY_MOD_LINKS` 引用对数 | 87 | 81 |
| `RecipeGuiLayoutsMixin.java` 物理行数 | 2,066 | 52 |

编译字节码确认减少 15 条环边，无新增环边；`crafting/model` 对其他 `crafting` 包的依赖仍为零。公开 `api/`、网络包 ID 和编解码、语言键、Mixin 配置均无变更，退役求解器未回流。字节码守卫同时检查新 JEI 协作者的端别。验收使用独立源码快照，未包含共享工作区同期的铜锅、投影及相关测试改动。

- 定向回归 56/56，覆盖虚拟兑换、阶段锁拒绝及原提示键、JEI 按钮布局和点击命中、全部架构守卫（`build/polish-03-targeted.log`）。
- `gradlew.bat fastTest check --offline --console=plain` 通过：快测 274 项；全量登记 4,295 项，4,288 项通过、7 项跳过、0 失败；含 `compileApismokeJava` 与全部架构守卫（`build/polish-fast-check.log`）。
- `gradlew.bat runGameTestServer --offline -x downloadAssets -x extractNatives --console=plain`：17/17（`build/polish-gametest.log`）。
- `gradlew.bat jarJar verifyReleaseJar --offline` 通过（`build/polish-release.log`）；两套专服实际加载的 `rs_integration-1.6.2.jar` SHA-256 均为 `b23959ae9f7de488828c43b1e8647b282f74cfc383e6a0ccc5c3d38cf9bdb7ac`。
- `gradlew.bat -PrunMalumNativeTests=true compileBenchmarkJava --offline --console=plain` 通过，临时复制的 Lodestone 已清理（`build/polish-benchmark.log`）。

| Forge 1.20.1-47.4.13 物理专服组合 | 到达 `Done` | 目录发布：物品 / 条目 / 纯配方 | 停服 |
| --- | ---: | ---: | --- |
| 单 RSI | 2.882 秒 | 794 / 1,434 / 1,407 | 保存并以 0 退出 |
| RSI + Refined Storage 1.12.4 | 2.736 秒 | 1,106 / 1,819 / 1,790 | 注册 RS 后端，保存并以 0 退出 |

专服日志见 `build/polish-physical-rsi.log` 和 `build/polish-physical-rsi-rs.log`。测试用超平坦配置缺少地层设置并回退；单 RSI 仍有两条既有共振容器战利品表解析错误。两项均未阻断启动、目录发布或停服。JEI 渲染和悬停提示未在真实客户端手测。

## 第五阶段：纯图漏斗盲区根治（2026-12-08）

旧轨删除后，搜索索引和纯图之间的差异暴露出来：记录可在浏览器找到，不代表它具有可以交给后台求解的输入及产物合同。此前目标未入图会被当成“不支持”，某些其他未入图配方还会连带拒绝一条已有解或已有确定缺料的计划。

覆盖缺口和零供给探针现在只用于诊断，共用正式求解的剩余预算。预览和确认共用终端准入：已有冻结根、动态目标、绑定槽位和具名终端优先；其余已认领但未入图的目标，只有能确认执行器、材料与产物时才在当前请求冻结终端。前置材料仍由唯一纯图规划器处理。无法证明输出标签时只声明物品身份；未冻结的脚本、无法枚举且不能从当前库存验证的输入、无法验证的产物和没有执行器的配方不进入后台或实际执行。未新增公共 API、包编号或编解码字段。

计划页原有切换配方、选材料变体保留。独立选择仅用于同一配方不能预先确定成品的情况：例如纹饰锻造指定底材及纹饰结果，禁忌魔法指定待修改的底材。RSI 从配方数据渲染选项，轮播不等于选择；服务端按实际配方重验。捕蟹笼仍只远程打开，不参加递归。

| 漏网点 | 根因、文件及修复 | 验收证据 | 剩余风险 |
| --- | --- | --- | --- |
| 1 · WR 配方族 | `WRRecipeHandler` 放行固定结晶注入；固定结晶器与迭代器允许作依赖。附魔迭代按等级冻结；香炉无执行器，结晶仪式只供迭代器引用。 | `WRRecipeProjectionTest`：固定、动态及逐级材料。 | 香炉没有自动执行路径；自定义结晶族需要实机验证。 |
| 2 · WR 炼金药剂 | `WRAlchemyAccess` 从原生配方的输入与输出药剂对象读取身份；`potionIngredient` 用严格 NBT 比较，执行用原生瓶子和声明的产物药剂，不把轮播标签当成权威。 | 审读本地配方 API 及炼金委托；`WRAlchemyRecipeHandlerTest` 现有材料、双产物与流体 NBT 回归通过。 | 尚缺真实 II 级药剂点选、扣料、收货的联合回归。 |
| 3 · Goety | `GoetyRecipeHandler` 声明转移能力、附魔和耐久的产物为运行时身份；替代仪式按尝试结算，清掉空白聚晶占位产物，由执行收取实际激活物。 | `GoetyRecipeHandlerTest`：手动仪式策略、三档附魔备料与替代仪式无占位保证。 | 真实祭坛交付及退单待实机。 |
| 4 · 女仆、附魔冷却器、学徒法典 | 各处理器通过结构化合同声明运行时标签。不能证明整份标签来自某个固定槽时保留未知身份。 | `RecipeConsolidatedTest` 与 `PureSupplyRoutedPlanningTest`：只按物品取料可行，严格标签需求不能误匹配。 | 各机器真实产物的标签来源仍需按版本复验。 |
| 5 · Embers/Aetherworks | 三个接口型处理器按接口读取，保留背景规划守卫，并要求输入、产物可提取；印模允许原生子类，按真实标签解析结果入图。 | 印模子类、空标签、沸腾与混合接口、金属成型接口的正反例。 | 接口若用固定展示物隐藏动态产物，仍需对应实现声明；空结果不会被索引。 |
| 6 · Biomancy、Aetherworks 概率终端 | 保持 `ATTEMPTS`：按操作次数而非必达产量记账，多结果铁砧没有必出成品，允许空产物。 | `CraftTerminalStepsTest`、`GenericCraftPacketTest` 覆盖定额尝试、空输出与终端结算；铁砧用真实处理器。 | Biomancy 的原生随机结果和真实设备回收入库尚缺专门实机覆盖。 |
| 7 · 纹饰锻造 | RSI 渲染选项；`SmithingRecipeHandler` 按底材和成品重建严格输入，`VanillaMachineBatchDelegate` 用实际材料组装并拒绝与选择不匹配的结果。 | 两个 GameTest：变体穿过现有包校验；错误底材拒绝、正确底材在锻造执行器交付。 | JEI、EMI 的渲染和人工点选未在玩家客户端操作。 |
| 8 · 鸟笼蛋与天气 | `SIDE_EFFECT` 空产物可作为指定目标，鸟笼蛋及天气不能充当递归供料。 | `CraftTerminalStepsTest` 用鸟笼和天气处理器验证准入及无保证端口的执行图。 | 世界中的掉落或天气变化需要装模组现场复验。 |
| 9 · 不可枚举原料 | `ImmutableRecipeGraphProjector` 遇到无法投影的端口，报告配方 ID、槽号、谓词类及计数；请求可以冻结当前库存中可验证的变体。 | `ImmutableRecipeGraphProjectorTest` 谓词和冻结例，`CraftTerminalStepsTest` 准入矩阵。 | 没有可验证实例时报告具体槽位，不能猜材料或给出保证产物。 |

| T3-B 补充项 | 修复与证据 | 剩余风险 |
| --- | --- | --- |
| 1 · 灵魂锅认领缓存 | `BossesDelightRecipeHandler` 不缓存实例判定，执行与取材料共用 `SoulCookingPotBatchDelegate.isSupportedRecipe`；一并禁用 MythicBotany 的实例序列化器缓存。处理器 AST 检查覆盖当前可选源码。 | 静态扫描覆盖直接访问和同类辅助调用，不保证识别任意跨类间接调用。 |
| 2 · 模组工作台耗损 | `ImmutableRecipeGraphProjector` 用 `CraftingInputTransitions` 保留耐久、替换及容器归还。保留 Malum 的复制槽与聚焦工具回归。 | 未建模的脚本余物继续不保证递归。 |
| 3 · 虚拟目录 | 市集、神化切宝石、远境和有明确成品的禁忌仪式接入 `VirtualRecipeCatalogs.Capture.addDeterministicEntry`；市集可实算为下游依赖，由 `RecipeIndexBuildSessionTest` 验证。 | 其余三个目录仍需各自完整模组环境确认从原生数据到下游依赖；原地修改仪式只靠实际执行确定产物。 |
| 4 · 副产物 | `RecipeIndex` 只为已承诺的副产物建立反查；确定副产物进入纯图的保证输出，不确定的继续展示。通用测试覆盖保证副产物作下游输入。 | YHK、精灵交易、WR 炼金副产物的原生收货与下游交付仍待实机。 |
| 5 · 坏配方隔离 | `RecipeIndex.BuildSession` 一条一条采集，计算完才写入；异常记录 ID 与累计数。用坏条目后仍能发布下一条的测试覆盖。 | 隔离目标是单配方，不延伸到第三方数据包加载前的反序列化。 |
| 6 · 铜锅同 ID | 图在索引、绑定和冻结时保留机器及产物区别；同 ID 上下文端口不会串线。`RecipeIndexBuildSessionTest` 验证铜锅产物、容器和机器。 | 整合包对锅输出或槽位的自定义仍需按配方复验。 |
| 7 · 中间机器开关 | `CraftPureExecutionPlanner` 预览仍采集动态依赖，`CraftExecutionPolicy` 在预览/确认禁止启动关掉的机器前置链。 | 真实联机条件下切换开关与库存时序待复验。 |
| 8 · 铁魔法卷轴回收 | `IronSpellBooksRecipeHandler` 用 `ACTUAL_OUTPUT`；`IronSpellBooksRecipeTest` 验证缺精确卷轴先求出制作节点，回收液体按实际产量。 | 原生机器回收概率和真实库存结算有待复验。 |
| 9 · 禁忌魔法锻造 | `FaRecipeHandler` 不把展示原件索引为成品；接入底材选择并经原生组装校验，确认后打开锻造台手工取出。 | 不保证手工锻造自动交付；需要绑定锻造台。 |
| 10 · 统一点击捕获 | JEI、EMI、农家与风情的原生配方书入口调用同一 `RecipeTargetPicker`，由动态目标注册判断；酿造不在 JEI 私自创建服务端未知 ID，禁忌仪式探测可重试。 | 不扩建原版工作台没有的入口；客户端的鼠标交互需玩家复验。 |
| 11 · NBT 来源槽 | `RecipeOutputNbtSpecializer` 不再按机器名猜槽位，使用处理器冻结的复制端口；`UnbreakableSmithingChainTest` 对照保有标签、耐久和精确需求。 | 没有证明来源槽的配方不会获得精确标签保证。 |

- 定向验证：T0 快测 273、定向 111；T1 定向 121；请求冻结快照 100、模组处理器快照 84、目录快照 61、末次契约与终端定向 34。分别见 `build/stage5-{t0-verified,t1-targeted,request-isolated,handlers-isolated,directory-isolated,contract-final}.log`。初始工作区的状态及差异快照保存在 `build/stage5-worktree-baseline.{txt,patch}`，第一次失败及隔离基线复跑均有日志。
- `fastTest check compileBenchmarkJava --offline --console=plain` 通过：快测 273；全量登记 4,291 项（4,284 通过、7 跳过）；包括 `compileApismokeJava`、基准编译及旧符号守卫。三块架构基线、公共 API 和网络包无差异；中英文键一致，既有值未改。见 `build/stage5-fast-check.log`。
- GameTest 17/17，见 `build/stage5-gametest.log`；`jarJar verifyReleaseJar --offline` 通过，见 `build/stage5-release.log`。两套物理专服读取同一个发布包，SHA-256 为 `3f0d3cb8be19a5aed7ac41f0589f3c6b45110a719f2730494112703d86a731df`。
- Forge 47.4.13：单 RSI 的 `Done` 为 1.731 秒，目录 794 / 1,434 / 1,407（物品 / 条目 / 纯配方）；RSI + Refined Storage 1.12.4 的 `Done` 为 1.758 秒，目录 1,106 / 1,819 / 1,790，确认 RS 后端注册。两套都正常执行 `stop` 并以 0 退出，见 `build/stage5-physical-rsi.log` 和 `build/stage5-physical-rsi-rs.log`。

本机未操作玩家客户端。「创造之心」按约定留给另一台电脑；最小物理专服只验证装载、目录和停服，不能代替表内列出的原生机器验证。
