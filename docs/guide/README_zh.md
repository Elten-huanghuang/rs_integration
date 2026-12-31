# RS Integration 使用指南

[English](README.md) | **简体中文** · [返回项目首页](../../README_zh.md)

适用于 Minecraft 1.20.1 / Forge 47+。本页介绍功能、兼容机器、按键、配置与诊断；RSI 版本、安装要求、构建与许可见[项目首页](../../README_zh.md)。

[主要功能](#主要功能) · [快速开始](#快速开始) · [按键](#按键) · [模组兼容](#模组兼容) · [开发者 API](#开发者-api) · [配置](#配置) · [诊断](#诊断)

## 主要功能

### 递归合成

- 从 JEI/EMI 启动合成，先查看配方图、步骤、现有/缺少材料、替代配方、概率估算和重复次数，再决定是否开始。
- 在计划底部的“材料来源”中分别选择物品栏、当前存储网络和精妙背包，默认全部启用；选择会同时影响规划、库存提示和实际取料，并自动保存。存储网络按当前 RS 或 BD 网络分别解析；会沿工作台、模组机器、交易和纯背包配方递归合成，但不会把 RS 与 BD 余额相加。
- 支持替代配方、概率材料补做、多产物、副产物、容器返还和流体容器配方；支持的机器可输入预载与批量处理，减少反复派发。
- DAG 调度、材料预留、机器/捕获租约、输入缓存和产物结算会在取消、机器卸载、玩家断线和失败时维持物料守恒。
- 支持时返还产物、容器和未用完材料；无法放入网络的流体会转为退款物品，背包满或离线后可用 `/rsi_fluid_refund` 领取。离线合成产生的普通物品退款会随世界保存，登录时自动领取，也可使用 `/rsi_item_refund` 补领。
- 按 `P` 查看进度，可在进度界面或输入 `/rsi cancel` 取消合成链。

### 工作台式即时批量

| 执行契约 | 当前接入 | 执行边界 |
|---|---|---|
| 原版稳定批处理 | 工作台的有序/无序配方、切石机配方 | 真实执行 `assemble/getRemainingItems`；稳定配方一次代表剩余执行次数，结果按 `Integer.MAX_VALUE` 分片 |
| 有界真实装配 | SlashBlade 工作台配方、Apotheosis 制箭台/宝石切割台、Iron's Spellbooks 卷轴撰写台/奥术铁砧、Apprentice Codex 施法者工作台、ISS CSW 法术锻炉、Eidolon 工作台、Biomancy 生物锻炉、符合条件的 Avaritia 压缩/极限工作台、Malum 符文工作台 | 没有原生加工 tick，但仍需真实装配或机器状态；单批最多 64 次，超过后继续下一批 |
| 直接账本结算 | RSI 流体容器转换、Lychee 确定性物品浸泡、Immortaler's Delight 温泉、Malum 虚空恩惠和 Farming for Blockheads 市场 | 处理器显式声明成本与产物确定；一个操作可代表剩余执行次数，`craftingVirtualExchangeBatchLimit=0` 时不额外限制，非零值才设置批上限 |

超过单个 `ItemStack.getCount()` 上限的产物会拆成多个真实堆叠，不会静默饱和或丢弃。

这些路径必须由 `InstantRecipePolicy` 显式选择；机器看起来是“秒出”并不会仅凭名称或 tick 速度被提升为直接倍增。无损催化剂和复用工具继续使用原有材料角色：每个 worker 或批次只预留一次，成功结算后原样返还。

批量拆分、机器输入预载和多机器并行仍是三项独立能力。EAEP 式 `64 + 64 + 余数` 决定请求如何切片，`InputBufferContract` 决定一台实体机器能预装多少，`BatchConcurrencyCapabilities` 决定多个操作能否并发。

### 机器远程访问

- 使用网络连接器、`Alt` + 右键或 `;` 附近扫描绑定机器；机器拆除后自动清理失效绑定。
- 终端侧边按钮只浏览有 GUI 的机器，并可直接打开；`P` 控制中心显示全部绑定机器，右上角 `X` 解除绑定，右键切换是否参与自动合成。收藏的 GUI 机器继续显示在终端快捷栏。
- 绑定机器卡片右下角的铅笔可设置自定义名称，名称随绑定保存并显示在收藏栏；留空保存可恢复机器原名。
- 多台兼容机器可以分担重复任务；单机操作上限和租约避免一台机器同时执行冲突任务。
- 自定义 GUI 绑定可远程打开不参与配方自动化的机器。
- 遵守 FTB Chunks/Cadmus 领地权限，不会强制加载远处区块，并会限制远程界面请求频率、重新校验每次服务端操作。

### 共振容器

- 共振魔力池继承 Botania 原生 `ManaPoolBlockEntity`，保留丢入物品手动灌注、火花、接收器、输出模式和原生魔力液面渲染。
- 共振魔源罐继承 Ars Nouveau 原生 `SourceJarTile`，中继器、分流器及魔源消费者走原生接口，不需要逐个配方打补丁。

### 万界归墟盘

- 同一张磁盘可保存物品、流体和魔法资源，并直接接入原版 RS 磁盘仓；物品种类、流体种类、单条目数据和整盘载荷上限均可配置。
- 每个精确物品或流体条目最高保存 `Long.MAX_VALUE`；RS 原生的 `ItemStack`、`FluidStack` 和 `IStorageDisk` 操作仍按 `int` 分片，RSI 会在混合终端和合成快照中补回完整数量，不会与原生缓存重复计算。
- `MANA`、`SOURCE` 和 `SOUL` 保持独立资源行，不互相换算；`MANA` 与 `SOUL` 可进入 RSI 递归合成，`SOURCE` 保留 Ars Nouveau 原生传输。
- 魔法资源存档使用 `long`，旧版 12 字节 `int` 记录可直接读取；物品与流体数量页也改为 `long`，并兼容旧版 4 字节数量页。
- 混合终端中的物品、流体和魔法数量，以及配方树标签、墨水数量和共振容器 HUD，统一使用 `K/M/G/T/P/E` 压缩显示，直到 `Long.MAX_VALUE` 都不会撑出格子；tooltip 仍保留完整数值。
- 保留 NBT 敏感物品身份，可参与存储缓存、自动化设备、混合终端、JEI/EMI 查询及物品/流体递归提取。
- 调高条目上限后旧盘会自动扩容；保存校验、异常 dirty 保留、掉落保护、虚空回收和按 UUID 的管理员找回降低丢盘风险。
- 缺失模组的物品或流体只会被隔离，正常库存继续可用；隔离条目保留原始数据、数量并继续占用容量。
- 存在对应配方时，无限容量 RS 磁盘可转化为万界归墟盘。
- RS 归墟盘与 BD 网络是两套独立库存，RSI 不会自动把两边余额相加。

### 共振存储盘

- RS 共振存储盘可让盘内物品提供属性、`inventoryTick`、事件驱动被动效果和物品/资源查询；受支持的状态变化会写回磁盘，而不是只模拟一次性副本。
- 被动效果由属性扫描、可配置 tick 模拟和事件钩子共同实现，覆盖药水护符、烈焰术士法杖、石英花、幽灵之眼护符、九剑书、Terra Curios 增益饰品和成组无限药水等物品。
- TaCZ 散装子弹会按口径参与换弹并保留 NBT 与真实数量；枪械 HUD 备弹包含盘内子弹，Shift 快速存入只有磁盘成功写入后才扣除背包物品。
- 细雪、原液、毒液、怨泉等资源可参与递归合成；通过井交互可获得 Malum 虚空恩惠及对应转化能力。
- 共振盘可打开 36 格共振背包界面，并防止被 RS 的 `Shift` + 右键快捷拆解；每个 RS 网络只启用一张共振盘。
- BD 共振网络发生器提供对应的盘式被动存储：右键绑定 BD 网络，必须随身携带，同网络多个发生器会在容量允许时合并。
- BD 发生器遵守网络权限并独立保存虚空恩惠；其内容保持为独立共振空间，不进入 BD `UnifiedStorage`。

### 其他模组组合集成

- **点餐终端**：浏览和搜索食物目录，递归补做缺少的材料，并可批量下单。
- **混合终端**：在同一列表中显示物品与流体，支持搜索筛选、JEI 传送及容器装液/倒液；容器无法接收时安全回滚。
- **流体容器配方**：独立显示装液、倒液和容器返还配方，执行前检查产物存储空间，并支持收藏与配方传送。
- **RS 终端模式**：可在工作台、切石机、锻造台和铁砧模式间切换；JEI 传送会跟随当前模式，不可用时回退原版 3×3 工作台。
- **配方操作**：支持的配方会显示 RSI 合成按钮；已连接机器还可能提供直接打开按钮。
- **JEI 专用页面**：提供 FTB Quests 物品提交、Distant Worlds Lithum 祭坛和 Project MMO 回收页面。
- **JEI 快捷操作**：可收藏缺少材料、按模组筛选、用 `Ctrl+T` 把配方传入 RS 网格，或在物品上按中键从网络取出一组。
- **侧边栏**：按 `Y` 打开或收起（配置默认关闭），无需关闭当前界面即可搜索存储和访问机器；按 `U`/`R` 查看用途或配方。
- **库存覆盖层**：显示网络库存数量和合成缺料；框选条目后可批量收藏或隐藏。
- **RS 搜索**：支持名称、模组（`@`）、标签（`$`）、提示文字（`#`）和拼音，并提供后台索引、最近搜索、收藏、删除及可配置的磁盘缓存。
- **终端快捷操作**：在 RS/BD 终端按 `F` 填入当前 JEI/EMI 物品；按住 `Ctrl` 拖过 RS 格子，每格取出一个物品。
- **Tetra 材料筛选**：加工台会筛选适合当前部件的材料；`Ctrl` 悬停可预览结果，也能按属性排序。
- **配置编辑器**：JEI 配置按钮可打开游戏内编辑器，按客户端、通用、服务端和存储分类搜索、校验、保存、恢复默认，并提示需要重启的选项。
- **机器自动化**：适配优先复用目标模组原生配方和传输路径，并且只在目标模组存在时加载。Embers 可解答并记住炼金台编码、运行熔炼炉/混合离心器/压印锤/微型锅炉；Aetherworks 支持自动锤炼、补料、控温及金属成型台物品/流体输入。
- **流体供给**：需要水的机器可从所选 RS 网络补水，`autoCrafting.freeWaterMachines` 决定哪些机器免费补水、哪些消耗网络流体。
- **仪式与机器模块**：Goety 只准备仪式不负责启动；Better Summoning Rituals 远程准备祭坛且不自动启动或收取世界掉落；Biomancy 支持消化器、生物实验室、分解器和生物锻炉；克苏鲁生物血肉祭坛支持带数量材料、批量投料和多祭坛。
- **Distant Worlds**：可配置研究跳过、关闭 Firon 随机失败、自动补充附近熔炉燃料，并设置搜索半径、单次补料上限和燃料优先级。
- **烹饪自动化**：Farmer's Delight、Farmer's Respite、Youkai's Homecoming、Dungeon's Delight、Twilight Delight、BOSSes' Delight、Casualness Delight、Farm & Charm、Candlelight、Bakery、Miner's Delight、Crock Pot 和 Gensokyo Delight 保留原生热源、容器、批量、流体及世界掉落规则。
- **HUD**：Aetherworks 显示锤炼、温度、余烬、补货和自动状态；Distant Worlds 显示祭坛、能量、配方和基座状态，可用 `distantWorlds.enableHud` 关闭；合成进度和绑定提示继续在世界内显示。
- **自动进食**：支持 SolCarrot 多样饮食、Diet 膳食均衡和堆叠暴食，可配置食物/状态效果黑名单、容器返还、使用条件、执行消耗和单次上限。
- **村民交易**：选中一笔交易，点击「自动交易」即可连续成交，先用背包材料，再从存储网络补货。按钮显示剩余次数，再次点击可随时停止；售罄、缺料或背包装不下整批产物时自动停止。按 `Space` 可单次补货。
- **补货**：在附魔台或 Apotheosis / Ancient Reforging 重铸台按 `Space`，可补充青金石或符石。在铁砧右侧点击记忆材料补货，右键锁定或解锁。
- **Alex's Mobs 嬗变台**：按住 `Space` 连续执行原版嬗变，每次选择第一个候选并正常消耗经验；三个候选任意一个与 JEI/EMI 收藏的物品及 NBT 匹配便停止。输入为空、经验不足或无法继续时也会停止，松开再按才能重启；手动点击不受影响。
- **Apotheosis**：附魔图书馆扫描并合并 RS 库存，执行服务端校验和安全退回；刷怪笼支持升级选择、材料规划、递归供料及 RS/BD 访问。
- **容器转移**：按 `F` 把容器内容转移到当前 RS/BD 网络，或用 `G` 选择的精妙背包；操作遵守过滤器、黑名单、容量、文字输入和原版 `F` 使用场景。
- **精妙背包**：磁铁、拾取、喂食、补货、存入和虚空升级可连接 RS；次元磁铁支持世界流体采集、JEI 液体过滤、幽灵槽筛选及容器/升级安全检查。
- **FTB Quests**：支持制作/存入进度、网络提交、缺料扫描、连续领取和可关闭的侧栏按钮；已有权威任务处理器优先。
- **自定义 GUI**：Crabber's Delight、Metal Barrels、PGP、EMX Arms、Apotheosis、Ancient Reforging、附魔台、Enchanting Infuser 系列和 Tetra 加工台可绑定并远程打开。
- **其他工具**：JEI 收藏保护交易，建筑手杖统计网络方块，RSI 虚空升级按规则销毁新放入物品，并继续适配 Miner's Delight、Terra Curio、History Stages 和 EMI 原生按钮位置。

## 快速开始

1. 安装本模组和 JEI；按需连接 RS 或 BD 网络，普通工作台配方也可仅使用玩家物品栏递归合成。
2. 需要机器加工时，手持兼容的网络连接器或终端，用 `Alt` + 右键绑定机器，或在附近按 `;` 扫描。
3. 在 JEI/EMI 打开配方并点击 RSI 合成按钮。需要指定成品或底材时（如锻造纹饰），先在成品选择器里选定目标，再进入预览。可按名称、物品 ID 或拼音搜索；只有一个候选时直接进入预览。
4. 检查配方树、缺料和机器条件，选择材料来源、配方、数量与产物去向，然后确认。
5. 按 `P` 查看合成进度和绑定机器；可在界面中取消，或输入 `/rsi cancel`。

## 按键

所有按键都可以在 Minecraft 控制设置中修改。

| 按键 | 功能 |
|---|---|
| `F` | 转移容器内容，或把 JEI/EMI 选中物品填入 RS/BD 搜索框 |
| `G` | 在 RS 和精妙背包之间切换转移目标 |
| `Y` | 显示/隐藏 RS 侧边栏 |
| `P` | 显示/隐藏 RSI 控制中心，包含活动合成与绑定机器管理 |
| `;` | 扫描并绑定附近支持的机器 |
| `Alt` + 右键 | 把手持终端绑定到准星指向的机器 |
| `Alt` + 左键 | 按模组筛选 JEI 物品 |
| `Alt` + 中键 | 清空 JEI 物品搜索 |
| `Ctrl+T` | 把 JEI 配方传入 RS 合成网格 |
| `空格` + 左键 | 点 RS 网格物品，先补同类未满堆，再填背包空格；点主背包或快捷栏的任意格子（含空格子），存入该区域所有可存入的物品，不限种类。可在控制设置的「RS 网格批量存取」中改键 |
| `Ctrl` + 左键拖动 | 从每个 RS 格子取出一个物品 |
| 左键拖框后按 `A` / `H` / `Esc` | 收藏 / 隐藏 / 清除 JEI 框选 |
| `U` / `R` | 查看侧边栏悬停物品的用途 / 配方 |
| `Space` | 补充村民交易材料、青金石或重铸符石 |

## 模组兼容

集成模块均在运行时按安装情况加载。JEI/EMI 使用目标模组自己的配方分类，并在支持时使用原生工作站入口。

<details>
<summary><strong>完整兼容表</strong></summary>

| 模组 | 支持的配方或机器 |
|---|---|
| JEI / EMI | 配方浏览器合成/机器按钮、配方传送、缺料收藏、Tetra 材料工具、网络提取，以及 FTB/Distant Worlds/PMMO 专用分类 |
| 苦旅 The Long Travail | 春之冠 JEI 变体会把当前选中花朵的 NBT 作为递归目标 |
| 原版 / 砖制熔炉 | 熔炉、高炉、烟熏炉、营火、炼药台、切石机、锻造台、铁砧、附魔台 |
| Iron Furnaces | 各等级熔炉的熔炼、烧炼和烟熏模式，包括工厂/彩虹熔炉整组批处理与多机器负载均衡 |
| Sophisticated Storage | 箱子升级配方 |
| Botania | 魔力池/催化器、花瓣药剂台、自动使用森林法杖的符文祭坛、植物酿造台、精灵交易、泰拉凝聚板、白雏菊 |
| Improved Botania Pools | Alfheim、Asgard、Muspelheim、Nilfheim 四种魔力池，支持植物魔法灌注配方、催化器、批处理和负载均衡 |
| MythicBotany | Mana Infuser（精灵凝聚板）配方，也支持整合包添加的兼容配方 |
| Ars Nouveau | 灌注室、附魔装置、抄写台魔符递归合成，以及复用受支持 Ars 配方类型的扩展配方；抄写台左右两半均可绑定 |
| Iron's Spells 'n Spellbooks | 卷轴撰写台、奥术铁砧的卷轴制作与升级；支持 Refined Mod、T.O Magic 'n Extras、Peyro's Scythe、GTBC's Geomancy Plus 等兼容附属卷轴 |
| Apprentice Codex | 精华熏炉、施法者工作台 |
| ISS CSW | 法术锻炉和使用多个卷轴的混合法术配方 |
| Goety / Goety Awaken | 注入器、火盆、祭坛、诅咒之笼、灵魂烛台、兼容仪式，以及支持递归供料和自动搅拌的女巫坩埚目录 |
| Better Summoning Rituals | 远程准备祭坛、带数量材料、催化剂、失败回滚和冲突回收；最终启动与世界掉落收取仍需手动 |
| Biomancy | 消化器、生物实验室、分解器和生物锻炉，支持营养/燃料、物品/流体输入、批处理及原生机器规则 |
| Cthulhu Creatures | 血肉祭坛配方，支持带数量材料、批量投料、多祭坛执行、远程界面和递归规划 |
| Malum | 精魂祭坛、精魂坩埚、符文工作台、精魂灌注及相关配方；相邻祭坛可分别收取产物，精魂催化器和符文木方尖碑的加速效果正常生效 |
| Eidolon | 工作台、坩埚、火盆 |
| Forbidden & Arcanus | 赫菲斯托斯锻炉、Clibano、锻造/词条应用流程 |
| Wizards Reborn | 秘蕴晶化器、奥术迭代器、工作台、水晶仪式 |
| Touhou Little Maid | 女仆祭坛，可从 RS 网络自动补充 P 点物品 |
| Touhou Little Maid - Personality | 共振磁盘支持永恒附魔金马铃薯恢复次数、涟漪之弓见证记录、怪兽战斗仪自动收纳和誓约女仆识别。「往日余音」可读取盘内唱片，饰品仍需佩戴。 |
| Wishing Fountain | 已建成许愿喷泉的绑定，以及群系/结构地图许愿；没有物品产出的天气许愿仍需手动完成 |
| Embers Rekindled | 炼金台、熔炼炉、混合离心器、压印锤、微型锅炉；炼金台支持自动试错猜测炼金编码、保存推断结果和确定性布局 |
| Create（机械动力 6.0.8） | 石磨、粉碎轮（含磨粉回退）、动力辊压机（置物台单压与工作盆压实）、动力锯（切割与切石）、动力搅拌器（混合、自动无序与自动酿药）、注液器、分液池、机械手、手动应用、砂纸打磨、动力合成器（支持 >3×3 与自动有序合成）、序列装配、工具箱染色与物品数据复制；明确不包含鼓风机加工（洗涤/烟熏/熔炼/缠魂）与纯展示条目 |
| Aetherworks | 天华砧、锻造工具站、金属成型台；支持自动锤炼、自动补料、锻造炉拉杆控温，以及温度/余烬/锤击进度 HUD。金属成型台支持物品与 RS 流体递归供料，需连接完整锻造炉、提供余烬并清空物品槽和流体罐 |
| The Aether | 冷冻器、孵化器、祭坛 |
| Crock Pot | 锅釜、便携锅釜，以及鸟笼的鹦鹉喂养/产蛋配方 |
| Farmer's Delight | 烹饪锅、煎锅、切菜板，以及兼容的奥术炉配方 |
| Dungeon's Delight | 怪物锅配方，支持容器规划、批量预载及多台锅并发，保留原生怪物热源要求 |
| Farmer's Respite | 茶壶 |
| Youkai's Homecoming | 摩卡壶、发酵罐、单层或多层蒸笼、水壶、各类烹饪锅、料理台 |
| Twilight Delight | 炽铁锅，保留原生自供热行为和 Farmer's Delight 烹饪配方 |
| BOSSes' Delight | 灵魂锅，校验冰/浮冰/蓝冰冷源，支持容器处理与批量烹饪 |
| Casualness Delight | 炸锅，保留原生热源要求并捕获世界掉落成品 |
| Farm & Charm | 烹饪锅与烘焙机，保留原生热源、容器和批量规则 |
| Candlelight | 汤锅/铜汤锅，复用 Farm & Charm 烹饪配方并接受烛火晚宴炉灶热源 |
| Bakery | 小烹饪锅，复用 Farm & Charm 烹饪配方与热源规则 |
| Gensokyo Delight | 发酵罐、蒸笼、水壶、各类烹饪锅和料理台，兼容重命名后的字段结构 |
| Immortaler's Delight | 新旧版本怨泉及温泉灌注配方；怨泉桶资源可通过共振磁盘参与合成 |
| Apotheosis | 制箭、宝石切割、附魔图书馆、重铸台和刷怪笼升级 |
| TACZ 与兼容枪包 | 枪械工作台 |
| Avaritia | 六级压缩工作台、终极锻造台、中子态素收集器、压缩箱及相关机器 |
| Until Eternity | 终末工作台的 5×5 配方递归合成；共振盘内的「我吃饱了！」可触发原模组的饱食度与口渴保护，「活力紫水晶」可通过原模组逻辑赋予紫水晶祝福 |
| SlashBlade | 支持带 NBT 条件的拔刀剑工作台配方 |
| Confluence | 工坊 |
| Distant Worlds | Lithum 祭坛及相关交互；准星 HUD 显示配方、能量、恢复速度和八个基座状态 |
| Lychee | 物品浸泡和方块交互配方；方块交互配方可使用绑定液压机执行 |
| Farming for Blockheads | 市场交换，也可以作为合成步骤使用 |
| Project MMO | 概率回收配方 |
| Crabber's Delight | 捕蟹笼处理 |
| Tetra | 加工台远程界面、材料筛选、Ctrl 悬停结果预览和可配置的 JEI 材料排序 |
| Miner's Delight | 支持容器返还与批处理的铜锅配方 |
| Terra Curio | 工坊配方、绑定和容器转移保护 |
| FTB Teams / FTB Quests | 网络提交、物品任务进度、连续领取奖励和可关闭的任务侧栏按钮 |
| Beyond Dimensions | 另一种存储网络，可用于支持的合成、机器访问和 JEI 提取 |
| Curios | 饰品栏连接器查找、共振/被动效果联动和 FTB 奖励物品检测 |
| FTB Chunks / Cadmus | 领地感知的机器绑定与远程操作校验 |
| Sophisticated Backpacks | 远程界面/转移，磁铁/拾取/喂食/补货/存入/虚空升级，世界流体采集与 Majrusz 压缩 |
| Enchanting Infuser | 普通与高级附魔灌注器远程界面绑定 |
| History Stages | 配方规划遵守阶段锁定 |
| Construction Wand | 建造魔杖可使用网络库存中的方块 |
| Easy Villagers / Trade Cycling / Trade Refresh / Retraining | JEI 收藏可防止村民交易被刷新重置 |

</details>

微型锅炉的煮沸配方使用 RS 流体，并按输入罐、气体罐和剩余次数分批。保持相连机器提供余热，绑定锅炉本体，并在合成时关闭输出抽取管道。内置转换为 1 mB 水生成 5 mB 蒸汽、1 mB 矮人油生成 1 mB 矮人气体。

### Create（机械动力 6.0.8）兼容说明与机器布置指南

可在 `config/rs_integration/common.toml` 中通过 `integrations.enableCreate`（默认 `true`）开关机械动力集成。所有受支持配方均经由真实绑定的机械动力机器（或手动应用/砂纸打磨的真实手持路径）执行，严格区分独立概率与加权择一池，绝不二次掷骰：

- **覆盖范围与排除说明**：完整覆盖 18 个非鼓风机 Create JEI 类别（`milling`、`crushing`、`pressing`、`sawing`、`block_cutting`、`mixing`、`automatic_shapeless`、`automatic_brewing`、`packing`、`automatic_packing`、`spout_filling`、`draining`、`deploying`、`item_application`、`sandpaper_polishing`、`automatic_shaped`、`mechanical_crafting`、`sequenced_assembly`）以及工具箱染色（`toolbox_dyeing`）与物品复制（`item_copying`）。**鼓风机加工**（`fan_washing`、`fan_smoking`、`fan_blasting`、`fan_haunting` 及 `create:splashing`/`create:haunting`）明确**不覆盖**，且不会借用或干扰原版熔炉/高炉/烟熏炉绑定；原版熔炼/烟熏/烧炼与鼓风机方块本身的合成完全不受影响。纯展示条目（`create:conversion`、`create:mystery_conversion` 及 JEI 原木去皮假配方）亦不提供合成入口。
- **旋转动力与转速**：所有动能机器均需提供旋转动力且所处应力网络未过载；其中**仅动力搅拌器**要求中等及以上转速（默认 `>= 30 RPM`），其余动能机器满足任意非零转速即可。合成途中若动力或热源中断，停滞超时计时会自动暂停，不会误判失败。
- **石磨与粉碎轮**：保持石磨输出槽通畅（任一输出槽满会暂停磨粉）。粉碎轮点击任一轮子或中间控制器均可绑定，RSI 会自动归一到中间控制器并校验成对同轴反向旋转，严格遵循「粉碎优先、未命中回退磨粉」优先级，并在扣料前拦截无匹配配方的物品以防被销毁。
- **动力辊压机（置物台单压 vs 工作盆压实）**：RSI 会根据辊压机正下方 2 格方块自动分流——下方为**置物台（Depot）**时绑定为单件压制（`create_press`），下方为**工作盆（Basin）**时绑定为工作盆压实（`create_compacting`）。开放、停转、倾斜或非空的传送带会在扣料前被拒绝，请改用正下方 2 格的独立置物台，且不要在置物台上方贴附漏斗。
- **工作盆与热源规则（搅拌器 / 压实）**：工作盆必须保持朝下无侧向出料嘴（`FACING=DOWN`，请移除斜下方传送带/工作盆或用扳手禁用出料嘴），避免成品被自动吐出脱离回收；开做前请清空残留物品与流体（容量上限：最多 9 组物品、2 种流体且每种不超过 1000 mB）。若多条配方原料重叠，请在工作盆过滤槽放入目标成品锁定配方。热源严格遵循 6.0.8 规则：`HEATED` 要求活跃烈焰人燃烧室（`>= FADING`，不接受 `SMOULDERING` 被动热源/岩浆/营火），`SUPERHEATED` 仅接受超级加热（`SEETHING`）。
- **动力锯（`sawing` 与 `block_cutting`）**：动力锯必须**锯片朝上**放置（`FACING=UP`）。当同一原料对应多个切割/切石产物时，原生动力锯会轮询切换产出，RSI 会在扣料前硬阻断并提示在动力锯过滤槽中放入目标成品。
- **注液器与分液池**：注液器正下方 2 格必须放置置物台（禁用开放传送带与上方漏斗），储罐单次上限 `1000 mB`。分液池储罐上限 `1500 mB`（通用 `IFluidHandlerItem` 单次最多排出 `1000 mB`），须保证水平面可投料且不要外接管道抢抽流体/容器。普通水瓶按 `250 mB minecraft:water` 互转，其余药水通过 `create:potion` 完整保留 `Potion`/`Bottle`/`CustomPotionEffects` NBT。流体材料与产物依赖当前选定的 RS 或超越维度流体存储（两者库存始终独立核算，不合并）。
- **机械手、手动应用与砂纸打磨**：绑定朝下的机械手并在其正下方 2 格放置物台，保持**使用（Use）模式**（非攻击模式）、未被红石锁定、溢出缓冲为空且过滤槽匹配手持物；带 `keepHeldItem` 的催化剂会留在主手复用，临时换下的原手持物会在任务结束后归还。消耗品和会磨损的工具需要空手。若匹配的机械手都已装物，预览会阻止下单，清空一台后重算即可。可自动化的手动应用配方在检测到就绪机械手时优先自动执行，否则回退真实手动路径（`_manual_only` 仅走手动）。砂纸打磨每次消耗 1 点耐久，优先借用共振磁盘中的砂纸。
- **动力合成器（`mechanical_crafting` 与 `automatic_shaped`）**：阵列内所有合成器须同朝向、无循环指向并汇合至唯一终端，点击任意一台即可归一绑定终端；支持 >3×3（最高 9×9，如 21 格粉碎轮）、槽盖与 `acceptMirrored` 镜像规则。终端出口须使用**空置物台**或**专用空容器**（合成前若容器非空会被拒绝以防误取无关物品；含空桶/空瓶等容器剩余物的配方不支持开放空气出口）。请勿让其他管道同时向出口供货。取消时只退回已收取的产物，尚未收取的物品请在出口查看。
- **序列装配**按工序类型各选一台绑定机器，由 RSI 转送半成品。机械手、辊压机、注液器下方各配空置物台。机械手开始时须空手，过滤槽要接受所有机械手步骤所需的手持材料。动力锯朝上，过滤槽需允许切削步骤的过渡产物。测试服验证了坚固板、列车轨道和精密构件。精密构件共 5 轮 15 步，复用一台机械手，按实际结果回收成品或废料。取消时退回未用材料，已回收的半成品保留装配进度。

自定义 GUI 默认包含 Crabber's Delight、Metal Barrels、PGP、EMX Arms、Apotheosis 和 Ancient Reforging，即使不自动制作配方也可绑定并远程打开。

## 开发者 API

第三方配方、机器、执行器、共振盘物品访问和 Consumer 接入统一见
[docs/api/README.md](../api/README.md)。唯一项目许可证 [LICENSE](../../LICENSE)
同时包含 RSI 主体专有条款和公共 API 的有限互操作许可。

下面的魔法资源入口按 RS 与 BD 后端拆分，余额不会自动共享或合并；它们与前述三套
公共 API 的范围不同，接入前请阅读指南中的“补充入口与边界”。

RS 魔法资源入口：[`RsiMagicApi`](../../src/main/java/com/huanghuang/rsintegration/api/magic/RsiMagicApi.java)

```java
RsiMagicApi.Session session = RsiMagicApi.network(network);
long available = session.available(MagicResourceKind.SOUL);

try (MagicResourceNetworkPool pool =
             session.reserve(MagicResourceKind.SOUL, available)) {
    long extracted = pool.withdraw(available);
    // 使用提取出的灵魂能量。
}
```

BD 魔法资源入口：[`BdMagicApi`](../../src/main/java/com/huanghuang/rsintegration/api/magic/BdMagicApi.java)

```java
BdMagicApi.Session session = BdMagicApi.network(player, networkId);
long souls = session.amount(BdMagicApi.SOUL_KEY);
```

- `RsiMagicApi.Session` 提供 `amount`、`available`、`insert`、`extract` 和 `reserve`。
- `BdMagicApi` 内置 `MANA_KEY`、`SOURCE_KEY`、`SOUL_KEY`，并提供对应 `Session` 方法。
- `BdMagicApi.registerAlias(alias, canonical)` 会把已登记的别名 Key 改写为规范 Key。
- 别名 Key 本身仍须由所属模组注册到 BD 的 `StackKeyRegistry`；RSI 不会替别人创建 Key 类型。

配方处理器通过 `InstantRecipePolicy` 描述即时执行方式：`NONE` 保持逐次执行，`LEDGER_TRANSACTION` 允许确定性的直接账本结算，`SIMULATED_ASSEMBLY` 开启有上限的真实装配批。复用输入必须继续声明为 `CATALYST` 材料角色，不能在另一套倍增逻辑里复制。

## 配置

- `config/rs_integration/common.toml`：功能开关和可选模组集成。
- `config/rs_integration/storage.toml`：混合终端、万界归墟盘容量、磁盘操纵器分片搬运、存储保存校验、终端拆包上限和流体容器检查。
- `saves/<世界>/serverconfig/rs_integration/server.toml`：服务端合成、机器和魔法资源行为。
- `config/rs_integration/client.toml`：界面、JEI 和 Tetra 显示设置。

旧版 `[integrations]` 中的 `enableYoukaisHomecomingCookingPotInputBuffer` 和 `youkaisHomecomingCookingPotInputBufferLimit` 已退役，升级时由 Forge 的配置校验移除；烹饪锅继续使用单份材料预留，蒸锅的预载设置不变。

主题选为 `CUSTOM` 时，客户端 `[craftingUi]` 的自定义颜色用于计划列表、计划材料格、合成监控器和共用控件。`panel`、`canvas`、`text` 等控制背景与文字，`materialStored`、`materialRunning`、`materialScheduled`、`materialBlocked`、`materialStopping`、`materialCompleted` 分别控制库存、合成中、待合成、阻塞、停止中和已完成的整格底色。颜色写成字符串，例如 `panel = "#D0CFD6"`；也支持 `#AARRGGBB`，其中 `AA` 是透明度（`FF` 不透明，`00` 全透明）。配置重新加载后生效，也可在游戏内客户端配置界面的“合成界面配色”分类修改并应用。完整默认值见 [配色示例](../config/crafting-ui.example.toml)。

点击合成工作区或控制中心的调色盘可打开配色轮盘：每页最多八张主题卡，中央 ‹ / › 翻页。点选卡片应用，或用方向键、滚轮和回车操作；Esc、右键或点击外侧取消。所有页面共用 `[craftingUi].theme`，默认 `QUARTZ`。升级时优先沿用旧监控器主题，失效时再读取旧树主题；已更名的主题会迁移到最接近的预设。切回 `CUSTOM` 即恢复自定义配色。详见[主题说明](../config/plan-ui.md#调色与尺寸)。

在配色轮盘中选“自定义背景 / 插入图片…”即可新建或选择背景模板。递归合成计划可以单独选背景；控制中心的计划列表、运行监控和绑定机器共用另一套设置。详见[自定义背景](../config/plan-ui.md#自定义背景)。

客户端 `[tooltips]` 中的 `customBackgrounds` 控制 RSI 特殊物品的主题底板，`obscureTooltipsCompat` 和 `modernUiCompat` 分别防止 Obscure Tooltips、Modern UI 圆角提示框接管这些物品。三个选项默认开启，配置重新加载后生效，也可在游戏内客户端配置界面编辑；关闭总开关后，两项兼容处理一起退出，不影响其他物品或原模组的字体设置。

可配置规划深度/节点预算、优先配方与材料变体、概率材料尝试上限、输入预载、DAG/机器并发和并行委托策略。服务端 `magicResources.pinnedBackend` 只会在没有生效空间管辖时决定后端，不会合并 RS 与 BD。

`integrations.enableGoetyCauldron` 默认开启，控制访问器右键打开女巫坩埚、一键补水与一键炼制，且受 `integrations.enableGoety` 总开关约束。坩埚直接使用玩家当前默认存储网络，无需绑定终端；缺料自动递归合成，到货后按原生顺序投料并使用巨勺搅拌，灵魂供能与亡灵火炉共用。清水锅可以打开，已有药液、废液、材料或正在炼制时需要先处理原有内容。设为 `false` 不影响其他 Goety 集成；修改后需重启游戏。

女巫坩埚目录支持中文、全拼、拼音首字母、多关键词与按顺序跳字搜索。巨勺可放在背包、副手或当前存储网络中，自动搅拌直接调用原生炼制函数，不替换主手物品。安装 Jade 后，注视坩埚可查看当前产物、药酿效果、炼制状态、灵魂进度、水位和加热状态；服务端与客户端均需安装本模组和 Jade 才能同步制作信息。

`integrations.enableGoetySoulReverseRefill` 默认关闭。开启后，灵魂方舟发生灵魂消耗时会从绑定的 RS 网络按剩余容量补满；同一玩家每 20 tick 最多尝试一次。

`integrations.goetyBrazierVirtualCandleCount` 默认 `64`，上限 `1024`，由亡灵火炉递归合成与女巫坩埚一键炼制共用。没有实体灵魂烛台时使用内存烛台推进进度，按实际进度消耗灵魂，配方总成本不变；玩家手动点火仍遵循 Goety 原版结构要求。

`autoCrafting.freeWaterMachines` 控制免费补水，女巫坩埚的 ID 为 `goety_witch_cauldron`，默认启用。列表中的机器免费补水，未列出的机器消耗所选存储网络中的流体；坩埚也支持水槽或背包中的水桶、水瓶。设为 `[]` 可关闭全部免费补水，配置注释中列有完整默认机器 ID。

升级时通常会保留已有设置，新增列表项可能需要手动补充。

`storage.diskManipulator.enabled` 默认开启。开启后所有磁盘操纵器共享 `budgetMicros` 指定的单 tick 时间预算，并按 `maxOperationsPerTick` 和 `maxItemsPerOperation` 分片搬运；关闭后完全恢复 RS 原版逻辑。网络或磁盘暂时无法继续接收时会按 `noProgressCooldownTicks` 冷却，避免空转。

网格搜索缓存保存在游戏目录 `rs_integration/cache/grid_search`，不会写入配置文件；旧版 `config/rs_integration/grid_search_cache` 文件会在读取时自动迁移。

## 诊断

- `/rsi cancel`：取消当前合成。
- `/rsi_fluid_refund`：领取因背包已满或玩家离线而保留的流体退款物品。
- `/rsi_item_refund`：领取因玩家离线而保存的普通合成退款物品。
- `/rsi_debug`：向权限等级 2 的管理员提供合成链、绑定、处理器、资源预留和性能诊断。
- `/rsi_unified_disk list [page]` 与 `recover <uuid>`：列出检查点并按 UUID 找回万界归墟盘物理凭据（权限等级 2）。
- `/rsi_storage_test insert <数量> <物品 ID>`：按 RS 原生 `int` 分片向玩家当前解析到的 RS 网络插入指定 `long` 数量，供管理员测试大数量库存（权限等级 2）。
- `/rsi_storage_test snapshot|simulate_insert|roundtrip <amount>`：供管理员对 RS 存储执行显式冒烟测试。
- `diagnosticVerboseLogging`：启用详细解析和调度日志。
