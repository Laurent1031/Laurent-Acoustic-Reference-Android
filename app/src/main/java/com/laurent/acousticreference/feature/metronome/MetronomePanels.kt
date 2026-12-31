package com.laurent.acousticreference.feature.metronome

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laurent.acousticreference.data.L10n

/**
 * 節拍器選單面板群（規格書 §3.1）：對照 iOS 返修批 11 的原生選單卡片
 * 定版，安卓側一律 ModalBottomSheet＋ListItem 行、選中項右側 Check；
 * 確認框用 AlertDialog。字串沿用 iOS zh-CN 源串（階段 5 再接本地化）。
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MetronomePanelSheet(
    panel: MetroPanel,
    viewModel: MetronomeViewModel,
    state: MetronomeUiState,
    onDismiss: () -> Unit,
    onSavePreset: () -> Unit,
    onDeletePreset: () -> Unit,
    onCustomRamp: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            when (panel) {
                MetroPanel.SIGNATURE -> SignaturePanel(viewModel, state, onDismiss)
                MetroPanel.SUBDIVISION -> SubdivisionPanel(viewModel, state, onDismiss)
                MetroPanel.TIMBRE -> TimbrePanel(viewModel, state, onDismiss)
                MetroPanel.PRESET -> PresetPanel(
                    viewModel, state, onDismiss, onSavePreset, onDeletePreset)
                MetroPanel.RAMP -> RampPanel(viewModel, onDismiss, onCustomRamp)
            }
        }
    }
}

@Composable
private fun PanelTitle(text: String) {
    Text(
        L10n.t(text), fontSize = 15.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

@Composable
private fun CheckRow(
    title: String,
    checked: Boolean,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(
                title, fontSize = 15.sp,
                color = if (destructive) MaterialTheme.colorScheme.error
                    else Color.Unspecified,
            )
        },
        trailingContent = {
            if (checked) {
                Icon(Icons.Filled.Check, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary)
            }
        },
        modifier = Modifier.clickable { onClick() },
    )
}

@Composable
private fun SignaturePanel(
    viewModel: MetronomeViewModel,
    state: MetronomeUiState,
    onDismiss: () -> Unit,
) {
    val s = state.settings
    PanelTitle("拍号")
    for ((beats, unit) in MetronomeSettings.signatures) {
        CheckRow(
            title = "$beats/$unit",
            checked = s.beatsPerBar == beats && s.beatUnit == unit,
        ) {
            viewModel.setSignature(beats, unit)
            onDismiss()
        }
    }
    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
    // 附點計拍（母本獨立分區）：僅八分拍號顯示。
    if (s.beatUnit == 8) {
        ListItem(
            headlineContent = { Text(L10n.t("附点计拍"), fontSize = 15.sp) },
            supportingContent = {
                Text(L10n.t("以附点四分音符为一拍（6/8、9/8、12/8）"), fontSize = 12.sp)
            },
            trailingContent = {
                Switch(
                    checked = s.dottedBeat,
                    onCheckedChange = { viewModel.setDottedBeat(it) },
                )
            },
        )
    }
}

@Composable
private fun SubdivisionPanel(
    viewModel: MetronomeViewModel,
    state: MetronomeUiState,
    onDismiss: () -> Unit,
) {
    PanelTitle("细分")
    for ((value, label) in MetronomeSettings.subdivisionOptions) {
        CheckRow(title = L10n.t(label), checked = state.settings.subdivision == value) {
            viewModel.setSubdivision(value)
            onDismiss()
        }
    }
}

@Composable
private fun TimbrePanel(
    viewModel: MetronomeViewModel,
    state: MetronomeUiState,
    onDismiss: () -> Unit,
) {
    PanelTitle("音色")
    for (timbre in MetronomeTimbre.entries) {
        CheckRow(title = L10n.t(timbre.sourceName), checked = state.settings.timbre == timbre) {
            viewModel.setTimbre(timbre)
            onDismiss()
        }
    }
}

@Composable
private fun PresetPanel(
    viewModel: MetronomeViewModel,
    state: MetronomeUiState,
    onDismiss: () -> Unit,
    onSavePreset: () -> Unit,
    onDeletePreset: () -> Unit,
) {
    PanelTitle("预设")
    Text(L10n.t("内置"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
    for (preset in MetronomePreset.builtins) {
        CheckRow(
            title = L10n.t(preset.name),
            checked = state.activePresetId == preset.id,
        ) {
            viewModel.applyPreset(preset)
            onDismiss()
        }
    }
    if (state.userPresets.isNotEmpty()) {
        Text(L10n.t("我的预设"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        for (preset in state.userPresets) {
            CheckRow(
                title = preset.name,
                checked = state.activePresetId == preset.id,
            ) {
                viewModel.applyPreset(preset)
                onDismiss()
            }
        }
    }
    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
    CheckRow(title = L10n.t("保存当前为预设"), checked = false) {
        onDismiss()
        onSavePreset()
    }
    val active = state.activePreset
    if (active != null && !active.builtin) {
        CheckRow(title = L10n.t("删除当前预设"), checked = false, destructive = true) {
            onDismiss()
            onDeletePreset()
        }
    }
}

@Composable
private fun RampPanel(
    viewModel: MetronomeViewModel,
    onDismiss: () -> Unit,
    onCustomRamp: () -> Unit,
) {
    PanelTitle("渐速")
    for (scheme in RampQuickScheme.all) {
        CheckRow(
            title = L10n.t(scheme.label),
            checked = viewModel.rampSchemeChecked(scheme),
        ) {
            if (scheme.id == "custom") {
                onDismiss()
                onCustomRamp()
            } else {
                viewModel.applyRampQuick(scheme)
                onDismiss()
            }
        }
    }
}

// MARK: - 保存／刪除預置對話框

@Composable
fun SavePresetDialog(viewModel: MetronomeViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L10n.t("保存预设")) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(L10n.t("预设名称")) },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (viewModel.savePreset(name)) onDismiss()
                },
            ) { Text(L10n.t("保存")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("取消")) }
        },
    )
}

@Composable
fun DeletePresetDialog(viewModel: MetronomeViewModel, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L10n.t("删除预设")) },
        text = { Text(L10n.t("确定要删除当前预设吗？此操作无法撤销。")) },
        confirmButton = {
            TextButton(
                onClick = {
                    viewModel.deleteActiveUserPreset()
                    onDismiss()
                },
            ) {
                Text(L10n.t("删除"), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(L10n.t("取消")) }
        },
    )
}

// MARK: - 自訂漸速面板

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomRampSheet(viewModel: MetronomeViewModel, onDismiss: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var fromText by remember { mutableStateOf(state.settings.bpm.toString()) }
    var toText by remember {
        mutableStateOf(minOf(state.settings.bpmMaxNow, state.settings.bpm + 20).toString())
    }
    var barsText by remember { mutableStateOf("4") }
    var stepText by remember { mutableStateOf("2") }
    var showError by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(L10n.t("自订渐速"), fontSize = 15.sp, fontWeight = FontWeight.Bold)
            if (state.rampState.active) {
                Text(
                    L10n.t("进行中：%d → %d", state.rampState.from, state.rampState.to),
                    fontSize = 14.sp, fontWeight = FontWeight.Medium,
                )
                OutlinedButton(
                    onClick = {
                        viewModel.stopRamp()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(L10n.t("停止渐速")) }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RampNumberField(L10n.t("起始 BPM"), fromText, Modifier.weight(1f)) { fromText = it }
                    RampNumberField(L10n.t("目标 BPM"), toText, Modifier.weight(1f)) { toText = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RampNumberField(L10n.t("每步小节"), barsText, Modifier.weight(1f)) { barsText = it }
                    RampNumberField(L10n.t("每步增减"), stepText, Modifier.weight(1f)) { stepText = it }
                }
                if (showError) {
                    Text(
                        L10n.t("请检查渐速参数"), fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = {
                        val from = fromText.toIntOrNull()
                        val to = toText.toIntOrNull()
                        val bars = barsText.toIntOrNull()
                        val step = stepText.toIntOrNull()
                        val ok = from != null && to != null && bars != null && step != null &&
                            viewModel.startCustomRamp(from, to, bars, step)
                        if (ok) onDismiss() else showError = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(L10n.t("开始渐速")) }
            }
        }
    }
}

@Composable
private fun RampNumberField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.filter { ch -> ch.isDigit() }) },
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

// MARK: - 重音分組面板

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupingSheet(viewModel: MetronomeViewModel, onDismiss: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val s = state.settings
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val presets = MetronomeSettings.groupingPresets(s.beatsPerBar, s.beatUnit)
    val current = viewModel.currentGrouping
    var draft by remember { mutableStateOf(current) }
    val draftSum = draft.sum()
    val draftValid = draftSum == s.beatsPerBar && draft.isNotEmpty()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            PanelTitle("重音分组")
            for (preset in presets) {
                CheckRow(
                    title = preset.joinToString("+"),
                    checked = viewModel.accentsMatchGrouping && current == preset,
                ) {
                    viewModel.setGrouping(preset)
                    onDismiss()
                }
            }
            ListItem(
                headlineContent = { Text(L10n.t("当前分组"), fontSize = 15.sp) },
                trailingContent = {
                    Text(current.joinToString("+"), fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold)
                },
            )
            Text(
                L10n.t("也可直接点按节拍圆点逐拍调整重音等级。"),
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
            if (s.groupingBySignature.containsKey(s.currentSignatureKey)) {
                CheckRow(title = L10n.t("清除分组"), checked = false, destructive = true) {
                    viewModel.clearGrouping()
                    onDismiss()
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
            Text(L10n.t("自定义分组"), fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            draft.forEachIndexed { index, size ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                ) {
                    Text(L10n.t("第 %d 组", index + 1), fontSize = 14.sp,
                        modifier = Modifier.padding(start = 8.dp))
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = {
                            draft = draft.toMutableList().also { list ->
                                if (size > 1) list[index] = size - 1
                            }
                        },
                        enabled = size > 1,
                    ) { Icon(Icons.Filled.Remove, contentDescription = L10n.t("减少")) }
                    Text("$size", fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(28.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    IconButton(
                        onClick = {
                            draft = draft.toMutableList().also { list ->
                                if (draftSum < s.beatsPerBar) list[index] = size + 1
                            }
                        },
                        enabled = draftSum < s.beatsPerBar,
                    ) { Icon(Icons.Filled.Add, contentDescription = L10n.t("增加")) }
                    IconButton(
                        onClick = {
                            draft = draft.toMutableList().also { it.removeAt(index) }
                        },
                        enabled = draft.size > 1,
                    ) { Icon(Icons.Filled.Close, contentDescription = L10n.t("删除该组")) }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
            ) {
                TextButton(
                    onClick = { draft = draft + 1 },
                    enabled = draftSum < s.beatsPerBar,
                ) { Text(L10n.t("新增一组")) }
                Spacer(Modifier.weight(1f))
                Text(
                    L10n.t("合计 %d / %d", draftSum, s.beatsPerBar),
                    fontSize = 13.sp,
                    color = if (draftValid) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.error,
                )
            }
            Button(
                onClick = {
                    viewModel.setGrouping(draft)
                    onDismiss()
                },
                enabled = draftValid,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
            ) { Text(L10n.t("套用分组")) }
            Spacer(Modifier.height(4.dp))
        }
    }
}
