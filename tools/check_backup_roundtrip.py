#!/usr/bin/env python3
"""備份往返欄位核對：state（持久化模型）＝ export（BackupExporter 寫出鍵）
＝ import（BackupImporter 讀入＋SettingsRepository.applyImport 套用）。

為什麼是靜態核對而非 JVM unit test：BackupExporter/Importer 依賴
org.json 與 android.util.Base64（Android stub，JVM 上呼叫即拋 Stub!），
專案亦無 Robolectric／org.json 測試依賴；加依賴須動 Gradle（不在備份
修復範圍）。本腳本以欄位集合對照代替：任一持久化欄位未登記映射、
導出鍵未被匯入端認識、匯入計劃欄位未被套用，都令檢查失敗——
日後 AppState 新增欄位而未補備份映射時，這裡會先紅。

用法：python3 tools/check_backup_roundtrip.py（專案根目錄執行，exit 0 = 通過）
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DATA = ROOT / "app/src/main/java/com/laurent/acousticreference/data"


def read(name: str) -> str:
    return (DATA / name).read_text(encoding="utf-8")


def constructor_fields(source: str, class_name: str) -> list[str]:
    """取 data class 主建構子內的 val 欄位名（括號配平，不含 body 計算屬性）。"""
    m = re.search(rf"data class {class_name}\s*\(", source)
    assert m, f"找不到 data class {class_name}"
    i = m.end() - 1
    depth = 0
    start = i
    while True:
        if source[i] == "(":
            depth += 1
        elif source[i] == ")":
            depth -= 1
            if depth == 0:
                break
        i += 1
    block = source[start : i + 1]
    # 去掉註解，避免註解裡的 val 字樣誤入
    block = re.sub(r"/\*.*?\*/", "", block, flags=re.S)
    block = re.sub(r"//[^\n]*", "", block)
    return re.findall(r"\bval\s+(\w+)\s*:", block)


# 映射表：欄位路徑 -> (導出鍵 [(段, 鍵)], 匯入端證據字串, ImportPlan 欄位)
# 段：profile / settings（信封兩段）/ custom / preset / reftarget（巢狀物件鍵）
#     native-metro（nativeMetronome* 物件內 StateJson 形狀鍵＝欄位名）
# excluded：刻意不進備份，須附理由。
M = {}


def reg(path, export, needle, plan):
    M[path] = {"export": export, "needle": needle, "plan": plan}


def excluded(path, reason):
    M[path] = {"excluded": reason}


# --- AppState ---
excluded("AppState.version", "信封 v=1 表達格式版本，非用戶狀態")
reg("AppState.tunerSettings", [], None, None)  # 子欄位逐項登記於 TunerSettings.*
reg("AppState.pitchMode", [("profile", "pitchMode")], '"pitchMode"', "pitchMode")
reg("AppState.selectedInstrumentId", [("profile", "selectedInstId")], '"selectedInstId"', "selectedInstrumentId")
reg("AppState.favoriteInstrumentIds", [("profile", "favoriteInstIds")], '"favoriteInstIds"', "favoriteInstrumentIds")
reg("AppState.customInstruments", [("profile", "customInstruments")], '"customInstruments"', "customInstruments")
reg("AppState.droneTimbre", [("profile", "droneTimbre")], '"droneTimbre"', "droneTimbre")
reg("AppState.droneFollow", [("profile", "droneFollow")], '"droneFollow"', "droneFollow")
reg("AppState.metronomeSettings", [("profile", "nativeMetronomeSettings")], '"nativeMetronomeSettings"', "metronomeSettings")
reg("AppState.metronomeUserPresets", [("profile", "metroPresets")], '"metroPresets"', "metronomeUserPresets")
reg("AppState.appMode", [("settings", "mode")], '"mode"', "appMode")
reg("AppState.tunerDisplayMode", [("settings", "tunerDisplayMode")], '"tunerDisplayMode"', "tunerDisplayMode")
reg("AppState.themePreference",
    [("settings", "themeMode"), ("settings", "nativeThemeMode")],
    '"nativeThemeMode"', "themePreference")
reg("AppState.dynamicColorEnabled", [("settings", "dynamicColorEnabled")], '"dynamicColorEnabled"', "dynamicColorEnabled")
reg("AppState.language", [("settings", "lang")], '"lang"', "language")
reg("AppState.glassOpacity", [("settings", "glassAlpha")], '"glassAlpha"', "glassOpacity")
reg("AppState.primaryInstrumentId", [("profile", "primaryInstId")], '"primaryInstId"', "primaryInstrumentId")
reg("AppState.autoMicOnEnter", [("profile", "autoMicOnEnter")], '"autoMicOnEnter"', "autoMicOnEnter")
reg("AppState.metronomeDefault", [("profile", "nativeMetronomeDefault")], '"nativeMetronomeDefault"', "metronomeDefault")
reg("AppState.bgKind", [("profile", "bgKind"), ("settings", "bgKind")], '"bgKind"', "bgKind")
reg("AppState.bgColor", [("profile", "bgColor"), ("settings", "bgColor")], '"bgColor"', "bgColorHex")
for flag in ("guzhengFavMigrationDone", "displayModeV9Migrated", "autoMicDefaultV15Migrated"):
    excluded(f"AppState.{flag}", "一次性遷移旗標，載入期 applyLoadMigrations 已立起，匯入不應翻轉")

# --- TunerSettings ---
reg("TunerSettings.a4", [("profile", "defaultA4")], '"defaultA4"', "a4")
reg("TunerSettings.toleranceCents", [("profile", "tolerance")], '"tolerance"', "toleranceCents")
reg("TunerSettings.damping", [("profile", "damping")], '"damping"', "damping")
reg("TunerSettings.noiseGate", [("profile", "noiseGate")], '"noiseGate"', "noiseGate")
reg("TunerSettings.temperament", [("profile", "temperament")], '"temperament"', "temperament")
reg("TunerSettings.justTonicPc", [("profile", "justTonicPc")], '"justTonicPc"', "justTonicPc")
reg("TunerSettings.hapticsOn", [("settings", "hapticsOn")], '"hapticsOn"', "hapticsOn")
reg("TunerSettings.soundsOn", [("settings", "soundsOn")], '"soundsOn"', "soundsOn")
reg("TunerSettings.tuningHapticsOn", [("settings", "tuningHapticsOn")], '"tuningHapticsOn"', "tuningHapticsOn")

# --- MetronomeSettings（目前值與預設各一份，皆走 nativeMetronome* 物件；
#     預設另有母本 default* 形狀供網頁版，見下方 WEB_METRO_KEYS）---
for f in ("bpm", "beatsPerBar", "beatUnit", "dottedBeat", "subdivision", "timbre",
          "beatAccents", "bluetoothCompMs", "gapEnabled", "gapSoundBars",
          "gapSilentBars", "groupingBySignature"):
    reg(f"MetronomeSettings.{f}", [("native-metro", f)], None, "metronomeSettings")

# --- Instrument（customInstruments 巢狀物件）---
for f, key in (("id", "id"), ("category", "cat"), ("categoryLabel", "catLabel"),
               ("name", "name"), ("englishName", "en"), ("keyName", "keyName"),
               ("transposition", "trans"), ("minFrequency", "minF"),
               ("maxFrequency", "maxF"), ("refTargets", "refTargets"),
               ("stringNotes", "stringNotes"), ("isGuzheng", "isGuzheng"),
               ("isCustom", "isCustom")):
    reg(f"Instrument.{f}", [("custom", key)], f'"{key}"', "customInstruments")

# --- InstrumentRefTarget ---
for f in ("note", "label"):
    reg(f"InstrumentRefTarget.{f}", [("reftarget", f)], f'"{f}"', "customInstruments")

# --- MetronomePreset（metroPresets 巢狀物件）---
for f in ("id", "name", "bpm", "beats", "noteUnit", "subdivision", "timbre", "builtin"):
    reg(f"MetronomePreset.{f}", [("preset", f)], f'"{f}"', "metronomeUserPresets")

# 母本形狀附加鍵（非原生欄位本身：節拍器預設的網頁版呈現＋背景圖 data URL）
WEB_EXTRA_KEYS = {
    "profile": {"defaultBpm", "defaultBeats", "defaultNoteUnit", "dottedBeat",
                "defaultTimbre", "defaultSubdivision", "defaultBeatAccents",
                "defaultBluetoothCompMs", "defaultGapEnabled", "defaultGapSoundBars",
                "defaultGapSilentBars", "defaultGrouping", "customBgDataUrl"},
    "settings": {"customBgDataUrl"},
}
ENVELOPE_KEYS = {"app", "v", "bgOmitted", "profile", "settings"}
# ImportPlan 審計面欄位（不套用到狀態）
PLAN_AUDIT_FIELDS = {"unmappedKeys", "warnings", "summaryLines"}


def main() -> int:
    failures: list[str] = []

    def check(cond: bool, msg: str):
        if not cond:
            failures.append(msg)

    exporter = read("BackupExporter.kt")
    importer = read("BackupImporter.kt")
    repository = read("SettingsRepository.kt")
    state_json = read("StateJson.kt")

    # 1. 模型欄位集合 == 映射表（新增欄位未登記即失敗）
    models = {
        "AppState": constructor_fields(read("AppState.kt"), "AppState"),
        "TunerSettings": constructor_fields(read("TunerSettings.kt"), "TunerSettings"),
        "MetronomeSettings": constructor_fields(read("MetronomeSettings.kt"), "MetronomeSettings"),
        "MetronomePreset": constructor_fields(read("MetronomeSettings.kt"), "MetronomePreset"),
        "Instrument": constructor_fields(read("Instrument.kt"), "Instrument"),
        "InstrumentRefTarget": constructor_fields(read("Instrument.kt"), "InstrumentRefTarget"),
    }
    model_paths = {f"{cls}.{f}" for cls, fields in models.items() for f in fields}
    check(model_paths == set(M),
          f"模型欄位與映射表不一致：未登記={sorted(model_paths - set(M))} "
          f"多登記={sorted(set(M) - model_paths)}")

    # 2. 匯入端 KNOWN 鍵集合；證據搜尋時剝除 KNOWN 區塊（免自我證明）
    def known_keys(name: str) -> set[str]:
        m = re.search(rf"private val {name} = setOf\((.*?)\)", importer, flags=re.S)
        assert m, f"找不到 {name}"
        return set(re.findall(r'"(\w+)"', m.group(1)))

    known = {"profile": known_keys("KNOWN_PROFILE_KEYS"),
             "settings": known_keys("KNOWN_SETTINGS_KEYS")}
    importer_body = re.sub(r"private val KNOWN_\w+_KEYS = setOf\(.*?\)", "",
                           importer, flags=re.S)

    # 3. 逐欄位：導出鍵存在、匯入端認識且有讀取證據、計劃欄位被套用
    exporter_put_keys = set(re.findall(r'\bput\(\s*"(\w+)"', exporter))
    classified: set[str] = set(ENVELOPE_KEYS)
    for path, entry in sorted(M.items()):
        if "excluded" in entry:
            continue
        for section, key in entry["export"]:
            classified.add(key)
            if section == "native-metro":
                # 物件內鍵由 StateJson 編解碼（導出端須真的呼叫它）
                check("StateJson.encodeMetronomeSettings" in exporter,
                      "導出端未呼叫 StateJson.encodeMetronomeSettings")
                check(f'put("{key}"' in state_json,
                      f"{path}: StateJson.encode 未寫鍵 {key}")
                check(f'"{key}"' in state_json.split("decodeMetronomeSettings", 1)[-1],
                      f"{path}: StateJson.decode 未讀鍵 {key}")
                check("StateJson.decodeMetronomeSettings" in importer_body,
                      "匯入端未呼叫 StateJson.decodeMetronomeSettings")
            else:
                check(key in exporter_put_keys,
                      f"{path}: BackupExporter 未寫出鍵 {key}")
                if section in known:
                    check(key in known[section],
                          f"{path}: 鍵 {key} 不在 KNOWN_{section.upper()}_KEYS（匯入會進未映射）")
        if entry["needle"]:
            check(entry["needle"] in importer_body,
                  f"{path}: BackupImporter 無讀取證據 {entry['needle']}")
        if entry["plan"]:
            check(f"plan.{entry['plan']}" in repository,
                  f"{path}: applyImport 未套用 plan.{entry['plan']}")

    # 4. 導出鍵全分類、KNOWN 鍵全被導出（雙向不漂移）
    for section, keys in WEB_EXTRA_KEYS.items():
        classified |= keys
        for key in keys:
            check(key in exporter_put_keys, f"母本附加鍵 {key} 未被導出")
            check(key in known[section], f"母本附加鍵 {key} 不在 KNOWN_{section.upper()}_KEYS")
    # classified 另含 native-metro 物件內鍵（由 StateJson 寫出，非導出端 put）
    check(exporter_put_keys <= classified,
          f"BackupExporter 寫出未分類鍵：{sorted(exporter_put_keys - classified)}")
    for section, keys in known.items():
        check(keys <= exporter_put_keys,
              f"KNOWN_{section.upper()}_KEYS 有從未導出的鍵：{sorted(keys - exporter_put_keys)}")

    # 5. ImportPlan 欄位全被 applyImport 消費（審計面除外）
    plan_fields = constructor_fields(importer, "ImportPlan")
    for f in plan_fields:
        if f in PLAN_AUDIT_FIELDS:
            continue
        check(f"plan.{f}" in repository, f"ImportPlan.{f} 未被 applyImport 套用")

    # 6. 舊版相容守衛在位：缺鍵退原語義、明示 null 與缺鍵區分、背景省略不清圖
    for needle, why in (
        ("metronomeDefaultSet", "nativeMetronomeDefault 明示 null／缺鍵區分"),
        ("JSONObject.NULL", "導出端明示未設默認"),
        ("clearCustomBgImage", "背景非 image 清舊圖、省略不清圖"),
        ("selectedInstrumentId ?: primary", "舊備份選中收斂 primary"),
    ):
        check(needle in importer + exporter + repository, f"缺舊版相容守衛：{why}（{needle}）")

    total = len(model_paths)
    excluded_n = sum(1 for e in M.values() if "excluded" in e)
    print(f"模型持久化欄位 {total} 個：備份映射 {total - excluded_n} 個，"
          f"刻意排除 {excluded_n} 個（version＋3 遷移旗標）")
    print(f"導出鍵 {len(exporter_put_keys)} 個全分類；"
          f"KNOWN profile {len(known['profile'])}／settings {len(known['settings'])} 鍵全被導出")
    print(f"ImportPlan 欄位 {len(plan_fields)} 個（審計面 {len(PLAN_AUDIT_FIELDS)} 個除外全被套用）")
    if failures:
        print("\n失敗：")
        for f in failures:
            print(f"  ✗ {f}")
        return 1
    print("往返欄位核對通過：state ＝ export ＝ import")
    return 0


if __name__ == "__main__":
    sys.exit(main())
