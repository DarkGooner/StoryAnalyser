# Story Analyser

**1.18.3** • Adult scenes are tagged from the default protagonist

Android app that extracts the story from Ren'Py and RPG Maker games and shows a character
relationship tree, dialogue by character, and the dialogue in play order.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the design. Version **1.0** completes all planned steps, with the UI
built from the "Story Analyser mobile prototype" (Nocturne design system; optional Material You colours).

**Screens** (navigation drawer: Home · Character Tree · Timeline · Character Dialogue · Settings)

* **Home** — empty state, live import progress (Extracting → Parsing → Detecting characters → Building story graph,
  with %, ETA and Cancel), clear error states (encrypted archive, no dialogue, not a game), project summary with cover,
  stats and shortcuts, recent projects with swipe-to-remove + Undo.
* **Character Tree** — protagonist-centred graph; pan, pinch-zoom, double-tap zoom; long-press a card to move it
  (saved per layout); Tree / Radial layouts; legend; minimap; fit / zoom / reset; filters by relationship type and
  "hide minor characters"; protagonist picker. Tap a character for its sheet: stats, View dialogue, relationships,
  and editing — rename / describe, change picture (gallery or any game image), set as protagonist, hide, add/edit/delete
  relationships (type + label), add new characters. Export PNG (2160 × 2160) or JSON.
* **Timeline** — the story as a visual novel: scenes with sticky, collapsible headers, text boxes with avatar and
  **"Name | Relationship"** tags (relationship to the protagonist), centred narration. **Play-through mode**: the story
  stops at each choice until you pick; "Change" re-opens it; a breadcrumb bar lists your choices; conditions are tabs.
  **All-branches mode**: every choice becomes tabs. Scene navigator, in-timeline search, show/hide narration,
  "continues at…" links, reading position and choices remembered per game.
* **Character Dialogue** — characters with line counts (search, sort); detail page with "talks most with", scene and
  route filters, search; tap a line for Show in Timeline / Copy; export JSON/CSV.
* **Settings** — Material You colours, timeline defaults, cache size / clear.

Imports run as a **foreground job** (notification with progress and Cancel) and survive leaving the app; a cancelled
import resumes where it stopped. Images (including RPG Maker face sets and encrypted MV/MZ / RGSS images) load lazily.


## 1.18.3: cheating and swinging, from the protagonist

* Adult scenes are judged from the **default protagonist** (the one the tree is built on). Their partners and family, and the ties a story reading already found, are sent with every part and with the second check, including the lead-in where an agreement or a secret is said.
* **Cheating**, **cuckold / NTR** and **swinging / hotwife** are three different tags, judged from the default protagonist. Their partner with someone else, without them agreeing, is cuckold. Them hiding a scene from their partner is cheating. Agreeing, joining or asking to watch is swinging. A scene never gets more than one of those three. DeepSeek Flash names such as `ntr` and `hotwife` map onto them.
* More kinds a scene can carry, for the filter row: MMF, FFM, harem, double penetration, bukkake, toys, feet, rimming, rough, squirting, 69, spitroast, deepthroat, swallowing, fisting, ahegao, bareback, bondage, spanking, femdom is already there plus maledom, humiliation, blackmail, caught, filmed, hypnosis, sleep, intoxication, cnc, virgin, MILF, shower, phone or cam, sex work, teacher, boss, crossdressing, orgasm denial, oviposition, inflation, transformation, size difference, scat, netori.
* And another set, kept as their own tags instead of being folded into a neighbour: pegging, facesitting, fingering, scissoring, throatpie, cumswap, gaping, mating press, sex machine, breeding (separate from pregnancy), choking, chastity, aphrodisiac, cuckquean, gangbang, bimbo, knotting, in heat, mpreg, sex slave, overstimulation, erotic massage, stockings, latex, marking, hair pulling, blindfold, remote toy, spit, wax play, cosplay, body writing.
* The title and the one-line summary say the protagonist's place in the scene (taking part, left out, or agreeing).

## 1.18.2: DeepSeek PC bridge

* [DeepSeek PC bridge, Termux shortcuts and multiple API keys](DEEPSEEK.md)

## 1.18.0: adult scenes found by reading

* **Adult scenes** of games and books are found by the AI (`data/reading/AdultReader`, `AdultPrompts`, `AdultNotes`): every
  part is read side by side, then each scene a second time next to its own lines. Each has a title, one plain sentence, who
  is in it and its kinds; "implied" ones are marked. It runs after a story was read, or from the Adult scenes screen.
* **Nobody under 18.** A scene is left out when someone in it is under 18 or may be: noted by any reader (then every scene
  with that person), doubted in the second reading, or found by the app's own word check, which stays behind the AI. A
  doubt about a person is decided on everything the story says about their age, twice; only two clear answers clear it.
* The old word and picture detection is only a quick look until the AI has read the story. What it finds and the readers
  didn't mention is put to the second reading too.
* In books the AI goes by the text when the speaker names worked out by the app are wrong.
* Measured with Freepi: Summer Crush 1 min 40 s, The Owner and Lady Chatterley's Lover about 1 min each.

## 1.17.1: stuck parts, naming screens

* A model that stumbled on a part is asked again after 30 seconds instead of being left out while the others are busy; a
  busy spell is given up on after 5 minutes instead of 15 and tried again a minute later. The card names the models in use
  and says what each one answered.
* Freepi is recognised by its address when added under "Other", and joins an edited list of reading models when connected.
* Names and relationships typed on a game's own screens (`input value VariableInputValue(...)`, also from a list) are asked for.
* Names such as `[mc_name!c]` are filled in.

## 1.17.0: your version of the story; Freepi; fast or one by one

* **Your version of the story** (`data/reading/StorySetup`, `ui/story/SetupScreen`). Games that let the player type or pick a
  word that is then said in the text (`renpy.input`, a menu that sets a text, a `default` text the story never changes) are
  recognised by how the scripts are built. The app asks for these once when such a game is opened. The words are put into
  every line, on screen and for the AI.
* **Relationships set before reading**, for games and books: facts for the AI in every question, kept in the tree as set.
  Ties of another kind between the same two people are still found. Changing them starts a new reading.
* **Freepi** connection (DeepSeek V4.1 Flash), used first for reading when connected. It stores and trains on what is sent.
* **Fast / One by one** is chosen before reading and in Settings › AI.
* Measured: Summer Crush (1.2 M characters) 6 min fast and about 15 min one by one; Emma (0.9 M characters) 2 min fast.
* Ren'Py games are analysed again once after this update (starting texts of variables are now kept).

## 1.16.1: reading four times faster

* The parts of a story are read **side by side**, several per model, instead of one after another. Each part gets the end
  of the part before it for context. (A model on your own network still reads one part after another.)
* **Relationships are settled per pair**: a reader gets what every part noted on two people, the story's own lines behind
  those notes and a summary of the rest. This replaces the separate check. The summary is written at the same time.
* A model that takes longer than 70 seconds gets company: a second one is asked too and the first usable answer wins.
* Measured on Summer Crush (27 parts): 20.5 minutes instead of about 90.

## 1.16.0: the AI reads the story; every picture in the gallery

* **Story screen.** The AI reads the whole story in order, about 48,000 characters at a time, and takes its notes
  (summaries, events, facts about people, relationships, each with line numbers) along to the next part. Then every
  relationship is checked in a second reading of its own lines, by another model when there is one, and dropped or
  corrected if they don't show it. Code: `data/reading` (`StoryReader`, `ReaderPrompts`, `ModelPool`, `StoryNotes`), `ai/StoryReading`.
* **Character tree** comes only from that reading and from your own edits. The word-pattern relationship guesser is gone.
* **Models**, best first: `particle-ai/particle-1:free`, `z-ai/glm-5.3:free` (OpenRouter), then `qwen/qwen4-35b-a3b` (NVIDIA NIM).
  A busy or refusing model hands over to the next; the list is editable in Settings › AI.
* **Progress**: bar, time elapsed and time left on the Story and Character Tree screens and in the notification.
* **Gallery** in the style of [NestGallery](https://github.com/DarkGooner/NestGallery): folders with a path bar, everything below a
  folder in one grid, list or grid, names, search, sorting, fast scroller, hold to preview. It lists every picture and
  video file of the game, interface art and translation folders included.
* **Videos** have a time bar (elapsed, left, tap or drag to seek, double-tap for 10 s), also those played by VLC.
* The adult scenes section still uses the older detection; it is next.
* APKs are signed with the key in `app/keystore`, so builds from this source install over each other.

## Build the APK

Requirements: Android Studio (Meerkat / 2024.3 or newer) with Android SDK Platform 36 installed, or any JDK 17–21
plus the Android SDK command-line tools.

**Android Studio:** File → Open → select the `StoryAnalyser` folder → wait for sync → Build → Build App Bundle(s) / APK(s) → Build APK(s).

**Command line (Windows):**

```bat
cd StoryAnalyser
echo sdk.dir=C:\\Users\\%USERNAME%\\AppData\\Local\\Android\\Sdk> local.properties
gradlew.bat assembleDebug
```

**macOS / Linux:** `echo "sdk.dir=$HOME/Android/Sdk" > local.properties && ./gradlew assembleDebug`

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Install it with
`adb install -r app/build/outputs/apk/debug/app-debug.apk` or copy it to the phone.
`assembleRelease` gives a minified APK, signed with the debug key for testing.

## Run the tests

```bash
./gradlew :core:model:test :core:io:test :parser:api:test :parser:renpy:test :parser:rpgmaker:test :domain:test :data:testDebugUnitTest :app:testDebugUnitTest
```

`:data` and `:app` tests use Robolectric, which downloads a ~150 MB Android runtime on first run. The UI smoke test also
writes screenshots of every screen to `app/build/screens/`.

Regenerate the binary fixtures (only needed if you change them):

```bash
python3 tools/make_renpy_fixtures.py parser/renpy/src/test/resources/renpy
ruby tools/make_rpgmaker_fixtures.rb parser/rpgmaker/src/test/resources/rpgmaker
```

## Using the Ren'Py parser from code

```kotlin
val fs = ZipFileSystem(FileChannelSource.open(File("game.apk")), "game.apk")  // or DirectoryFileSystem(dir)
val registry = ParserRegistry(listOf(RenPyParser()))
val (parser, detection) = registry.detect(fs) ?: error("Unsupported game")
val summary = parser.parse(fs, myContext, mySink)   // suspend; streams ParsedScript into mySink
```

On Android, a SAF `Uri` is opened with `contentResolver.openFileDescriptor(uri, "r")` and wrapped as
`FileChannelSource(FileInputStream(pfd.fileDescriptor).channel) { pfd.close() }` (done in `:data`, step 3).

## What the Ren'Py parser supports

| Input | Support |
|---|---|
| `.rpy` | Labels (incl. local `.labels`, parameters), say (speaker id / literal name / narration, attributes, `@` temp attributes, `extend`), multi-line and triple-quoted strings, text tags, `menu` (caption, `if` conditions, nested blocks), `if/elif/else`, `while`, `jump`/`call` (incl. `expression`), `return`, `scene`, `show`, `$` lines, `define`/`default` Characters, `image` (statement and ATL), `init`/`init python`/`python` blocks (Character and `renpy.image` scanning). Screens, transforms, styles and audio are skipped; translations are applied over the original (see below). |
| `.rpyc` | `RENPY RPC2` (Ren'Py 6.18 – 8.x) and legacy whole-file zlib; Python 2 and Python 3 pickles (protocols 0–5). Decompiles Label, Say, TranslateSay, Menu, If, While, Jump, Call, Return, Scene, Show, Python, Init, Define, Default, Image, Translate(None). |
| `.rpa` | RPA-2.0, RPA-3.0, RPA-3.2; index only, members served as slices. |
| Containers | Folder, `.zip`, `.apk` (RAPT `assets/x-` layout), zip64; compressed archives inside a zip are spooled to a temp file. |

Rules: `.rpy` wins over `.rpyc` for the same script; loose files win over archived ones; `renpy/`
engine scripts, caches and saves are ignored; audio and video are never opened.

Translations (1.15.0): with Settings › Ren'Py games › "Read the game's translation" on (the default,
language "english"), the scripts under `game/tl/<language>/` (`.rpy` or `.rpyc`, loose or in an
`.rpa`) replace the original lines, menu choices and character names. "english" also finds folders
such as `en`, `en_US` or `English_patch`. Each translated line is matched to its original by the
translation id (compiled games), then by the `# game/script.rpy:123` comment Ren'Py writes above each
block (checked against the commented original text), then by that original text alone, so a script
edited after the translation was made still lines up. Untranslated placeholders (`e ""`) keep the
original line. Line numbers stay those of the original script. The language is part of each script's
fingerprint: after changing the setting, "Rescan changed files" re-reads only the affected scripts.
1.15.1: translated lines stored as `TranslateSay` nodes inside compiled tl files (newer Ren'Py) are
read, and lines are also matched through Ren'Py's alternate (older) translation id. The scan log
gets a line "Translation: N lines read, X of Y lines translated".
1.15.2: most compiled games keep plain `Say` nodes with no stored id; Ren'Py gives each line its id
when the game loads (last label + first 8 hex digits of the MD5 of the line's code, with `_1`, `_2`
for repeats, and any `voice`-like statement before it included). The converter now works these ids out
the same way (checked on a real game: every one of its 20,873 translatable lines matched).

## What the RPG Maker parser supports

| Input | Support |
|---|---|
| MV / MZ | `data/*.json` at the root, under `www/`, or in an APK's `assets/`. Actors, System (switch/variable names), MapInfos, maps, common events, troops. Tile data is skipped while reading. Encrypted images (`.rpgmvp`, `.png_`) are indexed and decoded on demand. |
| XP / VX / VX Ace | Ruby Marshal `.rxdata/.rvdata/.rvdata2`, loose or inside `Game.rgssad` (v1), `Game.rgss2a` (v1), `Game.rgss3a` (v3); archives are decrypted while streaming, only headers are read when indexing. |
| Event commands | Show Text 101/401 (with face), Scrolling Text 105/405, Choices 102/402/403/404, Conditional Branch 111/411/412, Loop 112/413, Exit 115, Common Event 117, Label/Jump 118/119, Switches/Variables 121/122/123 (with names), Transfer 201, Show Picture 231, Name changes 320/324, Script 355/655. |
| Speakers | MZ speaker name → message-plugin name boxes (`\n<Name>`) → name-only first line (actor name, `\N[n]`, `【Name】`, `Name:`) → `Name: text` for known actors → unique face graphic. Control codes are removed; `\N[n]` and `\V[n]` become names. |

Story structure: each map is a label `map:<id>` (scene marker with the display name) followed by one label per
event page `map:<id>/ev:<event>/p:<page>`; common events are `common:<id>`, battle events `troop:<id>/p:<page>`.

## Content patches (1.1)

Many Ren'Py games ship an optional patch (`incest_patch.rpyc`, `*patch*.rpy`, restoration patches) that switches a
flag such as `game.is_special` or `persistent.incest`; the scripts then branch on it (`"Mistress!"` vs `"Mom!"`).
The scanner detects patch files, reads which flags they switch on (`set_special(True)` → `special`, `x = True`), and
relationship guessing, character-name resolution and the timeline follow only the matching branch. Patch-decided
`if` blocks are not shown as tabs. Timeline ⋮ → **Patch content** flips this per game (re-analyses, no re-parse).

## Evidence sources (1.2)

Relationships, names and pictures come from whatever a game offers; none is required:

* **Dialogue and narration**: "my sister Lisa", "you're my brother", "Aunt Nadya", forms of address in two-person talk.
* **Character bios in the game's own data**: codex / encyclopedia / wiki / journal / contact entries are recognised by
  shape (a title-like string plus sentence-like text) in calls, keyword calls, `define`d objects and dict literals, in
  `python:` blocks, `init python`, `define` and `$` lines. Updates through the entry's variable are merged; `if`/`else`
  inside a code block follows the content-patch state. Third-person statements ("father to X, Y and Z", "her son Kit",
  "Your father…", "Nadya's daughter") become relationships; unknown people filed under a people section are added.
  RPG Maker actor nicknames and profiles go through the same rules.
* **Character definitions**: a speaker called "Mom" / "Aunt Lisa", ids and name variables like `mom`, `[sis_name]`.
* **Story variables**: affection / love / trust counters.
* **Pictures**: images whose paths name the character (codex portraits, `characters/lisa/`, `side lisa`) are searched
  with the on-device ML Kit face detector; the user confirms each face ("Is this Lisa?").

## Story-only timeline (1.2)

An `if` is shown as a branch only when it reads a variable the story sets while playing. Replay checks, supporter /
platform checks, GUI state, label parameters and image-only variants are followed silently (system flags read as off),
as are helper labels (`_call_…`), labels without dialogue and plain-colour scene cuts. `[name]` placeholders in text are
filled with the values the story assigns. `tools/icu-regex/check.sh` compiles every regex with Android's ICU engine.

## Pictures in the timeline (1.3)

Every `scene` / `show` (Ren'Py) and Show Picture / Change Parallax / Play Movie / `$gameScreen.showPicture` (RPG Maker)
is resolved to its file and shown inline as a CG card (tap: full screen, swipe, pinch-zoom). Ren'Py names resolve
through `image` declarations (animated images: first frame), automatic images from any `images/` sub-folder, literal
paths, and names inside expressions (`eye_blink("x")`, `Movie(play=...)`). Character sprites are left out. When an `if`
only switches pictures (no dialogue) every variant is shown as a strip, so no CG of a moment is skipped. Movies show as
a labelled placeholder. Timeline ⋮ → **Show pictures** turns this off. Also resolved: older folder-as-tag image names
(`images/bg/room.png` → `bg room`), formatted names (`"cg_%s.webp" % n` → first matching file), `renpy.show("x")` in
Python, RPG Maker pictures in sub-folders, parallaxes and movies. On the sample commercial game 6,583 of 6,724
scene/show statements resolve; the rest are plain `black`/`white` cuts and one text card.

Analysis is versioned (`GameScanner.ANALYSIS_VERSION`): games analysed by an older app version are re-analysed
automatically (no re-parse) when opened, so new features reach games imported earlier.

## Video, GIF and the timeline scroller (1.4)

* GIF / animated WebP animate inline (Coil animated decoders). Videos (`.webm`, `.mp4`, ...; Ren'Py `Movie` images and
  movies with the same name as a still, RPG Maker movies) show their still as a poster and play on tap (Media3 ExoPlayer,
  looped, muted until unmuted); full screen plays with sound and controls. Videos are copied out of archives into a
  700 MB LRU cache first. Theora `.ogv` is reported as unsupported by Android.
* All-branches view: a whole-story scroller. Bold ticks for episodes / chapters / days / acts (with numbers), a faint
  density strip for choices, a bubble with the scene and position while dragging; release or tap to jump.
* Archives: RPA-1.0 (with `.rpi`), RPA-2.0, 3.0, 3.2, 4.0, ALT-1.0 and renamed RPA-3-style headers. RPG Maker:
  RGSSAD v1/v3, MV/MZ encrypted images (restored from the PNG header, no key needed).

## Robustness across games (1.5)

Rules that are about *kinds* of games, not one game:

* **Which script copy to read.** For a `.rpy` + `.rpyc` pair the `.rpyc` (what the game runs) wins, unless the `.rpy`
  was edited after it (mods / patches). Decompiler output (unrpyc, rpycdec...) never overrides the original `.rpyc`:
  it can be lossy (dropped `if` lines leave orphaned `else:`).
* **Newer Ren'Py compiled ASTs.** Fields that became properties (8.2+: `Label.name` → `_name`) are read through an
  underscore fallback on every attribute; `PyExpr` from `renpy.astsupport` is handled like before.
* **Screens drive the story.** Screens are parsed (from `.rpy` and from compiled SL2 in `.rpyc`) for buttons that
  `Jump` / `Call` / `Function(renpy.call|jump, ...)` / `Start` / `Show("screen")`. `call screen x` (and
  `renpy.call_screen`) becomes a choice between those destinations, with the button's `alt` / `tooltip` / text / image
  name as caption and its surrounding `if` as condition — free roam, maps, phones and point-and-click games read like
  menus. Screens without story buttons change nothing; a screen shown again links back.
* **Branch classification.** Any condition on a game variable is a story branch (variables can be set from screens);
  only engine / platform state is plumbing.
* **Player names** from `renpy.input(..., default="Jack")`.
* **Character definitions** only imply family ("Mom", "Aunt Lisa"); "Husband", "Boss", "Teacher" as speaker names
  are scene labels. "my sister's girl" is not "my sister".
* **`Movie(play=..., start_image=...)`** declarations play the clip with the still as poster.
* **Version bumps re-parse.** Games analysed by an older parser are re-parsed once (`REPARSE_BELOW`).

## Animated images and profile cards (1.5.1)

* Animated (ATL) images whose frames are other images (`image blink:` / `"room_a" with dissolve`) and
  aliases (`image a = "b"`) now resolve to the image they show, so their CGs appear in the timeline.
* Face candidates understand names glued into file names (`amberbio.png`, `lisa_pfp2.png`) and rank
  profile/bio cards first; UI folders are matched by folder name, not by substring.

## Import stability (1.5.2)

* Screens whose buttons open each other (phone → map → phone, or a screen that re-opens itself)
  no longer send the story walker into endless recursion ("stack size 1037KB" on import).
* Parsing and analysis run on threads with a 64 MB stack, so deeply nested scripts don't overflow
  Android's 1 MB default; any remaining overflow is reported with where it happened.

## Scenes, scene reader and VLC (1.6)

* The timeline opens on a table of contents: scenes (labels with their own dialogue) grouped by
  episode / chapter / day labels, else by script file, else by label family; each with its first
  picture, who talks, and line count. "Continue reading" returns to the last scene, "Read all"
  keeps the single long reader.
* A scene opens on its own, from its start to where it ends or jumps away (the flow engine now
  records each label's extent); scenes started inside it are links. Previous / next scene cards.
* "Show in Timeline" from a character's line opens that line's scene scrolled to the line, with the
  whole scene scrollable above it; back returns to the character.
* Videos ExoPlayer can't decode (AVI/DivX/Xvid, MPEG-1/2, Theora, WMV...) play through LibVLC, which
  is also the fallback when ExoPlayer fails on a file. The APK is ARM-only (arm64-v8a, armeabi-v7a).

## AI and media (1.7)

* **Ask AI** (drawer, when Settings › AI is on): chat about the loaded game with any OpenAI-compatible
  model — LM Studio or Ollama on your network, Groq, OpenAI, OpenRouter, Gemini or a custom server.
  Each question carries the game material: cast and relationships, attached characters / scenes
  (also opened from a character's page or a scene), and lines matching the question. Streaming,
  reasoning models' thinking kept apart, copy, stop.
* **Tree suggestions**: the model reads profiles and the lines where characters address each other
  and proposes relationships; each can be added to the tree (as a user edit) or skipped.
* The AI switch hides every AI feature; nothing leaves the phone while it is off.
* Media: ATL animations play as animations (all frames), Ren'Py side images give each line its
  speaker's expression portrait, pictures the scripts don't name are placed after their closest
  sibling in the story, and the rest are listed under "Gallery & extras" in the scenes list.

## AI chat fixes (1.7.1)

* Conversations are saved on the phone (`files/ai_chats/<game>/`), with a history list to reopen or
  delete them; "New chat" keeps the old one in history.
* Messages always appear: the chat on screen is one object for the session (starting a new chat no
  longer swaps in a copy the screen doesn't show).
* Answers: tolerant stream parsing (reasoning fields, errors sent as strings, events split over
  lines, servers that don't stream), 10-minute wait for slow local models with a live counter,
  automatic retry for chat templates without a system role, a clear message instead of a blank
  answer, and "Try again".
* "Build the tree with AI" (tree menu / chat): the cast is read in groups and the merged tree can be
  applied in one go, replacing the app's guesses and keeping the user's own relationships.

## Sources and speed (1.7.2)

* Every line sent to the model carries a tag (`[#seq]`, its place in the timeline). The model is
  asked to cite the tags behind each statement; the chat shows them as numbered links and lists
  the cited scenes under the answer. Tapping one opens that scene in the timeline at the line,
  highlighted. Tags the model invents are dropped.
* "Talks most with" (character page and AI context) used a self-join that took minutes on big games
  (486 s for one character in a 330k-row game); it is now computed from a cached speaker sequence
  (under 1 s). This was the long "Reading the game…" wait.
* Fixed a crash when the timeline was opened at a line before the scenes list had loaded.

## AI-built character trees (1.14.0)

Character Tree › ⋮ › **Build the tree with AI** (or Settings › AI › **Build character trees with AI** to do it after every analysis):

- The app picks the passages that could show a relationship: a family or romance word ("father", "my brother", "wed", "betrothed") in a line that names someone or is spoken by someone. Game of Thrones gives about 2,000 passages; nothing else of the story is sent.
- The model reads them **in story order**, a batch at a time, sized to *Game context sent with each question* (the new "Max · 128k" fits about 120 passages per request). Every request carries the relationships found so far, so the model adds, confirms, corrects ("change R4 to Uncle") or drops them as the story moves on, and is told not to use what it may know of the story from elsewhere.
- The app merges the answers: one tie per pair and side ("Robb is the Son of Ned" = "Ned is the Father of Robb"), one kinship per pair (Father or Uncle, not both), weaker labels (friend, mentor, enemy…) only when seen twice and when nothing stronger links the two, catch-alls like "coworker" left out.
- **AI first, rules as fallback**: the model's relationships replace the app's guesses for the same pairs; the app's guesses stay for other pairs, only the solid ones (stated relationships and "Knows"). Your own edits are never touched. "Back to the app's guesses" in the same menu removes the AI tree.
- Each AI relationship shows "By AI · N passages" and **Why?** lists the passages it rests on (tap to read one in the Timeline).
- The build runs in the background with a notification, keeps its progress after every batch (a stopped build carries on), and survives re-analysis.

Measured on A Game of Thrones with nvidia/nemotron-3.5-super-vl-120b-a12b on NVIDIA NIM: 2,085 passages, about 4 minutes at the 32k setting (8 minutes at 8k). The family core comes out right (Ned and Catelyn's children, Catelyn's father, sister and uncle, the Lannisters, Viserys and Rhaegar, Dany and Drogo, Theon as Ned's ward); a few wrong ties remain, usually from lines whose speaker the book reader guessed wrong.

## 1.13.0

- **Adult scenes, books**: novels describe sex in their own words ("he thrust himself inside her", "the wetness between her thighs"), so books are also read with a prose vocabulary; a scene needs the act itself or two intimate paragraphs. Of 46 classic novels, none of the 19th-century ones reports a scene.
- **Under-18 safeguard**: the scanner again leaves out every scene with an under-18 cue (this skip had been missing since 1.10.2). Books also look for characters the story says are under 18 ("Dany was thirteen", "SANSA, the eldest daughter, eleven", "a boy of seven"); scenes with any of them are never listed.
- **Relationship guesses cite their lines**: in a character's card, "Why?" under a guessed relationship lists the lines it rests on; tap one to read it in the Timeline. Inferred ones say how they were worked out.
- **Books, better people**: chapter titles combine the contents and the page heading ("Chapter 1 · Bran"); nicknames merge (Ned = Eddard, Dany = Daenerys); family names, places and things ("the Starks", "the Wall", "Your Grace") are no longer characters; narration in books is not read as the protagonist speaking; lines whose speaker is a guess no longer make family guesses; "Ned's son Robb" / "Edmure, Catelyn's brother" are read from narration. Pictures repeated for different readers are shown once.
- **Adult scenes screen**: one compact row for reading, people, certainty and kinds; the picture check, AI check and export moved to the ⋮ menu; checks in progress show as one slim line.

## Books (1.12.0)

Settings › Book support › **Open books** (off by default) lets you add an EPUB, PDF or text file with Import › Book. A book becomes a story like a game:

- **Chapters are scenes**, from the table of contents (EPUB), the bookmarks (PDF) or headings such as "CHAPTER IV" (text, PDFs without bookmarks). Very long chapters are split into parts.
- **Prose becomes dialogue**: quotations (“…”, "…", ‘…’, «…», „…“ and dash dialogue) are lines of the person who says them. Speakers come from speech tags with a name ("said Anna"), then pronouns ("she whispered", resolved to the people in the conversation), then the person a paragraph is about, then turn-taking. Lines found the last two ways are marked **guess**. First-person books get their narrator's name from what others call them.
- **Pages**: PDFs and EPUBs with page-break markers keep their printed pages; other books count pages of 300 words. Chapters and adult scenes show their pages.
- **Pictures**: EPUB illustrations and PDF pages that are mostly a picture appear in the story and the Gallery (PDF pages are drawn when shown). Running headers, footers and page numbers are removed from PDF text, and paragraphs split by a page break are joined.
- **Scanned PDFs**: pages without text are read with on-device text recognition (ML Kit, model from Google Play services).
- **Adult scenes** works on books too (a paragraph is weighed by its most explicit sentences). Each scene shows its pages; the bookmark saves them to a **Saved** list, and **Export saved pages** writes a PDF of those pages (PDF books) or a small EPUB of the passages with their pictures.
- **Check unsure speakers with AI** (off by default, Settings › Book support): a card on the book's home sends the passages with guessed lines to your AI model, which names the speakers; answers are kept when the book is read again.

With the AI check (nvidia/nemotron-3.5-super-vl-120b-a12b on NVIDIA NIM, reasoning off, 24 guessed lines per request with the lines around them), 25 of the corpus novels went from 69% to 78% of quotes right, guessed lines without tags from 60% to 76%; every novel improved. Pride and Prejudice took 10 seconds (71% → 86%). Smaller models help less (Nemotron Lightning 30B: about +3 points, and worse on first-person books).

Measured on the Project Dialogism Novel Corpus (28 novels, 30,000 quotes with their speakers marked by hand): 67% of quotes get the right speaker, 88% of those with a named speech tag; the lines not marked as guesses are right 79% of the time. A 700,000-word book takes about 5 s to convert on a desktop. Of 46 classic novels checked, two reported an adult scene (a scene in Moby-Dick, and a play whose character abbreviations read as slang).

## 1.11.1

- Fixed: "Check pictures" crashed the release build (the code shrinker renamed ONNX Runtime classes its native code looks up by name).

## Gallery, steadier videos and better adult-scene finding (1.11.0)

- **Gallery** (picture icon in the Timeline bar): every picture and video the story shows, in order, plus "Extras" the story never shows (gallery folders, single pictures), with folder chips. Open one and swipe through the rest; "Go to scene" opens the story at that picture.
- **Viewer swipes**: the picture viewer only takes the gesture for pinch or when zoomed, so one-finger swipes move to the next picture or video, also from a row of pictures.
- **Videos**: one video plays at a time ("Playing elsewhere · tap to play here"), one shared LibVLC instance, players are released when they leave the screen, and a player that fails to start falls back to VLC or shows an error instead of crashing.
- **Sticky search** in the Timeline contents; **kept state** (scroll, filters, search, tabs, zoom) when moving between screens.
- **Adult scenes**: searchable (title, people, kinds and the lines themselves); scenes referenced by a Ren'Py replay gallery (Replay.call / renpy.call_replay / gallery actions) are found from the referenced label to end_replay; pictures already shown in an adult scene mark their reuse (flashbacks) as adult; scenes no longer merge across replay ends.
- **Picture check** (optional, on device): "Check pictures" in Adult scenes rates each picture with a small NSFW image model (Marqo/nsfw-image-detection-384, Apache-2.0, int8, 6 MB, ONNX Runtime) and feeds the scores into the scene finder. Runs in the background; nothing leaves the phone.
- Scenes with under-18 cues are always excluded.
- Analysis version 15: games are re-analysed once.

## Faster analysis (1.10.1)

- The analysis after parsing ("Building story graph") is about 4× faster than 1.10.0 on a big game (Photo Hunt: 204 s → 54 s on a desktop): the adult-scene and gender passes no longer test every line against every character's name (names are looked up per word), lines without any sexual word skip the scoring patterns, the relationship guesser reuses the line scores and genders of the adult-scene pass instead of reading the story again, and scene classification reads each scene's lines once.
- The import screen says which analysis step is running ("Analysing adult scenes…", "Analysing relationships…").

## Adult scenes and a sharper tree (1.10.0)

- **Adult scenes** (Settings → Adult content, off by default, asks to confirm you are 18+): a new side-menu section listing a game's sex scenes. Found on the phone during analysis from the dialogue (explicit words, moans and sound cues like *Slurp*), the pictures and videos shown (`ep4_lisa_bj_07`), label names (`lisa_sex`, `h_scene`, gallery labels), Ren'Py replay sections (`renpy.end_replay()`) and adult-content switches (`if persistent.nsfw:`). Scores are smoothed over a few lines so crude jokes and talk about sex aren't scenes; a scene runs from its label or choice (the lead-up) to where it goes quiet.
- Each scene is tagged with every kind that applies: solo, couple, threesome, group/gangbang, lesbian; oral, vaginal, anal, hand/breast/foot, creampie, facial, kissing & foreplay; voyeurism, exhibitionism/public, BDSM, pregnancy, family, cheating/NTR, non-consent. Who is in it comes from who speaks and is named; gender from pronouns and relationships; family and cheating from the tree.
- Tabs per kind with counts, a filter by character, "Only certain". Tap a scene to read just that part of the timeline; "Read all" plays the chosen ones back to back with a "Next scene" button. Long-press to remove a wrong one; mark a scene yourself from the timeline (⋮ → Mark as adult scene). Corrections survive re-analysis.
- Optional AI check (✨ on the screen): your model reads the uncertain scenes and confirms, removes or re-tags them. Hosted models often refuse adult text; a local uncensored model works best.
- Scenes with any cue that someone in them is under 18 are left out.
- Checked on three real games: 80–97% of explicit lines fall inside found scenes, and samples of the found scenes were sex scenes.
- **Tree:** "Eva, my sister" in narration links again (a lower-case word before a name no longer hides it). Forms of address inside sex scenes ("mommy", "professor", "I'm your wife") count as role-play, not kinship; an endearment in a line that calls someone else by name isn't for the previous speaker; two keys of one character (flashback versions) aren't related to each other; and genders read from pronouns drop labels that can't fit.

## Relationship tabs and dialogue search (1.9.0)

- The character tree's legend is now a row of tabs: Everyone, Family, Love interests, Friends, Acquaintances, Rivals, Knows (no strong relationship), each with a count. A tab shows the protagonist with only that kind of relation, and the links among them.
- A character can be in several tabs. Relatives who are also lovers (some stories have this) appear in both Family and Love interests; in each tab the link shown is that kind ("Lover" vs "Stepsister") and the card mentions the other ("Stepsister · love interest").
- New category Acquaintance (boss, coworker, neighbour, teacher, client...). Labels are read for every kind they mention ("step-sister and lover" counts as both).
- Build the tree with AI knows the new categories and gives kinship and romance between the same two characters as two separate relations; one no longer replaces the other.
- The timeline's search now finds dialogue as well as scenes: every line (dialogue and narration) containing the text, with who says it, the match marked and its scene. Tap a line to open its scene at that line. The search field has a clear button.

## Prompt and answer length (1.8.1)

- Settings → AI → System prompt shows the full prompt sent before the game material. Edit it freely ({game} and {engine} are filled in) or reset it to the built-in one. Keep its SOURCES part for clickable sources.
- Settings → AI → Longest answer sets max output tokens (1k–32k presets or any value from 256 to 131072). Thinking models spend part of it on thinking.
- Citations written as 【#12】, ［#12］ or (#12) (gpt-oss and others) become clickable sources like [#12].

## Whole screens for RPG Maker (1.8.0)

- RPG Maker games build a screen from numbered picture slots (a body in one, the face or expression in another, eyes or effects on top). Show / Move / Erase Picture — from event commands or `$gameScreen.showPicture(...)` scripts — are now replayed in story order, and the timeline shows the whole screen at each moment: every picture at its position, scale, opacity and blend mode, on a screen of the game's size (MZ System settings, MV screen-size plugins, or the engine default).
- Picture changes with no line in between are one moment: one card shows the finished screen instead of a card per layer. Leftover screens while pictures are taken away are skipped. The screen starts empty at each map event.
- The full-screen viewer and picture strips show the composed screen too; the caption lists its layers.
- RPG Maker games are re-read once to pick up picture positions.

## AI in the background (1.7.5)

- An answer (or a tree being built) keeps going after you leave the chat, switch apps or turn the screen off. While one is being written, a quiet notification shows its progress and has a Stop button.
- The chat is saved every few seconds while the answer streams, so a partial reply isn't lost.
- When the reply finishes while the app isn't on screen, an "AI reply ready" notification shows the start of it; tapping it opens that game's chat. Opening the chat clears it.
- The AI screen asks for notification permission (Android 13+) the first time.

## Grounded answers (1.7.4)

- Relationships the app guessed automatically are labelled as unverified guesses everywhere the AI sees them (overview and character briefs); only ones you confirmed are given as facts.
- When a question names two or more characters, the lines that pass between them (one naming the other, or replies within a few lines) are put in front of the character briefs.
- Citations are checked against the sentence they end. A long list of tags whose lines only share the characters' names is dropped, at most three links are kept per statement, and a statement whose citations were all dropped is marked *(no cited line says this)*.
- Live test ("Is Evelyn Fiona's mother?"): Nemotron Ultra now answers that no line says so; Lightning is smaller and can still misread a line, so use Ultra for relationship questions.

## Hosted models and reasoning (1.7.3)

* NVIDIA NIM preset (free, `integrate.api.nvidia.com/v1`, `nvapi-` keys).
* Per-connection reasoning: Auto (retry with reasoning off when a thinking model runs out of room),
  Off (`reasoning_effort: low` + `chat_template_kwargs.enable_thinking=false`; unsupported fields are
  dropped and the request retried), Low, Full. Output limit raised to 8,192 tokens.
* The connection editor is a full-screen page: fixed header, model list with search, chat models
  only by default, A–Z or "Fastest first" with measured response times.
* Citations: clearer instruction, a reminder next to the question, the attached character / scene
  named in the context ("who is she?"), at most three links per citation and twelve in the list.
* Tree building reads short exchanges (who answers "Mom?") instead of lone lines, asks for
  "PERSON is OF's ROLE", recovers items from answers cut off at the limit, and drops contradictory
  ones (someone mostly called mother / sister listed as a father elsewhere).

## Known limitations

* Obfuscated / custom-encrypted `.rpa` and `.rpyc` (e.g. `ALT-1.0`, modified headers, re-keyed zlib)
  are reported as unsupported for that file; the rest of the game still loads. `RPA-1.0` (`.rpi` index) is not supported.
* Python is never executed, so dialogue generated at runtime (`renpy.say()` with computed text,
  custom user statements that display text, `Character` objects created in loops) is not extracted.
  Character names built from expressions are kept as their source text and flagged as dynamic.
* `layeredimage` definitions are not resolved to files; avatars fall back to side images and sprite files.
* A single `.rpy`/`.rpyc` larger than 64 MB is skipped (configurable in `RenPyParser.Options`).
* RPG Maker: text drawn by plugins (plugin commands 356/357, custom script calls) is not extracted; speaker
  detection is heuristic for MV and older (only MZ stores a speaker name); RPG Maker 2000/2003 (`.lmu`) is not supported.
  Games that protect `data/` with third-party packers (Enigma Virtual Box, custom encryption plugins) are not readable.
* Conditions in the timeline are shown as tabs, not evaluated (the app never runs game code). Dialogue placed after a
  `jump`/`return` in the same block can never play and is not in the timeline (it is still listed under its character).
* Relationship guesses are heuristics (kinship words, "my sister X", affection variables, who talks to whom) and are
  marked as guesses; edit them in the tree. Relationship labels describe "X is the <label> of Y".
* Play-through jumps into very large games walk the stored timeline from the start; on games with millions of lines
  a jump can take a few seconds.
* FTS5 is used when the device's SQLite supports it; otherwise FTS4 (same features for this app).
* UI was verified with Robolectric screenshot/smoke tests (no physical device in the build environment); bottom sheets
  are exercised manually only.
* Dependency versions in `gradle/libs.versions.toml` were current as of mid-2025; bump them to the latest stable
  releases (and `targetSdk`) when you open the project.
