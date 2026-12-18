#!/usr/bin/env python3
"""自 iOS Resources/localization.json 生成 Android 字串資源。

來源結構（已核實）：
- dict: {lang: {zh-CN源串: 譯文}}，lang ∈ zh-TW/en/ja/ko/de/fr/ru（zh-CN 為源語，恆等）
- supplement: {lang: {zh-CN源串: 譯文}}（原生專屬字串，同上 7 語）
- prefixes: [源串...]（前綴串，併入鍵集）
- 頂層另有一筆游離鍵 "第 %d 拍"（值為 {lang: 譯文}），一併併入。

輸出：
- app/src/main/res/values/strings_i18n.xml          （預設 = zh-TW，缺譯回源串，保證全鍵存在）
- app/src/main/res/values-zh-rTW/strings_i18n.xml   （zh-TW）
- app/src/main/res/values-zh-rCN/strings_i18n.xml   （源串恆等）
- app/src/main/res/values-{en,ja,ko,de,fr,ru}/strings_i18n.xml（缺譯不寫該鍵，Android 自動回退預設 zh-TW）
- data/L10nStrings.kt（源串 → R.string 對照表，供 L10n 服務按源串查表，比照 iOS L10n.t(源串) 模型）
"""
import json, re, sys
from pathlib import Path

SRC = Path.home() / "workspace/laurent-acoustic-reference-ios/AcousticReference/Resources/localization.json"
APP = Path.home() / "workspace/laurent-acoustic-reference-android/app/src/main"
LANGS = ["zh-TW", "zh-CN", "en", "ja", "ko", "de", "fr", "ru"]
QUAL = {"zh-TW": "values-zh-rTW", "zh-CN": "values-zh-rCN", "en": "values-en",
        "ja": "values-ja", "ko": "values-ko", "de": "values-de", "fr": "values-fr", "ru": "values-ru"}

data = json.loads(SRC.read_text(encoding="utf-8"))
dict_seg = data.get("dict", {})
supp_seg = data.get("supplement", {})

# supplement 在 localization.json 中是 {lang: {key: value}}；tools 原始檔是 {key: {lang: value}}，兩形都兼容。
supp_by_lang = {}
if supp_seg:
    first_key = next(iter(supp_seg))
    if first_key in LANGS:  # {lang: {key: val}}
        supp_by_lang = {k: v for k, v in supp_seg.items() if isinstance(v, dict)}
    else:  # {key: {lang: val}}
        for key, per in supp_seg.items():
            if key.startswith("_") or not isinstance(per, dict):
                continue
            for lang, val in per.items():
                supp_by_lang.setdefault(lang, {})[key] = val

# 游離頂層鍵（值為 {lang: 譯文} 的條目）
stray = {}
for k, v in data.items():
    if k not in ("version", "sourceLanguage", "defaultLanguage", "languages", "prefixes", "dict", "supplement") \
       and isinstance(v, dict):
        stray[k] = v


# --- Android 端專屬補鍵（2026-12-19 三功能頁 i18n 接線）---
# iOS localization.json 未收錄的源串在此補齊 8 語言，追加於鍵集尾端
# （txt_0540 起），不擾動既有 txt 編號。ALIASES：instruments.json 的
# zh-TW 渲染名（樂器名／分類名）映射到字典 zh-CN 源串、共用同一資源，
# 使 L10n.t(目錄名) 可命中。
EXTRA_ANDROID = {
 "开始校音": {"zh-TW":"開始校音","en":"Start Tuning","ja":"チューニング開始","ko":"조율 시작","de":"Stimmen starten","fr":"Commencer l'accordage","ru":"Начать настройку"},
 "轻点开始校音": {"zh-TW":"輕點開始校音","en":"Tap to start tuning","ja":"タップしてチューニング開始","ko":"탭하여 조율 시작","de":"Tippen, um zu stimmen","fr":"Touchez pour accorder","ru":"Нажмите, чтобы начать настройку"},
 "点按定格": {"zh-TW":"點按定格","en":"Tap to freeze","ja":"タップで固定","ko":"탭하여 고정","de":"Tippen zum Einfrieren","fr":"Touchez pour figer","ru":"Нажмите, чтобы зафиксировать"},
 "节拍提示": {"zh-TW":"節拍提示","en":"Beat hint","ja":"ビートヒント","ko":"박자 힌트","de":"Takthinweis","fr":"Indication du temps","ru":"Подсказка ритма"},
 "附点计拍": {"zh-TW":"附點計拍","en":"Dotted beat","ja":"付点拍","ko":"점음표 박","de":"Punktierter Schlag","fr":"Temps pointé","ru":"Счёт с точкой"},
 "以附点四分音符为一拍（6/8、9/8、12/8）": {"zh-TW":"以附點四分音符為一拍（6/8、9/8、12/8）","en":"Count a dotted quarter note as one beat (6/8, 9/8, 12/8)","ja":"付点四分音符を1拍とする（6/8、9/8、12/8）","ko":"점4분음표를 한 박으로 셉니다 (6/8, 9/8, 12/8)","de":"Punktierte Viertelnote als einen Schlag zählen (6/8, 9/8, 12/8)","fr":"Compter une noire pointée comme un temps (6/8, 9/8, 12/8)","ru":"Считать четверть с точкой одной долей (6/8, 9/8, 12/8)"},
 "内置": {"zh-TW":"內建","en":"Built-in","ja":"内蔵","ko":"내장","de":"Integriert","fr":"Intégrés","ru":"Встроенные"},
 "我的预设": {"zh-TW":"我的預設","en":"My presets","ja":"マイプリセット","ko":"내 프리셋","de":"Meine Presets","fr":"Mes préréglages","ru":"Мои пресеты"},
 "预设名称": {"zh-TW":"預設名稱","en":"Preset name","ja":"プリセット名","ko":"프리셋 이름","de":"Preset-Name","fr":"Nom du préréglage","ru":"Название пресета"},
 "删除预设": {"zh-TW":"刪除預設","en":"Delete preset","ja":"プリセットを削除","ko":"프리셋 삭제","de":"Preset löschen","fr":"Supprimer le préréglage","ru":"Удалить пресет"},
 "确定要删除当前预设吗？此操作无法撤销。": {"zh-TW":"確定要刪除目前預設嗎？此操作無法復原。","en":"Delete the current preset? This cannot be undone.","ja":"現在のプリセットを削除しますか？この操作は取り消せません。","ko":"현재 프리셋을 삭제할까요? 되돌릴 수 없습니다.","de":"Aktuelles Preset löschen? Dies kann nicht rückgängig gemacht werden.","fr":"Supprimer le préréglage actuel ? Cette action est irréversible.","ru":"Удалить текущий пресет? Это действие нельзя отменить."},
 "自订渐速": {"zh-TW":"自訂漸速","en":"Custom tempo ramp","ja":"カスタムテンポランプ","ko":"사용자 지정 템포 변화","de":"Eigene Tempoänderung","fr":"Rampe de tempo personnalisée","ru":"Своё изменение темпа"},
 "每步小节": {"zh-TW":"每步小節","en":"Bars per step","ja":"1ステップの小節数","ko":"단계당 마디","de":"Takte pro Schritt","fr":"Mesures par étape","ru":"Тактов на шаг"},
 "每步增减": {"zh-TW":"每步增減","en":"Change per step","ja":"1ステップの増減","ko":"단계당 증감","de":"Änderung pro Schritt","fr":"Variation par étape","ru":"Изменение на шаг"},
 "也可直接点按节拍圆点逐拍调整重音等级。": {"zh-TW":"也可直接點按節拍圓點逐拍調整重音等級。","en":"You can also tap the beat dots to adjust each beat's accent level.","ja":"ビートドットをタップして各拍のアクセントを調整することもできます。","ko":"박자 점을 탭하여 각 박의 강세를 조정할 수도 있습니다.","de":"Sie können auch auf die Taktpunkte tippen, um die Betonung jeder Zählzeit anzupassen.","fr":"Vous pouvez aussi toucher les points pour régler l'accent de chaque temps.","ru":"Можно также нажимать на точки долей, чтобы настроить акцент каждой доли."},
 "清除分组": {"zh-TW":"清除分組","en":"Clear grouping","ja":"グルーピングをクリア","ko":"그룹 지우기","de":"Gruppierung löschen","fr":"Effacer le groupement","ru":"Сбросить группировку"},
 "减少": {"zh-TW":"減少","en":"Decrease","ja":"減らす","ko":"줄이기","de":"Verringern","fr":"Diminuer","ru":"Уменьшить"},
 "增加": {"zh-TW":"增加","en":"Increase","ja":"増やす","ko":"늘리기","de":"Erhöhen","fr":"Augmenter","ru":"Увеличить"},
 "删除该组": {"zh-TW":"刪除該組","en":"Delete this group","ja":"このグループを削除","ko":"이 그룹 삭제","de":"Diese Gruppe löschen","fr":"Supprimer ce groupe","ru":"Удалить эту группу"},
 "套用分组": {"zh-TW":"套用分組","en":"Apply grouping","ja":"グルーピングを適用","ko":"그룹 적용","de":"Gruppierung übernehmen","fr":"Appliquer le groupement","ru":"Применить группировку"},
 "进行中：%d → %d": {"zh-TW":"進行中：%d → %d","en":"In progress: %d → %d","ja":"実行中：%d → %d","ko":"진행 중: %d → %d","de":"Läuft: %d → %d","fr":"En cours : %d → %d","ru":"Выполняется: %d → %d"},
 "第 %d 组": {"zh-TW":"第 %d 組","en":"Group %d","ja":"グループ %d","ko":"%d번째 그룹","de":"Gruppe %d","fr":"Groupe %d","ru":"Группа %d"},
 "合计 %d / %d": {"zh-TW":"合計 %d / %d","en":"Total %d / %d","ja":"合計 %d / %d","ko":"합계 %d / %d","de":"Gesamt %d / %d","fr":"Total %d / %d","ru":"Итого %d / %d"},
 "新增自订乐器": {"zh-TW":"新增自訂樂器","en":"Add custom instrument","ja":"カスタム楽器を追加","ko":"사용자 지정 악기 추가","de":"Eigenes Instrument hinzufügen","fr":"Ajouter un instrument personnalisé","ru":"Добавить свой инструмент"},
 "搜索乐器": {"zh-TW":"搜尋樂器","en":"Search instruments","ja":"楽器を検索","ko":"악기 검색","de":"Instrumente suchen","fr":"Rechercher un instrument","ru":"Поиск инструментов"},
 "取消收藏": {"zh-TW":"取消收藏","en":"Remove from favorites","ja":"お気に入りから削除","ko":"즐겨찾기 해제","de":"Aus Favoriten entfernen","fr":"Retirer des favoris","ru":"Убрать из избранного"},
 "加入收藏": {"zh-TW":"加入收藏","en":"Add to favorites","ja":"お気に入りに追加","ko":"즐겨찾기에 추가","de":"Zu Favoriten hinzufügen","fr":"Ajouter aux favoris","ru":"Добавить в избранное"},
 "名称": {"zh-TW":"名稱","en":"Name","ja":"名前","ko":"이름","de":"Name","fr":"Nom","ru":"Название"},
 "请输入名称": {"zh-TW":"請輸入名稱","en":"Please enter a name","ja":"名前を入力してください","ko":"이름을 입력하세요","de":"Bitte Namen eingeben","fr":"Veuillez saisir un nom","ru":"Введите название"},
 "英文名（选填）": {"zh-TW":"英文名（選填）","en":"English name (optional)","ja":"英語名（任意）","ko":"영어 이름 (선택)","de":"Englischer Name (optional)","fr":"Nom en anglais (facultatif)","ru":"Название на английском (необязательно)"},
 "调号（选填，如 1 = E♭）": {"zh-TW":"調號（選填，如 1 = E♭）","en":"Key (optional, e.g. 1 = E♭)","ja":"調号（任意、例：1 = E♭）","ko":"조표 (선택, 예: 1 = E♭)","de":"Tonart (optional, z. B. 1 = E♭)","fr":"Tonalité (facultatif, ex. 1 = E♭)","ru":"Тональность (необязательно, напр. 1 = E♭)"},
 "最低音": {"zh-TW":"最低音","en":"Lowest note","ja":"最低音","ko":"최저음","de":"Tiefster Ton","fr":"Note la plus grave","ru":"Самая низкая нота"},
 "最高音": {"zh-TW":"最高音","en":"Highest note","ja":"最高音","ko":"최고음","de":"Höchster Ton","fr":"Note la plus aiguë","ru":"Самая высокая нота"},
 "归属分类": {"zh-TW":"歸屬分類","en":"Category","ja":"カテゴリ","ko":"분류","de":"Kategorie","fr":"Catégorie","ru":"Категория"},
 "%s 降低": {"zh-TW":"%s 降低","en":"Lower %s","ja":"%sを下げる","ko":"%s 낮추기","de":"%s senken","fr":"Baisser %s","ru":"Понизить %s"},
 "%s 升高": {"zh-TW":"%s 升高","en":"Raise %s","ja":"%sを上げる","ko":"%s 높이기","de":"%s erhöhen","fr":"Hausser %s","ru":"Повысить %s"},
 "确定要删除「%s」吗？此操作无法撤销。": {"zh-TW":"確定要刪除「%s」嗎？此操作無法復原。","en":"Delete \u201c%s\u201d? This cannot be undone.","ja":"「%s」を削除しますか？この操作は取り消せません。","ko":"「%s」을(를) 삭제할까요? 되돌릴 수 없습니다.","de":"\u201e%s\u201c löschen? Dies kann nicht rückgängig gemacht werden.","fr":"Supprimer « %s » ? Cette action est irréversible.","ru":"Удалить «%s»? Это действие нельзя отменить."},
 "至少保留一个收藏": {"zh-TW":"至少保留一個收藏","en":"Keep at least one favorite","ja":"お気に入りを最低1つ残してください","ko":"즐겨찾기를 최소 하나 유지하세요","de":"Mindestens einen Favoriten behalten","fr":"Conservez au moins un favori","ru":"Оставьте хотя бы один избранный инструмент"},
 "音高轨迹，点按定格": {"zh-TW":"音高軌跡，點按定格","en":"Pitch trace, tap to freeze","ja":"音高トレース、タップで固定","ko":"음정 궤적, 탭하여 고정","de":"Tonhöhenverlauf, tippen zum Einfrieren","fr":"Trace de hauteur, touchez pour figer","ru":"График высоты, нажмите, чтобы зафиксировать"},
}
ALIASES = {
 "中音薩克斯":"中音萨克斯","高音薩克斯":"高音萨克斯","次中音薩克斯":"次中音萨克斯",
 "上低音薩克斯":"上低音萨克斯","長笛":"长笛","雙簧管":"双簧管","英國管":"英国管",
 "降B單簧管":"降B单簧管","A調單簧管":"A调单簧管","大管（巴松）":"大管 (巴松)",
 "降B調小號":"降B调小号","C調小號":"C调小号","F調圓號":"F调圆号","長號":"长号",
 "大號":"大号","交響鋼琴":"交响钢琴","豎琴":"竖琴","古箏（21弦）":"古筝 (21弦)",
 "揚琴":"扬琴","C調曲笛":"C调曲笛","D調曲笛":"D调曲笛","F調梆笛":"F调梆笛",
 "G調梆笛":"G调梆笛","G調洞簫":"G调洞箫","F調洞簫":"F调洞箫","D調嗩吶":"D调唢呐",
 "G調嗩吶":"G调唢呐","四弦貝斯":"四弦贝斯","五弦貝斯":"五弦贝斯",
 "西洋管樂":"西洋管乐","弦樂鍵盤":"弦乐键盘","民族樂團":"民族乐团",
 "現代樂隊":"现代乐队","自訂":"自订",
}

# 鍵集（保持穩定順序：dict zh-TW 出現序 → supplement → prefixes → stray）
keys, seen = [], set()
def add(k):
    if k and k not in seen:
        seen.add(k); keys.append(k)
for lang_map in dict_seg.values():
    for k in lang_map: add(k)
for lang_map in supp_by_lang.values():
    for k in lang_map: add(k)
for k in data.get("prefixes", []): add(k)
for k in stray: add(k)
for k in EXTRA_ANDROID: add(k)

def translation(lang, key):
    """查表順序比照 iOS L10n：母本字典 → supplement → stray。回 None 表示缺譯。"""
    if lang == "zh-CN":
        return key
    if key in EXTRA_ANDROID:
        return EXTRA_ANDROID[key].get(lang)
    m = dict_seg.get(lang, {})
    if key in m: return m[key]
    m = supp_by_lang.get(lang, {})
    if key in m: return m[key]
    if key in stray and lang in stray[key]: return stray[key][lang]
    return None

FMT_RE = re.compile(r"%(\d+)\$[@df]s?|%[@df]|%ld|%lu|%lld")
def convert_format(s):
    """iOS/母本格式符 → Android：%@→%s、%ld→%d、%1$@→%1$s 等；字面 % 轉 %%。"""
    out, i = [], 0
    while i < len(s):
        ch = s[i]
        if ch == "%":
            m = re.match(r"%(\d+)\$([@dfs])", s[i:])
            if m:
                out.append("%" + m.group(1) + "$" + ("s" if m.group(2) == "@" else m.group(2))); i += len(m.group(0)); continue
            m = re.match(r"%(lld|ld|lu|@|d|f|s)", s[i:])
            if m:
                tok = m.group(1)
                out.append("%s" if tok == "@" else "%d" if tok in ("ld", "lu", "lld") else "%" + tok)
                i += len(m.group(0)); continue
            out.append("%%"); i += 1; continue
        out.append(ch); i += 1
    return "".join(out)

def esc(s):
    s = convert_format(s)
    s = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")
    s = s.replace('"', '\\"').replace("'", "\\'")
    s = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    if s.startswith("@"): s = "\\" + s
    if s.startswith("?"): s = "\\" + s
    return s

def res_name(idx):
    return f"txt_{idx:04d}"

stats = {}
for lang in LANGS:
    present = sum(1 for k in keys if translation(lang, k) is not None)
    stats[lang] = present

header = ('<?xml version="1.0" encoding="utf-8"?>\n'
          '<!-- 自動生成，請勿手改：來源為 iOS 版 Resources/localization.json'
          '（母本字典＋supplement＋prefixes），由 tools/gen_i18n.py 抽取。 -->\n<resources>\n')
for lang in LANGS:
    folder = APP / "res" / QUAL[lang]
    folder.mkdir(parents=True, exist_ok=True)
    lines = [header]
    for i, k in enumerate(keys):
        v = translation(lang, k)
        if v is None:
            if lang == "zh-TW":
                v = k  # 預設語言缺譯回源串（比照 iOS 查表末端回源串）
            else:
                continue  # 其餘語言缺譯不寫，Android 回退 values/ 預設（zh-TW）
        lines.append(f'    <string name="{res_name(i)}">{esc(v)}</string>\n')
    lines.append("</resources>\n")
    (folder / "strings_i18n.xml").write_text("".join(lines), encoding="utf-8")

# 預設 values/ = zh-TW 全量（同 values-zh-rTW 內容另加 app 預設）
default_dir = APP / "res" / "values"
(default_dir / "strings_i18n.xml").write_text(
    (APP / "res" / QUAL["zh-TW"] / "strings_i18n.xml").read_text(encoding="utf-8"), encoding="utf-8")

# L10nStrings.kt 對照表
def kt_str(s):
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$").replace("\n", "\\n") + '"'
kt = ["package com.laurent.acousticreference.data\n\n",
      "import com.laurent.acousticreference.R\n\n",
      "/**\n * 自動生成，請勿手改：zh-CN 源串 → 字串資源 id 對照表。\n",
      " * 來源：iOS 版 Resources/localization.json（母本字典＋supplement＋prefixes），\n",
      " * 與 res/values*/strings_i18n.xml 同批生成（tools/gen_i18n.py）。\n */\n",
      "object L10nStrings {\n    val RES_ID: Map<String, Int> = mapOf(\n"]
for i, k in enumerate(keys):
    kt.append(f"        {kt_str(k)} to R.string.{res_name(i)},\n")
for alias, target in ALIASES.items():
    if alias not in seen and target in seen:
        kt.append(f"        {kt_str(alias)} to R.string.{res_name(keys.index(target))},\n")
kt.append("    )\n}\n")
(APP / "java/com/laurent/acousticreference/data/L10nStrings.kt").write_text("".join(kt), encoding="utf-8")

print("total keys:", len(keys))
for lang in LANGS:
    print(f"{lang}: {stats[lang]}/{len(keys)}")
print("dict langs:", {k: len(v) for k, v in dict_seg.items()})
print("supp langs:", {k: len(v) for k, v in supp_by_lang.items()})
print("stray keys:", list(stray.keys()))
