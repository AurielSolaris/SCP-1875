# SCP-1875 architecture and compatibility

Stage 1 records the compatibility checks to run before and after each extraction. The fixtures were generated with the pre-refactor application at commit `2321f1e` from invented players and moves. They contain no personal games, machine paths, or user settings. Tests read working copies in temporary folders.

| Frozen fixture | Contents | SHA-256 |
| --- | --- | --- |
| [games-v2.sqlite](../desktop/src/test/resources/compatibility/games-v2.sqlite) | Schema version 2, one unfinished game, one completed game, one imported dataset, accepted and rejected move attempts, saved training settings, and imported-training progress | `abe21d880a487ac0efa4be6365ce2a08ff72c94c4dd44c4b8637282cb4c40c44` |
| [trained-engine-v1.jar](../desktop/src/test/resources/compatibility/trained-engine-v1.jar) | Standalone UCI export of a model trained on eight synthetic `e2e4` observations and one `e7e5` observation | `f1ba321ee68fd8bdde920e8a5753cc7fa4f8634c95e942ddb28a670f0d3c2654` |

Treat those files as historical inputs. If a later format needs a fixture, add one for that version and keep the earlier files.

## Checks

- `CompatibilityBaselineTest` opens the frozen database with the current store, checks stored games and settings, verifies SQLite integrity, and exercises PGN and CSV round trips. It also checks exact preference bonuses from the frozen trained model and launches both the original and a fresh export in separate JDK processes. Both must complete the UCI handshake and return the same depth-two move.
- `DesktopSmokeTest` starts the desktop app's Compose content with an isolated profile, plays White against the built-in Reference engine, checks the saved human and engine plies in SQLite, then recreates the content and resumes the same game. It uses the app's existing text and board accessibility labels. Compose UI tests exercise startup and gameplay in an offscreen scene. Native window-manager behavior is a separate check.
- The existing tests continue to cover move generation, special moves, draw detection, search, database migrations and concurrency, PGN and CSV input, training, UCI errors and timeouts, and the optional dialogue integration.

```sh
./gradlew :desktop:test --tests chess.CompatibilityBaselineTest --tests chess.DesktopSmokeTest
./gradlew test build
ctest --test-dir inference/build --output-on-failure
```

For each module extraction, run the full JVM build and move relevant tests with their owners. Keep the desktop smoke test in the final app. Run the native suite when changing the Granite build or integration. The native real-model JNI and CUDA tests require their separate runtime and hardware setup.

## Stage 2 · Shared chess core

`:chess-core` is a Kotlin/JVM 21 library with the board, move, standard rules, draw handling, FEN, and SAN. Its production dependency is the Kotlin standard library. Desktop depends on the core. At this stage, move-attempt records and their database transaction remained in desktop.

The public types and notation functions keep the `chess` package. Pseudo-legal move generation stays internal to the core. Callers should validate untrusted moves with `StandardRules` before applying them. The position key, result strings, and notation keep their prior encoding.

Stage 2 moved core classes into their own artifact. Both frozen fixtures retained their original bytes.

Core tests own perft, move classification, special moves, draws, FEN, and SAN. Desktop tests cover move-attempt transactions, persistence compatibility, import/export, trained UCI exports, and gameplay.

```sh
./gradlew :chess-core:test :chess-core:jar
./gradlew test build
```

## Stage 3 · Gameplay engine and training

Stage 3 established the gameplay and training boundaries. The current module dependencies are listed under Stage 4.

Training accepts game records and produces a move-preference model for the gameplay engine. The engine can run independently with its built-in evaluation or consume a trained model. SCP-1875-A uses the shared chess core.

The standalone build packages the gameplay engine, chess core, Kotlin runtime, and an empty preference model into one JAR. Desktop **Export engine** uses that JAR as a template and replaces its model and UCI name. Both builds use `chess.UciMainKt`, the existing model format, and the same resource names. The SQLite schema and saved setting keys are unchanged. A standalone engine test starts the JAR in a clean directory and checks its UCI handshake and depth-two search. Desktop tests exercise a fresh trained export alongside the frozen pre-refactor export.

```sh
./gradlew :gameplay-engine:test :gameplay-engine:standaloneJar :training:test
java -jar gameplay-engine/build/libs/scp-1875-e.jar
./gradlew test build
```

## Stage 4 · Data and external integrations

All modules target JVM 21. The table shows direct project dependencies.

| Module | Responsibility | Project dependencies |
| --- | --- | --- |
| `:chess-core` | Position, standard rules, and notation | None |
| `:game-domain` | Game and move-attempt records, difficulty, training settings, and the `GameRepository` interface | Chess core |
| `:gameplay-engine` | SCP-1875-E search, evaluation, move preferences, and standalone UCI entry point | Chess core |
| `:training` | Source selection and preference learning | Game domain and gameplay engine |
| `:persistence` | SQLite schema, migrations, queries, and game and move-attempt transactions | Game domain |
| `:game-io` | PGN and CSV reading and writing, and safe file export | Game domain |
| `:uci-client` | Stockfish discovery and external UCI process communication | Game domain |
| `:desktop` | SCP-1875-U, application workflows, trained JAR export, and optional Granite integration | All seven libraries |

Desktop opens the SQLite implementation at startup and uses the repository interface to save games, record attempts, and persist training settings. SQLite stays behind the persistence module. The schema remains at version 2 and existing settings and on-disk formats retain their encodings. The format and UCI modules can be tested with no database or Compose runtime.

The desktop export still uses the standalone engine template from Stage 3. The extracted UCI client can launch that JAR or a native UCI executable. The gameplay engine and training library have no dependency on the client. The [desktop build guide](BUILD.MD) covers launching from Gradle and from the Linux app image.

```sh
./gradlew :persistence:test :game-io:test :uci-client:test
./gradlew test build
```

## Stage 5 · Independent analysis

`:analysis-core` owns the API, PGN review, classification, opening catalogue, facts, and report formats. `:analysis-uci` supplies the persistent UCI backend and official Stockfish installation. `:analysis-store` owns review checkpoints. `:analysis-ai` supplies opt-in local and hosted explanations. `:analysis-app` is the standalone Compose client and `:analysis-cli` is the independent command-line client. Chess Ception embeds only the analysis core and UCI adapter for its position dialog. Both analysis entry points share evaluation and protocol logic. [Analysis build, API, and limits](ANALYSIS.MD)

## Optional R8 optimization for exported chess engines

R8 operates on the JVM bytecode in a standalone UCI engine export. The native inference library, its CUDA kernels, and the Compose Desktop app are separate. The optimizer keeps the export's trained model and JAR manifest and emits JVM class files. [Google R8 classfile documentation](https://r8.googlesource.com/r8/+/refs/heads/main)

```sh
curl -fL -o /tmp/r8-8.13.17.jar https://storage.googleapis.com/r8-releases/raw/8.13.17/r8.jar
python tools/optimize_engine.py /tmp/r8-8.13.17.jar engine.jar engine-r8.jar
java -jar engine-r8.jar
```

In the Stage 3 check, R8 8.13.17 reduced the baseline SCP-1875-E JAR from 1,814,454 to 89,675 bytes. The optimized JAR retained byte-identical model and engine-name resources and completed a UCI handshake and depth-two search. Search speed was outside this check.
