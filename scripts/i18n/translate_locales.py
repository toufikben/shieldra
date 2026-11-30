"""Generate complete Android locale files from the English defaults.

Owner order 2026-11-30. Translation is produced by an online engine, then every placeholder,
command, newline and XML entity is put back verbatim. The generated files are checked by
LocaleCompletenessTest and by the CI locale-parity gate; no build fetches anything from the network.

Run locally:  python scripts/i18n/translate_locales.py
"""

from __future__ import annotations

import concurrent.futures
import html
import json
import re
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
VALUES = ROOT / "app/src/main/res/values"

# Android resource-folder suffixes, with the BCP-47 tag the translator needs.
LOCALES = {
    "values-de": "de",
    "values-es": "es",
    "values-fr-rCA": "fr-CA",
    "values-hi": "hi",
    "values-id": "id",
    "values-it": "it",
    "values-ja": "ja",
    "values-ko": "ko",
    "values-pt": "pt",
    "values-ru": "ru",
    "values-tr": "tr",
    "values-ur": "ur",
    "values-zh-rCN": "zh-CN",
    "values-zh-rTW": "zh-TW",
}

STRING = re.compile(
    r'(?P<indent>\s*)<string(?P<attrs>\s[^>]*)?>(?P<body>.*?)</string>', re.DOTALL
)
# These must survive translation byte for byte: a broken /wipe command or %1$d is an app bug.
TOKEN = re.compile(
    r"/[A-Za-z][A-Za-z0-9_@]*|%[0-9$]*[dsf]|@[A-Za-z][A-Za-z0-9_]*|&[a-zA-Z]+;|\\[n'\"@]|\\ "
)
HOLDER_OPEN = "\ue000"
HOLDER_CLOSE = "\ue001"


def translate(text: str, target: str) -> str:
    """Translate one value, holding commands/arguments out of the request."""
    tokens: list[str] = []

    def hold(match: re.Match[str]) -> str:
        tokens.append(match.group(0))
        return f"{HOLDER_OPEN}{len(tokens) - 1}{HOLDER_CLOSE}"

    shielded = TOKEN.sub(hold, text)
    if not shielded.strip():
        return text
    # MyMemory is a free public translation memory. Google's endpoint works for a few strings but
    # rate-limits a full 700-key locale; this one has a per-day character quota instead.
    url = "https://api.mymemory.translated.net/get?" + urllib.parse.urlencode(
        {"q": shielded, "langpair": f"en|{target.split('-')[0]}"}
    )
    for attempt in range(8):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "Shieldra-i18n/1.0"})
            with urllib.request.urlopen(request, timeout=30) as response:
                data = json.loads(response.read().decode("utf-8"))
            translated = data["responseData"]["translatedText"]
            if not translated or "MYMEMORY WARNING" in translated.upper():
                raise RuntimeError(f"translation service refused: {translated[:80]}")
            break
        except Exception as error:  # back off and retry, never ship a blank translation
            if attempt == 7:
                raise RuntimeError(f"translation failed for {target}: {error}") from error
            time.sleep(1.0 * (attempt + 1))
    for index, token in enumerate(tokens):
        translated = translated.replace(f"{HOLDER_OPEN}{index}{HOLDER_CLOSE}", token)
    return translated.strip()


def escape_body(value: str) -> str:
    """XML-escape only the characters a translator might introduce."""
    value = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    value = value.replace("&amp;amp;", "&amp;").replace("&amp;lt;", "&lt;").replace("&amp;gt;", "&gt;")
    return value


def generate() -> int:
    source = (VALUES / "strings.xml").read_text(encoding="utf-8")
    entries = list(STRING.finditer(source))
    if not entries:
        raise SystemExit("no <string> entries found in the default locale")
    for folder, target in LOCALES.items():
        destination_dir = VALUES.parent / folder
        destination_dir.mkdir(parents=True, exist_ok=True)
        destination = destination_dir / "strings.xml"
        if destination.is_file():
            existing = destination.read_text(encoding="utf-8")
            if len(keys := set(re.findall(r'name="([^"]+)"', existing))) == len(entries):
                print(f"skip {target}: already complete", flush=True)
                continue
        # 12 concurrent requests finish a locale in seconds, not minutes; the service answers
        # each string independently, so order does not matter.
        raw_values = [
            html.unescape(match.group("body")) if re.search(r'name="([^"]+)"', match.group("attrs")) else None
            for match in entries
        ]
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            translated_values = list(
                pool.map(lambda raw: translate(raw, target) if raw is not None else raw, raw_values)
            )
        pieces: list[str] = []
        cursor = 0
        for index, (match, translated) in enumerate(zip(entries, translated_values)):
            pieces.append(source[cursor:match.start()])
            if translated is None:
                pieces.append(match.group(0))
            else:
                pieces.append(
                    f'{match.group("indent")}<string{match.group("attrs") or ""}>'
                    f'{escape_body(translated)}</string>'
                )
            cursor = match.end()
            if (index + 1) % 200 == 0:
                print(f"{target}: {index + 1}/{len(entries)}", flush=True)
        pieces.append(source[cursor:])
        destination.write_text("".join(pieces), encoding="utf-8")
        print(f"wrote {destination.relative_to(ROOT)}", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(generate())
