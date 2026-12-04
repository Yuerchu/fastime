package cn.yuxiaoqiu.fastime.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.yuxiaoqiu.fastime.BuildConfig
import cn.yuxiaoqiu.fastime.data.AppearancePrefs
import cn.yuxiaoqiu.fastime.data.DictInfoDto
import cn.yuxiaoqiu.fastime.data.FastImeRepository
import cn.yuxiaoqiu.fastime.data.HintsStatusDto
import cn.yuxiaoqiu.fastime.data.HostConfigDto
import cn.yuxiaoqiu.fastime.data.KeyboardPalette
import cn.yuxiaoqiu.fastime.data.LearnedSummaryDto
import cn.yuxiaoqiu.fastime.data.SystemImeState
import cn.yuxiaoqiu.fastime.data.ThemeMode
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuBadge
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuBadgeTone
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuButton
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuButtonSize
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuButtonVariant
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuDivider
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuSegmentedControl
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuSettingsGroup
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuSettingsRow
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuSwitch
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuTabbar
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuTray
import cn.yuxiaoqiu.yuerchu.ui.theme.YuerchuSpace
import cn.yuxiaoqiu.yuerchu.ui.theme.YuerchuTheme
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.launch

private enum class SettingsTab(val label: String) {
    HOME("首页"),
    DICTS("词库"),
    INPUT("输入"),
    DATA("数据"),
}

private enum class PlaygroundKind(val label: String, val keyboardType: KeyboardType) {
    TEXT("普通文本", KeyboardType.Text),
    NUMBER("数字键盘", KeyboardType.Number),
    EMAIL("英文邮箱", KeyboardType.Email),
}

@Composable
fun FastImeSettingsApp() {
    val context = LocalContext.current
    val repo = remember(context) { FastImeRepository(context.applicationContext) }
    val scope = rememberCoroutineScope()

    var tab by remember { mutableStateOf(SettingsTab.HOME) }
    var appearance by remember { mutableStateOf(AppearancePrefs()) }
    var config by remember { mutableStateOf(HostConfigDto()) }
    var dicts by remember { mutableStateOf<List<DictInfoDto>>(emptyList()) }
    var learned by remember { mutableStateOf(LearnedSummaryDto()) }
    var hints by remember { mutableStateOf(HintsStatusDto()) }
    var imeState by remember { mutableStateOf(repo.querySystemImeState()) }
    var statusBanner by remember { mutableStateOf<Pair<String, YuerchuBadgeTone>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var learnBusy by remember { mutableStateOf(false) }
    var learnedQuery by remember { mutableStateOf("") }

    fun reloadAll() {
        scope.launch {
            imeState = repo.querySystemImeState()
            runCatching { repo.loadAppearance() }.onSuccess { appearance = it }
            runCatching { repo.loadConfig() }.onSuccess { config = it }
            runCatching { repo.listDicts() }.onSuccess { dicts = it }
            runCatching { repo.listLearned(learnedQuery.ifBlank { null }) }.onSuccess { learned = it }
            runCatching { repo.hintsStatus() }.onSuccess { hints = it }
        }
    }

    LaunchedEffect(Unit) { reloadAll() }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                imeState = repo.querySystemImeState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val dictImportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            statusBanner = "正在导入词库..." to YuerchuBadgeTone.Accent
            runCatching { repo.importFromUri(uri) }
                .onSuccess { summary ->
                    val toneTag = if (summary.toned) "带声调" else "无调"
                    statusBanner = "已导入 ${summary.name}（${formatCount(summary.entries)} 词，$toneTag）" to YuerchuBadgeTone.Success
                    dicts = repo.listDicts()
                }
                .onFailure { err ->
                    statusBanner = "词库导入失败：${err.message ?: err}" to YuerchuBadgeTone.Danger
                }
            busy = false
        }
    }

    fun runLearnImport(uri: android.net.Uri, replace: Boolean) {
        scope.launch {
            learnBusy = true
            statusBanner = (if (replace) "正在导入并覆盖学习词库..." else "正在从备份合并学习词条...") to YuerchuBadgeTone.Accent
            runCatching { repo.importLearnFromUri(uri, replace = replace) }
                .onSuccess { summary ->
                    val mode = if (replace) "已覆盖导入" else "已合并导入"
                    statusBanner = "$mode ${summary.words} 条造词 / ${summary.weights} 条权重 / ${summary.choices} 条偏好" to YuerchuBadgeTone.Success
                    learned = repo.listLearned(learnedQuery.ifBlank { null })
                }
                .onFailure { err ->
                    statusBanner = "学习记录导入失败：${err.message ?: err}" to YuerchuBadgeTone.Danger
                }
            learnBusy = false
        }
    }

    val learnMergePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runLearnImport(uri, replace = false)
    }

    val learnReplacePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runLearnImport(uri, replace = true)
    }

    val learnExportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            learnBusy = true
            statusBanner = "正在导出学习词库备份..." to YuerchuBadgeTone.Accent
            runCatching { repo.exportLearnZipToUri(uri) }
                .onSuccess { summary ->
                    statusBanner = "已导出 ${summary.words} 条造词 / ${summary.weights} 条权重（Meridian 兼容格式）" to YuerchuBadgeTone.Success
                }
                .onFailure { err ->
                    statusBanner = "导出失败：${err.message ?: err}" to YuerchuBadgeTone.Danger
                }
            learnBusy = false
        }
    }

    fun updateConfig(transform: (HostConfigDto) -> HostConfigDto) {
        val next = transform(config)
        config = next
        scope.launch {
            runCatching { repo.saveConfig(next) }
                .onSuccess { config = it }
                .onFailure { statusBanner = "保存设置失败：${it.message}" to YuerchuBadgeTone.Danger }
        }
    }

    fun updateAppearance(transform: (AppearancePrefs) -> AppearancePrefs) {
        val next = transform(appearance)
        appearance = next
        scope.launch { repo.saveAppearance(next) }
    }

    val systemDark = isSystemInDarkTheme()
    val dark = when (appearance.themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    YuerchuTheme(darkTheme = dark, reducedMotion = appearance.reducedMotion) {
        val c = YuerchuTheme.colors
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = c.background,
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(c.background)
                        .statusBarsPadding(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = YuerchuSpace.s4, vertical = YuerchuSpace.s3),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "FastIME",
                                style = YuerchuTheme.typography.title2,
                                color = c.text,
                            )
                            Text(
                                text = "零拷贝原生 Rust 输入法",
                                style = YuerchuTheme.typography.caption,
                                color = c.textSecondary,
                            )
                        }
                        YuerchuBadge(text = "v${BuildConfig.VERSION_NAME}", tone = YuerchuBadgeTone.Info)
                    }
                    statusBanner?.let { (msg, tone) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = YuerchuSpace.s4, end = YuerchuSpace.s4, bottom = YuerchuSpace.s3),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            YuerchuBadge(
                                text = msg,
                                tone = tone,
                                dot = true,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                text = "关闭",
                                style = YuerchuTheme.typography.caption,
                                color = c.textSecondary,
                                modifier = Modifier
                                    .clickable { statusBanner = null }
                                    .padding(horizontal = YuerchuSpace.s2, vertical = YuerchuSpace.s1),
                            )
                        }
                    }
                    YuerchuDivider()
                }
            },
            bottomBar = {
                YuerchuTabbar(
                    items = SettingsTab.entries,
                    selected = tab,
                    onSelect = { tab = it },
                    label = { it.label },
                    icon = { item, _, tint -> TabIcon(item, tint) },
                )
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when (tab) {
                    SettingsTab.HOME -> HomeTab(
                        context = context,
                        imeState = imeState,
                        config = config,
                        dicts = dicts,
                        learned = learned,
                        onOpenImport = { tab = SettingsTab.DICTS },
                    )
                    SettingsTab.DICTS -> DictsTab(
                        dicts = dicts,
                        busy = busy,
                        onPickFile = { dictImportPicker.launch(arrayOf("*/*")) },
                        onToggle = { file, enabled ->
                            scope.launch {
                                repo.setDictEnabled(file, enabled)
                                dicts = repo.listDicts()
                            }
                        },
                        onMove = { file, delta ->
                            scope.launch {
                                repo.moveDict(file, delta)
                                dicts = repo.listDicts()
                            }
                        },
                        onRemove = { file ->
                            scope.launch {
                                repo.removeDict(file)
                                dicts = repo.listDicts()
                                statusBanner = "已移除词库 $file" to YuerchuBadgeTone.Info
                            }
                        },
                    )
                    SettingsTab.INPUT -> InputTab(
                        config = config,
                        onUpdate = ::updateConfig,
                    )
                    SettingsTab.DATA -> DataTab(
                        appearance = appearance,
                        learned = learned,
                        learnedQuery = learnedQuery,
                        learnBusy = learnBusy,
                        hints = hints,
                        onUpdateAppearance = ::updateAppearance,
                        onQueryChange = { q ->
                            learnedQuery = q
                            scope.launch { learned = repo.listLearned(q.ifBlank { null }) }
                        },
                        onImportLearnMerge = { learnMergePicker.launch(arrayOf("*/*")) },
                        onImportLearnReplace = { learnReplacePicker.launch(arrayOf("*/*")) },
                        onExportLearn = { learnExportPicker.launch("fastime-learn.zip") },
                        onForgetWord = { word ->
                            scope.launch {
                                repo.forgetWord(word)
                                statusBanner = "已请求遗忘「$word」，下次调起键盘生效" to YuerchuBadgeTone.Info
                            }
                        },
                        onForgetAll = {
                            scope.launch {
                                repo.forgetAll()
                                statusBanner = "已请求清空全部个人学习记录，下次调起键盘生效" to YuerchuBadgeTone.Warning
                            }
                        },
                        onClearHints = {
                            scope.launch {
                                repo.clearHints()
                                hints = repo.hintsStatus()
                                statusBanner = "已清空上下文提示" to YuerchuBadgeTone.Info
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeTab(
    context: Context,
    imeState: SystemImeState,
    config: HostConfigDto,
    dicts: List<DictInfoDto>,
    learned: LearnedSummaryDto,
    onOpenImport: () -> Unit,
) {
    var playgroundKind by remember { mutableStateOf(PlaygroundKind.TEXT) }
    var playgroundText by remember { mutableStateOf("") }
    val c = YuerchuTheme.colors
    val enabledDicts = dicts.filter { it.enabled }
    val totalEntries = enabledDicts.sumOf { it.entries }
    val hasToned = enabledDicts.any { it.toned }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(YuerchuSpace.s4),
        verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s6),
    ) {
        item {
            val (statusLabel, statusTone) = when {
                imeState.selected -> "当前使用中" to YuerchuBadgeTone.Success
                imeState.enabled -> "已启用" to YuerchuBadgeTone.Accent
                else -> "未启用" to YuerchuBadgeTone.Warning
            }
            YuerchuTray(
                heading = "系统输入法",
                actions = {
                    YuerchuBadge(text = statusLabel, tone = statusTone, dot = true)
                },
                footer = {
                    Text(
                        text = if (enabledDicts.isEmpty()) "尚未导入词库" else "${enabledDicts.size} 个启用词库 / ${formatCount(totalEntries)} 词条",
                        style = YuerchuTheme.typography.tabular(YuerchuTheme.typography.caption),
                        color = c.textSecondary,
                    )
                    Text(
                        text = schemeLabel(config.scheme),
                        style = YuerchuTheme.typography.caption,
                        color = c.textSecondary,
                    )
                },
            ) {
                Text(
                    text = when {
                        imeState.selected -> "FastIME 已就绪，可以直接在下方试打区测试声调注拼、全拼与英文补全。"
                        imeState.enabled -> "已在系统设置中开启 FastIME，点击下方按钮切换为当前键盘。"
                        else -> "前往 Android 系统「语言与输入法」开启 FastIME，然后切换为默认输入法。"
                    },
                    style = YuerchuTheme.typography.small,
                    color = c.textSecondary,
                )
                Spacer(Modifier.height(YuerchuSpace.s3))
                Row(horizontalArrangement = Arrangement.spacedBy(YuerchuSpace.s2)) {
                    if (!imeState.enabled) {
                        YuerchuButton(
                            text = "前往系统启用",
                            onClick = {
                                context.startActivity(
                                    Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    YuerchuButton(
                        text = if (imeState.selected) "切换其他键盘" else "选择 FastIME",
                        variant = if (imeState.enabled && !imeState.selected) {
                            YuerchuButtonVariant.Primary
                        } else {
                            YuerchuButtonVariant.Secondary
                        },
                        onClick = {
                            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                            imm.showInputMethodPicker()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item {
            YuerchuTray(
                heading = "实时试打",
                description = "无需离开设置即可检验手势与候选",
                actions = {
                    if (playgroundText.isNotEmpty()) {
                        Text(
                            text = "清空",
                            style = YuerchuTheme.typography.caption,
                            color = c.textSecondary,
                            modifier = Modifier
                                .clickable { playgroundText = "" }
                                .padding(horizontal = YuerchuSpace.s2, vertical = YuerchuSpace.s1),
                        )
                    }
                },
            ) {
                YuerchuSegmentedControl(
                    options = PlaygroundKind.entries.map { it to it.label },
                    selected = playgroundKind,
                    onSelect = { playgroundKind = it },
                )
                Spacer(Modifier.height(YuerchuSpace.s3))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .clip(YuerchuTheme.shapes.control)
                        .background(c.surfaceSunken)
                        .border(1.dp, c.borderStrong, YuerchuTheme.shapes.control)
                        .padding(YuerchuSpace.s3),
                ) {
                    if (playgroundText.isEmpty()) {
                        Text(
                            text = "点此唤起 FastIME 试打（支持带调注拼、全拼、英文补全与 4 行数字盘）...",
                            style = YuerchuTheme.typography.body,
                            color = c.textSecondary,
                        )
                    }
                    BasicTextField(
                        value = playgroundText,
                        onValueChange = { playgroundText = it },
                        textStyle = YuerchuTheme.typography.bodyLg.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(keyboardType = playgroundKind.keyboardType),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        item {
            YuerchuSettingsGroup(heading = "引擎概览") {
                YuerchuSettingsRow(
                    title = "启用词库",
                    trailing = {
                        Text(
                            text = "${enabledDicts.size} 个",
                            style = YuerchuTheme.typography.tabular(YuerchuTheme.typography.smallMedium),
                            color = c.text,
                        )
                    },
                )
                YuerchuDivider()
                YuerchuSettingsRow(
                    title = "有效词条总数",
                    trailing = {
                        Text(
                            text = formatCount(totalEntries),
                            style = YuerchuTheme.typography.tabular(YuerchuTheme.typography.smallMedium),
                            color = c.text,
                        )
                    },
                )
                YuerchuDivider()
                YuerchuSettingsRow(
                    title = "声调数据",
                    trailing = {
                        YuerchuBadge(
                            text = if (hasToned) "v3 带调" else "无调",
                            tone = if (hasToned) YuerchuBadgeTone.Accent else YuerchuBadgeTone.Info,
                        )
                    },
                )
                YuerchuDivider()
                YuerchuSettingsRow(
                    title = "个人学习词库",
                    trailing = {
                        Text(
                            text = "${learned.totalWords} 造词 / ${learned.totalWeights} 权重",
                            style = YuerchuTheme.typography.tabular(YuerchuTheme.typography.small),
                            color = c.textSecondary,
                        )
                    },
                )
                if (enabledDicts.isEmpty()) {
                    YuerchuDivider()
                    YuerchuSettingsRow(
                        title = "立即导入词库",
                        description = "导入带调 .mdict v3 主包即可开始完整中文输入",
                        trailing = {
                            YuerchuButton(
                                text = "前往词库",
                                variant = YuerchuButtonVariant.Secondary,
                                size = YuerchuButtonSize.Sm,
                                onClick = onOpenImport,
                            )
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DictsTab(
    dicts: List<DictInfoDto>,
    busy: Boolean,
    onPickFile: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onMove: (String, Int) -> Unit,
    onRemove: (String) -> Unit,
) {
    val c = YuerchuTheme.colors
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(YuerchuSpace.s4),
        verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s6),
    ) {
        item {
            YuerchuTray(
                heading = "导入词库",
                description = "mdict v3 / Rime yaml",
            ) {
                Text(
                    text = "优先导入预编译 .mdict v3 文件（百毫秒零拷贝挂载），也兼容 Rime .dict.yaml 源文件。",
                    style = YuerchuTheme.typography.small,
                    color = c.textSecondary,
                )
                Spacer(Modifier.height(YuerchuSpace.s3))
                YuerchuButton(
                    text = if (busy) "正在导入..." else "选择 .mdict 或 .dict.yaml 文件",
                    enabled = !busy,
                    onClick = onPickFile,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item {
            YuerchuSettingsGroup(
                heading = "已安装词库",
                description = if (dicts.isEmpty()) "尚未安装任何词库" else "按列表先后决定候选匹配优先级",
            ) {
                if (dicts.isEmpty()) {
                    YuerchuSettingsRow(
                        title = "等待导入词库",
                        description = "导入中文带调主包与英文词库后，会在这里按优先级列出。",
                    )
                } else {
                    dicts.forEachIndexed { index, dict ->
                        if (index > 0) YuerchuDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = YuerchuSpace.s4, vertical = YuerchuSpace.s3),
                            verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s2),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(text = dict.name, style = YuerchuTheme.typography.bodyMedium, color = c.text)
                                    Text(
                                        text = "${formatCount(dict.entries)} 词 / ${formatBytes(dict.sizeBytes)}",
                                        style = YuerchuTheme.typography.tabular(YuerchuTheme.typography.caption),
                                        color = c.textSecondary,
                                    )
                                }
                                YuerchuSwitch(
                                    checked = dict.enabled,
                                    onCheckedChange = { onToggle(dict.file, it) },
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(YuerchuSpace.s1),
                                verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s1),
                            ) {
                                if (dict.toned) {
                                    YuerchuBadge("带声调", tone = YuerchuBadgeTone.Accent)
                                }
                                YuerchuBadge(
                                    if (dict.kind == "latin") "英文" else "中文",
                                    tone = YuerchuBadgeTone.Info,
                                )
                                dict.languages.forEach { lang ->
                                    YuerchuBadge(lang, tone = YuerchuBadgeTone.Info)
                                }
                                if (dict.license.isNotBlank() && dict.license != "UNKNOWN") {
                                    YuerchuBadge(dict.license, tone = YuerchuBadgeTone.Info)
                                }
                                if (dict.state != "ready") {
                                    YuerchuBadge(dict.state, tone = YuerchuBadgeTone.Warning)
                                }
                            }
                            if (dict.authors.isNotEmpty()) {
                                Text(
                                    text = "作者：${dict.authors.joinToString(", ")}",
                                    style = YuerchuTheme.typography.caption,
                                    color = c.textSecondary,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(YuerchuSpace.s2),
                            ) {
                                YuerchuButton(
                                    text = "上移",
                                    variant = YuerchuButtonVariant.Secondary,
                                    size = YuerchuButtonSize.Sm,
                                    enabled = index > 0,
                                    onClick = { onMove(dict.file, -1) },
                                    modifier = Modifier.weight(1f),
                                )
                                YuerchuButton(
                                    text = "下移",
                                    variant = YuerchuButtonVariant.Secondary,
                                    size = YuerchuButtonSize.Sm,
                                    enabled = index < dicts.lastIndex,
                                    onClick = { onMove(dict.file, +1) },
                                    modifier = Modifier.weight(1f),
                                )
                                YuerchuButton(
                                    text = "移除",
                                    variant = YuerchuButtonVariant.Destructive,
                                    size = YuerchuButtonSize.Sm,
                                    onClick = { onRemove(dict.file) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InputTab(
    config: HostConfigDto,
    onUpdate: ((HostConfigDto) -> HostConfigDto) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(YuerchuSpace.s4),
        verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s6),
    ) {
        item {
            YuerchuSettingsGroup(heading = "输入方案") {
                YuerchuSettingsRow(
                    title = "默认中文键盘",
                    description = "注拼 9 列带声调键，或传统全拼 / 注音",
                    below = {
                        YuerchuSegmentedControl(
                            options = listOf("grid" to "注拼 9 列", "pinyin" to "全拼", "zhuyin" to "注音"),
                            selected = config.scheme,
                            onSelect = { s -> onUpdate { it.copy(scheme = s) } },
                        )
                    },
                )
                YuerchuDivider()
                YuerchuSettingsRow(
                    title = "中文默认标点",
                    below = {
                        YuerchuSegmentedControl(
                            options = listOf("full_width" to "全角标点", "half_width" to "半角标点"),
                            selected = config.punctuation,
                            onSelect = { p -> onUpdate { it.copy(punctuation = p) } },
                        )
                    },
                )
            }
        }

        item {
            YuerchuSettingsGroup(heading = "智能辅助") {
                YuerchuSettingsRow(
                    title = "提交后联想预测",
                    description = "上屏后自动给出高频后续词",
                    trailing = {
                        YuerchuSwitch(
                            checked = config.prediction,
                            onCheckedChange = { v -> onUpdate { it.copy(prediction = v) } },
                        )
                    },
                )
                YuerchuDivider()
                YuerchuSettingsRow(
                    title = "本地学习输入习惯",
                    description = "仅保存在本机，密码框与隐私模式自动静默",
                    trailing = {
                        YuerchuSwitch(
                            checked = config.learning,
                            onCheckedChange = { v -> onUpdate { it.copy(learning = v) } },
                        )
                    },
                )
            }
        }

        item {
            YuerchuSettingsGroup(heading = "触屏手感") {
                YuerchuSettingsRow(
                    title = "按键震动反馈",
                    description = "敲击按键时触发轻触震动",
                    trailing = {
                        YuerchuSwitch(
                            checked = config.hapticFeedback,
                            onCheckedChange = { v -> onUpdate { it.copy(hapticFeedback = v) } },
                        )
                    },
                )
                YuerchuDivider()
                YuerchuSettingsRow(
                    title = "按键弹出预览",
                    description = "按下字符键时在指尖上方放大提示",
                    trailing = {
                        YuerchuSwitch(
                            checked = config.keyPreview,
                            onCheckedChange = { v -> onUpdate { it.copy(keyPreview = v) } },
                        )
                    },
                )
                YuerchuDivider()
                val heightBucket = when {
                    config.keyboardHeightPercent <= 94 -> 90
                    config.keyboardHeightPercent >= 106 -> 112
                    else -> 100
                }
                YuerchuSettingsRow(
                    title = "键盘高度",
                    below = {
                        YuerchuSegmentedControl(
                            options = listOf(90 to "紧凑 90%", 100 to "标准 100%", 112 to "加高 112%"),
                            selected = heightBucket,
                            onSelect = { h -> onUpdate { it.copy(keyboardHeightPercent = h) } },
                        )
                    },
                )
                YuerchuDivider()
                val lpBucket = when {
                    config.longPressMs <= 250 -> 220
                    config.longPressMs >= 360 -> 400
                    else -> 300
                }
                YuerchuSettingsRow(
                    title = "长按菜单延迟",
                    below = {
                        YuerchuSegmentedControl(
                            options = listOf(220 to "快 220ms", 300 to "标准 300ms", 400 to "稳 400ms"),
                            selected = lpBucket,
                            onSelect = { ms -> onUpdate { it.copy(longPressMs = ms) } },
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun DataTab(
    appearance: AppearancePrefs,
    learned: LearnedSummaryDto,
    learnedQuery: String,
    learnBusy: Boolean,
    hints: HintsStatusDto,
    onUpdateAppearance: ((AppearancePrefs) -> AppearancePrefs) -> Unit,
    onQueryChange: (String) -> Unit,
    onImportLearnMerge: () -> Unit,
    onImportLearnReplace: () -> Unit,
    onExportLearn: () -> Unit,
    onForgetWord: (String) -> Unit,
    onForgetAll: () -> Unit,
    onClearHints: () -> Unit,
) {
    val c = YuerchuTheme.colors
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(YuerchuSpace.s4),
        verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s6),
    ) {
        item {
            YuerchuSettingsGroup(heading = "外观") {
                YuerchuSettingsRow(
                    title = "主题模式",
                    below = {
                        YuerchuSegmentedControl(
                            options = listOf(ThemeMode.SYSTEM to "跟随系统", ThemeMode.LIGHT to "浅色", ThemeMode.DARK to "深色"),
                            selected = appearance.themeMode,
                            onSelect = { m -> onUpdateAppearance { it.copy(themeMode = m) } },
                        )
                    },
                )
                YuerchuDivider()
                YuerchuSettingsRow(
                    title = "键盘配色",
                    description = "默认使用 Yuerchu Ink 高对比无彩阶，也可选跟随系统壁纸",
                    below = {
                        YuerchuSegmentedControl(
                            options = listOf(
                                KeyboardPalette.YUERCHU to "Yuerchu Ink",
                                KeyboardPalette.DYNAMIC to "跟随壁纸",
                            ),
                            selected = appearance.keyboardPalette,
                            onSelect = { p -> onUpdateAppearance { it.copy(keyboardPalette = p) } },
                        )
                    },
                )
                YuerchuDivider()
                YuerchuSettingsRow(
                    title = "减弱动效",
                    description = "关闭按键按压缩放与位移动画，仅保留瞬时切换",
                    trailing = {
                        YuerchuSwitch(
                            checked = appearance.reducedMotion,
                            onCheckedChange = { r -> onUpdateAppearance { it.copy(reducedMotion = r) } },
                        )
                    },
                )
            }
        }

        item {
            YuerchuTray(
                heading = "学习词库与 Meridian 迁移",
                actions = {
                    YuerchuBadge("${learned.totalWords} 造词 / ${learned.totalWeights} 权重")
                },
            ) {
                Text(
                    text = "直接导入 Meridian 导出的 meridian-ime-learn.zip（或单个 user*.tsv 词表），即可完整迁移个人造词、词频权重、选词偏好与双字搭配；导出的备份包亦可直接导回 Meridian。",
                    style = YuerchuTheme.typography.small,
                    color = c.textSecondary,
                )
                Spacer(Modifier.height(YuerchuSpace.s3))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(YuerchuSpace.s2),
                ) {
                    YuerchuButton(
                        text = if (learnBusy) "处理中..." else "从 Meridian 导入合并",
                        variant = YuerchuButtonVariant.Primary,
                        size = YuerchuButtonSize.Sm,
                        enabled = !learnBusy,
                        onClick = onImportLearnMerge,
                        modifier = Modifier.weight(1f),
                    )
                    YuerchuButton(
                        text = "导出备份 (.zip)",
                        variant = YuerchuButtonVariant.Secondary,
                        size = YuerchuButtonSize.Sm,
                        enabled = !learnBusy,
                        onClick = onExportLearn,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(YuerchuSpace.s2))
                YuerchuButton(
                    text = "导入并覆盖本地学习记录",
                    variant = YuerchuButtonVariant.Secondary,
                    size = YuerchuButtonSize.Sm,
                    enabled = !learnBusy,
                    onClick = onImportLearnReplace,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(YuerchuSpace.s4))
                YuerchuDivider()
                Spacer(Modifier.height(YuerchuSpace.s3))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(YuerchuTheme.shapes.control)
                        .background(c.surfaceSunken)
                        .border(1.dp, c.borderStrong, YuerchuTheme.shapes.control)
                        .padding(horizontal = YuerchuSpace.s3, vertical = 10.dp),
                ) {
                    if (learnedQuery.isEmpty()) {
                        Text("搜索本地学习词条...", style = YuerchuTheme.typography.body, color = c.textSecondary)
                    }
                    BasicTextField(
                        value = learnedQuery,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = YuerchuTheme.typography.body.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(YuerchuSpace.s3))
                if (learned.items.isEmpty()) {
                    Text(
                        text = if (learnedQuery.isBlank()) "暂无个人学习词条。可以从上方导入 Meridian 备份或直接开始输入。" else "没有匹配「$learnedQuery」的词条。",
                        style = YuerchuTheme.typography.small,
                        color = c.textSecondary,
                    )
                } else {
                    learned.items.take(15).forEachIndexed { idx, item ->
                        if (idx > 0) YuerchuDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = YuerchuSpace.s2),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(text = item.text, style = YuerchuTheme.typography.bodyMedium, color = c.text)
                                Text(
                                    text = listOfNotNull(
                                        item.code,
                                        "频次 ${item.count}",
                                        if (item.isUserWord) "自造词" else null,
                                    ).joinToString(" / "),
                                    style = YuerchuTheme.typography.caption,
                                    color = c.textSecondary,
                                )
                            }
                            YuerchuButton(
                                text = "遗忘",
                                variant = YuerchuButtonVariant.Ghost,
                                size = YuerchuButtonSize.Sm,
                                onClick = { onForgetWord(item.text) },
                            )
                        }
                    }
                }
                if (learned.totalWords > 0 || learned.totalWeights > 0) {
                    Spacer(Modifier.height(YuerchuSpace.s3))
                    YuerchuButton(
                        text = "清空全部个人学习记录",
                        variant = YuerchuButtonVariant.Destructive,
                        size = YuerchuButtonSize.Sm,
                        onClick = onForgetAll,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item {
            YuerchuSettingsGroup(
                heading = "开放生态接口",
                description = "通过 context/memory-hints.json 接收 Meridian 等外部应用的脱敏上下文短语",
            ) {
                YuerchuSettingsRow(
                    title = "当前上下文提示",
                    description = if (hints.sample.isEmpty()) "暂无外部应用推送的上下文短语" else hints.sample.joinToString("  "),
                    trailing = {
                        YuerchuBadge(
                            text = "${hints.count} 条",
                            tone = if (hints.count > 0) YuerchuBadgeTone.Accent else YuerchuBadgeTone.Info,
                        )
                    },
                    below = if (hints.sample.isNotEmpty()) {
                        {
                            YuerchuButton(
                                text = "清空上下文提示",
                                variant = YuerchuButtonVariant.Secondary,
                                size = YuerchuButtonSize.Sm,
                                onClick = onClearHints,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/** Minimal 20dp geometric line icons for `.ui-tabbar` (1.75dp stroke, round caps). */
@Composable
private fun TabIcon(tab: SettingsTab, tint: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val stroke = Stroke(width = 1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        when (tab) {
            SettingsTab.HOME -> {
                val roof = Path().apply {
                    moveTo(w * 0.14f, h * 0.46f)
                    lineTo(w * 0.50f, h * 0.16f)
                    lineTo(w * 0.86f, h * 0.46f)
                }
                drawPath(roof, tint, style = stroke)
                val body = Path().apply {
                    moveTo(w * 0.24f, h * 0.42f)
                    lineTo(w * 0.24f, h * 0.84f)
                    lineTo(w * 0.76f, h * 0.84f)
                    lineTo(w * 0.76f, h * 0.42f)
                }
                drawPath(body, tint, style = stroke)
            }
            SettingsTab.DICTS -> {
                val book = Path().apply {
                    moveTo(w * 0.22f, h * 0.18f)
                    lineTo(w * 0.78f, h * 0.18f)
                    lineTo(w * 0.78f, h * 0.82f)
                    lineTo(w * 0.22f, h * 0.82f)
                    close()
                }
                drawPath(book, tint, style = stroke)
                drawLine(tint, Offset(w * 0.36f, h * 0.18f), Offset(w * 0.36f, h * 0.82f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.48f, h * 0.42f), Offset(w * 0.66f, h * 0.42f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.48f, h * 0.58f), Offset(w * 0.62f, h * 0.58f), stroke.width, StrokeCap.Round)
            }
            SettingsTab.INPUT -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.24f),
                    size = Size(w * 0.76f, h * 0.52f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.28f, h * 0.44f), Offset(w * 0.34f, h * 0.44f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.47f, h * 0.44f), Offset(w * 0.53f, h * 0.44f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, h * 0.44f), Offset(w * 0.72f, h * 0.44f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.60f), Offset(w * 0.66f, h * 0.60f), stroke.width, StrokeCap.Round)
            }
            SettingsTab.DATA -> {
                val arcH = h * 0.22f
                drawOval(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.16f),
                    size = Size(w * 0.64f, arcH),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.18f, h * 0.27f), Offset(w * 0.18f, h * 0.73f), stroke.width, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.82f, h * 0.27f), Offset(w * 0.82f, h * 0.73f), stroke.width, StrokeCap.Round)
                val mid = Path().apply {
                    moveTo(w * 0.18f, h * 0.50f)
                    quadraticTo(w * 0.50f, h * 0.62f, w * 0.82f, h * 0.50f)
                }
                drawPath(mid, tint, style = stroke)
                val bottom = Path().apply {
                    moveTo(w * 0.18f, h * 0.73f)
                    quadraticTo(w * 0.50f, h * 0.85f, w * 0.82f, h * 0.73f)
                }
                drawPath(bottom, tint, style = stroke)
            }
        }
    }
}

private fun schemeLabel(scheme: String): String = when (scheme) {
    "grid" -> "注拼 9 列"
    "pinyin" -> "全拼"
    "zhuyin" -> "注音"
    else -> scheme
}

private fun formatCount(n: Long): String = NumberFormat.getIntegerInstance(Locale.US).format(n)

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) String.format(Locale.US, "%.1f MB", mb) else "${bytes / 1024} KB"
}
