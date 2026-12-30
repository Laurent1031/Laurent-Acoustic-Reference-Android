package com.laurent.acousticreference.feature.instruments

import com.laurent.acousticreference.data.AppLanguage
import com.laurent.acousticreference.data.L10n
import com.laurent.acousticreference.feature.tuner.PitchMath
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laurent.acousticreference.ui.layout.AppWindowLayout
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 樂器庫頁（規格書 §3.1／§8 階段 3）：Material 3 原生組件——
 * ScrollableTabRow 分類分頁、搜尋欄、ListItem 樂器列（收藏星切換鈕
 * 與行身命中分區，對照 iOS 返修批 7 的手勢分區修法）、自訂樂器
 * 表單頁（Material 表單語彙）、刪除走 AlertDialog 確認（安卓原生
 * 模式； iOS 為兩段式行內確認，屬平台差異、已註記於產出說明）。
 *
 * 清單構成逐項對照 iOS visibleInstruments：搜尋跨分類、按
 * name／englishName／keyName 匹配；自訂頁含全部自訂樂器；
 * 新增鈕只在自訂頁且搜尋為空時出現。開啟時落在目前樂器分頁。
 */
@Composable
fun InstrumentLibraryScreen(
    viewModel: InstrumentLibraryViewModel,
    onSelected: (Instrument) -> Unit = {},
    modifier: Modifier = Modifier,
    windowLayout: AppWindowLayout = AppWindowLayout.Compact,
) {
    val storeState by viewModel.store.state.collectAsStateWithLifecycle()
    val tab by viewModel.tab.collectAsStateWithLifecycle()
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val form by viewModel.form.collectAsStateWithLifecycle()
    val toast by viewModel.toast.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<Instrument?>(null) }

    LaunchedEffect(toast) {
        val message = toast ?: return@LaunchedEffect
        snackbarHost.showSnackbar(L10n.t(message))
        viewModel.clearToast()
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (form != null) {
            // 大屏表單限寬置中，不橫貫全屏。
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                CustomInstrumentForm(
                    form = form!!,
                    viewModel = viewModel,
                    modifier = Modifier.widthIn(max = 640.dp),
                )
            }
        } else if (windowLayout.useDualPane || windowLayout.isTabletop) {
            // 大屏雙欄：左分類側欄、右搜尋＋清單（擴展寬雙列網格）。
            Row(modifier = Modifier.fillMaxSize()) {
                CategoryRail(tab) { viewModel.setTab(it) }
                if (windowLayout.verticalHingeWidthDp > 0f) {
                    Spacer(Modifier.width(windowLayout.verticalHingeWidthDp.dp))
                }
                Column(modifier = Modifier.weight(1f).fillMaxSize()) {
                    SearchField(query) { viewModel.setSearchQuery(it) }
                    InstrumentGrid(
                        viewModel = viewModel,
                        storeState = storeState,
                        tab = tab,
                        query = query,
                        columns = if (windowLayout.useExpandedColumns) 2 else 1,
                        onSelected = onSelected,
                        onDeleteRequest = { pendingDelete = it },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                CategoryTabs(tab) { viewModel.setTab(it) }
                SearchField(query) { viewModel.setSearchQuery(it) }
                InstrumentGrid(
                    viewModel = viewModel,
                    storeState = storeState,
                    tab = tab,
                    query = query,
                    columns = 1,
                    onSelected = onSelected,
                    onDeleteRequest = { pendingDelete = it },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        SnackbarHost(
            hostState = snackbarHost,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp),
        )
    }

    pendingDelete?.let { inst ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(L10n.t("删除自订乐器")) },
            text = { Text(L10n.t("确定要删除「%s」吗？此操作无法撤销。", inst.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteCustom(inst.id)
                        pendingDelete = null
                    },
                ) {
                    Text(L10n.t("删除"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(L10n.t("取消")) }
            },
        )
    }
}

/**
 * 樂器清單網格：小屏／中屏單列、擴展寬雙列（同一實現，列數參數化）。
 * 新增鈕恆跨滿列寬。
 */
@Composable
private fun InstrumentGrid(
    viewModel: InstrumentLibraryViewModel,
    storeState: InstrumentsState,
    tab: InstrumentCategory,
    query: String,
    columns: Int,
    onSelected: (Instrument) -> Unit,
    onDeleteRequest: (Instrument) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible = viewModel.visibleInstruments()
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        modifier = modifier,
    ) {
        items(visible, key = { it.id }) { inst ->
            InstrumentRow(
                inst = inst,
                isSelected = inst.id == storeState.selectedInstrumentId,
                isFavorite = viewModel.store.isFavorite(inst.id),
                keyLabel = viewModel.store.keyLabel(inst),
                onSelect = {
                    viewModel.selectInstrument(inst.id)
                    onSelected(inst)
                },
                onToggleFavorite = { viewModel.toggleFavorite(inst.id) },
                onEdit = { viewModel.openForm(inst) },
                onDelete = { onDeleteRequest(inst) },
            )
        }
        if (tab == InstrumentCategory.CUSTOM && query.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                OutlinedButton(
                    onClick = { viewModel.openForm(null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(L10n.t("新增自订乐器"))
                }
            }
        }
    }
}

/** 大屏分類側欄（取代小屏橫向 Tab 列；每項觸控目標 ≥48dp）。 */
@Composable
private fun CategoryRail(
    selected: InstrumentCategory,
    onSelect: (InstrumentCategory) -> Unit,
) {
    Column(
        modifier = Modifier
            .width(168.dp)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        InstrumentCatalog.categories.forEach { entry ->
            val isSelected = entry.category == selected
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onSelect(entry.category) }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = L10n.t(entry.name),
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

@Composable
private fun CategoryTabs(
    selected: InstrumentCategory,
    onSelect: (InstrumentCategory) -> Unit,
) {
    val entries = InstrumentCatalog.categories
    val selectedIndex = entries.indexOfFirst { it.category == selected }
        .coerceAtLeast(0)
    ScrollableTabRow(selectedTabIndex = selectedIndex, edgePadding = 8.dp) {
        entries.forEachIndexed { index, entry ->
            Tab(
                selected = index == selectedIndex,
                onClick = { onSelect(entry.category) },
                text = { Text(L10n.t(entry.name), fontSize = 14.sp) },
            )
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text(L10n.t("搜索乐器")) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Filled.Close, contentDescription = L10n.t("清除搜索"))
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun InstrumentRow(
    inst: Instrument,
    isSelected: Boolean,
    isFavorite: Boolean,
    keyLabel: String,
    onSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    // 收藏星爆裂回饋的安卓等價：加入收藏時星形彈跳一次
    // （母本 burstStar 的平台對應，§3.3 高級感判準 6）。
    val starScale = remember { Animatable(1f) }
    var prevFavorite by remember { mutableStateOf(isFavorite) }
    LaunchedEffect(isFavorite) {
        val becameFavorite = isFavorite && !prevFavorite
        prevFavorite = isFavorite
        if (becameFavorite) {
            starScale.snapTo(0.6f)
            starScale.animateTo(1.28f, spring(dampingRatio = 0.45f, stiffness = 420f))
            starScale.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 300f))
        }
    }
    val lowNote = PitchMath.noteName(
        PitchMath.roundHalfAway(PitchMath.exactMidi(inst.minFrequency, 440.0)))
    val highNote = PitchMath.noteName(
        PitchMath.roundHalfAway(PitchMath.exactMidi(inst.maxFrequency, 440.0)))
    ListItem(
        headlineContent = {
            Text(
                // 內建樂器名走字典（目錄名經別名命中）；中文保留英文名後綴，
                // 其餘語言譯名已含義、不重複後綴。自訂樂器為用戶數據、原樣顯示。
                if (inst.isCustom) {
                    inst.displayName
                } else if (L10n.language == AppLanguage.ZH_TW ||
                    L10n.language == AppLanguage.ZH_CN
                ) {
                    "${L10n.t(inst.name)} · ${inst.englishName}"
                } else {
                    L10n.t(inst.name)
                },
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Text(
                "$keyLabel   ·   $lowNote – $highNote",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (inst.isCustom) {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Filled.Edit, contentDescription = L10n.t("编辑自订乐器"))
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = L10n.t("删除自订乐器"))
                    }
                }
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                        contentDescription = if (isFavorite) L10n.t("取消收藏") else L10n.t("加入收藏"),
                        tint = if (isFavorite) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.graphicsLayer {
                            scaleX = starScale.value
                            scaleY = starScale.value
                        },
                    )
                }
            }
        },
        colors = ListItemDefaults.colors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                Color.Transparent
            },
        ),
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .selectable(selected = isSelected, onClick = onSelect),
    )
}

// MARK: - 自訂樂器表單

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomInstrumentForm(
    form: CustomInstrumentFormState,
    viewModel: InstrumentLibraryViewModel,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            // imePadding 須在 verticalScroll 之前：鍵盤彈出時先縮小可視
            // 高度再捲動，底部按鈕才捲得到鍵盤上方（反序只加內容內距）。
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (form.editingId != null) L10n.t("编辑自订乐器") else L10n.t("新增自订乐器"),
            fontSize = 17.sp, fontWeight = FontWeight.Bold,
        )
        OutlinedTextField(
            value = form.name,
            onValueChange = { value ->
                viewModel.updateForm { it.copy(name = value, nameError = false) }
            },
            singleLine = true,
            label = { Text(L10n.t("名称")) },
            isError = form.nameError,
            supportingText = if (form.nameError) {
                { Text(L10n.t("请输入名称")) }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.englishName,
            onValueChange = { value ->
                viewModel.updateForm { it.copy(englishName = value) }
            },
            singleLine = true,
            label = { Text(L10n.t("英文名（选填）")) },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = form.keyName,
            onValueChange = { value ->
                viewModel.updateForm { it.copy(keyName = value) }
            },
            singleLine = true,
            label = { Text(L10n.t("调号（选填，如 1 = E♭）")) },
            modifier = Modifier.fillMaxWidth(),
        )
        TranspositionDropdown(form, viewModel)
        CategoryDropdown(form, viewModel)
        MidiStepperRow(
            label = L10n.t("最低音"),
            midi = form.lowMidi,
            onStep = { delta ->
                viewModel.updateForm {
                    it.copy(lowMidi = (it.lowMidi + delta).coerceIn(12, 108), rangeError = false)
                }
            },
        )
        MidiStepperRow(
            label = L10n.t("最高音"),
            midi = form.highMidi,
            onStep = { delta ->
                viewModel.updateForm {
                    it.copy(highMidi = (it.highMidi + delta).coerceIn(12, 108), rangeError = false)
                }
            },
        )
        if (form.rangeError) {
            Text(
                L10n.t("最高音必须高于最低音"),
                fontSize = 13.sp, color = MaterialTheme.colorScheme.error,
            )
        }
        // 捲動 Column 內不可用 weight（高度無界，weight 失效／量測異常），固定間距。
        Spacer(Modifier.height(24.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = { viewModel.closeForm() },
                modifier = Modifier.weight(1f),
            ) { Text(L10n.t("取消")) }
            Button(
                onClick = { viewModel.saveForm() },
                modifier = Modifier.weight(1f),
            ) { Text(L10n.t("保存")) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranspositionDropdown(
    form: CustomInstrumentFormState,
    viewModel: InstrumentLibraryViewModel,
) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = form.transpositionOptions
        .firstOrNull { it.value == form.transposition }?.label?.let { L10n.t(it) } ?: ""
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
    ) {
        OutlinedTextField(
            value = currentLabel,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(L10n.t("移调关系（记谱与实音）")) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(androidx.compose.material3.MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            for (option in form.transpositionOptions) {
                DropdownMenuItem(
                    text = { Text(L10n.t(option.label), fontSize = 14.sp) },
                    onClick = {
                        viewModel.updateForm { it.copy(transposition = option.value) }
                        expanded = false
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryDropdown(
    form: CustomInstrumentFormState,
    viewModel: InstrumentLibraryViewModel,
) {
    var expanded by remember { mutableStateOf(false) }
    val entries = InstrumentCatalog.categories
    val currentName = entries.firstOrNull { it.category == form.category }?.name?.let { L10n.t(it) } ?: ""
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
    ) {
        OutlinedTextField(
            value = currentName,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(L10n.t("归属分类")) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(androidx.compose.material3.MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            for (entry in entries) {
                DropdownMenuItem(
                    text = { Text(L10n.t(entry.name), fontSize = 14.sp) },
                    onClick = {
                        viewModel.updateForm { it.copy(category = entry.category) }
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun MidiStepperRow(
    label: String,
    midi: Int,
    onStep: (Int) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { onStep(-1) }) {
            Icon(Icons.Filled.Remove, contentDescription = L10n.t("%s 降低", label))
        }
        Text(
            PitchMath.noteName(midi),
            fontSize = 16.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.width(56.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        IconButton(onClick = { onStep(1) }) {
            Icon(Icons.Filled.Add, contentDescription = L10n.t("%s 升高", label))
        }
    }
}
