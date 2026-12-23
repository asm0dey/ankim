# Ankim

An Android flashcard app for learning a language, with Kurt, a dachshund who grows a bit longer on each day that you
study. It opens Anki decks. A session takes about four minutes and always ends: you pick, type and hear words and fill
gaps, or simply flip cards. [FSRS](https://github.com/open-spaced-repetition/fsrs-rs) decides when a card comes back.

Ankim works offline. It has no account, and doesn't ask Android for access to the internet.

It needs Android 8.0 or later on a 64-bit device (arm64-v8a or x86_64).

## Building

You need Java, the Android SDK with the NDK, and Rust with [cargo-ndk](https://github.com/bbqsrc/cargo-ndk), because the
scheduler is a Rust library. With [mise](https://mise.jdx.dev) all of them come in the right versions:

```sh
mise install
mise run setup
mise run build
```

Without mise, take the versions from `.sdkmanrc`, `mise.toml` and `gradle/libs.versions.toml`, and name the SDK's
directory as `sdk.dir` in `local.properties`. Then this does the same:

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew assembleDebug
```

The debug build is `app/build/outputs/apk/debug/app-debug.apk`. It installs beside the release build, with its own data.

## Tests

```sh
mise run test                                      # on this computer
mise run check                                     # these, formatting and lint
ANDROID_SERIAL=emulator-5554 mise run test-device  # on a device or an emulator; adb devices lists them
```

`tools/make_fixtures.py` makes the Anki files that the tests read. The words in them are invented.

## Installing on a phone

The release build is the small, fast version. Android installs only signed apps, so make a key once:

```sh
(umask 077 && openssl rand -hex 24 > ~/ankim.jks.password)
keytool -genkeypair -keystore ~/ankim.jks -storepass:file ~/ankim.jks.password -dname CN=Ankim -alias ankim -keyalg RSA -keysize 4096 -validity 10000
```

Keep both files out of the repository, and keep a copy of them. Android accepts an update only if it is
signed with the same key. Without the key you have to uninstall Ankim first, and that deletes all progress that isn't in
a backup.

Build it, sign it and install it. `adb` is in the SDK's `platform-tools`:

```sh
mise run release # raise versionCode in app/build.gradle.kts for each APK that you give to someone
adb install -r app/build/outputs/apk/release/ankim.apk
```

`adb` needs USB debugging on the phone. You can also copy `ankim.apk` to the phone and open it there.

## Adding decks

Choose a file in the app, or open or share it from another app:

- Anki decks, `.apkg` or `.colpkg`, with their sounds and pictures. Anki exports them, and ankiweb.net has shared ones.
  If the export has your reviews ("Include scheduling information" in Anki), Ankim goes on from there.
- Text files with cards. From another app, Ankim only takes them as `.md` files. Choose all others in the app.

  ```
  Q: The capital of Italy
  A: Rome

  C: The [cat] sleeps on the [sofa].
  ```

  Each pair of brackets becomes a gap to fill. An entry ends at the next one, or at a line with `---`.

Ankim shows which decks the file has, and works out the rest by itself: which language each one teaches and what is on the
cards. It only asks what it can't tell. "Check the cards" shows you everything before it is added.

Adding a newer version of the same Anki deck updates its cards and keeps your progress. In a text file, only entries that
you didn't change keep it. A changed entry comes in as a new card without progress, and the old card stays, too.

## Backup

Settings > Save a backup writes all decks, sounds, pictures, progress and settings into one zip file. Settings > Restore
a backup replaces everything in the app with such a file. Keep a copy outside of the phone.

## Licenses

`NOTICE` has the licenses of the work of others that Ankim includes. The app shows them under Settings > Licenses.
