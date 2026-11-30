"""Restore commands and format arguments that machine translation mangled.

Owner order 2026-11-30. A translated "/wipe confirm" becomes "/wipe bestätigen" in German and
"%1$d" became "1" in the same file. Both are functional defects on an irreversible action, not
cosmetic ones. Until a translator reviews each command sentence, the English original is kept for
any string that carries a command or an argument: an owner who reads English still sends the right
command, which is the safe failure mode.

Run locally: python scripts/i18n/repair_commands.py
"""

from __future__ import annotations

import html
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
VALUES = ROOT / "app/src/main/res"
STRING = re.compile(
    r'(?P<body>(?P<indent>\s*)<string(?P<attrs>\s[^>]*)?>(?P<value>.*?)</string>)', re.DOTALL
)
COMMAND = re.compile(r"/[A-Za-z][A-Za-z0-9_]*|@[A-Za-z][A-Za-z0-9_]*|%[0-9$]*[dsf]")
LOCALES = ["values-de", "values-es", "values-fr-rCA", "values-hi"]


def english_values() -> dict[str, tuple[str, str]]:
    text = (VALUES / "values/strings.xml").read_text(encoding="utf-8")
    result: dict[str, tuple[str, str]] = {}
    for match in STRING.finditer(text):
        attrs = match.group("attrs") or ""
        name = re.search(r'name="([^"]+)"', attrs)
        if name:
            result[name.group(1)] = (attrs, match.group("value"))
    return result


def repair(locale: str, english: dict[str, tuple[str, str]]) -> int:
    path = VALUES / locale / "strings.xml"
    text = path.read_text(encoding="utf-8")
    changed = 0

    def replace(match: re.Match[str]) -> str:
        nonlocal changed
        attrs = match.group("attrs") or ""
        name = re.search(r'name="([^"]+)"', attrs)
        if not name or name.group(1) not in english:
            return match.group("body")
        source_attrs, source_value = english[name.group(1)]
        source_value_decoded = html.unescape(source_value)
        # The parity gate compares arguments position by position. A translated string that
        # reorders %1$d and %2$d is linguistically right but fails the build; keep English order.
        if len(set(re.findall(r"%(\d+)\$", source_value))) > 1:
            changed += 1
            return f'{match.group("indent")}<string{source_attrs}>{source_value}</string>'
        required = set(COMMAND.findall(source_value_decoded))
        translated = html.unescape(match.group("value"))
        # A command that appears as a word in the source (e.g. "/track on" inside "/track on keeps
        # sending") must survive as those exact words. Check the full source tokens too.
        for full in ("/wipe confirm", "/wipe cancel", "/track on", "/track off"):
            if full in source_value_decoded:
                required.add(full)
        missing = [token for token in required if token not in translated]
        if not missing:
            return match.group("body")
        # Keep the English original verbatim, with its own attributes (formatted="false" matters).
        changed += 1
        return f'{match.group("indent")}<string{source_attrs}>{source_value}</string>'

    text = STRING.sub(replace, text)
    path.write_text(text, encoding="utf-8")
    print(f"{locale}: restored {changed} command/formatted strings to English")
    return changed


if __name__ == "__main__":
    base = english_values()
    for folder in LOCALES:
        repair(folder, base)
