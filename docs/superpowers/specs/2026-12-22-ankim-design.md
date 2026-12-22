# Ankim: design

Working title. Status: approved by the user on 2026-12-22.

"**Decided**" marks what the user chose or said. "**Call**" marks a choice made for them, open to correction.

## Intent

An Android flashcard app the user cannot stop opening, used first to learn German words and grammar.

Anki has the memory science but fails this user in four ways, in their words: it never reminds them it's time, it looks boring, it isn't interactive, and it doesn't gamify enough. They want "the level of addiction of Duolingo". What hooked them there was streaks, prizes and achievements, and that it "doesn't take too much time". They have a Duolingo streak of about 2,000 days, so a long-running number is proven to work on this user, and the design has to stay rewarding for years.

They already tried once: in February 2026 they wrote 32 cards on German articles and pronouns (`/home/finkel/work_self/hashcards/`), studied on the 16th and 18th, and have no session after that.

**Success (call):** in the 21 days after installing stage 1, they study on at least 18.

## Goals

- Bring the user back daily through reminders, a mascot and rewards.
- Make them produce answers, with plain card flipping always available.
- Teach German grammar around the words they are already learning.
- Fit in 15 minutes a day, in sessions of about 4 minutes that always end.
- Open existing Anki decks.

## Non-goals

- Accounts, leagues, friends, a server (call).
- iOS, web or desktop (call).
- Syncing back to Anki or AnkiWeb (call).
- A built-in course with a fixed path. The user considered it and declined.
- Showing Anki's custom card templates exactly as designed.
- Built-in article and plural questions for languages other than German. Everything else, including grammar through gap cards, works for a deck in any language (decided: the app is not only for German, and "grammar is also just decks").

## Anti-goals

The app has failed, even if it works, when:

- it greets a returning user with a pile of overdue cards;
- easy or repeated grinding pays better than due reviews;
- a mistake locks the user out;
- the game changes what the scheduler would have shown;
- it teaches wrong German with confidence.

## Constraints

- Everything except generating AI sentences works offline.
- FSRS-7 is the scheduler (decided: "the best there"). On 2026-12-22 the official Rust library `fsrs-rs` 7.0.0 has it. The Kotlin ports found stop at FSRS-6, and Anki's own main branch still pins 6.6.2.
- Wiktionary data requires attribution and share-alike. Check the exact terms before bundling it.
- FSRS-7 is clearly better once tuned to the person (public benchmark, same-day reviews left out: 0.362 with default settings, 0.340 tuned; counting them: 0.340 and 0.321), so stage 1 tunes it to the user's own reviews once there are enough (call: 400).
- Progress must survive app updates. Losing months of progress would end the habit.

## Approaches

| Approach | Trade-off |
|---|---|
| **A. New native Android app (picked)** | Full control of look, animation and reminders. We write the deck importer, and unusual card designs may look plain. |
| B. Fork AnkiDroid | Perfect import from day one, but means reworking a large app built around the flip-card experience the user finds boring. |
| C. Web app | Runs everywhere, but reminders are weaker and need a server, and offline is harder. |

The user picked A: look and daily pull are the point, and those are where B and C are weakest.

For grammar material they picked "your decks + dictionary + AI sentences" over "decks only" (too limited) and "a built-in course" (by far the most work).

## How it works

### Prototype

`assets/ankim-prototype.html`, next to this file, is the clickable reference for look, tone and flow. Open it in a browser. The user picked the mascot and the ice treatment from it. Its content is illustrative; this document wins where they differ.

### Cards and tracks

An imported note becomes one **word**, or one or more **plain cards** if it isn't a German word with a meaning. Each word has separate **tracks**, each with its own FSRS state, so knowing *Hund* doesn't hide trouble with its plural. The split and the exercises are calls:

| Track | Applies to | New | Learning (under 21 days) | Strong |
|---|---|---|---|---|
| **Understand** (German to meaning) | every word | see it, pick the meaning | hear it, pick the meaning | hear or see it, type the meaning or flip |
| **Recall** (meaning to German) | every word | pick the German word | type it | type it |
| **Article** | nouns in the dictionary | tap *der/die/das* | tap | type article and noun |
| **Plural** | nouns in the dictionary | pick the plural | type it | type it |
| **Verb forms** | verbs in the dictionary | pick the form | type it | type it |
| **Case in a sentence** | nouns with sentences | pick the article for the gap | pick | type it |
| **Gap** | gap cards, any language | type the missing form into the sentence | same | same |

- "New" lasts until the track's stability passes 3 days. "Learning" and "Strong" also go by stability. Here and below, "days of stability" means the interval at which FSRS expects 90% recall.
- An exercise grades only the track it belongs to.
- **Unlocking:** Recall opens when Understand reaches 3 days of stability. Grammar tracks open when it reaches 7. At most one new track per word starts per day, because in FSRS-7 a single right answer is already worth about 5 days.
- **Pacing:** newly opened tracks wait in a queue and share the daily new-item budget with new words. Grammar takes at most a third of it. Installing a later stage or importing a deck with history therefore never causes a flood.
- **Plain cards** have one track and appear as flip cards.
- **Gap cards** are the main way to learn grammar (decided): a full phrase with something missing, and the user puts in the right word in the right form. They come from Anki cloze notes, from `[gaps]` in Markdown files, and from ordinary cards with a blank such as `___` in the question. The gap shows the deck's hint if it has one, usually the base form: *Ich helfe [… der] Mann* wants *dem*. The answer must be exact. Typing the base form gets "Right word, wrong form". Afterwards the whole correct sentence is shown and read aloud, with the note's extra text as the reason. Gaps longer than 3 words, or several gaps hidden at once, are flip cards (call).
- **Sentence gaps (decided):** a German word whose card has an example sentence also gets a Gap track, made on the phone from that sentence. For a noun the gap is the article or *ein*-word in front of it (*Ich tanze mit [… mein] Partner*: *meinem*), including articles that don't change, so that "it always changes" is never a safe guess. For other words it is the changed form (*leicht*: *einen leichten Rucksack*). The sentence's translation is shown with the question, because *den Künstler* and *die Künstler* can both fit without it. A sentence the rules can't handle with certainty makes no gap.
- **The deck's own article and plural** beat the dictionary's. Plural-only words (*die Leute*) are never taught as feminine.
- **Language** belongs to the deck: guessed at import, changed by the user, or none. The voice and spelling rules follow it. The dictionary and the Article and Plural tracks apply to German decks only. In this document "German" in Understand and Recall means the deck's language.

### Practice

Exercises get harder as a track gets stronger, as in the table above.

- **Wrong answer:** show the right one with a one-line reason, then ask again before the session ends.
- **Grading (call):** wrong is Again. Right is Good. Right but with a small typo is Hard, for Understand and Recall only: in grammar one letter is often the whole point (*den*, *dem*), so there it is wrong. The app never assigns Easy. Every answer is recorded, including repeats in the same session, because FSRS-7 models same-day reviews.
- **Typed answers (call):** `ae/oe/ue/ss` count as `ä/ö/ü/ß`. A missing capital is accepted with a note. A missing umlaut is wrong, because it can change the word (*Mutter*, *Mütter*).
- **Audio:** the deck's recording if there is one, otherwise Android's text-to-speech in the deck's language. With neither, listening exercises are not offered.

### Flip

Decided: flipping must always be available. Same due cards as Practice, shown front then back. "Forgot" (or swipe left) is Again; "Knew it" (or swipe right) is Good. The user can switch between Practice and Flip mid-session. A Flip session counts fully for the day.

Flip covers every track except case in a sentence, as simple question-and-answer cards. Understand shows the German first; Recall shows the meaning first. Sentence tracks wait for the next Practice session and never count as overdue, so someone who only flips is never penalised (call).

### Sessions and the daily load

- **Decided:** 15 minutes on a normal weekday, adjustable. Assumed to be for this app alone, with their Duolingo streak continuing separately.
- **Call:** a session aims for 4 minutes, sized from the user's own recent answer times, starting at 20 exercises.
- **Call:** one session keeps Kurt safe; the 15 minutes are the plan for the day, about four sessions. After the first, the end screen says Kurt is safe and how many sessions are left in the plan, without pressure.
- **Call:** new items start at 9 a day. The limit then follows the minutes actually studied over the last 14 days, up to the chosen 15, so a one-session-a-day user gets fewer new words and not a growing backlog.
- **After a break:** the app never shows a total of overdue cards. It fills a normal session with the due cards that gain most from review now and spreads the rest over the following days. New items pause while more than two days' worth of reviews is waiting, and resume below one day's worth (call).
- With nothing due, a session offers new words, then early reviews of the weakest cards.
- A day runs from 04:00 to 04:00 local time (call).

### Kurt

Decided: the mascot is Kurt, a dachshund who grows. "Kurz" is German for short.

- The first finished session of a day makes him one day longer. Later sessions that day are a bonus and don't grow him.
- Every 7 days of length adds a stripe to his sweater.
- The number under him reads "days long", not "days in a row", because it can shrink without resetting.
- He must stay rewarding at 2,000 days and more. **Call:** on the home screen his body stops stretching at about 60 days. From there the newest stripe is knitted a seventh at a time, so every day still changes something. Each 52 stripes (364 days) becomes a year badge on his collar and the sweater starts a new colour. Tapping him scrolls along his true full length.
- **Call:** the count of days in a row is kept too, shown smaller next to his length, with the personal best. Days covered by ice cubes keep it going. A miss without enough cubes resets that count, while Kurt himself loses only a stripe.

**Missed days (decided):**

| What happened | Result |
|---|---|
| Missed, enough ice cubes for every missed day | Cubes are spent and Kurt keeps his length |
| Missed without enough cubes | Kurt loses one stripe (7 days), never going below 1 |
| Away for weeks | Still one stripe for the whole absence |

**Call:** if the cubes can't cover the whole gap, none are spent. At most 3 are held.

**Ice (decided: freezes must look frosty):** the freeze item is an ice cube. When cubes save him, Kurt appears frozen in a block of ice with icicles and snow, keeping his length. The next finished session thaws him, and he then grows as usual.

### Prizes and achievements

- **Chest:** one after the first session of each day. Contents vary: an ice cube, a sweater pattern, a hat, a scene for Kurt, or a card style. **Call:** at least one ice cube every 7 chests while holding fewer than 3, and no duplicate cosmetics until the set is complete.
- **Achievements** mark real learning, such as "100 words you'll still know in a month" (predicted by FSRS) or "50 articles right in a row". **Call:** about 15 at launch.
- **Match:** pair words with meanings against the clock. A bonus game that never affects the schedule or Kurt's length, because recognising is easier than recalling.
- **Call:** no XP or points. Kurt's length is the score. No hearts, no purchases.

### Reminders

- At most two a day, in Kurt's voice, and none after the day's first session.
- The first comes at the user's usual study time: chosen at setup, then the median start time of the last 14 days (call).
- The second comes at 20:30 (call, adjustable) if the day is still at risk, and says what's at stake, such as a stripe.
- Tone: funny and a little needy, never insulting.
- Tapping one opens straight into a session. Exact-to-the-minute timing isn't needed. They must survive a reboot.

### Importing decks

- Anki `.apkg` and `.colpkg` files, both the older and the current format, with notes, media and review history where present. History from a German-to-meaning card seeds Understand, and from a meaning-to-German card seeds Recall. A note's other cards become plain cards with their own history, so nothing is lost.
- The first real deck is a B1 word list from German to Russian, 3,322 words with article, plural, picture, audio and an example sentence (`Goethe-Zertifikat_B1_Wortliste____DERU.apkg`, the user's download). It is never added to the repository.
- Subdecks come in as one deck with their parent (call). New words from an alphabetical deck are shuffled, others keep the deck's order (call).
- The user picks which decks to bring in, and can switch a deck off later. Switched-off decks never count as due.
- After import, for each note type, a screen shows sample notes and asks which field is the word and which is the meaning, and what language the deck teaches, with guesses filled in. Audio and pictures are detected.
- Importing the same deck again updates its text and adds new notes, without touching progress.
- The February file's Markdown format (`Q:`/`A:` pairs and `C:` with `[gaps]`), cards only. Its history is 69 reviews and isn't worth matching up (call).
- A broken or unsupported file changes nothing and says what was wrong.

### Where the first words come from

Open. The user wants both grammar and words from the start (decided) but hasn't chosen a source: "we will see". The February file covers grammar rules only and would last about four days.

**Call:** build so that this doesn't block. Stage 1 relies on importing a deck. Before stage 1 is finished, ask the user again, with the working importer in hand: a deck of theirs, a shared AnkiWeb deck, or a built-in list of about 2,000 common words made from the dictionary. The built-in list is extra work and isn't in stage 1 unless they pick it. Stage 1 isn't done until there is a real vocabulary deck on the phone.

### Dictionary

A compact German set drawn from Wiktionary ships in the app: article, plural, case forms, verb forms and part of speech. Imported words are matched to it with any article in the card removed. A word with no match, or an ambiguous one (*der See*, *die See*) that the card doesn't settle, keeps only Understand and Recall. The app never guesses a gender.

### AI sentences

- Generated in the background when online, a few days ahead, for words whose sentence track is due soon. Studying never waits for one.
- The gap is the article in front of the noun. The track rotates through accusative and dative, singular and plural.
- Each sentence uses words the user already knows where possible, and comes with its answer, an English translation and a one-line reason.
- **Checks before use (call):** the sentence must be built on a verb or preposition from a bundled, hand-checked list that says which case each one takes; the answer must match the dictionary's form for that case; and a second AI request must fill the gap the same way without seeing the answer. Sentences that fail any check are dropped. Prepositions that take either case (*in*, *auf*) are left out at first.
- "This sentence is wrong" removes the sentence for good and undoes its effect on the schedule.
- With none available, that word's other tracks carry on as normal.
- The user supplies their own API key, stored encrypted. Only German words and grammar instructions are sent. A monthly spending limit is set in the app (call: 2 USD by default), and generation stops at it.
- **Call:** Claude, using a small, low-cost model. Confirm the model and price in the current documentation when building.

### Look

Chunky, soft-3D, toy-like style ("claymorphism"), as in the prototype: indigo `#4F46E5` for the main action on a pale `#EEF2FF` ground; Fredoka for headings and buttons, Nunito for text. *Der* is blue, *die* red and *das* green everywhere, always with the word itself so colour is never the only signal. Follow the system's light or dark setting (call). Text contrast at least 4.5:1, touch targets at least 48dp, reduced motion respected, everything usable with a screen reader.

### Keeping progress safe

Call: the user can save a full backup to a file and restore it, and Android's own backup is turned on, excluding the API key.

## Stages

Each stage is usable by itself and gets its own implementation plan.

0. **Risk check.** Prove `fsrs-rs` 7 schedules a card on a real Android phone. If it can't be made to work, stop and return to the user with options.
1. **Daily habit, words and grammar.** Import, Flip, the dictionary, the Understand, Recall, Article and Plural tracks, FSRS-7, sessions and daily load, Kurt with stripes, ice and missed days, reminders, backup. Because chests arrive in stage 3, stage 1 gives one ice cube for every new stripe (call).
2. **Deeper grammar.** Verb forms, and cases in AI sentences. Reconsider before planning it: sentence gaps from the deck already cover much of the case practice, and since grammar is decks, AI sentences may be better as generated gap decks in any language than as a German-only track.
3. **Prizes.** Chests, cosmetics, achievements, Match.

## The how

- Kotlin and Jetpack Compose, Android only.
- FSRS through the Rust library, compiled into the app.
- Conventions from the user's other projects apply: Kotest, a Gradle version catalog, `renovate.json` from the start, BellSoft Liberica JDK, mise tasks for automation, Google Tink for encrypting the API key.

**Left to the builder:** storage, module structure, minimum Android version, how Rust is bridged, background scheduling, the exact "gains most from review" formula, sentence prompts, the achievement list, reminder texts, Kurt's final artwork and animation, sounds and vibration.

## Testing

- Kurt's length, stripes, cubes and missed days, including time zone changes and the 04:00 boundary.
- Import against real decks in both formats, plus broken files and re-import.
- FSRS results against the Rust library's own reference values.
- Session filling after a long break.
- Typed-answer checking, including umlauts and no typo allowance in grammar.
- New-item limits for someone who does one session a day, and for someone who only flips.
- AI sentences rejected when the form doesn't match the dictionary.
