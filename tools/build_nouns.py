#!/usr/bin/env python3
"""Builds the app's noun list from Wiktionary data, as extracted by Wiktextract and published on kaikki.org.

    python3 tools/build_nouns.py INPUT.jsonl|- [OUTPUT.tsv.gz]

INPUT is https://kaikki.org/dictionary/German/kaikki.org-dictionary-German.jsonl (1 GB, read as a stream).
Each output row is word<TAB>genders<TAB>plurals, in source order: "Hund	m	Hunde", "Meter	m:n	Meter".
One word can have several rows, one per dictionary entry. Rows for genders that the source gives only unclearly
come last and have no plurals. Counts of what was left out or added go to stderr.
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
SENSE_GENDERS = {"masculine": "m", "feminine": "f", "neuter": "n"}

# A comma or a colon, but not inside a [note].
COMMA = re.compile(r",(?![^\[]*\])")
COLON = re.compile(r":(?![^\[]*\])")

# Endings that fix the gender. -chen counts only after a noun (not in Kuchen), and -ik only as -rik and -tik (not in
# Mosaik). -lett, -omid and -ting are not German suffixes, but every other noun with them in the data is neuter.
SUFFIXES = {
    "ung": "f", "heit": "f", "keit": "f", "schaft": "f", "tion": "f", "tät": "f", "rik": "f", "tik": "f",
    "chen": "n", "lein": "n", "tum": "n", "lett": "n", "omid": "n", "ting": "n", "ismus": "m", "ling": "m",
}  # fmt: skip

# Nouns that many longer words end in by accident, because the letters are really a suffix or part of a foreign word:
# Psycho-loge, Fäs-serin, Exi-stenz. They say nothing about the word they end.
ACCIDENTAL_ENDS = set(
    "ader agon aster dauer dung ecker eider elle ende genie gier ion kation kerl kern lauer lein lende lenz lese lette "
    "list loge meter niss order pathie perl ping rant ring sarin schaft serin stag stenz ster stern stier tanz tein "
    "thie thum tier ufer vier zier".split()
)

# Right as they are, although they seem to contradict their last part or their suffix.
EXCEPTIONS = set(
    # Not that last part: Kar-toffel, Schwin-del. Or a foreign word with a gender of its own.
    "Applaus Aspirin Attribut Barbier Bernhardiner Dispositiv Diapositiv Engadiner Feedback Furunkel Gerangel "
    "Gestotter Gezanke Griechische Heimkehr Hellebarde Inkunabel Jahrzehnt Karaffe Kartoffel Konfetti Krampfader "
    "Lesbier Limoncello Lorbeer Metropole Monotonie Multimedia Newsletter Orchester Penthouse Pudding Rückkehr "
    "Schachtel Schranken Schwester Schwindel Stroboskop Trampolin Trimester "
    # Compounds that don't follow their last part.
    "Betreff Habenichts Hackenporsche Hanswurst Mikroplastik Raufaser Rückgrat Schwermut Taugenichts Wartburg "
    "Weitwinkel "
    # Not that suffix.
    "Domestik Dung Fahrenheit Groschen Hartung Hornung Irrtum Jung Kation Latschen Nibelung Petschaft Reichtum "
    "Schwung Sprung Bowling Feeling Helling Marshalling Recycling Reeling Reling Upselling Wrestling".split()
)


def genders(arg):
    """Reads argument 1 of {{de-noun}}: "m", "m:n", "" when only minor genders are left, None when unreadable."""
    if re.fullmatch(r"\(\(<[^<>]*>(,<[^<>]*>)+\)\)", arg):
        # Several declensions, such as Autor's ((<m,s,en>,<m.weak.[rare, proscribed]>)): readable if they agree.
        # A note on a whole declension comes last, after a dot.
        declensions = [re.fullmatch(r"(.*?)(\.\[[^\]]*\])?", d).groups("") for d in re.findall(r"<([^<>]*)>", arg)]
        found = {genders(declension) for declension, note in declensions if not MINOR.search(note)} - {""}
        return found.pop() if len(found) == 1 else None if found else ""
    kept = []
    for alternative in COLON.split(COMMA.split(arg)[0]):
        if MINOR.search(alternative):
            continue
        gender = re.sub(r"(\.\w+)+$", "", alternative)
        if gender not in ("m", "f", "n"):
            return None
        kept.append(gender)
    return ":".join(kept)


def sense_tags(entry):
    return {tag for sense in entry["senses"] for tag in sense.get("tags", [])}


def is_plural_only(entry, args):
    """Whether an entry gives a word that has no singular, such as Shorts, even if it gives a gender as well."""
    unreadable = any(genders(arg) is None for arg in args)
    return any(re.match(r"[mfn]?p\b", arg) for arg in args) or unreadable and "plural-only" in sense_tags(entry)


def fold(word):
    return word.lower().replace("ß", "ss")


def contradictions(words):
    """The words whose genders can't be right, because they contradict the word's last part or its suffix.

    Wiktionary has such mistakes: it calls Kondenswasser feminine. The right gender isn't computed, since a rule that
    finds mistakes isn't sure enough to teach from.
    """
    nouns = defaultdict(set)
    for word, found in words.items():
        if len(word) > 2 and word[0].isupper():
            nouns[fold(word)] |= found

    def is_noun(part):
        """Whether the first part of a compound is a noun, with or without a linking sound: Arbeit-s, Weg-e, Miet(e)."""
        part = part.rstrip("- ")
        stems = [part.removesuffix(link) for link in ("s", "es", "n", "en", "ens", "e", "er") if part.endswith(link)]
        return part in nouns or part + "e" in nouns or any(len(stem) > 2 and stem in nouns for stem in stems)

    def contradicts_last_part(word, found):
        folded = fold(word)
        # The longest last part decides, unless another way to split the word agrees with its gender.
        longest = None
        for start in range(3, len(folded) - 2):
            last = folded[start:]
            if last not in nouns or last in ("stier", "tein"):
                continue
            first_is_noun = is_noun(folded[:start])
            if first_is_noun and found & nouns[last]:
                return False
            # The shorter the last part, the more often it is an accident, so the more its first part has to prove.
            plausible = len(last) > 3 and first_is_noun or len(last) > 4 and start > 3 or len(last) > 5
            if longest is None and plausible and last not in ACCIDENTAL_ENDS:
                longest = last
                # Neuter verbs (das Aus-graben) and collectives (das Ge-flüster, das Ur-ge-stein) only contain the noun.
                verb = re.search(r"(en|ern|eln)$", folded)
                collective = folded[:start].endswith("ge") or folded.startswith("ge") and not first_is_noun
                if "n" in found and (verb or collective):
                    longest = ""
                if found & nouns[last]:
                    return False
        return bool(longest)

    def contradicts_suffix(word, found):
        for suffix, gender in SUFFIXES.items():
            if word.endswith(suffix) and gender not in found:
                stem = fold(word.removesuffix(suffix)).translate(str.maketrans("äöü", "aou"))
                if suffix != "chen" or is_noun(stem):
                    # Hoch-sprung and Arten-reichtum end in a noun, not in a suffix.
                    return not any(
                        len(exception) > 4
                        and word.lower().endswith(exception.lower())
                        and found & words.get(exception, set())
                        for exception in EXCEPTIONS
                    )
        return False

    return {
        word
        for word, found in words.items()
        if word not in EXCEPTIONS
        and " " not in word
        and (contradicts_suffix(word, found) or not has_right_suffix(word, found) and contradicts_last_part(word, found))
    }


def has_right_suffix(word, found):
    return any(word.endswith(suffix) and gender in found for suffix, gender in SUFFIXES.items())


def rows(lines, notes):
    found = []
    readable = defaultdict(set)
    skipped = defaultdict(set)
    for line in lines:
        entry = json.loads(line)
        word = entry["word"]
        heads = [
            (number, head["args"].get("1", ""))
            for number, head in enumerate(entry.get("head_templates", []), start=1)
            if head["name"] == "de-noun"
        ]
        if is_plural_only(entry, [arg for _, arg in heads]):
            notes["entry skipped: plural only"] += 1
            continue
        for number, arg in heads:
            kept = genders(arg)
            if kept is None:
                notes["entry skipped: gender not plain m, f or n"] += 1
                skipped[word] |= {g for tag, g in SENSE_GENDERS.items() if tag in sense_tags(entry)}
            elif not kept:
                notes["entry skipped: only rare, dated or regional genders"] += 1
            else:
                plurals = [
                    form["form"]
                    for form in entry.get("forms", [])
                    if form.get("tags") == ["plural"] and "source" not in form and form.get("head_nr", number) == number
                ]
                readable[word].update(kept.split(":"))
                found.append((word, kept, ",".join(dict.fromkeys(plurals))))

    # Without these rows a word would look unambiguous when it isn't: die Cola is readable, das Cola is not.
    # They have no plurals, because the source doesn't say clearly which gender a plural belongs to.
    unclear = [
        (word, gender, "")
        for word, shown in skipped.items()
        if word in readable
        for gender in "mfn"
        if gender in shown - readable[word]
    ]
    notes["row added without plurals: another gender in a skipped entry"] = len(unclear)

    result = found + unclear
    words = defaultdict(set)
    for word, kept, _ in result:
        words[word].update(kept.split(":"))
    wrong = contradictions(words)
    notes["word left out: its gender contradicts its last part or its suffix"] = len(wrong)
    return [row for row in result if row[0] not in wrong]


def main():
    source = sys.argv[1]
    output = Path(sys.argv[2]) if len(sys.argv) > 2 else ASSET
    notes = Counter()
    with sys.stdin.buffer if source == "-" else open(source, "rb") as lines:
        result = rows(lines, notes)
    if not result:
        sys.exit("no nouns in the input, nothing written")
    text = "".join("\t".join(row) + "\n" for row in result)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(gzip.compress(text.encode(), mtime=0))
    print(f"{len(result)} rows, {len({row[0] for row in result})} words, {output.stat().st_size} bytes", file=sys.stderr)
    for reason, count in notes.items():
        print(f"{count} {reason}", file=sys.stderr)


if __name__ == "__main__":
    main()
