#!/usr/bin/env python3
"""Writes the Anki files that AnkiPackageTest reads, with Anki itself. All content is invented.

    uv run --no-project --with anki==26.11 python tools/make_fixtures.py
"""

import tempfile
from pathlib import Path

from anki.collection import Collection, ExportAnkiPackageOptions

DECKS = Path(__file__).parent.parent / "app/src/test/resources/decks"
DAY = 86_400_000
START = 1_750_000_000_000  # 2025-06-15, in milliseconds

GOOD, LEARNING, REVIEW, MANUAL = 3, 0, 1, 4


def add_note(col: Collection, type_name: str, deck: str, *fields: str):
    note = col.new_note(col.models.by_name(type_name))
    note.fields[: len(fields)] = fields
    col.add_note(note, col.decks.id(deck))
    return note


def add_review(col: Collection, card_id: int, at: int, ease: int, kind: int) -> None:
    col.db.execute("insert into revlog values (?, ?, -1, ?, 1, 0, 2500, 1500, ?)", at, card_id, ease, kind)


def main() -> None:
    DECKS.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        col = Collection(f"{tmp}/collection.anki2")
        col.media.write_data("hund.mp3", b"woof " * 100)

        hund = add_note(
            col, "Basic (and reversed card)", "German::Nouns", "<b>der Hund</b>&nbsp;[sound:hund.mp3]", "dog"
        )
        add_note(col, "Cloze", "German::Nouns", "Ich habe {{c1::eine}} Katze.")
        add_note(col, "Basic", "German::Nouns", "die Maus", "")
        add_note(col, "Basic", "Maths", "7 × 8", "56")

        first, second = hund.card_ids()
        add_review(col, first, START, GOOD, LEARNING)
        add_review(col, first, START + 2 * DAY, 1, REVIEW)
        add_review(col, first, START + 2 * DAY + DAY // 2, 4, REVIEW)
        # A card rescheduled by hand is not a review.
        add_review(col, first, START + 9 * DAY, 0, MANUAL)
        add_review(col, second, START + DAY, 2, LEARNING)

        for name, legacy in ("legacy", True), ("current", False):
            col.export_anki_package(
                out_path=str(DECKS / f"{name}.apkg"),
                options=ExportAnkiPackageOptions(
                    with_scheduling=True, with_deck_configs=False, with_media=True, legacy=legacy
                ),
                limit=None,
            )
        col.export_collection_package(str(DECKS / "collection.colpkg"), include_media=True, legacy=False)


if __name__ == "__main__":
    main()
