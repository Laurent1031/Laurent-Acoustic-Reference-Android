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

def translation(lang, key):
    """查表順序比照 iOS L10n：母本字典 → supplement → stray。回 None 表示缺譯。"""
    if lang == "zh-CN":
        return key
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
kt.append("    )\n}\n")
(APP / "java/com/laurent/acousticreference/data/L10nStrings.kt").write_text("".join(kt), encoding="utf-8")

print("total keys:", len(keys))
for lang in LANGS:
    print(f"{lang}: {stats[lang]}/{len(keys)}")
print("dict langs:", {k: len(v) for k, v in dict_seg.items()})
print("supp langs:", {k: len(v) for k, v in supp_by_lang.items()})
print("stray keys:", list(stray.keys()))
