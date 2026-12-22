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
        ("n:m[Austria]", "n"),
        # Not regional: these are the standard in Germany, so they can't be thrown away.
        ("n:f[not in Austria]", None),
        ("n[Germany, Switzerland]:m[Austria],es:s", None),
        ("m:n[Austria, southern Germany]", None),
        ("m[Austria, Germany]:n", None),
        # Commas and colons inside a note don't end the genders.
        ("m:n[rare, sense 1]:f,s", "m:f"),
        ("m:n[nonstandard, rare],s:es[rare],s:e", "m"),
        ("m:n[rare: sense 1]:f,s", "m:f"),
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


def test_a_plural_only_word_is_not_a_feminine_singular():
    # The real entry: one with both heads, and both readings in its sense tags.
    shorts = entry("Shorts", "p", "f,-", forms=[{"form": "Shorts", "tags": ["plural"], "head_nr": 2}], senses="fp")
    assert rows(shorts) == []


def test_another_entry_can_still_give_a_plural_only_word_a_singular():
    assert rows(
        entry("Penne", "f", plurals=["Pennen"], senses="f"),
        entry("Penne", "p", senses="p"),
    ) == [("Penne", "f", "Pennen")]


def test_a_plural_only_entry_shows_no_gender():
    assert rows(entry("Dakota", "m", senses="m"), entry("Dakota", "np", senses="np")) == [("Dakota", "m", "")]


def words(*pairs):
    """The words left of these (word, genders)."""
    return [row[0] for row in rows(*(entry(word, arg) for word, arg in pairs))]


@pytest.mark.parametrize(
    ("last_part", "compound"),
    [
        (("Wasser", "n"), ("Kondenswasser", "f")),
        (("Steak", "n"), ("Beefsteak", "m")),
        (("Sekunde", "f"), ("Femtosekunde", "m")),
        # ß and ss are the same, whichever of the two spells it which way.
        (("Anzug", "m"), ("Massanzug", "n")),
        (("Schloß", "n"), ("Wasserschloss", "m")),
    ],
)
def test_a_compound_that_contradicts_its_last_part_is_left_out(last_part, compound):
    parts = [("Wasser", "n"), last_part]
    assert compound[0] not in words(*parts, ("Maß", "n"), compound)
    assert compound[0] in words(*parts, ("Maß", "n"), (compound[0], last_part[1]))


def test_one_shared_gender_is_enough():
    assert "Vorteil" in words(("Teil", "m:n"), ("Vorteil", "m"))


def test_a_short_last_part_needs_a_noun_before_it():
    assert "Kamerafrau" not in words(("Kamera", "f"), ("Frau", "f"), ("Kamerafrau", "m"))
    assert "Antwort" in words(("Wort", "n"), ("Antwort", "f"))


def test_a_split_that_agrees_wins():
    # Hau + Stier would make it masculine.
    nouns = [("Hau", "m"), ("Haus", "n"), ("Stier", "m"), ("Tier", "n"), ("Haustier", "n")]
    assert "Haustier" in words(*nouns)


def test_neuter_verbs_and_collectives_are_not_compounds():
    assert "Ausgraben" in words(("Aus", "n"), ("Graben", "m"), ("Ausgraben", "n"))
    assert "Geflüster" in words(("Lüster", "m"), ("Geflüster", "n"))
    assert "Geldbetrag" not in words(("Geld", "n"), ("Betrag", "m"), ("Geldbetrag", "n"))
    assert "Urgestein" in words(("Stein", "m"), ("Urgestein", "n"))


@pytest.mark.parametrize(
    ("word", "right", "wrong"),
    [
        ("Zeitung", "f", "n"),
        ("Freiheit", "f", "m"),
        ("Höflichkeit", "f", "m"),
        ("Mannschaft", "f", "m"),
        ("Nation", "f", "n"),
        ("Universität", "f", "n"),
        ("Elektrik", "f", "n"),
        ("Tischchen", "n", "m"),
        ("Tischlein", "n", "m"),
        ("Tourismus", "m", "n"),
        ("Lehrling", "m", "n"),
        ("Zarentum", "n", "m"),
        ("Kabriolett", "n", "m"),
        ("Ferchromid", "n", "m"),
        ("Clickbaiting", "n", "m"),
        ("Irrtum", "m", None),
        ("Artenreichtum", "m", None),
        ("Hochsprung", "m", None),
        ("Kuchen", "m", None),
        ("Mosaik", "n", None),
    ],
)
def test_a_suffix_fixes_the_gender(word, right, wrong):
    nouns = [("Tisch", "m"), ("Reichtum", "m"), ("Art", "f"), ("Sprung", "m")]
    assert word in words(*nouns, (word, right))
    if wrong:
        assert word not in words(*nouns, (word, wrong))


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
