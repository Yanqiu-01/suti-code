#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:-$ROOT/app/build/outputs/apk/debug/app-debug.apk}"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK" && -f "$ROOT/local.properties" ]]; then
 SDK="$(sed -n 's/^sdk.dir=//p' "$ROOT/local.properties" | head -1)"
fi
: "${SDK:?请设置 ANDROID_HOME 或 local.properties}"
java -jar "$SDK/build-tools/36.1.0/lib/apksigner.jar" verify --verbose "$APK"
if [[ "$(uname -m)" == "aarch64" ]]; then
 AAPT="$ROOT/tools/aapt2"
 "$AAPT" dump badging "$APK"
 qemu-x86_64 "$SDK/build-tools/36.1.0/zipalign" -c -P 16 4 "$APK"
else
 AAPT="$SDK/build-tools/36.1.0/aapt2"
 "$AAPT" dump badging "$APK"
 "$SDK/build-tools/36.1.0/zipalign" -c -P 16 4 "$APK"
fi
badging="$("$AAPT" dump badging "$APK")"
version=$(awk -F'"' '/^[[:space:]]*versionName = /{print $2;exit}' "$ROOT/app/build.gradle.kts")
code=$(awk '/^[[:space:]]*versionCode = /{print $3;exit}' "$ROOT/app/build.gradle.kts")
[[ -n "$version" && "$code" =~ ^[0-9]+$ ]]
grep -Fq "name='dev.andcode.workbench' versionCode='$code' versionName='$version'" <<<"$badging"
if grep -Fq 'application-debuggable' <<<"$badging"; then
 echo '交付 APK 仍启用了应用调试' >&2; exit 1
fi
manifest="$($AAPT dump xmltree "$APK" --file AndroidManifest.xml)"
if grep -Eq ':(debuggable|jniDebuggable)(\([^)]*\))?=(true|0xffffffff)' <<<"$manifest"; then
 echo '交付 APK 仍含调试标记' >&2; exit 1
fi
if grep -Fq '"androidx.activity.ComponentActivity"' <<<"$manifest"; then
 echo '测试宿主被错误合并进交付清单' >&2; exit 1
fi
for permission in android.permission.MANAGE_EXTERNAL_STORAGE android.permission.READ_EXTERNAL_STORAGE android.permission.FOREGROUND_SERVICE android.permission.FOREGROUND_SERVICE_SPECIAL_USE android.permission.WAKE_LOCK android.permission.ACCESS_NETWORK_STATE android.permission.ACCESS_WIFI_STATE android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS android.permission.POST_NOTIFICATIONS android.permission.SYSTEM_ALERT_WINDOW; do
 grep -Fq "\"$permission\"" <<<"$manifest" || { echo "缺少存储权限: $permission" >&2; exit 1; }
done
grep -Fq 'TaskService' <<<"$manifest"
grep -Fq 'android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE' <<<"$manifest"
echo '前台任务服务、specialUse 子类型与后台/悬浮权限已打包'
python3 "$ROOT/tools/test-dex-strings.py"
PYTHONPATH="$ROOT/tools${PYTHONPATH:+:$PYTHONPATH}" python3 - "$APK" "$ROOT" "$AAPT" <<'PY'
import sys, zipfile, re, subprocess
from pathlib import Path
from dex_strings import read_dex_strings
path=Path(sys.argv[1]); root=Path(sys.argv[2]); aapt=Path(sys.argv[3])
resource_dump=subprocess.check_output([str(aapt), 'dump', 'resources', str(path)], text=True)
def resource_file(resource_type, name):
    pattern=rf"(?m)^\s+resource 0x[0-9a-f]+ {re.escape(resource_type+'/'+name)}\n\s+\(\) \(file\) (\S+)"
    match=re.search(pattern, resource_dump)
    assert match, f'APK 缺少资源映射: {resource_type}/{name}'
    return match.group(1)
with zipfile.ZipFile(path) as archive:
    assert archive.testzip() is None, 'APK ZIP CRC 校验失败'
    names=archive.namelist()
    for name in ['AndroidManifest.xml','resources.arsc','classes.dex']:
        assert name in names, f'缺少 {name}'
    dex_files=[archive.read(n) for n in names if n.startswith('classes') and n.endswith('.dex')]
    dex=b''.join(dex_files)
    dex_strings=frozenset().union(*(read_dex_strings(data) for data in dex_files))
    for lib in (root/'app/src/main/jniLibs/arm64-v8a').glob('*.so'):
        assert archive.read('lib/arm64-v8a/'+lib.name)==lib.read_bytes(), f'运行库与源文件不一致: {lib.name}'
    for license in ('BouncyCastle.txt','PdfBox-Android.txt'):
        assert archive.read('assets/licenses/'+license), f'APK 缺少文档组件许可: {license}'
    font_entry=resource_file('font', 'lxgw_wenkai_lite_regular')
    assert font_entry in names, 'APK 缺少霞鹜文楷字体'
    assert archive.read(font_entry)==(root/'app/src/main/res/font/lxgw_wenkai_lite_regular.ttf').read_bytes(), '内置字体资源不符'
    assert archive.read('assets/licenses/LXGW-WenKai-Lite-OFL.txt')==(root/'app/src/main/assets/licenses/LXGW-WenKai-Lite-OFL.txt').read_bytes(), 'APK 字体许可证与源码不符'
    assert archive.read('assets/licenses/jsoup-MIT.txt')==(root/'app/src/main/assets/licenses/jsoup-MIT.txt').read_bytes(), 'APK jsoup MIT 许可证与源码不符'
    assert b'Ldev/andcode/core/WebSearchClient;' in dex and b'web_search' in dex and b'web_open' in dex, 'APK 缺少内置网页检索工具'
    assert archive.read('assets/licenses/font-sources.json')==(root/'app/src/main/assets/licenses/font-sources.json').read_bytes(), 'APK 字体来源记录与源码不符'
    for script in ('bootstrap.sh','go-tools.sh','android-sdk.sh','android-check.sh'):
        assert archive.read('assets/runtime/'+script)==(root/'app/src/main/assets/runtime'/script).read_bytes(), f'APK 脚本与源码不一致: {script}'
    licenses=['GPL-3.txt' ,'PRoot-GPL-2.txt','libandroid-shmem-BSD.txt','talloc-LGPL-3.txt']
    for license in licenses:
        member='assets/runtime/licenses/'+license
        assert member in names and archive.read(member), f'APK 缺少运行库许可: {license}'
    backup_entry=resource_file('xml', 'data_extraction_rules')
    assert backup_entry in names, 'APK 缺少备份排除规则'
    backup_dump=subprocess.check_output([str(aapt), 'dump', 'xmltree', str(path), '--file', backup_entry], text=True)
    assert 'E: cloud-backup ' in backup_dump and 'E: device-transfer ' in backup_dump, 'APK 备份排除规则不完整'
    assert backup_dump.count('E: exclude ')==18, 'APK 备份排除项不完整'
    for domain in ('root', 'file', 'database', 'sharedpref', 'external', 'device_root', 'device_file', 'device_database', 'device_sharedpref'):
        assert backup_dump.count(f'domain="{domain}"')==2, f'APK 备份排除范围缺失: {domain}'
    classes=['dev/andcode/workbench/data/PendingPatchWorkflow','dev/andcode/core/HttpTransportKt','dev/andcode/workbench/TaskService','dev/andcode/workbench/TaskRuntime','dev/andcode/workbench/RunnerSettings','dev/andcode/workbench/ExecutionSettingsKt','dev/andcode/core/RunnerClient','dev/andcode/core/RetryPolicy','dev/andcode/core/CandidateArchive','dev/andcode/workbench/MainActivity','dev/andcode/workbench/WorkbenchApplication',
             'dev/andcode/workbench/data/WorkbenchDatabase_Impl','dev/andcode/workbench/data/Store_Impl',
             'dev/andcode/workbench/security/SecretVault','dev/andcode/core/ApiClient','dev/andcode/core/Agent',
             'dev/andcode/core/ContextCompactor','dev/andcode/core/StreamingTextKt',
             'dev/andcode/core/WorkspaceListing','dev/andcode/core/ProjectImporter','dev/andcode/core/EmptyCopyRecovery',
             'dev/andcode/workbench/data/WorkbenchMigrations','dev/andcode/workbench/data/Rows$ContextSnapshot',
             'dev/andcode/workbench/TranscriptItem$Activity','dev/andcode/workbench/ActivityRowKt',
             'dev/andcode/workbench/ContextSettingsKt','dev/andcode/workbench/WindowSettingsKt','dev/andcode/workbench/ThreadActions',
             'dev/andcode/workbench/data/ThreadRecords','dev/andcode/workbench/data/Rows$ComposerDraft','dev/andcode/workbench/ComposerDrafts',
             'dev/andcode/workbench/ConversationHistoryViewKt','dev/andcode/workbench/ReferencePickerKt','dev/andcode/core/ReferenceBundle','dev/andcode/workbench/MacaronPalette','dev/andcode/core/DeviceLibrary','dev/andcode/core/DeviceRef',
             'dev/andcode/core/FileRelevance','dev/andcode/core/SystemInstructions','dev/andcode/core/ModelCatalog','dev/andcode/core/ReasoningEffort','dev/andcode/core/WorkspaceSource','dev/andcode/workbench/SystemPromptPaneKt',
             'dev/andcode/workbench/PhoneLibraryPaneKt','dev/andcode/workbench/platform/PhoneStorage','dev/andcode/workbench/data/DirectoryScope','dev/andcode/workbench/data/ProjectRecords','dev/andcode/workbench/WorkspacePickerKt','dev/andcode/workbench/HighRefreshController','dev/andcode/workbench/RefreshRatePolicy','dev/andcode/workbench/AppDiagnostics','dev/andcode/workbench/DiagnosticsStore','dev/andcode/workbench/DiagnosticsPaneKt','dev/andcode/workbench/TombstoneSummary','dev/andcode/workbench/NativeCrashText','dev/andcode/workbench/ReplyStreams','dev/andcode/workbench/PagedMessageTextKt','dev/andcode/workbench/MessagePagesKt','dev/andcode/core/ReplyPreview','dev/andcode/workbench/MarkdownTableKt','dev/andcode/workbench/MarkdownBlock$Table','dev/andcode/workbench/BackgroundNetworkState','dev/andcode/workbench/TaskNetworkLease','dev/andcode/workbench/EnvironmentLogKt','dev/andcode/workbench/NavigationSidebarKt','dev/andcode/workbench/TargetMode','dev/andcode/core/GoalPlan','dev/andcode/core/GoalStep','dev/andcode/workbench/WorkbenchTypographyKt','dev/andcode/workbench/MacaronPaletteKt','dev/andcode/workbench/WorkbenchCommands','dev/andcode/workbench/RewindPaneKt','dev/andcode/workbench/InterfaceFonts','dev/andcode/workbench/InterfaceFontSettingsKt','dev/andcode/workbench/ConversationBranchesKt']
    classes+=['dev/andcode/core/DocumentText','dev/andcode/core/TaskStopSignal','dev/andcode/workbench/PdfDocumentsKt','dev/andcode/workbench/ReviewNotes']
    for cls in classes:
        assert ('L'+cls+';').encode() in dex_strings, f'DEX 缺少 {cls}'
    for command in (b'/compact',b'/context',b'/goal',b'/rewind',b'/fork',b'/new',b'/export',b'/help'):
        assert command in dex_strings, f'APK 缺少完整命令字符串 {command}'
    for removed in (b'/prompt',b'/settings',b'/history',b'/files',b'/changes',b'/browse'):
        assert removed not in dex_strings, f'APK 仍包含已移除的完整命令字符串：{removed}'
    for removed_description in ('整理较早的对话，保留当前工作脉络','设定目标，让 AI 拆解并推进步骤','选择一条旧消息之前，创建新分支','复制当前上下文，原会话保留','在当前项目开始一段新对话','导出当前项目 ZIP','显示所有可用命令'):
        assert removed_description.encode('utf-8') not in dex_strings, f'APK 仍包含命令副标题：{removed_description}'
    print('DEX 完整字符串核验通过：八项工作命令齐全，配置/导航命令与命令副标题已移除')
    for marker in (b'abortMessage',b'systemDescription',b' framesOmitted=',b'threadsOmitted=',b'summaryTruncated=true\n'):
        assert marker in dex_strings, f'APK 缺少完整原生诊断标记: {marker}'
    assert b'Landroidx/compose/ui/tooling/inspection/LayoutInspectorTree;' not in dex_strings, '交付 APK 仍含 Compose 布局检查工具'
    assert b'update_goal_plan' in dex, 'APK 缺少目标步骤工具'
    assert b'[AndCode target mode]' in dex, 'APK 缺少目标模式策略'
    assert b'[AndCode ultra delegation policy]' in dex, 'APK 缺少 ultra 委派策略'
    assert b'dispatch_subagents' in dex and b'andcode-home' in dex, 'APK 缺少子任务或默认主目录实现'
    assert all(symbol in dex for symbol in (b'setRequestedFrameRate',b'preferredDisplayModeId',b'getHistoricalProcessExitReasons',b'getTraceInputStream',b'getDescription')), 'APK 缺少高刷或退出诊断原生接口'
    for test_cls in [b'Ldev/andcode/core/AgentIntegrationTest;',b'Ldev/andcode/workbench/WorkbenchComposeTest;',b'Lorg/robolectric/RobolectricTestRunner;',b'Lorg/sqlite/JDBC;',b'Ldev/andcode/workbench/data/ConversationDeletionTest;',b'Ldev/andcode/core/DeviceLibraryTest;',b'Ldev/andcode/core/FileRelevanceTest;',b'Ldev/andcode/workbench/DirectoryAndDefaultsTest;',b'Ldev/andcode/workbench/JdbcOpenHelperFactory;',b'Ldev/andcode/core/SubagentTest;',b'Ldev/andcode/workbench/TaskLifecycleTest;',b'Ldev/andcode/workbench/HighRefreshTest;',b'Ldev/andcode/workbench/DiagnosticsHostTest;',b'Ldev/andcode/workbench/ReturningApplication;',b'Ldev/andcode/workbench/RenderingStressTest;',b'Ldev/andcode/workbench/TombstoneSummaryTest;',b'Ldev/andcode/workbench/ReplyStreamsTest;',b'Ldev/andcode/workbench/MessagePagesTest;',b'Ldev/andcode/core/ReplyPreviewTest;',b'Ldev/andcode/core/StreamingTimeoutTest;',b'Ldev/andcode/workbench/MarkdownTableTest;',b'Ldev/andcode/workbench/BackgroundNetworkStateTest;',b'Ldev/andcode/workbench/EnvironmentLogTest;',b'Ldev/andcode/workbench/TargetModeTest;',b'Ldev/andcode/core/GoalPlanTest;']:
        assert test_cls not in dex, '测试类被错误打入 APK'
    print('ZIP CRC、清单、资源、启动入口、Room 实现、安全层、模型目录、SAF 来源、API 与 Agent 类核验通过')
    print('APK 中运行库与源码一致；全部第三方许可证已打包')
    print('DEX 文件数:',sum(n.startswith('classes') and n.endswith('.dex') for n in names))
    print('打包 ABI:',', '.join(sorted({n.split('/')[1] for n in names if n.startswith('lib/')})))
print('APK 字节数:',path.stat().st_size)
PY
