# 第三方组件说明

RS Integration 不通过单一项目许可证重新授权第三方组件。第三方组件继续适用其各自许可证。

## 发布 jar 中的组件

当前发布 jar 只允许通过 jar-in-jar 打包以下已审计组件：

| 组件 | 版本 | 许可证 | 许可文件 |
|---|---|---|---|
| `io.github.llamalad7:mixinextras-forge` | `0.4.1` | MIT | `META-INF/licenses/MIT-MixinExtras.txt` |

`verifyReleaseJar` 会拒绝新增未登记的 jar-in-jar 依赖，以及打包进主 jar 的非
`com/huanghuang/rsintegration/` 类。

## 随包分发的美术资源

液态经验的以下贴图及动画元数据复制自 Beyond Dimensions：

- 来源项目：`https://github.com/Frostbite-time/BeyondDimensions`
- 作者及版权：Copyright (c) 2025 Frostbite-time
- 许可证：MIT，完整许可随包保存在 `META-INF/licenses/MIT-BeyondDimensions.txt`
- 原始文件：`assets/beyonddimensions/textures/block/xp_fluid_still.png`、
  `xp_fluid_flow.png` 及各自的 `.mcmeta`
- 本项目文件：`assets/rs_integration/textures/block/experience_still.png`、
  `experience_flow.png` 及各自的 `.mcmeta`

仅重命名资源路径，不修改贴图或动画内容；使用这些资源不要求安装 Beyond Dimensions。

## 仅编译或测试使用的模组

`libs/` 中的 `FarmersDelight-1.20.1-1.3.3.jar` 和
`FarmersDelight-1.20.1-1.2.8.jar` 由 vectorwing 发布，采用 MIT 许可证，许可文本位于
`libs/LICENSE-FarmersDelight.txt`。两版用于砧板兼容测试，不进入发布 jar。

`libs/` 中的 `until_eternity-1.2.0-all.jar` 用于构建，作者为
carrot123。JAR 内的 `META-INF/mods.toml` 声明 MIT；其附带的 MixinExtras 和 MixinSquared
保留原有许可文件。Until Eternity 的许可文本位于 `libs/LICENSE-Until-Eternity.txt`。

通过官方 Maven 解析用于 Create 6.0.8 联动编译、测试及可选开发运行的组件（均不进入发布 jar）：

- `com.simibubi.create:create-1.20.1:6.0.8-289:slim`（MIT）
- `net.createmod.ponder:Ponder-Forge-1.20.1:1.0.91`（MIT）
- `dev.engine-room.flywheel:flywheel-forge-api-1.20.1:1.0.5` / `flywheel-forge-1.20.1:1.0.5`（MIT）
- `com.tterrag.registrate:Registrate:MC1.20-1.3.3`（MPL-2.0）

`libs/` 中的其它模组 jar 和 Maven 依赖用于编译、测试或开发运行，不会仅因出现在
`libs/` 中而自动进入发布 jar。它们仍是各自作者的版权作品，适用各自许可证。

“可以编译”不代表“允许重新分发”。新增集成、升级依赖或改变打包方式时，必须同时确认：

- 依赖是否实际进入发布 jar；
- 许可证是否允许当前分发方式；
- 是否需要在 `META-INF/licenses/` 增加许可和归属文件；
- 是否引入了静态链接、shade、源码复制或 GPL/AGPL 等额外义务。

本说明记录工程边界和已审计的发布内容，不替代针对具体版本的正式法律审查。
