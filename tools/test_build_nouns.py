import gzip
import json
import subprocess
import sys
from collections import Counter

import build_nouns
import pytest

TAGS = {"m": "masculine", "f": "feminine", "n": "neuter", "p": "plural-only"}


def entry(word, *args, plurals=(), senses="", forms=(), template="de-noun"):
    return {
        "word": word,
        "head_templates": [{"name": template, "args": {"1": a}} for a in args],
        "forms": [{"form": p, "tags": ["plural"]} for p in plurals] + list(forms),
        "senses": [{"tags": [TAGS[g]]} for g in senses],
    }


def rows(*entries):
    return build_nouns.rows((json.dumps(e) for e in entries), Counter())


@pytest.mark.parametrize(
    ("arg", "genders"),
    [
        ("m,es:s,e:^e[regionally]", "m"),
        ("f.sg", "f"),
        ("m,ns.weak", "m"),
        ("m.sg.ss", "m"),
        ("m:n", "m:n"),
        ("m:n[dated, formerly in technical usage]", "m"),
        ("n:m[now rare]", "n"),
        ("n:m[less common],s", "n"),
        ("f[archaic],-:s", ""),
        # Regional without the word itself: a dialect, or a country other than Germany.
        ("m[dialectal].sg", ""),
        ("n:m[alternatively in Switzerland]", "n"),
        ("m:n[Austria, southern Germany]", "m"),
        # Not regional: these are the standard in Germany, so they can't be thrown away.
        ("n:f[not in Austria]", None),
        ("n[Germany, Switzerland]:m[Austria],es:s", None),
        ("p", None),
        ("+", None),
        # Two declensions, from Herr, Autor, Bauer, Nachbar and Store.
        ("((<m,,en.weak_n>,<m,,n.weak.[archaic]>))", "m"),
        ("((<m,s,en>,<m.weak.[rare, proscribed]>))", "m"),
        ("((<m.weak.[*standard]>,<m,s,n.[informal]>))", "m"),
        ("((<m.weak_n>,<m,s[more informal],n>))", "m"),
        ("((<m,,s>,<f>))", None),
        ("((<m>,<f.[rare]>))", "m"),
        ("((<m.[rare]>,<f.[rare]>))", ""),
        ("rote<+> Karte<f>", None),
        ("", None),
    ],
)
def test_genders(arg, genders):
    assert build_nouns.genders(arg) == genders


def test_plurals_are_only_the_unmarked_ones_from_the_head_line():
    hund = entry(
        "Hund",
        "m,es:s,e:^e[regionally]",
        plurals=["Hunde"],
        forms=[
            {"form": "Hünde", "tags": ["error-unknown-tag", "plural"]},
            {"form": "Hunde", "tags": ["definite", "nominative", "plural"], "source": "declension"},
            {"form": "Hundes", "tags": ["plural"], "source": "declension"},
            {"form": "Hündchen", "tags": ["diminutive", "neuter"]},
        ],
    )
    assert rows(hund) == [("Hund", "m", "Hunde")]


def test_no_plural():
    assert rows(entry("Schadenfreude", "f.sg")) == [("Schadenfreude", "f", "")]


def test_entries_stay_apart_and_in_source_order():
    assert rows(
        entry("Mutter", "f,^", plurals=["Mütter"]),
        entry("Mutter", "f", plurals=["Muttern"]),
    ) == [("Mutter", "f", "Mütter"), ("Mutter", "f", "Muttern")]


def test_other_templates_are_not_nouns():
    assert rows(entry("Hunde", "de", "noun form", template="head"), {"word": "x", "senses": []}) == []


def test_each_head_of_an_entry_keeps_its_own_plurals():
    pier = entry(
        "Pier",
        "m,s:es,e:s",
        "f,s:en",
        forms=[
            {"form": "Piere", "tags": ["plural"], "head_nr": 1},
            {"form": "Piers", "tags": ["plural"], "head_nr": 1},
            {"form": "Piers", "tags": ["plural"], "head_nr": 2},
            {"form": "Pieren", "tags": ["plural"], "head_nr": 2},
        ],
    )
    assert rows(pier) == [("Pier", "m", "Piere,Piers"), ("Pier", "f", "Piers,Pieren")]


def test_two_declensions_of_one_gender_are_read():
    assert rows(
        entry("Bauer", "((<m.weak.[*standard]>,<m,s,n.[informal]>))", plurals=["Bauern"], senses="m"),
        entry("Bauer", "n:m", plurals=["Bauer"], senses="nm"),
        entry("Bauer", "m", plurals=["Bauer"], senses="m"),
    ) == [("Bauer", "m", "Bauern"), ("Bauer", "n:m", "Bauer"), ("Bauer", "m", "Bauer")]
    herr = entry(
        "Herr",
        "((<m,,en.weak_n>,<m,,n.weak.[archaic]>))",
        plurals=["Herren"],
        forms=[{"form": "Herrn", "tags": ["archaic", "plural"]}],
        senses="m",
    )
    assert rows(herr) == [("Herr", "m", "Herren")]


def test_unreadable_entries_are_skipped():
    assert rows(entry("Leute", "p", senses="p"), entry("Abgeordneter", "+", senses="m")) == []


def test_another_gender_in_a_skipped_entry_gets_a_row_without_plurals():
    assert rows(
        entry("Alter", "n", plurals=["Alter"], senses="n"),
        entry("Alter", "+", plurals=["Alte"], senses="m"),
    ) == [("Alter", "n", "Alter"), ("Alter", "m", "")]


def test_another_gender_in_a_skipped_head_gets_a_row_without_plurals():
    cola = entry(
        "Cola",
        "f,s[referring to different kinds or brands]:-[referring to quantities]",
        "n[alternatively in southern Germany, Austria and Switzerland],-:s,s",
        forms=[{"form": "Colas", "tags": ["plural"], "head_nr": n} for n in (1, 2)],
        senses="fn",
    )
    assert rows(cola) == [("Cola", "f", "Colas"), ("Cola", "n", "")]


def test_a_skipped_entry_of_the_same_gender_adds_nothing():
    assert rows(entry("Taube", "f", plurals=["Tauben"], senses="f"), entry("Taube", "+", senses="f")) == [
        ("Taube", "f", "Tauben")
    ]


def test_a_dropped_rare_gender_adds_nothing():
    assert rows(entry("Butter", "f.sg", "m[dialectal].sg", senses="fm")) == [("Butter", "f", "")]


@pytest.mark.parametrize("as_stdin", [True, False])
def test_command_writes_the_same_bytes_every_time(tmp_path, as_stdin):
    source = tmp_path / "in.jsonl"
    source.write_text(json.dumps(entry("Hund", "m", plurals=["Hunde"])) + "\n", encoding="utf-8")
    outputs = []
    for name in ("a.gz", "b.gz"):
        out = tmp_path / name
        command = [sys.executable, build_nouns.__file__, "-" if as_stdin else source, out]
        subprocess.run(command, stdin=source.open("rb"), check=True)
        outputs.append(out.read_bytes())
    assert outputs[0] == outputs[1]
    assert gzip.decompress(outputs[0]).decode() == "Hund\tm\tHunde\n"


def test_command_does_not_replace_the_file_with_nothing(tmp_path):
    out = tmp_path / "nouns.tsv.gz"
    out.write_bytes(b"old")
    result = subprocess.run([sys.executable, build_nouns.__file__, "-", out], input=b"", capture_output=True)
    assert result.returncode != 0
    assert out.read_bytes() == b"old"
