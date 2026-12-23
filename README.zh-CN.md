# Litematica Printer — Hana

[English](README.md) | **简体中文**

[![Modrinth](https://img.shields.io/modrinth/dt/nriQwbvD?logo=modrinth&label=Modrinth)](https://modrinth.com/mod/litematica-printer-hana)
[![License](https://img.shields.io/github/license/Yur1Ca/litematica-printer)](LICENSE.md)

**Litematica Printer — Hana** 是一款配合 Litematica 使用的 Fabric 客户端模组。加载投影、备好材料后，沿着建筑移动，打印机会按投影自动放置交互范围内的方块。

除了打印，你还可以在工作台切换到挖掘、填充、铺盖、排流体或破基岩模式。建造大型工程时，可以通过材料清单查看缺料情况，配合潜影盒取料或服务端虚空仓库补货。

本项目基于多个 Litematica Printer 分支独立维护，重写了破基岩流程，并持续改进投影扫描和方块放置逻辑。

## 下载与安装

- [Modrinth](https://modrinth.com/mod/litematica-printer-hana) 提供多版本通用包，推荐通过启动器安装和更新。
- [GitHub Releases](https://github.com/Yur1Ca/litematica-printer/releases) 提供通用包和按 Minecraft 版本区分的独立包。发布版本使用 `RC` 编号。

手动安装时，在通用包和对应游戏版本的独立包中任选一个，与下方列出的必需模组一起放入游戏实例的 `mods` 文件夹。

## 支持的 Minecraft 版本

`master` 分支支持在以下 Minecraft 版本上使用 **Fabric** 加载本模组。下载时请核对所选发布版本的兼容列表。

- 1.21.11
- 26.1、26.1.1、26.1.2
- 26.2
- 26.3
- 26.4、26.4.1

需要适配其他 Minecraft 版本？请在 [GitHub Issues](https://github.com/Yur1Ca/litematica-printer/issues/new/choose) 中选择「功能建议」，注明希望支持的游戏版本。**目前仅考虑 Fabric 的适配需求，暂不计划移植到 Forge、NeoForge 等其他模组加载器。**

[`old` 分支](https://github.com/Yur1Ca/litematica-printer/tree/old)保留了早期版本的代码，现已归档，停止维护。

## 前置模组

必需：

- [Fabric Loader](https://fabricmc.net/)
- [Fabric API](https://modrinth.com/mod/fabric-api)
- [MaLiLib](https://modrinth.com/mod/malilib)
- [Litematica](https://modrinth.com/mod/litematica)

可选联动：

- [Tweakeroo](https://modrinth.com/mod/tweakeroo)
- [Quick Shulker](https://github.com/MoRanpcy/quickshulker)
- [Take It Out](https://modrinth.com/mod/takeitout)，需要有兼容当前 Minecraft 的版本
- [Neko-Carpet-Addition](https://github.com/YoshinoShizuka/Neko-Carpet-Addition)，服务端虚空仓库联动，需要匹配当前服务端版本

所有前置模组都需要选择与当前 Minecraft 版本匹配的版本。

## 快速上手

1. 用 Litematica 加载投影，准备好所需材料。
2. 按默认快捷键 `Z + Y` 打开设置，在「工作台」选择「单模式」和「打印」。
3. 靠近投影，按 `Caps Lock` 开启工作总开关。沿投影移动，打印机会自动放置范围内的方块。
4. 再按一次 `Caps Lock` 停止作业。

**工作台**用于切换作业模式。单模式下点击按钮即可切换任务，多模式下可以分别开启或关闭各项任务。左侧分类用于查看和调整对应功能的设置，窗口较窄时可通过下拉菜单切换分类。

查找具体选项时，可以在顶部搜索框输入名称或拼音，也可以点击左下角的「完整配置列表」。将鼠标悬停在选项上可查看说明。

## 功能

### 打印与性能

- 以玩家为中心、按距离排序执行放置。
- 面向大选区的扫描缓存与时间预算迭代。
- 数据包放置模式，降低幽灵方块并提高效率。
- 打印进度 HUD 与缺少材料 HUD。
- 服务器卡顿防护与方块同步，减少混合材料打印错位。
- 对方向和状态敏感方块提供更安全的放置处理。
- 打印机在开始或继续拆除错误方块前会重新核对投影和现场。如果其他玩家已经修正了目标，打印机会取消该次拆除。

### 建造工具

- 在活动投影或选区内填充。
- 自动移除水源和岩浆源。
- 在选区内自动挖掘。
- 使用铺盖模式在选区内铺设防刷怪方块。
- 分别控制多余方块和错误状态方块的处理。
- 带白名单的独立破基岩模式。
- 含水方块放置和破冰放水。
- 使用活珊瑚替换投影中的死珊瑚。

### 物品联动

- 在热键设置中绑定“同步容器”，主手选空槽，指向模板箱子、木桶、潜影盒、漏斗、发射器、投掷器或合成器后按下热键。容器同步独立于工作总开关，在后台分批按模板槽位整理 Litematica 区域选区内同类型、同容量的其他容器，双箱按一个整体处理。需要走到目标容器的正常交互范围内。
- 合成器只同步物品，保留各目标的禁用槽位；模板要求向禁用格放物品时暂停，不计入合成结果预览格。
- 同步使用背包材料，多余物品回收到背包。缺料或空间不足时暂停，处理后按热键重试。运行时再按一次热键可取消，当前搬运会先安全收尾。主手、护甲、副手及受保护的快捷栏不参与搬运，不依赖远程取物联动。
- 搬运中被服务器强制关箱时，会等待完整库存确认后暂停。鼠标物品由服务器处理，背包放不下时原版可能产生掉落物。

- Quick Shulker 自动取料与有序存回。
- 当打印机已启用的来源缺料时，由 Take It Out 通过其原生入口处理支持的中键取物和轻松放置。
- 虚空仓库：缺料时从服务端仓库补货，并可将仓库库存计入材料列表的“已有数量”。需要服务端安装对应版本的 [Neko-Carpet-Addition](https://github.com/YoshinoShizuka/Neko-Carpet-Addition)，同时开启 `voidWarehouse` 和 `voidWarehouseRestock` 两条 Carpet 规则。
- 虚空仓库余料返还：补货发的是整组材料，用不完的零头会整批退回仓库 —— 收工时退一次，打印途中空槽只剩 3 个或更少时也会退。只退仓库确实给过的那部分，玩家自己的存量一格不动。
- 虚空仓库直接放置：生存模式下，普通方块优先使用服务端仓库库存；服务端预扣一件材料并按原版流程放置，不用先向背包补一组，也不用预留背包空槽，玩家背包里已有的材料会保留。正常取消或放置失败会退料；进入放置后若第三方钩子抛异常、结果不明，会保守结算这一件材料。需要服务端安装配套的 Neko-Carpet-Addition，并同时开启 `voidWarehouse`、`voidWarehouseRestock` 和新增的 `voidWarehouseDirectPlace` 规则；新增服务端规则默认 `false`。
- 开启轻松放置协议时，精确仓库直放借助服务端 Servux 保留其支持的朝向与方块状态，并遵守 Servux 的轻松放置设置和玩家权限。打印机与 Neko-Carpet-Addition 均须更新到支持此功能的配套版本（R2），服务端安装 Servux 即可，客户端不需要增加依赖。旧服务端或未安装 Servux 时继续使用原有精确放置与补货流程，轻松放置协议可以一直保持开启。
- 桶、工具、重复点击，以及门、床、告示牌等特殊方块物品继续走原有放置与补货流程；服务端不支持、仓库候选材料已空或直接点击被拒绝时也会回退。直接放置以服务端方块更新确认结果，材料列表的库存快照不会作为扣料依据；每 5 秒重新协商服务端规则，中途开启可自动恢复。
- 在打印机设置中按需开启“虚空仓库补货”“虚空仓库直接放置”“材料列表计入虚空仓库库存”“余料退回虚空仓库”，四项客户端选项均默认关闭。直接放置有独立的客户端开关，回退流程是否向背包补货仍由“虚空仓库补货”控制。
- 切换材料时锁定放置，尽量避免使用上一个快捷栏物品错放。

打印机还包含大量原版方块的专用放置逻辑，包括楼梯、门、活版门、漏斗、箱子、拉杆、红石粉、藤蔓、垂落植物、砂轮、合成器和多种方向方块。

## 暂不完整支持的内容

以下内容可能会被跳过，或者无法可靠还原状态：

- 头颅、告示牌、旗帜以及其他具有复杂状态或数据的方块。
- 装有液体的炼药锅。
- 物品展示框、盔甲架、画等实体。
- 未明确适配的非原版内容。

如果原版方块在较保守的工作间隔下仍然放置错误，请提交[方块支持报告](https://github.com/Yur1Ca/litematica-printer/issues/new/choose)。

## 常见问题

### 开启打印机后没有工作

- 部分反作弊会拦截打印机的静默转向或放置交互。
- 工作间隔过短可能超过服务器放置速率限制。请提高间隔，或者在服务器支持时尝试数据包打印。
- 登录状态或会话异常偶尔会影响交互数据包，可以尝试重新登录账号或服务器。

### 放置出的方块状态错误

- 服务器反作弊或高延迟可能导致模拟朝向未被接受。
- 工作间隔过短时，服务器可能来不及确认材料切换和放置。
- 方块可能尚未实现对应放置规则。提交 Issue 时请提供方块 ID、目标状态、Minecraft 版本、打印机版本和稳定复现步骤。

### 快捷潜影盒无法使用

- 服务器需要支持所选模式对应的背包内潜影盒打开方式。
- 打印机设置中的模式必须与实际安装的模组或服务器功能一致。
- Litematica 的 `pickBlockableSlots` 必须包含可用快捷栏槽位，且不应全部放置潜影盒。

![推荐的快捷选择栏位](预设位置.png)

### 客户端调试日志

1. 在启动器里找到当前实例的 **JVM 参数**，添加 `-Dprint.debug=true`，然后重启游戏。
2. 复现问题，记下当时的操作和大致时间。
3. 在下次启动游戏前，把当前实例的 `logs/latest.log` 附到反馈中。搜索 `[PrinterDebug] client started` 可以确认调试已开启。其他带 `[PrinterDebug]` 的记录可以查到工作暂停的原因、材料取自哪里，以及放置、挖掘或容器搬运的结果。

调试日志默认关闭。同类高频事件会抽样记录，连续放很多方块或多次切换工具时，可能只看到其中一次。排查完后移除参数并重启即可关闭。如果还保留着旧的调试参数，改用 `-Dprint.debug=false` 并重启即可统一关闭。

## 反馈与交流

- 安装帮助、配置问题、兼容性讨论和一般交流请使用 [GitHub Discussions](https://github.com/Yur1Ca/litematica-printer/discussions)。
- 可稳定复现的 Bug、方块支持问题、功能建议和 Fabric 版本适配需求请使用 [GitHub Issues](https://github.com/Yur1Ca/litematica-printer/issues/new/choose)。
- 提交前请搜索已有 Issues 和 Discussions。
- 每个 Issue 只提交一个可以独立复现的问题，并按情况附上 `latest.log`、崩溃报告、截图或短视频。

### QQ 群

不方便使用 GitHub 的中文用户，可以[点击这里加入 QQ 群](https://qm.qq.com/q/L8wglHf3GI)进行交流、反馈和获取帮助。

## 编译

构建需要 JDK 25。以下命令会构建全部 Minecraft 目标和多版本 Wrapper：

```bash
./gradlew :fabricWrapper:build
```

构建产物：

- 多版本 Wrapper：`fabricWrapper/build/libs/`
- 各版本独立 JAR：`fabricWrapper/build/libs/jars/`

首次构建会下载 Minecraft 和模组依赖，需要能够正常访问对应 Maven 仓库。在中国大陆网络环境下，如果下载失败，请检查网络或代理配置。

GitHub Actions 会在 `master` 的模组源码变更时自动构建。普通推送和 PR 只生成构建产物。维护者在 GitHub 上发布带编号的 RC 版本后，工作流会将通用包和独立包附到对应的 Release。正式发布时，通用包还会同步到 Modrinth。

## 贡献者与致谢

- [@kripypastishka](https://github.com/kripypastishka) 改进了树叶放置、水桶使用和下界传送门点火逻辑，还为打印机添加了误挖保护，优化了扫描重试队列，并补全了俄语翻译。
- [bunny_i](https://github.com/bunnyi116) 为项目提供了广泛的支持和贡献。

感谢以下项目为本模组提供的基础和联动支持。

- [aleksilassila/litematica-printer](https://github.com/aleksilassila/litematica-printer)：原始项目。
- [zhaixianyu/litematica-printer](https://github.com/zhaixianyu/litematica-printer)：早期修复与功能改进。
- [MoRanpcy/quickshulker](https://github.com/MoRanpcy/quickshulker)：Quick Shulker 联动支持。
- [bunnyi116/fabric-bedrock-miner](https://github.com/bunnyi116/fabric-bedrock-miner)：破基岩功能基础。

也感谢所有参与测试、反馈问题、贡献代码和支持项目的朋友。

## 许可证

本项目使用 [GNU Affero General Public License v3.0](LICENSE.md) 许可证。
