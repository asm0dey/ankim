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
- Teach grammar through the decks themselves: gap cards, example sentences and the deck's own extra fields.
- **Nothing hardcoded for any language (decided).** No word lists, endings, spelling rules, article names or field names of any language in the code. What the app knows about a language it learns from the deck.
- Fit in 15 minutes a day, in sessions of about 4 minutes that always end.
- Open existing Anki decks.

## Non-goals

- Accounts, leagues, friends, a server (call).
- iOS, web or desktop (call).
- Syncing back to Anki or AnkiWeb (call).
- A built-in course with a fixed path. The user considered it and declined.
- Showing Anki's custom card templates exactly as designed.
- A built-in dictionary or grammar of any language. A deck without articles or plurals gets no questions about them.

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

An imported note becomes one **word**, or one or more **gap cards** or **plain cards**. Each word has separate **tracks**, each with its own FSRS state, so knowing *Hund* doesn't hide trouble with its plural. The split and the exercises are calls:

| Track | Applies to | New | Learning (under 21 days) | Strong |
|---|---|---|---|---|
| **Understand** (word to meaning) | every word | see it, pick the meaning | hear it, pick the meaning | hear or see it, type the meaning or flip |
| **Recall** (meaning to word) | every word | pick the word | type it | type it |
| **Choice field** | words whose deck has a field with only a few different values, such as *der/die/das* | tap the value | tap | tap |
| **Typed field** | words whose deck has another short field, such as the plural | pick it | type it | type it |
| **Gap** | gap cards, any language | type the missing form into the sentence | same | same |

- "New" lasts until the track's stability passes 3 days. "Learning" and "Strong" also go by stability. Here and below, "days of stability" means the interval at which FSRS expects 90% recall.
- An exercise grades only the track it belongs to.
- **Unlocking:** Recall opens when Understand reaches 3 days of stability. The other tracks open when it reaches 7. At most one new track per word starts per day, because in FSRS-7 a single right answer is already worth about 5 days.
- **Pacing:** newly opened tracks wait in a queue and share the daily new-item budget with new words. The app doesn't distinguish vocabulary from grammar (decided): what is studied is up to the user, who switches decks on and off. New cards and the next exercises of cards already begun take turns, and so do the decks. Installing a later stage or importing a deck with history therefore never causes a flood.
- **Plain cards** have one track and appear as flip cards.
- **Gap cards** are the main way to learn grammar (decided): a full phrase with something missing, and the user puts in the right word in the right form. They come from Anki cloze notes, from `[gaps]` in Markdown files, and from ordinary cards with a blank such as `___` in the question. The gap shows the deck's hint if it has one, usually the base form: *Ich helfe [… der] Mann* wants *dem*. The answer must be exact. Typing the base form gets "Right word, wrong form". Afterwards the whole correct sentence is shown and read aloud, with the note's extra text as the reason. Gaps longer than 3 words, or several gaps hidden at once, are flip cards (call).
- **Sentence gaps (decided):** a word whose card has an example sentence also gets a Gap track, made from that sentence by comparing letters only. If the deck shows a choice value before the word (*der Partner*), the gap is the short word in front of it that starts with the same letter (*Ich sehe [… der] Kampf*: *den*), also when it hasn't changed. Otherwise it is the word itself, when it appears in a changed form (*leise*: *mit leiser Stimme*). The translation is shown with the question. A sentence without exactly one match makes no gap.
- **Extra fields** are suggested at import from what they contain, and the user switches each on or off. A value that repeats on many notes of a typed field, such as *kein Pl.*, is never asked.
- **Language** belongs to the deck and only chooses the voice that reads it aloud. The user picks it at import; Android's own language detection may fill in a guess.

### Practice

Exercises get harder as a track gets stronger, as in the table above.

- **Wrong answer:** show the right one with a one-line reason, then ask again before the session ends.
- **Grading (call):** wrong is Again. Right is Good. Right but with a small typo is Hard, for Understand and Recall only: where the form itself is asked, one letter is often the whole point (*den*, *dem*), so there it is wrong. The app assigns Easy only when the user presses "I know this" after the first answer to a new card, if that was right (decided; in Flip, once the card is turned): it then returns after about two months as a check. For a word this covers only the translation, both ways; its extra fields and gaps are still asked (decided). A known card doesn't use up the day's new items. For the session it is done, like any right answer, so the bar never goes back (decided). Every answer is recorded, including repeats in the same session, because FSRS-7 models same-day reviews.
- **Typed answers (call):** letter case, punctuation, text in brackets and words starting with `+` never matter, so *abbiegen* is right for *ab|biegen* and *denken an* for *denken an +Akk*. A missing accent or umlaut is wrong, with a note, because it can change the word. Comparison follows Unicode, not the rules of a language.
- **Audio:** the deck's recording if there is one, otherwise Android's text-to-speech in the deck's language. With neither, listening exercises are not offered.
- **Picture (call):** a card's picture is shown after the answer and on the back of a flip card, never before, because it can give the answer away.

### Flip

Decided: flipping must always be available. Same due cards as Practice, shown front then back. "Forgot" (or swipe left) is Again; "Knew it" (or swipe right) is Good. The user can switch between Practice and Flip mid-session. A Flip session counts fully for the day.

Flip covers every track as simple question-and-answer cards; a gap card shows the whole sentence on its back. Understand shows the word first; Recall shows the meaning first. Nothing waits for Practice, so someone who only flips is never penalised (call).

### Sessions and the daily load

- **Decided:** 15 minutes on a normal weekday, adjustable. Assumed to be for this app alone, with their Duolingo streak continuing separately.
- **Call:** a session aims for 4 minutes, sized from the user's own recent answer times, starting at 20 exercises.
- **Call:** one session keeps Kurt safe; the 15 minutes are the plan for the day, about four sessions. After the first, the end screen says Kurt is safe and how many sessions are left in the plan, without pressure.
- **Call:** new items start at 9 a day. The limit then follows the room that reviews leave in the minutes actually studied over the last 14 days, up to the chosen 15 (decided): whoever answers fast and right gets more new items, whoever forgets gets fewer, and no backlog grows. Simulated with the real app over 120 days, 12 seconds an answer: 18 to 23 new exercises a day for a strong learner, 12 falling to 9 for an average one, 8 falling to 4 for one who forgets a lot; never more than 38 reviews due.
- **After a break:** the app never shows a total of overdue cards. It fills a normal session with the due cards that gain most from review now and spreads the rest over the following days. New items pause while more than two days' worth of reviews is waiting, and resume below one day's worth (call).
- **Further sessions of a day (decided):** whoever goes on wants new cards. After what is due come new ones, whatever the day's limit: the faster and the more right today's answers were, the more, up to a full session, but only as many as the coming reviews leave time for (call). Simulated with four sessions a day over 45 days, 12 seconds an answer: at 90% right 58 new exercises on the first day, falling to about 15, and never more than 28 reviews due; at 67% right about 3 a day after the first days.
- With nothing due or new, a session offers early reviews of the weakest cards, but never cards marked as known, and never those answered on the same day (decided).
- **Order (decided):** new cards of a deck come mixed, not in the order of the file, and so does everything in a session.
- A session that was opened but not answered is planned anew, so that it follows the choice of decks.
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

**Call:** if the cubes can't cover the whole gap, none are spent. At most 3 are held. The home screen says how many more days of study earn the next stripe, and the ice cube if there is room for it.

**Ice (decided: freezes must look frosty):** the freeze item is an ice cube. When cubes save him, Kurt appears frozen in a block of ice with icicles and snow, keeping his length. The next finished session thaws him, and he then grows as usual.

### Your progress

One step from home, for all decks or one of them (decided).

- **Strength** is how long the app waits before it asks again: very strong from 3 months, strong from 1 month, growing from 1 week, weak below that. A word is as strong as the weaker direction of its translation, because picking one of four is easy without really knowing it.
- **Known** means strong or very strong. The number of known words is the main thing on the page, with what the last 7 days added and a bar for each of the last 12 weeks.
- Gaps, and articles and other forms, are counted apart, so that they don't hold the number down.

### Prizes and achievements

- **Chest:** one after the first session of each day. Contents vary: an ice cube, a sweater pattern, a hat, a scene for Kurt, or a card style. **Call:** at least one ice cube every 7 chests while holding fewer than 3, and no duplicate cosmetics until the set is complete.
- **Achievements** mark real learning, such as "100 words you'll still know in a month" (predicted by FSRS) or "50 gaps right in a row". **Call:** about 15 at launch.
- **Match:** pair words with meanings against the clock. A bonus game that never affects the schedule or Kurt's length, because recognising is easier than recalling.
- **Call:** no XP or points. Kurt's length is the score. No hearts, no purchases.

### Reminders

- At most two a day, in Kurt's voice, and none after the day's first session.
- The first comes at the user's usual study time: chosen at setup, then the median start time of the last 14 days (call).
- The second comes at 20:30 (call, adjustable) if the day is still at risk, and says what's at stake, such as a stripe.
- Tone: funny and a little needy, never insulting.
- Tapping one opens straight into a session. Exact-to-the-minute timing isn't needed. They must survive a reboot.

### Importing decks

- Anki `.apkg` and `.colpkg` files, both the older and the current format, with notes, media and review history where present. History from a word-to-meaning card seeds Understand, and from a meaning-to-word card seeds Recall. A note's other cards become plain cards with their own history, so nothing is lost.
- The first real deck is a B1 word list from German to Russian, 3,322 words with article, plural, picture, audio and an example sentence (`Goethe-Zertifikat_B1_Wortliste____DERU.apkg`, the user's download). It is never added to the repository.
- The second is a German grammar deck from A1 to B2 (`German_Study_Kit_A1B2Grammar_Verbs__Phrases_with_Audio.apkg`, also the user's download and never added): 1,400 cloze sentences, 1,606 different sentence pairs in 83 numbered subdecks, 80 irregular verbs, recordings, and 82 explanations, most with tables. So: explanations are kept with their tables and are one tap away on every card, the same sentence is imported once, subdecks can be chosen, and chapters come in order.
- Subdecks come in as one deck with their parent (call). If a single top deck without cards of its own only holds 2 to 10 others together, such as the levels of a course, each of those is suggested as a deck instead (decided 2026-12-23; the numbers are a call). New words from an alphabetical deck are shuffled, others keep the deck's order (call).
- The user picks which decks to bring in, and can switch a deck off later. Switched-off decks never count as due.
- The app works out by itself which field is the word and which is the meaning, and what language the deck teaches (decided 2026-12-23). It only asks when it can't tell: no language was recognized, the language is the phone's own, or the word isn't on the side of the deck's language. "Check the cards" shows sample notes and all guesses before the import. Audio and pictures are detected.
- Importing the same deck again updates its text and adds new notes, without touching progress.
- The February file's Markdown format (`Q:`/`A:` pairs and `C:` with `[gaps]`), cards only. Its history is 69 reviews and isn't worth matching up (call).
- A broken or unsupported file changes nothing and says what was wrong.

### Where the first words come from

Open. The user wants both grammar and words from the start (decided) but hasn't chosen a source: "we will see". The February file covers grammar rules only and would last about four days.

**Call:** build so that this doesn't block. Stage 1 relies on importing a deck. Before stage 1 is finished, ask the user again, with the working importer in hand: a deck of theirs, a shared AnkiWeb deck. Stage 1 isn't done until there is a real vocabulary deck on the phone.

### No dictionary

Decided on 2026-12-22, replacing the earlier choice of "decks + dictionary + AI sentences": the app ships no language data. A Wiktionary noun list had been built and was removed; it is in the git history before Task 16.

### AI sentences

Open, for stage 2. If the user still wants them, the AI writes ordinary gap cards for a deck, in that deck's language, with nothing about the language in the app. Constraints that stay: generated ahead in the background, the user's own API key stored encrypted, a monthly spending limit (call: 2 USD), and "This sentence is wrong" removes a sentence for good.

### Look

Chunky, soft-3D, toy-like style ("claymorphism"), as in the prototype: indigo `#4F46E5` for the main action on a pale `#EEF2FF` ground; Fredoka for headings and buttons, Nunito for text. The values of a choice field get their own colours, always with the word itself so colour is never the only signal. Follow the system's light or dark setting (call). Text contrast at least 4.5:1, touch targets at least 48dp, reduced motion respected, everything usable with a screen reader.

### Keeping progress safe

Call: the user can save a full backup to a file and restore it, and Android's own backup is turned on, excluding the API key.

## Stages

Each stage is usable by itself and gets its own implementation plan.

0. **Risk check.** Prove `fsrs-rs` 7 schedules a card on a real Android phone. If it can't be made to work, stop and return to the user with options.
1. **Daily habit, words and grammar.** Import, Flip, the Understand, Recall, field and Gap tracks, FSRS-7, sessions and daily load, Kurt with stripes, ice and missed days, reminders, backup. Because chests arrive in stage 3, stage 1 gives one ice cube for every new stripe (call).
2. **More grammar.** Generated gap cards, if the user still wants them.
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
- Typed-answer checking, including accents and no typo allowance where the form is asked.
- New-item limits for someone who does one session a day, and for someone who only flips.
- Every rule about words tested with decks in at least two unrelated languages.
