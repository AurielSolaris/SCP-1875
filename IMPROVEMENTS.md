# Engineering improvement pass

This pass keeps the existing Compose Desktop, Kotlin search, and SQLite architecture. The game continues to use standard chess and Chess Ception’s automatic threefold and fifty-move adjudication. Training remains statistical move-preference learning.

## Bugs fixed and files changed

| Area | Files | Changes |
| --- | --- | --- |
| Rules and position identity | `Position.kt`, `Rules.kt`, `Fen.kt`, `MoveHints.kt` | Centralized FEN reading and writing, preserved the fullmove number on a FEN round trip, and reject castling rights that lack a king or rook on the appropriate home square. King captures are excluded from pseudo-legal generation. En passant requires the captured pawn, is recognized as a capture for ordering and hints, and affects repetition only when the capture is legal. Raw position equality retains the en passant target and halfmove clock. The legacy model key retains its format and omits clock fields by design. |
| Search | `Engine.kt`, `Position.kt` | Replaced per-check attack sequences with precomputed rays and knight destinations. The leaf search tests for any legal move and stops at the first one. Fixed-depth untrained search carries its best score between root moves for pruning. Trained root moves retain full windows so a preference bonus cannot invalidate a cutoff. The search now treats insufficient material as a draw, keeps mate scores distance-aware, and checks cancellation at each searched node. |
| Training and model | `Engine.kt`, `MoveModel.kt`, `TrainingScreen.kt` | Kept source limits and color selection. Reimporting a game with an unscoped Custom engine opponent no longer feeds that side back into the model. Explicitly selecting that player still permits it. Training checks for interruption between games. Model loading verifies the version, counts, and duplicate entries. The existing bonus cap and learned-score formula were retained. |
| UCI | `UciMain.kt`, `UciClient.kt` | Separated external subprocess communication from search. The client waits interruptibly for replies with a deadline and rejects missing or illegal best moves. The exported engine reports invalid commands and positions, bounds timed searches, accepts `searchmoves` and `nodes`, and waits for `stop` in infinite mode while answering `isready`. Replacing a search discards its pending reply. |
| Standalone export | `EngineExport.kt`, `UciMain.kt`, `MoveModel.kt` | Included shared FEN and UCI search classes in exports. Bad or incompatible model files fail on stderr with a nonzero exit rather than starting an untrained engine or emitting a stack trace on the protocol stream. Existing valid version 1 model data remains readable. |
| SQLite and data interchange | `Store.kt`, `Import.kt`, `Export.kt` | Added additive, versioned migrations and bounded busy waits. Engine moves and resignations compare the saved move list and result before updating, preventing stale writes from replacing newer games. Human attempts retain their existing all-or-nothing transaction. Import deduplication compares normalized White and Black identities within the dataset. New imports store an available source link. Versioned CSV encoding round-trips spreadsheet-protected fields and multiline content. A blank PGN field can use the UCI moves in the same record. Malformed stored move tokens report the game ID and leave the row intact. |
| Desktop | `Main.kt`, `Board.kt`, `TrainingScreen.kt` | Extracted the existing board and training controls into separate Compose files. Startup reads and game writes run on the I/O dispatcher. Built-in engine work uses cancellable background execution. Kept the existing desktop layout and navigation. |
| Documentation and QA | `README.md`, `benchmarks/SearchBenchmark.java`, tests listed below | Documented the supported behavior and added a fixed-depth benchmark plus regression coverage. |

## Performance

The benchmark uses the same three positions, depth four, and no training bonus. It performs three warmup searches followed by seven measured searches per position and reports the median. The cancellation callback counts visited search nodes. The baseline is initial commit `8e6d934`. Both runs used OpenJDK 21 and a fixed 512 MiB heap on the same machine. The before and after runs picked the same moves in these positions. This measures fixed-depth search latency and node count. It does not measure playing strength, UI latency, or model training speed.

| Position | Baseline nodes | Updated nodes | Baseline median | Updated median |
| --- | ---: | ---: | ---: | ---: |
| Initial position | 88,459 | 60,808 | 924.28 ms | 92.14 ms |
| Kiwipete | 92,684 | 6,953 | 2,247.60 ms | 34.64 ms |
| Endgame fixture | 4,368 | 880 | 45.15 ms | 3.31 ms |

From the project root, use the same Java harness with the class directory of each revision:

```sh
./gradlew :desktop:classes
stdlib=$(find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.2.20" \
  -name 'kotlin-stdlib-2.2.20.jar' -print -quit)
java -Xms512m -Xmx512m --class-path "desktop/build/classes/kotlin/main:chess-core/build/classes/kotlin/main:$stdlib" benchmarks/SearchBenchmark.java
```

## Verification

- `./gradlew test` and `./gradlew build` passed with JDK 21. The Gradle test report contains 32 passing tests. Gradle needed local socket access outside the restricted sandbox.
- `PositionRegressionTest.kt` matches the published Kiwipete, en passant endgame, and promotion-heavy perft counts. It also covers a pinned en passant pawn, a rook capture affecting castling rights, invalid FEN metadata, and draw and mate precedence. [Perft reference](https://www.chessprogramming.org/Perft_Results)
- `SearchTest.kt` compares pruned and full-window decisions on the same positions and checks cancellation and mate preference.
- `EngineExportTest.kt` starts a standalone JAR with Java, compares learned scores across serialization, tests move search, verifies invalid-position recovery and infinite-search stopping, and checks that an incompatible model produces no stdout. `UciClientTest.kt` covers malformed and illegal engine responses, timeouts, and coroutine cancellation. A direct check against the installed Stockfish 19 returned a legal move. [UCI protocol reference](https://backscattering.de/chess/uci/)
- `StoreIntegrityTest.kt` covers a legacy schema, malformed records, stale writes, concurrent import, and transaction rollback. A copy of the existing database migrated successfully. All 34,302 games, 237 move attempts, and the existing training records retained their previous column values. SQLite’s integrity check passed on the migrated copy.
- `CsvImportTest.kt` covers spreadsheet-protected text, quotes, newlines, source provenance, and a CSV with a missing PGN field. `TrainingPlanTest.kt` checks that reimported Custom engine play is excluded by default while explicitly selected sides still contribute. Existing tests continue to cover setting persistence and game replay.

## Limitations and decisions to revisit

- Search is capped at four plies in the exported engine. UCI uses iterative deepening and keeps the result from the last completed depth. UCI interoperability was tested through subprocesses and the Stockfish adapter, with no GUI-client certification. Pondering, tablebases, and full UCI option coverage remain out of scope.
- Search accounts for checkmate, stalemate, material draws, and the halfmove clock. It does not carry game history into its evaluation of future repetitions. A transposition table would need a clock-aware identity, mate-score normalization, and an explicit decision about repetition history. Killer and history heuristics and quiescence search are deferred until tactical and time-budget benchmarks can justify them. Raw position equality and the persisted repetition/model key serve different purposes.
- The existing model can award up to 115 centipawns of preference at the root. This is bounded and cannot replace a mate score, but a small or biased dataset can still skew ordinary choices. These tests establish reproducible preference changes rather than generalization or stronger play. Held-out evaluation by game should precede any retuning.
- Duplicate import identity is still based on players and move sequence within a dataset. Distinct source games with identical players and moves can therefore collapse into one training record. Existing imports have no source-link backfill. Malformed stored tokens fail with a game ID, and the app performs no automatic database repair or full legality scan of historical games at startup.
- The desktop layout was not visually exercised in this pass. Gradle reports the existing Compose SVG-loader deprecation. The current UI still reads the library as a complete collection, and the external UCI adapter still starts one process per move. Pagination and a persistent UCI session would be reasonable next optimizations if profiling shows a need.
