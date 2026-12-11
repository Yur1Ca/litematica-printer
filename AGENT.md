# Litematica Printer 维护约定

## 以游戏行为为准

- 清理和重构默认保持当前玩法、配置键、默认值、热键顺序和提示不变。改动前记录涉及的场景及可观察结果。
- 保留每 tick 的执行预算、候选顺序、冷却、手部和背包占用、服务端回执顺序。拆分方法时检查提前返回、延迟回调、取消和跨世界重置。
- 同一次迭代使用当前 tick 的客户端、世界和玩家。任务跨 tick 时重新核对归属，避免把旧世界的预测或回执应用到新目标。
- 测试与实机冲突时，先复现并核对 Minecraft 和模组源码、实际方块更新、背包同步或服务端日志。记录游戏版本、模组组合、单机或服务器、相关配置和复现步骤。未经实机确认的判断要标明。

## 代码放在哪里

- 共享实现位于 `src/main/java/me/aleksilassila/litematica/printer`。功能入口在 `handler/handlers`，扫描在 `handler/scan`，交互在 `interaction`，外部模组适配在 `integration`。
- 先找已有规则和调用者，再决定是否提取共用方法。相似判断要逐项核对边界，例如实时硬度与默认硬度、手持槽与背包槽、预测与确认。
- 删除符号前检查反射、Mixin、资源键、Gradle 任务和版本预处理分支。保留 `//#if`、`//$$` 等指令，修改共享源码，不编辑 `versions/*/build` 生成文件。
- 生产代码按职责拆分。状态由所属流程管理，优先使用包内可见的实现。避免为满足大小限制压缩代码或删掉解释游戏约束的注释。

## 验证

使用 JDK 25 和仓库内的 Gradle Wrapper。在 PowerShell 中按变更范围选择命令。

| 目的 | 命令 |
| --- | --- |
| 检查架构边界 | `.\gradlew.bat verifyArchitecture` |
| 运行主版本回归 | `.\gradlew.bat :26.1:test --no-parallel --max-workers=2` |
| 构建多版本整合包 | `.\gradlew.bat :fabricWrapper:build --no-parallel --max-workers=2` |

主版本为 26.1。其他构建目标见 `settings.gradle.kts`。跨版本改动检查各目标的预处理、编译和打包结果。

现有测试保留作回归线索。涉及 `Unsafe`、反射、隔离类加载器、模拟网络或时间预算的用例，先检查夹具是否真实反映游戏状态。不要为通过用例改动游戏规则、删除断言或跳过失败项。汇报时分开说明静态检查、自动化测试、构建和实机验证。

实机回归按改动选择场景，例如无支撑含水台阶只放本体、挖掘切工具后继续破坏、潜影盒开箱与取消、虚空仓库整组返还、切换世界后清理在途任务。

## 提交前检查

新检出可用 `git config --local core.hooksPath .githooks` 启用钩子。已启用 Git 工作树独立配置时可改用 `git config --worktree core.hooksPath .githooks`。用 `git hook run pre-commit` 检查当前暂存区。

`.githooks/pre-commit` 按暂存内容检查 Java、Kotlin、Gradle、Groovy 和 Scala 文件，单文件上限 20,000 字节。跳过测试目录、资源和文档，不运行测试。构建与 CI 的测试策略独立于此钩子。
