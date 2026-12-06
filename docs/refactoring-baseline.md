# SCP-1875 modularization baseline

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

`:chess-core` is a Kotlin/JVM 21 library with the board, move, standard rules, draw handling, FEN, and SAN. Its production dependency is the Kotlin standard library. Desktop depends on the core. Move-attempt records, their review labels, and the database transaction remain in desktop.

The public types and notation functions keep the `chess` package. Pseudo-legal move generation stays internal to the core. Callers should validate untrusted moves with `StandardRules` before applying them. The position key, result strings, and notation keep their prior encoding.

The standalone engine exporter now reads its allowlisted classes from the core and desktop artifacts. It still writes `chess.UciMainKt` in the manifest and the same model and engine-name resources. The frozen database and engine fixtures also retain their original bytes.

Core tests own perft, move classification, special moves, draws, FEN, and SAN. The desktop tests still own move-attempt transactions, persistence compatibility, import/export, standalone UCI, and the gameplay smoke test.

```sh
./gradlew :chess-core:test :chess-core:jar
./gradlew test build
```
