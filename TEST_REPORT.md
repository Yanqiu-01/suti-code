# Suti-Code 1.4.7（100）验证说明

本次基于 Suti-Code 1.4.6（99）源码构建 1.4.7（100）。以下验证均在 1.4.7 候选源码上完成：
- 完整 `:app:testDebugUnitTest` 通过，0 失败；覆盖应用单元测试。
- 核心测试通过：`ExpandedReadLimitTest`、`CoreBatch1FixesTest`、`CoreBatch2FixesTest`。
- 聚焦 Compose/Robolectric 界面测试通过：引用卡片与图片编辑、相册图片/视频、引用格式化，以及首节点回退后再次发送。
- `run-runner-tests.py` 的 31 项、`test-dex-strings.py` 的 8 项和 Room v1–v7 数据迁移检查全部通过。
- Release APK 使用原发布证书签名，采用 Build Tools 36.1.0 完成 16 KiB 对齐、v1/v2/v3 签名；校验包名、版本、应用名、签名和 ZIP 内容。源码包排除本机配置、签名密钥及构建产物。

以下为原工程历史报告，测试数量和 SHA-256 不适用于 1.4.6。

## AndCode 1.2.5（76）发布验证

核心 434 项、应用单元测试 235 项、运行端 19 项、Robolectric/Compose 定向界面测试 53 项，均通过。

- 长任务：子智能体连续 121 轮、批量分发、72 个工具错误后恢复、长时间限流后继续与手动停止。限流测试使用模拟响应和等待。
- 运行端：20 万字符命令、无默认超时、显式超时、取消、历史查询及产物索引。
- 离屏界面：持续模式开关、工作区 HTML 与源码跳转、HTTPS 浏览器意图、聊天图片、原地播放和全屏入口。
- APK：版本、签名、CRC、16 KiB 对齐、原生库、内置运行端及手机副本哈希一致性检查通过。
- APK SHA-256：`26200fb225f1582a12e046d37ff46a9bdce6f4c0c2997141b1fdf43e51eec3ea`

# AndCode 1.1.3（63）定向验证

**67 项通过，0 失败，0 跳过。** 共 15 个测试类，其中 Core 12 项，Android 模块 55 项。界面交互使用 Robolectric 和 Compose 在离屏环境验证。

## 模型与计划

- **供应商和模型**：先浏览供应商，再选模型。核对同名模型、当前模型定位和连接内搜索。用 18 个供应商、每家 80 个模型检查长列表。进入「管理连接」再返回，草稿保持原样。
- **进度记录**：用 Chat Completions 和 Responses 两种协议的模拟响应检查普通计划和持续目标。验证已完成步骤须附依据、同一时间只标记一个进行中步骤。按回合读取最后一份有效回执，忽略损坏、失败或属于其他任务的记录。
- **计划卡**：检查展开和收起时进度条的位置，展开时显示当前步骤，进度更新时保留阅读位置。检查停止、中断、失败、受阻和等待审查的显示。覆盖 320 dp 宽、1.35 倍应用字号、深色主题和键盘弹起。

## 成果与导航

- **文件与 Diff**：用 12 个文件检查待审查项置顶、独立滚动及收起按钮位置。核对同路径不同版本的内容，退出会话内 Diff 后草稿和滚动位置保持原样。
- **媒体与阅读**：命令生成的图片在长回复末尾保留一个下载入口，全屏预览退出后回到成果区。检查视频封面、时长、播放和关闭。翻阅历史时，流式回复结束和新增成果保留阅读位置；停在最新消息时继续跟随。
- **返回与会话状态**：检查历史页顶栏与系统返回键先清除搜索词、会话删除确认、运行中会话保护、跨工作区标识以及从另一会话返回运行任务的入口。

## 图标系统与覆盖更新

- **完整资源**：47 个唯一图标键名全部接入 `Glyph`。浅色、深色各提供 47 个 256 × 256 RGBA PNG；图形源稿、颜色和提示词随独立图标方案交付。
- **主题选择**：`Glyph` 根据当前 Material 主题背景选择对应资源。带有明确背景色的发送、停止、媒体预览和错误操作继续支持单色 tint，因此不会降低按钮对比度。
- **消息操作**：四个消息操作改用 `message_rewind`、`message_fork`、`message_copy`、`message_edit` 的彩色主题资源，保留 22 dp 图案、48 dp 点击区、0 dp 间距、中文无障碍标签和禁用态。
- **验收**：资源测试逐项检查 94 个主题 PNG 的尺寸、透明边距和轮廓差异；GUI 测试覆盖 6 套马卡龙主题状态和消息按钮可见性。

## 安装包与覆盖更新

`dev.andcode.workbench` · 版本 1.1.3（63）· 29,038,956 字节（27.69 MiB）。签名、ZIP 对齐、CRC、清单及资源核验通过。APK v2 签名证书与 1.1.1 逐字节一致，权限集合、Room v5 数据库及实体声明、内置运行端脚本与上一版一致。交付包关闭应用调试，排除测试宿主和测试类。

## 复现

解压 `AndCode-source.zip`，在工程根目录运行以下 Bash 命令。`proof` 指向交付目录中的 `test-evidence/1.1.3/`。

```bash
proof=../test-evidence/1.1.3
core=(); app=()
while IFS= read -r name; do core+=(--tests "$name"); done < "$proof/core-filters.txt"
while IFS= read -r name; do app+=(--tests "$name"); done < "$proof/filters.txt"
./gradlew --offline --max-workers=1 :core:test --rerun "${core[@]}"
./gradlew --offline --max-workers=1 -PguiTests=true :app:testDebugUnitTest --rerun "${app[@]}"
./gradlew --offline --max-workers=1 :app:assembleDebug
bash tools/verify-apk.sh app/build/outputs/apk/debug/app-debug.apk
```

`summary.log` 列出测试方法，`TEST-*.xml` 记录逐项结果；`assemble.log`、`apk.log`、`upgrade.log` 和 `ui.log` 记录构建、安装包检查、签名比对和界面模块核验结果。
