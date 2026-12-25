# Story Analyser — Architecture

## Goals that drive the design

| Constraint | Design answer |
|---|---|
| Inputs of 20 GB+ | Everything goes through `RandomAccessSource` (positional reads on a `FileChannel`). Archives are opened by reading their index only; members are exposed as *slices* of the parent file, never copied. |
| Many engines | Each engine is a `GameParser` plugin in its own Gradle module, discovered through `ParserRegistry`. |
| Parsers must be testable and fast to iterate | Parser modules are **pure Kotlin/JVM** (no Android dependency). They run in plain JUnit on a laptop. |
| Never crash on bad input | Every file is parsed inside its own `try/catch`; failures go to `ParseLogger` and the scan continues. The unpickler never executes code. |
| 1M+ lines at 60 fps | Parsers stream `ParsedScript`s into a `StorySink`; the data layer writes them to Room in batched transactions; every UI list is backed by Paging 3. |
| Reopen < 1 s | Results are cached per game in Room, keyed by a game fingerprint; reopening only reads the `games` row and the first page of each list. |

## Layers (Clean Architecture)

```
 ┌──────────────────────────── :app ─────────────────────────────┐
 │ Compose UI (Tree / Characters / Timeline), ViewModels, DI,    │
 │ WorkManager foreground ScanWorker, SAF pickers, Coil fetcher  │
 └───────────────▲───────────────────────────────▲───────────────┘
                 │ use cases                      │
 ┌───────────── :domain ────────────┐   ┌──────── :data ──────────┐
 │ Repositories (interfaces),       │◄──┤ Room + FTS5, DAOs,      │
 │ use cases, flow engine (timeline │   │ batching StorySink,     │
 │ linearisation), relationship     │   │ SAF VirtualFileSystem,  │
 │ guesser                          │   │ cache/fingerprints      │
 └───────────────▲──────────────────┘   └──────────▲──────────────┘
                 │                                  │
 ┌──────────── :parser:api ─────────────────────────┴──────────────┐
 │ GameParser, ParserRegistry, ParseContext, StorySink, progress   │
 └──────▲─────────────────────────▲────────────────────────────────┘
        │                         │
 ┌ :parser:renpy ┐        ┌ :parser:rpgmaker ┐      (future engines…)
 │ .rpy .rpyc    │        │ MV/MZ JSON,      │
 │ .rpa, apk/zip │        │ Ruby Marshal,    │
 └──────▲────────┘        │ RGSSAD           │
        │                 └──────▲───────────┘
 ┌──────┴──────── :core:io ──────┴───────────┐  ┌──── :core:model ────┐
 │ RandomAccessSource, slices, ZipFileSystem │  │ Story IR (nodes),   │
 │ (zip64, APK), DirectoryFileSystem, spool  │  │ CharacterDef, Asset │
 └───────────────────────────────────────────┘  └─────────────────────┘
```

Dependency rule: arrows point inwards. `:core:*` and `:parser:*` know nothing
about Android, Room or Compose.

## The Story IR

All engines convert to one engine-neutral tree (`:core:model`):

* `LabelNode(name, body)` – a jump target (Ren'Py label, RPG Maker map event page, common event).
* `SayNode(speakerId | speakerName, text, attributes)` – a dialogue line; no speaker means narration.
* `MenuNode(caption, choices[ChoiceNode(text, condition, body)])`
* `IfNode(branches[IfBranch(condition, body)])`, `WhileNode`
* `JumpNode`, `CallNode`, `ReturnNode`
* `SceneNode` / `ShowNode` – scene markers and sprite changes (used for chapter markers and expression avatars)
* `PythonNode` – one-line script statements (kept because `$ lucy_love += 1` is a strong relationship signal)

A `ParsedScript` is one source unit (one `.rpy`, one RPG Maker map) holding the
top-level node list plus the `CharacterDef`s and `ImageDecl`s it declares.

The timeline (Feature 3) is produced later by the **flow engine** in `:domain`,
which walks this tree from the entry label, following jumps/calls, and writes a
flattened, ordered `timeline` table. Branches are stored as outline entries so
the UI can either follow one branch or show all of them.

## Scan pipeline

```
SAF Uri ──► VirtualFileSystem (dir / zip / apk) ──► ParserRegistry.detect()
                                                        │
          ScanWorker (foreground) ◄── progress ── GameParser.parse(fs, ctx, sink)
                                                        │  N workers (bounded)
                                              ParsedScript stream
                                                        ▼
                         BatchingStorySink ── Room transaction every 500 scripts
                                                        ▼
                         FlowEngine → timeline table, FTS5 index, relationship guesses
```

* **Incremental re-scan** – every script has a `FileFingerprint(path, size, mtime / archive slice)`.
  `ParseContext.isUpToDate(fp)` lets the parser skip unchanged files; the data layer then deletes
  rows for files that disappeared.
* **Images** are never decoded during the scan. Parsers emit `AssetRef`s that point to a loose file
  or an archive slice (`container, offset, length, prefix`). A custom Coil `Fetcher` opens just that
  slice when a node is first drawn.
* **Audio / video** are skipped by extension and never opened.

## Module / folder structure

```
StoryAnalyser/
├── settings.gradle.kts, build.gradle.kts, gradle.properties
├── gradle/libs.versions.toml
├── core/
│   ├── model/      Story IR, CharacterDef, AssetRef, FileFingerprint           (JVM)
│   └── io/         RandomAccessSource, FileChannelSource, SliceSource,
│                   ZipFileSystem (zip64/APK), DirectoryFileSystem, Spooler    (JVM)
├── parser/
│   ├── api/        GameParser, ParserRegistry, ParseContext, StorySink,
│   │               ParseProgress, EtaEstimator                                 (JVM)
│   ├── renpy/      rpy/  (lexer, statement parser, python-call parser)
│   │               rpyc/ (container reader, safe unpickler, AST converter)
│   │               rpa/  (RPA-2.0 / 3.0 / 3.2 archive reader)
│   │               RenPyParser (orchestration)                                 (JVM)
│   └── rpgmaker/   json/ (streaming JSON), marshal/ (Ruby Marshal 4.8),
│                   rgss/ (RGSSAD v1/v3), EventInterpreter, RmText (speakers)   (JVM)
├── domain/         FlowEngine (timeline), LabelIndex, Protagonist/Relationship guessers (JVM)
├── data/           Room DB, FTS5/FTS4 index, ScanDao/ReadDao, GameScanner (batched single
│                   writer, fingerprint cache, IR files), GameRepository (keyset paging), SAF
└── app/            StoryApp (graph, Coil, WorkManager config), ScanWorker (foreground),
                    image/ (game-asset fetcher, face-set crop), ui/ theme (Nocturne + Material You),
                    home, tree (graph layout, gestures, editing, PNG export), timeline (play-through),
                    chars, settings, share (JSON/CSV/PNG via FileProvider)
```

## Build order (one module group per step)

1. **Architecture + Ren'Py parser** (this step): `core:model`, `core:io`, `parser:api`, `parser:renpy`, tests.
2. RPG Maker parser (MV/MZ JSON, Marshal, RGSSAD).
3. Data + domain: Room/FTS5 schema, batching sink, fingerprint cache, flow engine, relationship guesser.
4. App shell: scan screen, foreground WorkManager job, Characters + Timeline screens with Paging 3.
5. Relationship tree: graph layout, editing, pan/zoom/drag, PNG/JSON export.

## Storage (step 3)

| Table | Contents |
|---|---|
| `games` | one row per source (SAF uri), engine, protagonist, scan status, reading position |
| `script_files` | one row per parsed file: fingerprint (incremental key) and path of its encoded story IR file |
| `dialogue_lines` + `dialogue_fts` | every line with speaker key, source position; external-content FTS5 (FTS4 fallback) |
| `timeline` | play-order entries keyed by `seq`; menus/options/branches carry `end_seq`, references carry `target_seq` |
| `labels`, `image_decls`, `assets` | flow-engine label index, Ren'Py image declarations, lazily loaded images |
| `characters`, `relationships`, `node_positions` | engine data plus user edits (custom name/avatar, edited relationships, tree layout) |

The story IR of each file is stored as a compact deflated blob on disk (not in SQLite, because Android cursors
cannot read rows over 2 MB). The flow engine re-reads scripts through a small LRU, so building the timeline for a
huge game never holds the whole story in memory. Every UI list uses keyset paging (`id`/`seq` > key), not OFFSET.

## Reader (play-through) model

`PlaythroughWalker` (data) reads the stored timeline in chunks and applies the reader's state: at a menu it enters
only the chosen option (or stops with a pending choice), then resumes after the menu; conditionals show the selected
branch. Its pages feed Paging 3 directly, keyed by a small `WalkKey` (cursor + branch frames), so the reader streams
any size of game. "Show in timeline" computes the menus/conditionals enclosing a line and the walk key to start at.

## Database migrations

v1 → v2 (`Migrations.M1_2`, tested with `MigrationTestHelper`): cover image, routes on timeline rows, relationship
categories, per-layout node positions. Games scanned with v1 rebuild their derived data on the next rescan.
