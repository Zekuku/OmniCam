package local.jiege.ui

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.itos.coui.icons.CouiIcons
import local.jiege.settings.ModelPresets
import local.jiege.settings.ModuleSettings

/** The model disguise card of the 杂项 tab, with its preset entry. */
@Composable
internal fun modelSpoofItems(store: SettingsStore, onOpenPresets: () -> Unit) {
    var spoofWatermark by remember { mutableStateOf(store.get(ModuleSettings.MODEL_SPOOF_WATERMARK)) }
    val presetName = ModelPresets.nameFor(store.getString(ModuleSettings.MODEL_PRESET_ID), store.getString(ModuleSettings.MODEL_CUSTOM_PRESETS))
    UiGroup(title = "机型伪装") {
        SettingSwitch(
            store = store,
            key = ModuleSettings.MODEL_SPOOF_WATERMARK,
            title = "水印机型伪装",
            summary = "水印上的机型名称换成所选预设",
            onChange = { spoofWatermark = it },
        )
        SettingSwitch(
            store = store,
            key = ModuleSettings.MODEL_SPOOF_EXIF,
            title = "EXIF 伪装",
            summary = "同时修改成片 EXIF 里的机型，需先开启水印机型伪装",
            enabled = spoofWatermark,
        )
        CouiNavRow(
            title = "预设管理",
            summary = presetName,
            onClick = onOpenPresets,
        )
    }
}

/** The preset page: pick a model preset, add one, delete the ones added. */
@Composable
internal fun ModelPresetScreen(
    contentPadding: PaddingValues,
    overscrollEffect: OverscrollEffect,
    listState: LazyListState,
    store: SettingsStore,
) {
    var custom by remember { mutableStateOf(store.getString(ModuleSettings.MODEL_CUSTOM_PRESETS)) }
    var selected by remember { mutableStateOf(store.getString(ModuleSettings.MODEL_PRESET_ID)) }
    var adding by remember { mutableStateOf(false) }
    val presets = ModelPresets.all(custom)
    val effective = presets.firstOrNull { it.id == selected }?.id ?: presets.first().id

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        overscrollEffect = overscrollEffect,
    ) {
        item(key = "presets") {
            UiGroup(title = "机型预设") {
                presets.forEach { preset ->
                    CouiRadioRow(
                        title = preset.name,
                        summary = if (preset.builtin) "内置" else "自定义",
                        selected = preset.id == effective,
                        onClick = {
                            selected = preset.id
                            store.setString(ModuleSettings.MODEL_PRESET_ID, preset.id)
                        },
                        trailingExtra = if (preset.builtin) null else {
                            {
                                CouiTopIconAction(
                                    onClick = {
                                        custom = ModelPresets.remove(custom, preset.id)
                                        store.setString(ModuleSettings.MODEL_CUSTOM_PRESETS, custom)
                                        if (selected == preset.id) {
                                            selected = ModelPresets.DEFAULT_ID
                                            store.setString(ModuleSettings.MODEL_PRESET_ID, selected)
                                        }
                                    },
                                    contentDescription = "删除",
                                ) {
                                    UiIcon(imageVector = CouiIcons.Filled.Close, modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                    )
                }
            }
        }
        item(key = "add") {
            UiGroup {
                CouiNavRow(
                    title = "新增预设",
                    onClick = { adding = true },
                )
            }
        }
    }

    if (adding) {
        AddPresetDialog(
            onSave = { name ->
                custom = ModelPresets.add(custom, name)
                store.setString(ModuleSettings.MODEL_CUSTOM_PRESETS, custom)
                adding = false
            },
            onDismiss = { adding = false },
        )
    }
}

@Composable
private fun AddPresetDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue("")) }
    val trimmed = name.text.trim()
    CouiTextInputDialog(
        title = "新增预设",
        message = "用于水印显示与 EXIF 机型写入",
        placeholder = "请输入机型名称",
        value = name,
        onValueChange = { updated ->
            name = if (updated.text.length <= 60) updated else updated.copy(text = updated.text.take(60))
        },
        confirmText = "保存预设",
        confirmEnabled = trimmed.isNotEmpty(),
        counter = "${name.text.length}/60",
        onConfirm = { if (trimmed.isNotEmpty()) onSave(trimmed) },
        onDismiss = onDismiss,
    )
}
