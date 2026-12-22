#!/usr/bin/env python3
"""Builds the app's noun list from Wiktionary data, as extracted by Wiktextract and published on kaikki.org.

    python3 tools/build_nouns.py INPUT.jsonl|- [OUTPUT.tsv.gz]

INPUT is https://kaikki.org/dictionary/German/kaikki.org-dictionary-German.jsonl (1 GB, read as a stream).
Each output row is word<TAB>genders<TAB>plurals, in source order: "Hund	m	Hunde", "Meter	m:n	Meter".
One word can have several rows, one per dictionary entry. What was left out, and why, goes to stderr.
"""

import gzip
import json
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

ASSET = Path(__file__).parent.parent / "app/src/main/assets/nouns.tsv.gz"

# Notes on a gender the app should not teach. A note that names Germany, or says "not in Austria", marks a
# standard gender, so it doesn't count.
MINOR = re.compile(
    r"\[(?!.*(Germany|\bnot\b)).*"
    r"\b(rare|dated|archaic|obsolete|uncommon|less common|regional|dialect|Austria|Switzerland)"
)
SENSE_GENDERS = {"masculine": "m", "feminine": "f", "neuter": "n", "plural-only": "p"}


def genders(arg):
    """Reads argument 1 of {{de-noun}}: "m", "m:n", "" when only minor genders are left, None when unreadable."""
    kept = []
    for alternative in arg.split(",")[0].split(":"):
        if MINOR.search(alternative):
            continue
        gender = re.sub(r"(\.\w+)+$", "", alternative)
        if gender not in ("m", "f", "n"):
            return None
        kept.append(gender)
    return ":".join(kept)


def rows(lines, dropped):
    found = []
    readable = defaultdict(set)
    skipped = defaultdict(set)
    for line in lines:
        entry = json.loads(line)
        word = entry["word"]
        for number, head in enumerate(entry.get("head_templates", []), start=1):
            if head["name"] != "de-noun":
                continue
            kept = genders(head["args"].get("1", ""))
            if kept is None:
                dropped["entry skipped: gender not plain m, f or n"] += 1
                tags = {tag for sense in entry["senses"] for tag in sense.get("tags", [])}
                skipped[word] |= {g for tag, g in SENSE_GENDERS.items() if tag in tags} or {"unknown"}
            elif not kept:
                dropped["entry skipped: only rare, dated or regional genders"] += 1
            else:
                plurals = [
                    form["form"]
                    for form in entry.get("forms", [])
                    if form.get("tags") == ["plural"] and "source" not in form and form.get("head_nr", number) == number
                ]
                readable[word].update(kept.split(":"))
                found.append((word, kept, ",".join(dict.fromkeys(plurals))))

    # A skipped entry of another gender would make the word look unambiguous when it isn't: der Gepard, the
    # animal, can't be read, and the entry that can is feminine. No answer is better than a wrong one.
    hidden = {word for word in readable if not skipped[word] <= readable[word]}
    result = [row for row in found if row[0] not in hidden]
    dropped["row dropped: a skipped entry of the word has another gender"] = len(found) - len(result)
    return result


def main():
    source = sys.argv[1]
    output = Path(sys.argv[2]) if len(sys.argv) > 2 else ASSET
    dropped = Counter()
    with sys.stdin.buffer if source == "-" else open(source, "rb") as lines:
        result = rows(lines, dropped)
    if not result:
        sys.exit("no nouns in the input, nothing written")
    text = "".join("\t".join(row) + "\n" for row in result)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(gzip.compress(text.encode(), mtime=0))
    print(f"{len(result)} rows, {len({row[0] for row in result})} words, {output.stat().st_size} bytes", file=sys.stderr)
    for reason, count in dropped.items():
        print(f"{count} {reason}", file=sys.stderr)


if __name__ == "__main__":
    main()
