package cn.yuxiaoqiu.fastime.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuButtonVariant
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuCard
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuDivider
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuInsetTray
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuListRow
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuSectionLabel
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuSegmentedControl
import cn.yuxiaoqiu.yuerchu.ui.components.YuerchuSwitch
import cn.yuxiaoqiu.yuerchu.ui.theme.YuerchuSpace
import cn.yuxiaoqiu.yuerchu.ui.theme.YuerchuTheme
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.launch

private enum class SettingsTab(val label: String) {
    HOME("首页"),
    DICTS("词库"),
    INPUT("输入"),
    MORE("外观与数据"),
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

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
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
                    statusBanner = "导入失败：${err.message ?: err}" to YuerchuBadgeTone.Danger
                }
            busy = false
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
                        .statusBarsPadding()
                        .padding(horizontal = YuerchuSpace.s4, vertical = YuerchuSpace.s3),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(
                                text = "FastIME",
                                style = YuerchuTheme.typography.title2,
                                color = c.text,
                            )
                            Text(
                                text = "原生零拷贝 Rust 输入法",
                                style = YuerchuTheme.typography.caption,
                                color = c.textSecondary,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(YuerchuSpace.s2)) {
                            YuerchuBadge(text = "v${BuildConfig.VERSION_NAME}", tone = YuerchuBadgeTone.Info)
                            YuerchuBadge(text = "GPL-3.0", tone = YuerchuBadgeTone.Accent)
                        }
                    }
                    statusBanner?.let { (msg, tone) ->
                        Spacer(Modifier.height(YuerchuSpace.s2))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            YuerchuBadge(text = msg, tone = tone, modifier = Modifier.weight(1f, fill = false))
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
                }
            },
            bottomBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(c.surface)
                        .navigationBarsPadding(),
                ) {
                    YuerchuDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = YuerchuSpace.s3, vertical = YuerchuSpace.s2),
                        horizontalArrangement = Arrangement.spacedBy(YuerchuSpace.s1),
                    ) {
                        for (item in SettingsTab.entries) {
                            val active = tab == item
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(YuerchuTheme.shapes.item)
                                    .background(if (active) c.surfaceMuted else c.surface)
                                    .clickable { tab = item }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = item.label,
                                        style = if (active) YuerchuTheme.typography.smallMedium else YuerchuTheme.typography.small,
                                        color = if (active) c.text else c.textSecondary,
                                    )
                                    if (active) {
                                        Spacer(Modifier.height(3.dp))
                                        Box(
                                            modifier = Modifier
                                                .width(16.dp)
                                                .height(2.dp)
                                                .clip(YuerchuTheme.shapes.pill)
                                                .background(c.accent),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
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
                        onOpenImport = { tab = SettingsTab.DICTS },
                    )
                    SettingsTab.DICTS -> DictsTab(
                        dicts = dicts,
                        busy = busy,
                        onPickFile = { importPicker.launch(arrayOf("*/*")) },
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
                                statusBanner = "已移除 $file" to YuerchuBadgeTone.Info
                            }
                        },
                    )
                    SettingsTab.INPUT -> InputTab(
                        config = config,
                        onUpdate = ::updateConfig,
                    )
                    SettingsTab.MORE -> MoreTab(
                        appearance = appearance,
                        learned = learned,
                        learnedQuery = learnedQuery,
                        hints = hints,
                        onUpdateAppearance = ::updateAppearance,
                        onQueryChange = { q ->
                            learnedQuery = q
                            scope.launch { learned = repo.listLearned(q.ifBlank { null }) }
                        },
                        onForgetWord = { word ->
                            scope.launch {
                                repo.forgetWord(word)
                                statusBanner = "已请求遗忘「$word」，下次调起键盘生效" to YuerchuBadgeTone.Info
                            }
                        },
                        onForgetAll = {
                            scope.launch {
                                repo.forgetAll()
                                statusBanner = "已请求清空全部个人学习记录" to YuerchuBadgeTone.Warning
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
        verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s4),
    ) {
        item {
            YuerchuCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("系统输入法状态", style = YuerchuTheme.typography.title3, color = c.text)
                    val (label, tone) = when {
                        imeState.selected -> "当前使用中" to YuerchuBadgeTone.Success
                        imeState.enabled -> "已启用" to YuerchuBadgeTone.Accent
                        else -> "未启用" to YuerchuBadgeTone.Warning
                    }
                    YuerchuBadge(text = label, tone = tone)
                }
                Spacer(Modifier.height(YuerchuSpace.s2))
                Text(
                    text = when {
                        imeState.selected -> "FastIME 已就绪，可以直接在下方试打框测试声调注拼、全拼与英文补全。"
                        imeState.enabled -> "已在系统设置中启用 FastIME，点击下方按钮切换为当前键盘。"
                        else -> "第一步：前往 Android 系统「语言与输入法」开启 FastIME，然后切换为默认输入法。"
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
                        variant = if (imeState.enabled && !imeState.selected) YuerchuButtonVariant.Primary else YuerchuButtonVariant.Secondary,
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
            YuerchuCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("实时试打区", style = YuerchuTheme.typography.title3, color = c.text)
                    if (playgroundText.isNotEmpty()) {
                        Text(
                            text = "清空",
                            style = YuerchuTheme.typography.smallMedium,
                            color = c.textSecondary,
                            modifier = Modifier
                                .clickable { playgroundText = "" }
                                .padding(horizontal = YuerchuSpace.s2, vertical = YuerchuSpace.s1),
                        )
                    }
                }
                Spacer(Modifier.height(YuerchuSpace.s3))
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
                        .border(1.dp, c.borderControl, YuerchuTheme.shapes.control)
                        .padding(YuerchuSpace.s3),
                ) {
                    if (playgroundText.isEmpty()) {
                        Text(
                            text = "点此唤起 FastIME 试打（支持带调注拼、全拼、纯英文补全、4 行数字盘）...",
                            style = YuerchuTheme.typography.bodyLg,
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
            YuerchuCard {
                Text("引擎概览", style = YuerchuTheme.typography.title3, color = c.text)
                Spacer(Modifier.height(YuerchuSpace.s3))
                YuerchuInsetTray {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        StatCell("启用词库", "${enabledDicts.size}")
                        StatCell("词条总数", formatCount(totalEntries))
                        StatCell("声调支持", if (hasToned) "v3 带调" else "无调")
                        StatCell("默认方案", schemeLabel(config.scheme))
                    }
                }
                if (enabledDicts.isEmpty()) {
                    Spacer(Modifier.height(YuerchuSpace.s3))
                    YuerchuButton(
                        text = "去导入带调 .mdict 词库",
                        variant = YuerchuButtonVariant.Secondary,
                        onClick = onOpenImport,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(text = label, style = YuerchuTheme.typography.caption, color = YuerchuTheme.colors.textSecondary)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = YuerchuTheme.typography.tabular(YuerchuTheme.typography.headline),
            color = YuerchuTheme.colors.text,
        )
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
        verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s3),
    ) {
        item {
            YuerchuCard {
                Text("导入词库包", style = YuerchuTheme.typography.title3, color = c.text)
                Spacer(Modifier.height(YuerchuSpace.s2))
                Text(
                    text = "推荐直接导入预编译 .mdict v3 文件（百毫秒级零解析完成，低内存不卡顿），也兼容 Rime .dict.yaml 源文件。",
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

        if (dicts.isEmpty()) {
            item {
                YuerchuCard {
                    Text("尚未导入词库", style = YuerchuTheme.typography.headline, color = c.text)
                    Spacer(Modifier.height(YuerchuSpace.s1))
                    Text(
                        text = "导入中文带调主包（如 fastime_zh_hans_toned.mdict）与英文词库（melt_eng.mdict）即可开启完整候选。",
                        style = YuerchuTheme.typography.small,
                        color = c.textSecondary,
                    )
                }
            }
        } else {
            item { YuerchuSectionLabel("已安装词库（按优先级排序）") }
            itemsIndexed(dicts, key = { _, d -> d.file }) { index, dict ->
                YuerchuCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = dict.name, style = YuerchuTheme.typography.headline, color = c.text)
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
                    Spacer(Modifier.height(YuerchuSpace.s2))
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
                        Spacer(Modifier.height(YuerchuSpace.s2))
                        Text(
                            text = "作者：${dict.authors.joinToString(", ")}",
                            style = YuerchuTheme.typography.caption,
                            color = c.textSecondary,
                        )
                    }
                    Spacer(Modifier.height(YuerchuSpace.s3))
                    YuerchuDivider()
                    Spacer(Modifier.height(YuerchuSpace.s2))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(YuerchuSpace.s2),
                    ) {
                        YuerchuButton(
                            text = "上移",
                            variant = YuerchuButtonVariant.Secondary,
                            enabled = index > 0,
                            onClick = { onMove(dict.file, -1) },
                            modifier = Modifier.weight(1f),
                        )
                        YuerchuButton(
                            text = "下移",
                            variant = YuerchuButtonVariant.Secondary,
                            enabled = index < dicts.lastIndex,
                            onClick = { onMove(dict.file, +1) },
                            modifier = Modifier.weight(1f),
                        )
                        YuerchuButton(
                            text = "删除",
                            variant = YuerchuButtonVariant.Danger,
                            onClick = { onRemove(dict.file) },
                            modifier = Modifier.weight(1f),
                        )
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
        verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s4),
    ) {
        item {
            YuerchuCard {
                Text("输入方案", style = YuerchuTheme.typography.title3)
                Spacer(Modifier.height(YuerchuSpace.s3))
                YuerchuSegmentedControl(
                    options = listOf("grid" to "注拼 9 列", "pinyin" to "全拼", "zhuyin" to "注音"),
                    selected = config.scheme,
                    onSelect = { s -> onUpdate { it.copy(scheme = s) } },
                )
                Spacer(Modifier.height(YuerchuSpace.s4))
                Text("中文默认标点", style = YuerchuTheme.typography.bodyMedium)
                Spacer(Modifier.height(YuerchuSpace.s2))
                YuerchuSegmentedControl(
                    options = listOf("full_width" to "全角标点", "half_width" to "半角标点"),
                    selected = config.punctuation,
                    onSelect = { p -> onUpdate { it.copy(punctuation = p) } },
                )
            }
        }

        item {
            YuerchuCard {
                Text("智能辅助", style = YuerchuTheme.typography.title3)
                Spacer(Modifier.height(YuerchuSpace.s2))
                YuerchuListRow(
                    title = "提交后联想预测",
                    subtitle = "上屏后自动给出高频后续词",
                    trailing = {
                        YuerchuSwitch(
                            checked = config.prediction,
                            onCheckedChange = { v -> onUpdate { it.copy(prediction = v) } },
                        )
                    },
                )
                YuerchuDivider()
                YuerchuListRow(
                    title = "本地学习输入习惯",
                    subtitle = "所有学习记录仅保存在本机，密码框自动静默",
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
            YuerchuCard {
                Text("触屏手感", style = YuerchuTheme.typography.title3)
                Spacer(Modifier.height(YuerchuSpace.s2))
                YuerchuListRow(
                    title = "按键震动反馈",
                    subtitle = "敲击按键时触发轻触反馈",
                    trailing = {
                        YuerchuSwitch(
                            checked = config.hapticFeedback,
                            onCheckedChange = { v -> onUpdate { it.copy(hapticFeedback = v) } },
                        )
                    },
                )
                YuerchuDivider()
                YuerchuListRow(
                    title = "按键弹出预览气泡",
                    subtitle = "手指按下字符键时在上方放大显示",
                    trailing = {
                        YuerchuSwitch(
                            checked = config.keyPreview,
                            onCheckedChange = { v -> onUpdate { it.copy(keyPreview = v) } },
                        )
                    },
                )
                YuerchuDivider()
                Spacer(Modifier.height(YuerchuSpace.s3))
                Text("键盘高度", style = YuerchuTheme.typography.bodyMedium)
                Spacer(Modifier.height(YuerchuSpace.s2))
                val heightBucket = when {
                    config.keyboardHeightPercent <= 94 -> 90
                    config.keyboardHeightPercent >= 106 -> 112
                    else -> 100
                }
                YuerchuSegmentedControl(
                    options = listOf(90 to "紧凑 90%", 100 to "标准 100%", 112 to "加高 112%"),
                    selected = heightBucket,
                    onSelect = { h -> onUpdate { it.copy(keyboardHeightPercent = h) } },
                )
                Spacer(Modifier.height(YuerchuSpace.s4))
                Text("长按菜单延迟", style = YuerchuTheme.typography.bodyMedium)
                Spacer(Modifier.height(YuerchuSpace.s2))
                val lpBucket = when {
                    config.longPressMs <= 250 -> 220
                    config.longPressMs >= 360 -> 400
                    else -> 300
                }
                YuerchuSegmentedControl(
                    options = listOf(220 to "快 220ms", 300 to "标准 300ms", 400 to "稳 400ms"),
                    selected = lpBucket,
                    onSelect = { ms -> onUpdate { it.copy(longPressMs = ms) } },
                )
            }
        }
    }
}

@Composable
private fun MoreTab(
    appearance: AppearancePrefs,
    learned: LearnedSummaryDto,
    learnedQuery: String,
    hints: HintsStatusDto,
    onUpdateAppearance: ((AppearancePrefs) -> AppearancePrefs) -> Unit,
    onQueryChange: (String) -> Unit,
    onForgetWord: (String) -> Unit,
    onForgetAll: () -> Unit,
    onClearHints: () -> Unit,
) {
    val c = YuerchuTheme.colors
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(YuerchuSpace.s4),
        verticalArrangement = Arrangement.spacedBy(YuerchuSpace.s4),
    ) {
        item {
            YuerchuCard {
                Text("外观（Yuerchu UI）", style = YuerchuTheme.typography.title3)
                Spacer(Modifier.height(YuerchuSpace.s3))
                Text("主题模式", style = YuerchuTheme.typography.bodyMedium)
                Spacer(Modifier.height(YuerchuSpace.s2))
                YuerchuSegmentedControl(
                    options = listOf(ThemeMode.SYSTEM to "跟随系统", ThemeMode.LIGHT to "浅色", ThemeMode.DARK to "深色"),
                    selected = appearance.themeMode,
                    onSelect = { m -> onUpdateAppearance { it.copy(themeMode = m) } },
                )
                Spacer(Modifier.height(YuerchuSpace.s4))
                Text("键盘配色风格", style = YuerchuTheme.typography.bodyMedium)
                Spacer(Modifier.height(YuerchuSpace.s2))
                YuerchuSegmentedControl(
                    options = listOf(
                        KeyboardPalette.YUERCHU to "Yuerchu Ink（默认）",
                        KeyboardPalette.DYNAMIC to "跟随壁纸取色",
                    ),
                    selected = appearance.keyboardPalette,
                    onSelect = { p -> onUpdateAppearance { it.copy(keyboardPalette = p) } },
                )
                Spacer(Modifier.height(YuerchuSpace.s3))
                YuerchuListRow(
                    title = "减弱动效",
                    subtitle = "关闭按钮缩放与位移过渡，仅保留柔和淡入淡出",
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
            YuerchuCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("本地学习词条", style = YuerchuTheme.typography.title3)
                    YuerchuBadge("${learned.totalWords} 造词 / ${learned.totalWeights} 权重")
                }
                Spacer(Modifier.height(YuerchuSpace.s3))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(YuerchuTheme.shapes.control)
                        .background(c.surfaceSunken)
                        .border(1.dp, c.borderControl, YuerchuTheme.shapes.control)
                        .padding(horizontal = YuerchuSpace.s3, vertical = 10.dp),
                ) {
                    if (learnedQuery.isEmpty()) {
                        Text("搜索已学习词条...", style = YuerchuTheme.typography.body, color = c.textSecondary)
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
                    Text("暂无匹配的个人学习词条。", style = YuerchuTheme.typography.small, color = c.textSecondary)
                } else {
                    learned.items.take(15).forEachIndexed { idx, item ->
                        if (idx > 0) YuerchuDivider()
                        YuerchuListRow(
                            title = item.text,
                            subtitle = listOfNotNull(
                                item.code,
                                "频次 ${item.count}",
                                if (item.isUserWord) "自造词" else null,
                            ).joinToString(" / "),
                            trailing = {
                                YuerchuButton(
                                    text = "遗忘",
                                    variant = YuerchuButtonVariant.Ghost,
                                    onClick = { onForgetWord(item.text) },
                                )
                            },
                        )
                    }
                }
                if (learned.totalWords > 0 || learned.totalWeights > 0) {
                    Spacer(Modifier.height(YuerchuSpace.s3))
                    YuerchuButton(
                        text = "清空全部个人学习记录",
                        variant = YuerchuButtonVariant.Danger,
                        onClick = onForgetAll,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item {
            YuerchuCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("开放生态接口（Meridian 联动）", style = YuerchuTheme.typography.title3)
                    YuerchuBadge("${hints.count} 条提示", tone = YuerchuBadgeTone.Accent)
                }
                Spacer(Modifier.height(YuerchuSpace.s2))
                Text(
                    text = "FastIME 通过开放的 context/memory-hints.json 契约接收外部应用（如 Meridian）推送的脱敏上下文短语，且支持后续无缝委派 Meridian 本地语音识别（STT）。",
                    style = YuerchuTheme.typography.small,
                    color = c.textSecondary,
                )
                if (hints.sample.isNotEmpty()) {
                    Spacer(Modifier.height(YuerchuSpace.s2))
                    YuerchuInsetTray {
                        Text(
                            text = hints.sample.joinToString("  "),
                            style = YuerchuTheme.typography.small,
                            color = c.text,
                        )
                    }
                    Spacer(Modifier.height(YuerchuSpace.s3))
                    YuerchuButton(
                        text = "清空上下文提示",
                        variant = YuerchuButtonVariant.Secondary,
                        onClick = onClearHints,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private fun schemeLabel(scheme: String): String = when (scheme) {
    "grid" -> "注拼"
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
