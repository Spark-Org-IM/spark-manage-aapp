#!/usr/bin/env python3
"""Validate Android string resources for Weblate translation.

Checks:
  - every base and translation strings*.xml is valid XML;
  - translation files only contain keys defined in the base strings;
  - format placeholders (%1$s, %d, ...) match the base string;
  - core shipped locales have no untranslated translatable strings;
  - every values-<locale> directory is listed in res/xml/locales_config.xml
    and every locale in locales_config.xml has a matching resource directory.

Run from the repository root:

    python3 scripts/check_i18n.py
"""

from __future__ import annotations

import glob
import os
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter

RES = "app/src/main/res"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
# Locales committed to this repository that must stay fully translated.
# Languages added later by Weblate may be partial; missing keys fall back to
# the base (English) resource at runtime.
REQUIRED_LOCALES = {"zh"}

PLACEHOLDER_RE = re.compile(
    r"%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?([a-zA-Z%])"
)


def attr(el: ET.Element, name: str) -> str | None:
    return el.get(f"{ANDROID_NS}{name}", el.get(name))


def placeholders(text: str) -> Counter:
    """Return the multiset of printf/Android format conversion types."""
    result: Counter = Counter()
    for match in PLACEHOLDER_RE.finditer(text):
        conv = match.group(2)
        if conv == "%":
            continue
        result[conv] += 1
    return result


def load_strings(directory: str) -> tuple[dict[str, dict], list[str]]:
    entries: dict[str, dict] = {}
    errors: list[str] = []
    files = sorted(glob.glob(os.path.join(directory, "strings*.xml")))
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as exc:
            errors.append(f"{path}: invalid XML: {exc}")
            continue
        for child in root:
            if child.tag not in ("string", "plurals"):
                continue
            name = child.get("name")
            if not name:
                errors.append(f"{path}: <{child.tag}> without a name attribute")
                continue
            if name in entries:
                errors.append(
                    f"{path}: duplicate resource name {name!r} "
                    f"(also in {entries[name]['file']})"
                )
                continue
            translatable = (attr(child, "translatable") or "true").lower() != "false"
            formatted = (attr(child, "formatted") or "true").lower() != "false"
            if child.tag == "string":
                value = "".join(child.itertext())
                entries[name] = {
                    "kind": "string",
                    "text": value,
                    "translatable": translatable,
                    "formatted": formatted,
                    "file": path,
                }
            else:
                items = {}
                for item in child.findall("item"):
                    quantity = item.get("quantity")
                    if quantity:
                        items[quantity] = "".join(item.itertext())
                entries[name] = {
                    "kind": "plurals",
                    "items": items,
                    "translatable": translatable,
                    "formatted": formatted,
                    "file": path,
                }
    return entries, errors


def locale_tag(directory_name: str) -> str:
    """Map values-zh / values-zh-rCN / values-b+zh+Hans to a BCP 47 tag."""
    suffix = directory_name[len("values-"):]
    if suffix.startswith("b+"):
        return suffix[2:].replace("+", "-")
    match = re.fullmatch(r"([a-zA-Z]{2,3})(?:-r([A-Z]{2}))?", suffix)
    if match:
        tag = match.group(1)
        if match.group(2):
            tag += "-" + match.group(2)
        return tag
    return suffix


def main() -> int:
    base_dir = os.path.join(RES, "values")
    base, errors = load_strings(base_dir)
    if not base:
        errors.append(f"{base_dir}: no base strings found")

    res_dirs = sorted(
        d for d in glob.glob(os.path.join(RES, "values-*"))
        if os.path.isdir(d) and glob.glob(os.path.join(d, "strings*.xml"))
    )

    locales_config_path = os.path.join(RES, "xml", "locales_config.xml")
    configured = None
    if os.path.exists(locales_config_path):
        try:
            root = ET.parse(locales_config_path).getroot()
            configured = {
                el.get(f"{ANDROID_NS}name", el.get("name"))
                for el in root.findall("locale")
            }
            configured.discard(None)
        except ET.ParseError as exc:
            errors.append(f"{locales_config_path}: invalid XML: {exc}")

    dir_tags = {d: locale_tag(os.path.basename(d)) for d in res_dirs}

    if configured is not None:
        for d, tag in dir_tags.items():
            if tag not in configured:
                errors.append(
                    f"{d}: locale {tag!r} is missing from "
                    f"{os.path.relpath(locales_config_path)}"
                )
        base_tag = "en"
        for tag in sorted(configured):
            if tag == base_tag:
                continue
            if tag not in dir_tags.values():
                errors.append(
                    f"{os.path.relpath(locales_config_path)}: locale {tag!r} "
                    f"has no values-* strings directory"
                )

    for directory in res_dirs:
        tag = dir_tags[directory]
        translated, file_errors = load_strings(directory)
        errors.extend(file_errors)
        for name, entry in sorted(translated.items()):
            base_entry = base.get(name)
            if base_entry is None:
                errors.append(f"{entry['file']}: unknown string {name!r}")
                continue
            if base_entry["kind"] != entry["kind"]:
                errors.append(
                    f"{entry['file']}: {name!r} is a {entry['kind']} but the "
                    f"base resource is a {base_entry['kind']}"
                )
                continue
            if not base_entry["translatable"] or not base_entry["formatted"]:
                continue
            if entry["kind"] == "string":
                text = entry["text"].strip()
                if not text:
                    continue  # untranslated; falls back to the base string
                if placeholders(base_entry["text"]) != placeholders(entry["text"]):
                    errors.append(
                        f"{entry['file']}: {name!r} placeholders differ: "
                        f"base {sorted(placeholders(base_entry['text']).items())}, "
                        f"translated {sorted(placeholders(entry['text']).items())}"
                    )
            else:
                for quantity, text in sorted(entry["items"].items()):
                    if not text.strip():
                        continue
                    base_text = base_entry["items"].get(quantity)
                    if base_text is None:
                        errors.append(
                            f"{entry['file']}: {name!r} has unknown plural "
                            f"quantity {quantity!r}"
                        )
                    elif placeholders(base_text) != placeholders(text):
                        errors.append(
                            f"{entry['file']}: {name!r}[{quantity}] placeholders "
                            f"differ from the base resource"
                        )

        missing = [
            name for name, entry in base.items()
            if entry["translatable"]
            and (name not in translated or (
                entry["kind"] == "string" and not translated[name]["text"].strip()
            ))
        ]
        if missing and tag in REQUIRED_LOCALES:
            errors.append(
                f"{directory}: {len(missing)} translatable string(s) missing: "
                + ", ".join(missing[:10])
                + (" ..." if len(missing) > 10 else "")
            )
        elif missing:
            print(
                f"note: {directory}: {len(missing)} untranslated string(s) "
                f"(allowed for non-core locales)"
            )

    if errors:
        print("i18n check failed:", file=sys.stderr)
        for error in errors:
            print(f"  - {error}", file=sys.stderr)
        return 1
    base_count = sum(1 for e in base.values() if e["translatable"])
    print(
        f"i18n check passed: {base_count} translatable base strings, "
        f"{len(res_dirs)} translation locale(s)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
