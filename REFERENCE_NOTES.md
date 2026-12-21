# 产品与开源实现参考

## 1.2.5：长任务与预览

`Agent` 与子任务使用同一上下文策略和停止信号。并发槽只控制同时运行的工作量，其他子任务进入队列。`RetryPolicy.persistent()` 用于当前会话的可重试模型请求；普通任务和持续模式都不设置整轮时限。`TaskService` 在运行时续期唤醒锁。`ReplyDestinations` 分发项目文件和网页链接；`HtmlPreviewDialog` 使用临时 HTTPS 来源流式读取当前项目中的离线资源。`MediaStrip` 支持原地播放和全屏切换。

## 1.1.3：完整交互图标系统

- `IconAssets.kt` 用 47 个语义键名分别关联浅、深两套 PNG。`Glyph` 根据 `MaterialTheme.colorScheme.background` 的亮度选图；明确传入 tint 的停止、发送与媒体蒙层图标保留前景色覆盖。默认和列表展示使用彩色资源。四枚消息操作作为普通语义键复用相同绘制入口，保留 22 dp 图案与 48 dp 点击区。资源测试校验全部 94 个 PNG；离屏 Compose 测试在浅深模式间反复切换并逐枚检查 22 dp 可见。SVG 母版和接口图集单独交付。

## 1.1.2：模型连接、计划和本轮成果

- `ModelPicker` 分开保存浏览中的供应商和已经使用的模型。左栏、右栏独立滚动并沿输入栏上缘定位。选择具体模型才提交连接和模型 ID；历史模型只补回所属连接。`ConnectionList` 搜索模型时按匹配结果展开。
- `Agent` 向普通父智能体提供 `update_plan`，持续目标使用 `update_goal_plan`。两者复用 `GoalPlan` 校验步骤状态及完成依据。普通计划保存在工具事件中，`TurnWork` 只读取当前任务成功保存的回执，每轮取最后一份有效计划。子智能体和只读计划模式沿用原工具范围。
- `WorkPlanCard` 同时展示已完成步数、当前动作和分段进度。展开详情时按当前动作初始定位，后续进度变化保留滚动位置。任务停止、中断或失败后，摘要显示对应状态。
- `TurnResults` 在回复完成后归集命令媒体与本轮文件变更。相同媒体来源去重，用户附件留在原消息中。变更列表向上展开，待审查文件排在前面。`TaskScreen` 用补丁 ID 打开本轮版本，保留底层会话；项目变更页仍按文件汇总。
- 交互参考：[Claude Code Desktop 会话详情和变更审查](https://code.claude.com/docs/en/desktop)、[Cowork 任务进度](https://support.claude.com/en/articles/13345190-get-started-with-cowork)。手机上把当前步骤放在会话顶部，把可查看的成果放在回复末尾。

## 1.1.1：文件、会话与交互

- `BrowserMatches.kt` 用 `visitFiles(folder)` 按字面目录递归匹配文件。`Workspace.codeResults()` 仅在文件页传入 `directoryPath`，省略参数仍从根目录检索。目录请求序号、项目、页签和查询共同决定是否接收异步结果。
- `WorkspaceEditor` 把待恢复路径与正在编辑的内容分开，导航状态按顺序写入。`EditorGuard` 确认时重新检查项目和路径。抽屉展开时暂停下层页面的返回键处理，关闭后恢复。
- `WorkspaceHistory` 仅在历史页读取全局预览。`Store` 用 `substr(prompt,1,240)` 投影提示词前 240 个字符，省去长对话正文。会话正文在选中后按所属项目读取。Room v5 沿用原表结构。
- `WorkbenchTypography` 统一流式与排版后的文字尺寸。霞鹜文楷 Lite 内置单一字重，Markdown 重点文字在加粗之外还混入主题色。`WorkbenchShell` 用短程横移配合淡入淡出，工具记录与目标步骤按顶部对齐展开。动效测试用 Compose 时钟检查过渡中间帧和收起后的布局。

## 1.1.0：工作台模块与状态归属

入口：`app/src/main/java/dev/andcode/workbench/`。各目录按职责组织，沿用 `dev.andcode.workbench` 包名。

| 目录 | 负责内容 | 状态与更新规则 |
| --- | --- | --- |
| `ui/` | `WorkbenchShell`、工具栏、首页、公共标题和尺寸 | 屏幕宽度达到 840 dp 时保留 288 dp 常驻栏；阅读列最大 800 dp。 |
| `chat/` | 输入栏、模型与思考强度、消息、附件 | 草稿按工作区和会话绑定；导入相册后重新核对归属。文字操作与图片、视频预览分开。 |
| `workspace/` | 文件浏览、分页编辑、项目诊断和模型选择 | 文件区可用宽度达到 680 dp 时左右分栏。离开目录取消旧请求；结果只交给匹配的工作区、路径和请求编号。 |
| `review/` | 文件累计差异、历史和审查详情 | 按路径聚合展示，应用、拒绝、撤销及行评语仍对应原始补丁。 |
| `settings/` | 连接列表、模型配置表单 | 设置页统一负责导航和弹窗状态。 |
| `appearance/` | 调色板选择、字体、背景和外观设置 | 以文件路径与修订号共同标识背景。侧栏与正文复用解码结果，侧栏先绘制不透明底色。 |
| `execution/` | 运行端设置、单轮命令、事件和上下文用量 | 每轮捕获运行端与审批状态；按会话保存事件，当前页面只显示所属会话的流式内容。 |

`WorkbenchModel` 协调导航与任务生命周期，`WorkbenchUi` 提供界面状态快照。`leaveWorkspace()` 清理工作区内容、分页游标、目标、计划和上下文用量，同时保留全局偏好与正在运行的任务标识。删除工作区时，先等待当前文件读取和目录任务结束。

测试入口：`WorkbenchLayoutTest` 覆盖手机、平板和同路径背景替换；`WorkspaceStateTest` 验证切换时保留与清除的字段；实际界面的抽屉、工作区和设置入口由 `WorkbenchComposeTest` 验证。

## 1.0.2：全文阅读、会话与工具结果的边界

- **定位和续页**：工作区和本轮选中的手机附件共用文本分页逻辑。`read_file` 返回从 1 开始的 `start_line`、`start_column`；`read_patch` 用从 0 开始的 UTF-16 偏移。页长按实际返回的字符和转义开销调整，下一页从原文继续。PDF、DOCX、XLSX 和 PPTX 的行列以提取文本为准。
- **浏览与导出**：普通 SAF 目录列举只请求元数据。浏览 `@archives/` 时枚举对应目录，打开具体归档或搜索范围内的成员时再读取 ZIP。未缓存的普通文本成员直接流式搜索，文档解析所需的临时文件在本次扫描后清理。`visitProjectFiles` 用于导出和命令快照，跳过与原成员逐字节相同的预览缓存，保留私有修改。待审补丁只叠加到命令候选副本。
- **正文和策略**：本地历史用 `turn_id` 和 `user_text_length` 关联发送事件与正文，回退时据此分离附件标签。两项元数据均不随 API 请求发送。目标策略放在系统提示中；目标和进度随当前消息提供。计划模式使用只读提示和相应的工具定义，运行时再次检查工具权限。
- **预算和压缩**：按实际系统提示、工具定义和消息估算。服务端输入量样本只用于请求配置一致、历史前缀匹配的后续请求。自动压缩保留本轮消息与附件样本，用独立摘要指令归纳旧记录；无效摘要不替换历史。原始快照和压缩结果在同一事务中保存。
- **本地记录与模型历史**：本地事件保存工具返回的脱敏详情，模型侧再按返回预算缩短 JSON 字段或减少完整条目；列表游标按实际返回数推进。子智能体完整报告存入本地事件，主会话接收摘要片段和截断标记。
- **持久化**：Room 保持 v5。在同一事务中读取长度和正文，超过 262,144 字节的正文按 BLOB 分段读取，合并后解码 UTF-8。补丁的原始、候选、撤销内容分别还原，区分空文件和不存在的文件。

## 0.9.12：多引擎网页搜索

- Agent 新增 `web_search` 与 `web_open`，覆盖 DuckDuckGo HTML、Bing SERP、Google SERP，以及聚合搜索。主智能体、无工作区只读会话和只读子智能体均可调用，不依赖 API key。
- 搜索结果保留标题、HTTPS URL 与摘要；读取正文提供页面标题、URL 和截断后的正文，方便回答引用来源。
- HTTP 客户端关闭自动跳转；每跳只接受公网 HTTPS 标准端口，DNS 所有返回地址必须为公网地址，限制响应大小、读取超时和跳转数。网页文本作为不可信内容处理。
- Host 测试覆盖三引擎结果解析、跟踪链接、安全 URL 过滤和子智能体工具权限；产品客户端实测 Bing 搜索与 jsoup.org 正文读取成功。当前主机网络的 DuckDuckGo 超时、Google 连接重置；聚合搜索保留 Bing 结果并报告引擎失败。

核对日期：2026-12-08（保留各旧版本的原始核对记录）。

## 0.9.11：默认窗口迁移、会话选择与嵌套 ZIP

- 旧默认 65,536 tokens 在没有用户显式保存标记时升级到 272,000；设置中明确保存的数值不变。
- 从空白会话切换工作区时，将 fresh 标记转移到目标项目，避免恢复目标项目的上次会话。
- 最新聊天条目变更时自动回到底部；手动阅读旧记录时保留位置，新发送消息始终返回最新位置。
- ZIP 索引递归遍历已选工作区内的普通目录，安全过滤敏感/生成目录及符号链接；虚拟路径按相对位置展开，如 `@archives/AndCode/AndCode-source.zip!/app/src/Main.kt`。

## 0.9.10：服务端上下文用量与 ZIP 源码浏览

- 0.9.9 只修正 Responses 本地估算重复计数，没有接入服务端 usage；会话重开仍从历史重新估算，所以已有显示不会因此变成精确值。
- 0.9.10 Chat Completions 请求要求流式 prompt usage，Responses 从完成事件取 input_tokens；有服务端值时按会话持久化，UI 标记为服务端报告，无值时显示本地近似值。既有历史没有 usage 快照，无法从已保存聊天记录还原服务商当时计数；下一次有 usage 的请求后该会话更新。
- ZIP 文件以前只作为普通文件显示。新增 @archives 虚拟路径与按需成员流读取，不落盘展开整包；扫描拒绝绝对路径、路径穿越与敏感文件名。设备端验证安装后再完成。

## 0.9.9：Responses 历史上下文估算

- Responses assistant 历史同时保存面向界面的 `content`/`calls` 和原样回传的 `items`。API 请求有 `items` 时只发送 `items`，旧估算却把两种表示序列化后一并计数，导致上下文百分比偏高。
- 修复估算器：Responses `items` 按线上的原始项目计数，不再额外计入对应显示文本与 calls；新增重复表示回归。
- token 数仍由本地字符启发式估算；不同服务商 tokenizer 与本地估算之间仍会有偏差。

## 0.9.8：子智能体时限

- 用户指出升级窗口策略后，子智能体仍因“达到 6 轮工具上限”停止。源码同时在 `Agent.run` 限制子任务 6 轮，并在 `SUBAGENT_SYSTEM` 提示 6 轮；主智能体使用 18 轮。
- 0.9.8 移除主/子智能体固定轮数上限；子任务时限由 120 秒扩至 10 分钟，外层 Android 任务仍受 30 分钟总时限控制。
- 新增回归：模拟子任务连续 19 轮只读工具调用，并在第 20 轮完成；验证模型交互不会被固定轮数截断，主任务取得完整报告。

## 0.9.7：统一子智能体上下文策略

- 用户指出子智能体以“上下文接近设定容量”退出；源码此前将 `childPolicy` 固定为 `minOf(parent.windowTokens, 48_000)`，自动压缩关闭，阈值 75%、保留轮数 1。这会使主会话 272K 配置下的子任务仍受 48K 硬上限，并在累积工具结果后无法压缩。
- 0.9.7 直接沿用父会话的 `ContextPolicy`，包含窗口、自动压缩开关、触发百分比和保留轮数；子任务仍使用空白独立历史，不复制父会话 transcript。
- 新增宿主回归：65K 主窗口分发两个含超长内容的文件读取，要求子会话自动发起摘要请求、继续执行并成功回报；旧 48K/禁压缩策略会在第二次模型请求前失败。
- 本项修复基于源代码和确定性 HTTP 模拟测试；设备端执行结果仍需安装 0.9.7 后复测。

## 0.9.6：委派中断与 API 回调异常

- 用户确认设备已安装 AndCode 0.9.5 / versionCode 21，并报告三次 `dispatch_subagents` 都只返回中断提示、没有子组结论。现有模拟 API 委派测试不能覆盖真实网络断流。
- 旧完整 bugreport 的 `tombstone_09–10` 在 `ApiClient.onResponse` 的 HTTP/SSE 异常处理路径出现 `ApiFailure: 协议解析失败：Software caused connection abort`；`tombstone_11` 对应 Responses `response.incomplete`。异常在 OkHttp 回调内通过 `resumeWithException` 续抛，随后 ART 报出待处理异常并中止。
- 0.9.6 将回调结果改成 `Value/Failure`，由挂起协程恢复后再抛出 API 错误；子任务的协议失败由 Agent 转成 `FAILED/PARTIAL` 工具结果，使主任务保留失败原因并继续处理其他结果。新增 Responses 子任务异常与取消竞争回归。
- 上述静态栈分析和宿主测试支持这项修复；设备端 0.9.6 尚未验证，不把 0.9.5 的中断现象说成已在手机消失。

## 0.9.5：系统报告定位与失败返回

- 用户提供的 PJZ110 完整 bugreport 中，22:51:50 的 `tombstone_13` 原始终止消息为 `No pending exception expected: java.lang.IllegalArgumentException`，对应 `Agent.kt:73` 的上下文容量校验；21:54:48 的 `tombstone_12` 对应 `StreamingText.kt:37`，由 `Agent.read_file` 传入非法行列范围触发。包信息记录实装版本为 0.9.3 / 19。
- 容量不够改为 `sink.state(FAILED, ...)` 后返回；分页参数先于工作区或手机文件读取校验，错误返回工具消息；连续失败预算同样不再通过抛异常退出。新增回归覆盖大历史、工具输出超限、同轮纠正与重复错误预算。
- 交付 APK 关闭 debuggable/JNI debug 标记；Compose tooling 仅供宿主 GUI 测试使用。门禁检查交付清单无调试标记及检查器类。此项为交付加固，未将其当成设备 ART 异常已经消失的证明。
- 当前工程直接保存 Git 历史；删除工作区中的旧版 AndCode ZIP、重复工程、一次性补丁/发布脚本与旧研究副本。当前源码、构建依赖和单套交付文件保留，不再生成版本归档。

## 0.9.4：ART 原生中止诊断

- 用户提供的 AndCode 栈包含 `art::ArtMethod::GetOatQuickMethodHeader`、`Runtime::Abort`、`DumpNativeStack` 和另一条中止线程；旧导出仅取每线程 12 帧并丢弃 abort 正文，无法据此确定最初触发条件。
- 按既有 `tombstone.proto` 的 `abort_message`、`causes` 与线程 map 补齐字段；崩溃/主线程及 ART 中止线程最多 96 帧，其他线程最多 48 帧，最多 8 条线程。主线程之后优先 ART 中止/挂起线程，每条追踪 65536 字符，记录帧/线程省略数与预算截断。
- `NativeCrashText` 保留技术术语、源文件行号、已识别 CHECK 条件与函数符号，移除凭据、引号载荷、URL、私有路径和未识别片段；指纹基于过滤后的正文。完整诊断上限 384000 字符，屏幕使用有界文本块，导出仍写入完整快照。
- 合成回归覆盖第 12 帧之后的原始调用、多个 ART 中止线程、脱敏正文、预算与损坏输入；宿主系统退出 API 和长报告滚动另作回归。具体设备 SIGABRT 触发点尚待补齐后的记录。

## 0.9.3：单行命令列表

- 按用户截图反馈移除命令副标题及描述字段；每项只显示命令与短名称，单行省略，点击区域至少 48dp。新增回归覆盖全部七项的单文本节点、单行布局、窄屏和键盘上方滚动；不增加导航入口。

## 0.9.2：设置与工作命令分层

- `/` 命令注册表只包含 `/compact`、`/goal`、`/rewind`、`/fork`、`/new`、`/export` 与 `/help`。系统提示词、上下文设置、应用设置以及历史/文件/变更/手机文件入口不注册为工作命令。
- 系统提示词编辑只从设置页进入；上下文窗口、自动压缩开关、压缩阈值和保留轮数在同页的单一全局设置区修改。模型配置表单移除上下文容量字段。
- Composer 的上下文占比只读；移除原逐会话上下文窗口编辑面板和其保存路径。Room v5 的历史 `tasks.windowTokens`、`profiles.windowTokens` 列继续保留兼容既有数据，但 `WorkbenchUi.contextPolicy` 始终解析全局设置，任何旧覆盖值均不改变请求窗口。
- 会话历史与变更改由侧栏入口导航。回归验证斜杠表不含配置/页面项、提示词只出现一个设置入口、上下文编辑器仅一处、输入栏用量无点击动作，旧任务/模型窗口值仍统一走全局设置。

## 0.9.1：本地命令与字体管理

- 工作操作统一为输入框 `/` 命令注册表，筛选和路由均由 AndCode 实现；去除两层溢出菜单、重复聊天标题和欢迎副标题。斜杠命令 UI 采用用户要求的通用命令交互，没有引入上游客户端实现。
- `/fork` 和 `/rewind` 使用同一项目下的新会话与 Room 事务。回退在选定用户消息前截断历史，保留源会话，将选定消息放入新草稿；项目文件仍为当前版本。用户消息的私有 `turn_id` 只保存于本地历史，不进入 Chat Completions 或 Responses payload，复制分支时随事件重建 ID。已压缩的早期消息不构造猜测的恢复点，旧版重复内容只展示可明确定位的节点。
- 内置文楷文件和 OFL 许可沿用下节固定版本；全局 Material 字重提升至至少 600，系统合成粗体。字体设置支持用户选择 TTF/OTF 后复制到私有目录、按 SHA-256 命名、切换、移除和恢复默认；界面保留字体名、预览和操作。原始字体许可仍在 assets/licenses 与本文提供。
- 安装校验包含 32 MiB 上限、SFNT 版本、表目录数量、必需字符/名称表、偏移和长度，之后调用 Android Typeface 解析。按内容分配不同缓存路径，新字体失败时保留已选字体。源文件不修改、不删除。

## 0.9.0：目标模式、侧栏、马卡龙配色与霞鹜文楷

### 视觉与导航依据

- Android Antigravity Android 源码调研沿用上节已固定的 `werdio325-png/antigravity-android` 提交。参考其按工作区/任务组织移动工作台和紧凑的底部配置入口；同时审视 `antigem/antigem` 的 `StepGroupPill.kt` 工具步骤摘要与会话展开状态、`theandroidlord/Android-Workspace` 的阶段内容组织。AndCode 使用原生 Compose 重新设计：宽屏固定 288dp 导航栏、手机 Modal drawer、顶栏只保留上下文标题，侧栏把新会话、项目、最近会话和次要入口分层。
- OpenAI 官方 [Introducing the Codex app](https://openai.com/index/introducing-the-codex-app/) 正文确认按项目组织独立 threads、任务切换保留上下文、会话内审查 Diff 的组织方式。正文存档为 `/workspace/research/andcode-design-0.9/codex-app.html`。采用项目/会话侧栏与聚焦工作区方向，未从非公开客户端提取素材或复制实现。

### 目标模式

- 目标作为私有 SharedPreferences 的会话级条目保存，键按项目 ID 与 task ID 隔离；未发送的新会话使用独立 draft 键，首次创建 task 时迁移至 task 键，关闭/调整目标清理旧步骤，删除会话或工作区同时清理对应目标/步骤偏好。
- 目标正文限制 800 UTF-16 字符并拒绝 NUL。应用用 `[AndCode target mode]` 独立系统上下文指示首次生成 3–7 个可验证检查项。专用 `update_goal_plan` 仅在主智能体目标模式启用，步骤 1–7 项，状态仅 pending/in_progress/completed/blocked，最多一项进行中；完成项必须提供非空证据。每项名称/证据分别限 120/400 字符，重复名称/未知字段拒绝，主密钥脱敏后才持久化。目标卡显示完成数，按需展开最多 180dp 的滚动检查项；运行时目标不可变，清除目标后恢复普通对话。
- 目标和已保存的步骤加入 `WorkbenchUi.projectSystem`、上下文 token 预算、压缩系统提示及每次 Agent system instructions，目标提示与 16000 字符用户提示词上限独立；额外工具定义纳入 Agent 请求预算。无目标时不添加目标工具或提示词。宿主回归检查保存/清除交互、目标绑定会话和策略文本预算。

### 字体与许可

- 官方仓库：[lxgw/LxgwWenKai-Lite](https://github.com/lxgw/LxgwWenKai-Lite/tree/99ff9e4f4507cbb64ca61588ad8dd89a5d3293e0)，固定提交 `99ff9e4f4507cbb64ca61588ad8dd89a5d3293e0`。选官方 `fonts/TTF/LXGWWenKaiLite-Regular.ttf`，上游大小 13,949,472 字节，SHA-256 `f799a538a3355877e597a0ae04050e897932c9ae7689eb9227c2953c5dd549ea`；字节保持原样放入 `res/font/`，没有自行子集化/修改。
- 字体项目说明其 Lite 包适合嵌入 APP；仅 Regular 单文件，Compose 使用系统字体合成粗体。少量较生僻字系统回退。完整 `OFL.txt` 随 APK 的 `assets/licenses/` 与源码包一并交付，包含 Klee 上游与保留字体名称声明；字体包哈希和许可证在 APK 核验脚本中校验。
- `Typography` 的 15 种 Material 3 文字样式统一使用文楷；代码 span/终端仍声明 `FontFamily.Monospace`，确保源代码辨识度。

### 配色

- 系统/浅色/深色主题选择保持原设置字段；新增独立的 0–3 macaron palette ID。四组 light/dark `ColorScheme` 共用固定状态语义，分别为豆蔻粉·粉蓝、晴空蓝·樱花粉、浅橙·浅粉、薄荷·奶油。
- 选项在设置页用 Material `OutlinedCard` 实时预览主/次/第三色，保存至 `palette` 偏好。测试校验每套浅/深文本、容器、surfaceVariant 和主控色 WCAG AA 对比度，白/黑背景叠加场景也校验；代码高亮和 Diff 颜色沿用独立语义色。

### 测试与非复制范围

- UI 测试覆盖新会话侧栏入口、项目/会话分区、目标卡编辑/关闭、空会话引导和配色选择。纯单元测试检查目标策略与字符边界、字体应用于全部 Material Typography，以及八套配色对比度。
- 上游截图与应用源码研究副本存放在 `/workspace/research/`，不放入 AndCode 安装包；字体文件与 OFL 许可按许可原样再分发并保留来源。AndCode UI 和目标模式实现均重新编写。

## 0.8.4：Android Antigravity 源码调研与环境日志

本次直接通过 GitHub API 固定提交，再读取原始源码，不以搜索摘要或 README 的宣传性描述代替实现核对。

### 阅读的仓库与源码

| 仓库 | 固定提交 | 根许可证 | 已阅读的关键实现 |
| --- | --- | --- | --- |
| [Antigravity for Android](https://github.com/werdio325-png/antigravity-android/tree/b315e3cf4627de66743ddb5d363a7d56b58d6ade) | `b315e3cf4627de66743ddb5d363a7d56b58d6ade` | Apache-2.0 | `app/src/main/java/com/agy/ui/splash/SplashController.java`、`LogExporter.java`、`runtime/EnvInstallScheduler.java`、`install/EnvInstaller.java` 与 `env/README.md` |
| [AntiGem](https://github.com/antigem/antigem/tree/ea23041c69041dc668739db76db0685b2a0608d1) | `ea23041c69041dc668739db76db0685b2a0608d1` | GPL-3.0 | `ui/settings/LocalToolsInstallDialog.kt`、`ui/onboarding/LinuxSetup.kt`、`ui/chat/StepGroupPill.kt`、`ui/components/ToolCallExpansionCache.kt` 与 `data/local/LocalInstallerState.kt`；路径前缀均为 `app/src/main/java/ai/antigem/` |
| [Android WorkSpace](https://github.com/theandroidlord/Android-Workspace/tree/4a6c02b873dd355475ad02a0b8b95261908defce) | `4a6c02b873dd355475ad02a0b8b95261908defce` | GPL-3.0 | `ui/setup/SetupScreen.kt`、`SetupViewModel.kt` 和 `ui/chat/ToolInspectionDrawer.kt`；路径前缀为 `app/src/main/java/com/androidworkspace/` |

### 得到的设计结论

1. **主界面显示可行动的状态，而非原始输出。** Antigravity 的 `SplashController` 把加载、临时重启和致命错误分成不同状态，错误提供重试，UI 就绪后幂等关闭覆盖层；日志通过独立 `LogExporter` 收集。
2. **安装步骤与细节分层。** Android WorkSpace 以 `SetupStage` 驱动阶段内容，下载时显示进度，完成时触发后续入口；AntiGem 把安装日志放进可展开、最大 150dp 的独立区域。AntiGem 的该处日志默认展开，不包含本次 AndCode 所需的结束自动收起，因此只借鉴有界明细，折叠行为按用户需求独立设计。
3. **工具活动优先摘要，细节保留可达性。** AntiGem 的 `StepGroupPill` 展示工具数量、运行状态和最新步骤，计时文字局部更新；展开状态按会话和工具标识管理。后续若优化 AndCode 的活动区，可借鉴稳定标识和会话隔离，保持现有正文/活动更新分离。
4. **工具链按用途扩展。** Antigravity 将 Bionic 工具层和核心运行桥分开准备，工具层失败不会阻塞核心启动；其核心代码注释仍区分 glibc core 与 Bionic 子进程环境，不能只凭 README 的“原生”描述推断所有工具均直接运行。本版继续保留 AndCode 的轻量 Shell/Python3、可选 Go/Android 套餐，不直接迁移执行后端。

### 本版落实

- 移除无条件显示的 6000 字符原始输出，改成默认收起的「查看下载与安装明细」。只有手动展开时才构造日志预览。
- 展开区域最大 200dp、独立滚动，预览按末尾 120 行/6000 UTF-16 字符双预算截断，避开代理对。
- 日志增量不改变展开选择；`busy` 进入或退出时重置为收起，覆盖准备完成、失败、取消和再次开始。失败摘要仍可见，命令退出错误不再附带整段日志。
- 本版实现和测试由 AndCode 独立编写，未复制上游源码、运行库或模型服务组件。调研副本与元数据位于 `/workspace/research/antigravity-android-2026-12-06/`，不打入 APK。

## 0.8.3：Markdown 表格、委派策略与后台网络

- 原解析器没有 Table 类型；本版独立实现表格块、列对齐、转义/代码内管道、行内格式及原生 Compose 单元格，完成态显示表格、流式保持纯文本。分页重复表头，按字符与文本节点预算拆行，超过 8 列或表头总长 800 字符时保留为有界文本。
- `ultra` 是应用模式，API 的 `reasoning_effort` / `reasoning.effort` 一律映射成 `max`。主任务在预算前注入幂等委派策略，有 `dispatch_subagents` 时才追加；子任务和摘要请求不注入，保留只读与不递归约束。
- 对比旧生产 bootstrap 清单，确认旧空间预留来自 Node/npm、双 JDK、C/C++ 和 QEMU 的整体安装。基础套餐现在仅 Shell/Python3 与基础文件工具；Go 和 Android/JDK/QEMU 显式可选，旧环境兼容保留。`tools/verify-minimal-runtime.py` 核验生产包清单、可选分支和默认选择。
- Android 官方 Doze / App Standby：`https://developer.android.google.cn/training/monitoring-device-state/doze-standby?hl=en`；Data Saver：`https://developer.android.google.cn/develop/connectivity/network-ops/data-saver?hl=en`。核对了 Doze 的网络暂停及流量节省授权机制，前台服务不等于电池/网络豁免。研究副本为 `/workspace/research/andcode-0.8.3/` 下 `doze.html`、`data-saver.html`。
- 官方 WifiManager：`https://developer.android.google.cn/reference/android/net/wifi/WifiManager?hl=en`；API34 起 HIGH_PERF 映射成 LOW_LATENCY，后者受亮屏/前台/连接接入点条件限制。兼容锁只记录 `wifiLockHeld`，不声称它解决 Android16 的 5G 或厂商后台限制。
- 请求代码确认旧长流继承 180 秒读超时和 200 秒总超时；改为无空闲读超时、30 分钟总上限，设置连接测试独立 60 秒。成功响应断流分类为 NETWORK 且不可重试，保留正文。错误阶段与网络布尔快照进入已有隐私过滤诊断，主动取消不报断网；设备具体断网成因与修复效果需升级后复测。

## 0.8.2：流式布局与原生 tombstone

- Android 官方 `ApplicationExitInfo` 实现与 `system/core/debuggerd/proto/tombstone.proto` 核对：API 30 提供退出分类与描述，Android 12 起原生崩溃的 `getTraceInputStream()` 返回 tombstone protobuf；追踪来自循环缓冲，可能为空。接口源码研究副本为 `/workspace/research/andcode-native-crash/ApplicationExitInfo.java` 与 `tombstone.proto`。
- 协议按原始字段读取：Tombstone 的 tid=6、signal_info=10、abort_message=14、causes=15、threads=16；threads 为 `map<uint32, Thread>`，不是直接 repeated Thread。只输出有界、经过过滤的信号、固定错误分类、线程与栈帧；不转存原始 protobuf、寄存器、内存、日志或 command_line。解析器独立实现，不引入完整 protobuf 运行库。
- 用户诊断已确认前台原生 SIGABRT（reason=5/status=6），不是 Java/Kotlin 未捕获异常。设备尚缺函数栈，不能把通用收尾加固或宿主 LEGACY 渲染通过写成这次原生崩溃已复现并修复。
- 代码审查定位到逐 token 全界面状态替换、Markdown 与长文本重布局，以及 IME 每帧尺寸阈值切换和 Scaffold/会话内容重复插入区。改为单回复 StateFlow、50 ms 合并、每秒检查点、有界分页、完成后后台 Markdown，以及固定栏尺寸和单处 IME 插入区。屏幕的原生 120 Hz 投票与文本合并周期分开。
- 新回归覆盖 tombstone map/异常输入/隐私/预算、正文流隔离与清理/检查点、分页字符内容与 UTF-16 代理对、3 万字符及 1.5 万硬换行实际布局，以及模拟 IME 多帧下的栏尺寸和单次位移。宿主不模拟 OnePlus GPU 驱动。

## 0.8.1：刷新率与生命周期诊断

- 使用当前 Android SDK API 签名和版本元数据核对：`WindowManager.LayoutParams.preferredDisplayModeId` 为 API 23+，`View.setRequestedFrameRate` 与 `Window.setFrameRateBoostOnTouchEnabled` 为 API 35+；本版分别通过老系统兼容分支和 API 35 封装调用。原生接口不引入持续重绘的计时器。
- 模式选择保持当前物理分辨率，兼容 119.88 / 120 Hz 等小数刷新率；活动窗口开始与恢复时申请，停止时撤回，使用 DisplayListener 处理屏幕能力变化。
- `ActivityManager.getHistoricalProcessExitReasons` / `ApplicationExitInfo` 在 API 30+ 提供系统退出分类。仅分析主进程记录，避免将 Ubuntu / 命令子进程的退出误当成应用闪退；不导出系统描述和原始追踪内容。
- 未捕获异常处理器先将有界的异常类型、调用栈和生命周期写入私有目录，再交回 Android 原处理器；不吞掉致命 UI 异常、不自动重启或重放模型请求。任务后台协程另设边界，将可恢复异常记录并结束服务。
- 新增真实 MainActivity + 应用级 Agent + 模拟 HTTP/SSE 的前后台测试，以及 API 28 / 35 的原生 Window / View 刷新率投票测试。宿主验证不能测量手机实际帧率，用户报告的那次退出仍需设备记录定位。

## 0.8.0：固定主目录、工作区管理与子智能体

- 工作区删除通过 Room 默认事务方法 `ProjectRecords.deleteWorkspace` 清理项目及其会话、活动、快照、草稿和补丁，再以不跟随符号链接的文件遍历清理私有副本；固定主目录保留。
- 子任务沿用 `Agent` 和现有两种模型 API，以 Kotlin 协程 `coroutineScope`、`async`、`Semaphore(2)` 和超时控制实现结构化并发。每轮最多 3 个子任务，子任务从独立空历史开始，并在工具定义和执行分支同时施加只读限制。
- 主目录、工作区选择和删除确认采用现有 Jetpack Compose / Material 3 组件。导航从底部三分栏改为紧凑顶部工具入口，主题前景/背景组合以自动化对比度测试校验。
- ARM64 宿主的新增仓储测试使用测试专用 `JdbcOpenHelperFactory` 适配 AndroidX SQLite 接口：实际调用生成的 Room DAO、事务及磁盘 SQLite；正式 APK 继续使用 Android SQLite。该桥位于测试源集，随源码包交付；正式 APK 使用 Android SQLite。
- 原生运行库、Ubuntu 来源及既有模型协议依赖沿用下列记录；本版代码与相应测试随源码包提供。

## 0.7.0：应用内运行环境

- Android 10 执行限制文档：`https://developer.android.google.cn/about/versions/10/behavior-changes-10?hl=en`；采用 APK native library 目录中的 PRoot/loader 启动，guest 程序由 loader 映射，不从应用可写目录直接 exec 宿主程序。
- 实际打包来源为 Termux 官方 PRoot 5.1.107.104、talloc2.5.0、libandroid-shmem0.7；Termux packages 固定提交 `f1a82df22a199347de0b505a9cfa1b664fa9b7a1`。对应源码、官方 .deb、构建配方和许可证随 `third_party/local-runtime/` 交付，SHA-256 见其 JSON。DT_NEEDED/SONAME 等长修补脚本随 tools/ 交付。
- Ubuntu Base 24.04.3 ARM64 来自 `https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/`，固定镜像 SHA-256：`7b2dced6dd56ad5e4a813fa25c8de307b655fdabc6ea9213175a92c48dabb048`。实际生产解压器已校验其 3413 条目和 ARM64 shell。
- Google SDK Command-line Tools12.0 使用 `commandlinetools-linux-11076708_latest.zip`，固定 SHA-256 `2d2d50857e4eb553af5a6dc3ad507a17adf43d115264b1afc116f95c92e5e258`；用户明确接受 SDK 许可后从 Google 下载。Android 官方仓库 XML 核对 API35 和 Build Tools36.1.0。
- 阅读 DroidNative 的 PRoot/nativeLibraryDir 说明用于机制核对，未复制其应用代码；未复制 RikkaHub AGPL 应用代码。应用内执行管理、安装器、审批/状态和导出为 AndCode 独立实现。
- 宿主已经运行在 PRoot 中，嵌套 PRoot 返回182；本版报告把真实镜像解压、宿主 Android 自检与手机 PRoot/首次安装验收分别记录，不将前两者写成设备验证。

## 0.6.0：有限重试、候选执行和后台任务

- Magpie：`yetone/magpie`，固定提交 `71bb8081798acad6ca2d34c7002638e24290b78f`，MIT。阅读 `retry_after_cap.go`、`retry_test.go`、`rate_backoff_test.go`，借鉴按失败次数退避、尊重更长 Retry-After、长期额度冷却交回处理，以及 `X-Should-Retry: false`。AndCode 使用独立 Kotlin 有限重试实现，未复制 Go 代码；额外关闭 OkHttp 自带的隐式重试，防止 503/Retry-After:0 绕开显式次数与等待记录。
- Harness：`deepseek-ai/deepseek-harness` 固定提交 `da0d9842537f4ce472691d53ad9467eaa5a0b0a8`（MIT），参考工具、执行状态和客户端解耦的架构方向。AndCode 的 JSON/ZIP 配对协议及 Python 运行端为自有实现。
- RikkaHub 运行空间：参考 `8dd1d582419857d843b854947981d0a1707e77d8` 中的本地 PRoot、SSH 和后台命令接口，确认执行后端与手机交互分离的必要性。该仓库为 AGPL-3.0，本版没有复制其执行代码或打包其 Rootfs。早期会话参考提交见下文历史记录。
- Android 前台服务官方文档：`https://developer.android.google.cn/develop/background-work/services/fgs/service-types?hl=zh-cn`。读取正文核对 `specialUse`、`FOREGROUND_SERVICE_SPECIAL_USE`、`FOREGROUND_SERVICE_TYPE_SPECIAL_USE` 和 `android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE`；本地存档 `/workspace/research/andcode-references/android-fgs/service-types.html`。本版通过原生 Manifest、Service、通知、WakeLock 和应用级任务 scope 实现，悬浮窗只作为控制面板。
- 本地 ARM64 宿主完成测试，不连接 ADB。运行端目录不是强 OS 沙箱；执行账号的文件/网络/系统权限需由专用用户或容器限制。应用内说明明确了每次命令上传、执行和副作用范围。

## Android 存储授权与只读浏览（0.5.0）

- 官方资料：[Android Developers《管理存储设备上的所有文件》](https://developer.android.google.cn/training/data-storage/manage-all-files?hl=zh-cn)。核对了 `MANAGE_EXTERNAL_STORAGE` 声明、授权设置 Intent、`Environment.isExternalStorageManager()`、共享存储/SD/OTG 范围、其他应用专用目录限制，以及 SAF 不因该权限自动扩大访问范围。
- Android 的「所有文件访问权」授予共享存储读写能力。AndCode 对手机文件仅暴露列表、分页读取与检索；实际编辑和补丁要求另行指定目录，始终操作应用私有副本。权限机制与应用内部只读边界分别实现和测试。
- API 30+ 通过 `StorageManager.storageVolumes` 和 `StorageVolume.getDirectory()` 枚举已挂载卷；API 26–29 使用运行时读取权限，直接浏览主存储。应用提供 SAF 单目录回退，不通过 ADB 授权。
- 本机 SDK 的 `platforms/android-37.2/android-stubs-src.jar` 已用于核对 `Environment`、`Settings` 和 `StorageVolume` API。官方页面正文存档在 `/workspace/research/andcode-references/android-storage/manage-all-files.zh.txt`；下载 HTML 的 SHA-256 为 `16e9be7f1a277b9620c4887d084b997e26c3b8cf1899b05f87c0bd7a43fb2c88`，研究副本不随应用分发。
- 手机搜索的匹配等级、源码/缓存权重、本轮引用精确授权，以及 272000 默认窗口和提示词编辑器，均为 AndCode 自有实现；相应回归见本版 `TEST_REPORT.md`。

## TRAE：文件引用与会话切换（0.4.0）

- [TRAE 官方《Mastering Context in TRAE》](https://www.trae.ai/blog/product_thought_0609)，Amber Shen，2025-06-09。`#File` 示例说明选择具体文件、展示目录以区分同名文件；[中文文件引用文档](https://docs.trae.cn/ide_number-sign.md) 描述了按关键词查找和显示目录。AndCode 输入栏的 **＋** 打开当前项目文件列表，优先显示当前打开的文件。点「完成」只更新引用；按发送时再读取所选文件的有界片段，沿用原有 workspace 安全检查。
- [TRAE 官方《对话》](https://docs.trae.cn/ide_chat)，参阅「管理多个侧边对话」：切换时草稿独立，关闭当前项后切到相邻项。AndCode 把这两条原则用于普通项目会话：草稿和文件引用按项目、会话分别保存；删除当前会话后优先选择列表下一项，没有则选上一项。
- **删除和撤销分开**：AndCode 的删除确认只作用于聊天数据。项目补丁与工作区文件保持原状，用户从「变更」单独决定如何处理。

## Claude Code Desktop 与 Codex App（0.3.0）

| 一手资料 | 核对内容 | AndCode 中的行为 |
| --- | --- | --- |
| [Claude Code Desktop · Switch view modes](https://code.claude.com/docs/en/desktop#switch-view-modes) | Normal 模式将工具收成摘要，保留正文；Verbose 展示逐步记录。 | 默认显示紧凑摘要，按需展开某步的输出。最终答复不折叠。 |
| [Claude Code Desktop · Check usage](https://code.claude.com/docs/en/desktop#check-usage) | 会话内查看上下文用量，文档描述了不同布局中的用量入口。 | 在手机输入栏模型旁显示“上下文 %”；首条消息发送前就能改窗口。 |
| [OpenAI · Introducing the Codex app](https://openai.com/index/introducing-the-codex-app/)（2026-02-02） | 以项目组织线程，可在会话中审查变更。 | 会话记录和文件审批独立；点会话中的文件直接打开对应 Diff。 |
| [Codex app-server `protocol/common.rs`](https://github.com/openai/codex/blob/3ce8141ab3590a1afb0e5845e2e1e90647f36910/codex-rs/app-server-protocol/src/protocol/common.rs) | `turn/started`、`turn/completed`、`item/started`、`item/completed`、`item/agentMessage/delta` 区分轮次、步骤与文本。 | 每个工具项有终态；展开状态绑定到该组当前阶段，完成、停止或切换下一步时失效。 |
| [Codex `config.schema.json`](https://github.com/openai/codex/blob/3ce8141ab3590a1afb0e5845e2e1e90647f36910/codex-rs/core/config.schema.json) | `model_context_window`（模型窗口）与 `model_auto_compact_token_limit`（触发阈值）是不同配置。 | 分别设置容量与压缩阈值；会话覆盖、连接默认、全局默认依次生效。 |

Claude 来源是官方桌面文档；Codex 的产品页说明 GUI，Rust 源码说明协议和配置。早期版本曾在输入栏提供上下文编辑；0.9.2 起上下文容量和自动压缩集中由「设置 → 上下文」编辑，输入栏仅显示用量。

## RikkaHub

```text
https://github.com/rikkahub/rikkahub
commit: 496c6311d395fefb21458535071ced6bbb694d2e
```

已阅读 `Conversation.kt`、`ConversationRepository.kt`、`CompressPrompt.kt`、`CompressContextDialog.kt` 及 `CompressionSummaryTest.kt`。

采用的设计原则：以持久会话而非单次请求保存历史；压缩产生可继续工作的结构化摘要；用户可手动触发并优先保留最近消息；压缩阶段禁止执行工具；只有有效摘要才能替换上下文。

本项目另外实现了可配置百分比触发、完整工具组保留、分块摘要请求、压缩前历史快照与上下文的事务提交，以及停止后的未完成调用修复。

## Claude Code 的 Rust 重写候选：Claw Code

用户没有指定仓库地址，本次选择以下可核对源码的候选，不将其当作 Anthropic 官方实现。

```text
https://github.com/StartripAI/claw_code
commit: e78f1d9dc076ef487470d611223610f805a18d2a
```

已阅读 `crates/runtime/src/lib.rs` 中的 `SessionState`、`clear_session` 和 `compact_session`，以及 `src/tools/FileReadTool/mod.rs`。

参考了会话持久化、显式新会话和读取工具的 offset/limit 接口。该提交的 `compact_session` 实际只保留尾部消息，并以“移除了多少条”写一条记录；读取工具也先全量读文件。它们不能解决本次的大文件和上下文信息保留要求，因此没有照搬：AndCode 使用真实模型摘要，以及固定缓冲区的流式检索与分页读取。

## 0.2.1 目录故障核对

本次直接反编译检查 Gradle 缓存中的 AndroidX `documentfile:1.0.1`：`TreeDocumentFile.listFiles()` 捕获目录查询异常，记录 `Failed query` 后返回已收集的条目数组；异常发生在第一条记录之前时，调用方收到空数组。旧导入器没有区分这种情况和真实空目录。

修复后直接使用 `DocumentsContract` / `ContentResolver.query` 枚举系统目录，把 null 游标、权限错误和子目录失败向上报告，并拒绝登记普通源码的 0 文件导入；0.5.0 的显式工作目录选择单独支持真正空目录。核心导入流程通过可注入目录源覆盖这些故障。另对本地 `File.listFiles()` 返回 null 的情况做了故障注入，验证其不再被转成空列表。

## 本地参考源码

研究副本在 `/workspace/research/andcode-references/`，不随应用打包。仓库 tree.json 记录了核对提交；应用交付源码包含自己的实现、本参考记录，以及 0.7.0 实际打包原生组件的对应源码与许可；研究用应用仓库不随包分发。
