#!/usr/bin/env python3
"""Generate Moonlight Shell Settings Schema Protocol v1 JSON from Artemis preferences.xml."""

import json
import pathlib
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / "app" / "src" / "main" / "res"
OUT = ROOT / "app" / "src" / "main" / "assets" / "ui-schema" / "settings-schema.android.json"

NS_ANDROID = "{http://schemas.android.com/apk/res/android}"
NS_SEEKBAR = "{http://schemas.moonlight-stream.com/apk/res/seekbar}"

CATEGORY_MAP = {
    "category_video_settings": ("basic", "基础", "monitor"),
    "音频设置": ("basic", "基础", "monitor"),
    "主机设置": ("host", "主机", "server"),
    "通用设置": ("host", "主机", "server"),
    "category_ui_settings": ("interface", "界面", "sparkles"),
    "category_perf_monitor_settings": ("interface", "界面", "sparkles"),
    "category_input_settings": ("input", "输入", "keyboard"),
    "category_virtual_trackpad_settings": ("input", "输入", "keyboard"),
    "category_gamepad_settings": ("gamepad", "手柄", "gamepad"),
    "category_onscreen_controls": ("gamepad", "手柄", "gamepad"),
    "category_special_key_layout": ("gamepad", "手柄", "gamepad"),
    "category_advanced_settings": ("advanced", "高级", "sliders"),
    "category_settings_misc": ("advanced", "高级", "sliders"),
}

CATEGORY_ORDER = ["basic", "host", "interface", "input", "gamepad", "advanced"]

GLOBAL_ONLY_KEYS = {
    "list_languages",
    "checkbox_small_icon_mode",
    "checkbox_disable_warnings",
    "checkbox_enable_post_stream_toast",
    "import_keyboard_file",
    "export_keyboard_file",
    "import_special_button_file",
    "share_performance_logs",
    "option_view_shared_pref_logs",
    "option_help_custom_keys",
    "pref_debug_info",
    "option_software_release",
    "option_follow_update",
    "option_reset_osc_preference",
    "option_reset_osc",
    "status.gamepad",
    "action.openNativeSettings",
    "action.resetDefaults",
}

KNOWN_ACTION_MAP = {
    "option_reset_osc_preference": {
        "buttonLabel": "重置",
        "actionId": "resetOsc",
        "danger": True,
        "confirm": {
            "title": "重置屏幕控制按钮布局？",
            "message": "将清除所有自定义的虚拟手柄按键位置与大小。",
            "confirmLabel": "重置",
            "danger": True,
        },
    },
    "option_reset_osc": {
        "buttonLabel": "重置",
        "actionId": "resetKeyboardLayout",
        "danger": True,
        "confirm": {
            "title": "重置特殊按键布局？",
            "message": "将清除当前布局方案下的全部自定义按键。",
            "confirmLabel": "重置",
            "danger": True,
        },
    },
    "import_keyboard_file": {
        "buttonLabel": "去原生设置导入",
        "actionId": "openNativeSettings",
    },
    "export_keyboard_file": {
        "buttonLabel": "去原生设置导出",
        "actionId": "openNativeSettings",
    },
    "import_special_button_file": {
        "buttonLabel": "去原生设置导入",
        "actionId": "openNativeSettings",
    },
    "share_performance_logs": {
        "buttonLabel": "分享日志",
        "actionId": "sharePerformanceLogs",
    },
    "pref_debug_info": {
        "buttonLabel": "查看",
        "actionId": "openDebugInfo",
    },
}

DEFAULT_SLIDER_VALUES = {
    "seekbar_bitrate_kbps": 20000,
    "seekbar_metered_bitrate_kbps": 0,
}

EXTRA_URLS: dict[str, str] = {}


def load_strings(path: pathlib.Path) -> dict[str, str]:
    out: dict[str, str] = {}
    if not path.exists():
        return out
    for el in ET.parse(path).getroot().findall("string"):
        name = el.attrib.get("name", "")
        text = "".join(el.itertext())
        text = text.replace("\\n", " ").replace("\\'", "'").replace('\\"', '"').strip()
        if name:
            out[name] = text
    return out


def load_arrays(path: pathlib.Path) -> dict[str, list[str]]:
    out: dict[str, list[str]] = {}
    if not path.exists():
        return out
    for el in ET.parse(path).getroot().findall("string-array"):
        name = el.attrib.get("name", "")
        if name:
            out[name] = ["".join(i.itertext()).strip() for i in el.findall("item")]
    return out


def main() -> int:
    zh = load_strings(RES / "values-zh-rCN" / "strings.xml")
    en = load_strings(RES / "values" / "strings.xml")
    arrays = load_arrays(RES / "values" / "arrays.xml")

    def resolve_str(raw: str | None) -> str:
        if not raw:
            return ""
        if raw in EXTRA_URLS:
            return EXTRA_URLS[raw]
        if raw.startswith("@string/"):
            k = raw[8:]
            if k in zh:
                return zh[k]
            if k in en:
                return en[k]
            return ""
        return raw.replace("\\n", " ").replace("\\'", "'").strip()

    def resolve_array(raw: str | None) -> list[str]:
        if not raw or not raw.startswith("@array/"):
            return []
        vals = arrays.get(raw[7:], [])
        return [resolve_str(v) if v.startswith("@string/") else v for v in vals]

    prefs_root = ET.parse(RES / "xml" / "preferences.xml").getroot()

    cat_buckets: dict[str, dict] = {}
    total_items = 0

    for cat_el in prefs_root:
        if cat_el.tag != "PreferenceCategory":
            continue
        raw_cat_key = cat_el.attrib.get(NS_ANDROID + "key", "")
        cat_label_zh = resolve_str(cat_el.attrib.get(NS_ANDROID + "title"))
        lookup = raw_cat_key or cat_label_zh
        if lookup not in CATEGORY_MAP:
            cat_id, shell_label, icon = "advanced", "高级", "sliders"
        else:
            cat_id, shell_label, icon = CATEGORY_MAP[lookup]

        if cat_id not in cat_buckets:
            cat_buckets[cat_id] = {
                "id": cat_id,
                "label": shell_label,
                "icon": icon,
                "groups": [],
            }

        # Prepend live gamepad status row in gamepad category
        if cat_id == "gamepad" and not cat_buckets[cat_id]["groups"]:
            cat_buckets[cat_id]["groups"].append(
                {
                    "id": "gamepad-status",
                    "label": "状态",
                    "items": [
                        {
                            "key": "status.gamepad",
                            "type": "status",
                            "label": "当前手柄状态",
                            "tone": "muted",
                            "valueText": "由系统原生按键接管",
                        }
                    ],
                }
            )

        group_id = raw_cat_key or f"group-{cat_id}-{len(cat_buckets[cat_id]['groups'])}"
        items = []

        for el in cat_el:
            tag = el.tag.split(".")[-1]
            key = el.attrib.get(NS_ANDROID + "key", "")
            if not key:
                continue
            label = resolve_str(el.attrib.get(NS_ANDROID + "title")) or key
            desc = resolve_str(el.attrib.get(NS_ANDROID + "summary"))
            dep = el.attrib.get(NS_ANDROID + "dependency")
            default_raw = el.attrib.get(NS_ANDROID + "defaultValue")

            base: dict = {"key": key, "label": label}
            if key in GLOBAL_ONLY_KEYS:
                base["scope"] = "global"
            if desc:
                base["desc"] = desc
            if dep:
                base["dependsOn"] = {"key": dep}

            if tag in ("CheckBoxPreference", "SmallIconCheckboxPreference"):
                val = str(default_raw).lower() == "true" if default_raw is not None else False
                item = {**base, "type": "toggle", "value": val, "defaultValue": val}
            elif tag == "SeekBarPreference":
                min_v = int(el.attrib.get(NS_SEEKBAR + "min", "0"))
                max_v = int(el.attrib.get(NS_ANDROID + "max", "100"))
                step_v = int(el.attrib.get(NS_SEEKBAR + "step", "1"))
                if step_v <= 0:
                    step_v = 1
                divisor = int(el.attrib.get(NS_SEEKBAR + "divisor", "1"))
                val = int(default_raw) if default_raw is not None else DEFAULT_SLIDER_VALUES.get(key, min_v)
                unit = resolve_str(el.attrib.get(NS_ANDROID + "text")).strip()
                item = {
                    **base,
                    "type": "slider",
                    "value": val,
                    "defaultValue": val,
                    "min": min_v,
                    "max": max_v,
                    "step": step_v,
                }
                if divisor > 1:
                    item["scale"] = round(1.0 / divisor, 6)
                if unit:
                    item["unit"] = unit
            elif tag in ("ListPreference", "LanguagePreference"):
                names = resolve_array(el.attrib.get(NS_ANDROID + "entries"))
                values = resolve_array(el.attrib.get(NS_ANDROID + "entryValues"))
                # Fix Artemis typo where keyboard_axi_names repeats keyboard_layout_set_1 five times
                if key == "keyboard_axi_list" and len(set(names)) == 1 and len(names) > 1:
                    fixed = []
                    for idx in range(1, len(names) + 1):
                        k = f"keyboard_layout_set_{idx}"
                        fixed.append(zh.get(k) or en.get(k) or f"{names[0]} {idx}")
                    names = fixed
                options = [
                    {"value": v, "label": n}
                    for n, v in zip(names, values)
                ]
                val = default_raw if default_raw is not None else (values[0] if values else "")
                item = {
                    **base,
                    "type": "select",
                    "value": val,
                    "defaultValue": val,
                    "presentation": "auto",
                    "options": options,
                }
            elif tag == "EditTextPreference":
                val = default_raw if default_raw is not None else ""
                item = {
                    **base,
                    "type": "text",
                    "value": val,
                    "defaultValue": val,
                    "inputMode": "number" if "bitrate" in key or "rate" in key else "text",
                }
            elif tag == "WebLauncherPreference":
                url_raw = el.attrib.get("url", "")
                if url_raw == "@string/obtainium_app_url":
                    action_id = "openObtainium"
                else:
                    url = resolve_str(url_raw)
                    action_id = f"openUrl:{url}" if url else "openNativeSettings"
                item = {
                    **base,
                    "type": "action",
                    "buttonLabel": "打开链接",
                    "actionId": action_id,
                }
            elif tag in ("Preference", "ConfirmDeleteOscPreference", "ConfirmDeleteKeyboardPreference"):
                meta = KNOWN_ACTION_MAP.get(
                    key,
                    {"buttonLabel": "打开原生设置", "actionId": "openNativeSettings"},
                )
                item = {**base, "type": "action", **meta}
            else:
                print(f"WARN: unhandled preference tag {tag} ({key})", file=sys.stderr)
                continue

            items.append(item)
            total_items += 1

        if items:
            cat_buckets[cat_id]["groups"].append(
                {
                    "id": group_id,
                    "label": cat_label_zh or group_id,
                    "items": items,
                }
            )

    # Append maintenance group in advanced category
    adv = cat_buckets.setdefault(
        "advanced",
        {"id": "advanced", "label": "高级", "icon": "sliders", "groups": []},
    )
    adv["groups"].append(
        {
            "id": "maintenance",
            "label": "维护",
            "items": [
                {
                    "key": "action.openNativeSettings",
                    "type": "action",
                    "label": "打开 Artemis 原生设置",
                    "desc": "用于导入/导出按键配置 JSON 或查看显示模式详情",
                    "buttonLabel": "打开",
                    "actionId": "openNativeSettings",
                },
                {
                    "key": "action.resetDefaults",
                    "type": "action",
                    "label": "恢复全部默认设置",
                    "desc": "重置所有串流与触控偏好，保留已配对主机",
                    "buttonLabel": "恢复默认",
                    "actionId": "resetDefaults",
                    "danger": True,
                    "confirm": {
                        "title": "恢复全部默认设置？",
                        "message": "将清除所有自定义设置并恢复 Artemis 默认值，不影响已配对主机。",
                        "confirmLabel": "恢复默认",
                        "danger": True,
                    },
                },
            ],
        }
    )

    schema = {
        "schemaVersion": 1,
        "platform": "android",
        "categories": [cat_buckets[cid] for cid in CATEGORY_ORDER if cid in cat_buckets],
    }

    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(schema, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Generated {OUT} ({len(schema['categories'])} categories, {total_items} native prefs + 3 shell rows)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
