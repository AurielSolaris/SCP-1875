# SCP-1875-A chess analysis

SCP-1875-A reviews standard chess positions and games using a replaceable UCI backend. Stockfish is the default. Game review, opening recognition, graphical reports, and rule-based explanations require no AI model or account.

## Run and build on Linux

Use a full JDK 21. Run commands from the repository root.

```sh
./gradlew :analysis-app:run
./gradlew :analysis-app:createDistributable
./analysis-app/build/compose/binaries/main/app/SCP-1875-A/bin/SCP-1875-A
```

Keep the complete `SCP-1875-A/` app image together. The Linux launcher includes its Java runtime and the knight icon at `lib/SCP-1875-A.png`. It starts independently of Chess Ception. Chess Ception also has an **Analyse** button on its board that reviews a snapshot in a separate dialog.

The analysis app looks for a saved executable, checks Stockfish on PATH and in common installation locations, and then looks for an app-managed copy. **Browse** selects another UCI executable. **Install or update** fetches the latest compatible official universal release, requires GitHub’s asset SHA-256, verifies the archive before extracting an executable, and installs it by version under `~/.scp-1875-analysis/engines`. Users can select or remove specific managed copies. The app keeps the license and the exact release and source links alongside a managed binary. An installed executable that you supply remains under your control. [Official Stockfish releases](https://github.com/official-stockfish/Stockfish/releases)

## Review a game or position

- Enter a FEN and choose **Analyse position**. Select a candidate line and use **Back in PV** or **Next in PV** to step through it. **Start live search** searches until you stop it or the request times out. **Stop search** returns the available result. **Cancel** abandons the active request.
- Choose **Use PGN** and import a PGN or paste its contents. For a file with several games, choose the game number. Use **Previous move** and **Next move** to review the main line, its evaluation graph, and the engine’s better alternatives. Nonstandard variants are outside the supported rules.
- Quick, Standard, and Deep use depths 10, 16, and 22 with 2, 3, and 4 candidate lines respectively. The Custom profile supports depth, time, or node limits and a MultiPV count. Threads, hash size, and an optional Syzygy directory are applied if advertised by the engine.
- Reviews are checkpointed in `~/.scp-1875-analysis/history.sqlite` every four plies and when a request finishes or is cancelled. **History** lets you reopen a review or a saved position. Resuming compares the original PGN, game index, profile, and engine identity, including the executable SHA-256. The game stays available if an AI request fails.
- Export annotated PGN, JSON, text, or an SVG evaluation graph. **Original PGN** exports the original input verbatim. Annotated PGN regenerates the selected game’s main line with marked engine annotations and alternatives. The original file and the JSON report preserve comments and variations that the generated PGN omits.

Centipawns and mate scores always use White’s perspective. Mate distance is in moves and mate zero represents checkmate on the supplied board. A bounded UCI score retains its bound with the sign and bound adjusted when Black is to move. The graph clips displayed values to ±6 and leaves gaps for missing or bounded results. Syzygy hits indicate use of a tablebase during search. The exported engine evaluation retains its normal UCI score semantics. [Stockfish protocol documentation](https://official-stockfish.github.io/docs/stockfish-wiki/UCI-&-Commands.html)

Classifications compare the best line with a same-depth MultiPV result for the played move where available. Otherwise the engine searches the same root with the played move as its only candidate. Evaluations must be exact and close in depth, and both searches must meet the profile’s minimum depth before the application assigns an evaluation-loss grade. The exact centipawn loss is recorded. The grade uses a compressed score beyond ±200 centipawns so large same-side advantages matter less. The thresholds and minimum depth can be configured via the Kotlin or JSON API. Fast searches may leave a move unassessed. A move that permits searched mate when an alternative avoids it is distinguished from a missed mating line.

The opening catalogue matches exact SAN move prefixes and reports the deepest named opening and the first ply after that match. An absent match yields no name. Tactical notes identify visible geometry and known lines, including forks, absolute pins, skewers, discoveries, double checks, mate, and captures with no immediate legal recapture. Positional notes cover material, pawn structure, promotion, king centralization, direct opposition geometry, and rooks on the seventh rank. These findings are distinct from an engine proving a win. Complex motifs such as overloading and deflection need additional detectors. [Lichess opening dataset, CC0](https://github.com/lichess-org/chess-openings/tree/3ba6b20d31b2e6125cb0e6a2e792f400717d9d39)

## CLI and integration

The standalone CLI uses JDK 21 and runs without Compose. Build and run it from the repository root.

```sh
./gradlew :analysis-cli:installDist
analysis_cli=./analysis-cli/build/install/analysis-cli/bin/analysis-cli
"$analysis_cli" fen 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1' quick
"$analysis_cli" pgn saved-game.pgn standard - pgn > annotated.pgn
"$analysis_cli" pgn saved-game.pgn quick - svg > evaluation.svg
"$analysis_cli" engines
"$analysis_cli" install-stockfish
```

Position commands emit JSON. Game commands accept `json`, `pgn`, `text`, or `svg` as the final argument. The engine slot accepts an executable path or `-` for discovery. `position-json` and `game-json` accept a request file or `-` for stdin. For example, a position request can be:

```json
{
  "fen": "7k/6Q1/6K1/8/8/8/8/8 b - - 0 1",
  "limit": {"type": "depth", "plies": 12},
  "multiPv": 2
}
```

A game request has `pgn`, an optional zero-based `gameIndex`, and an optional `profile` with the same search-limit model. JSON reports include API version 1 and structured scores. `AnalysisJson` exposes the same codecs to Kotlin callers.

From a checkout, `./gradlew publishAnalysis` builds a local Maven repository at `build/analysis-maven`, including the shared domain and chess libraries required at runtime. Add that folder as a Maven repository along with Maven Central and use `io.github.aurielsolaris.scp1875:analysis-uci:0.1.0`. Use `analysis-core` alone for a custom backend. Inside this repository use the corresponding Gradle project dependency.

```kotlin
import java.nio.file.Path
import scp1875.analysis.*

suspend fun reviewPosition(stockfish: Path, fen: String): String =
    UciAnalysisBackend(stockfish).use { backend ->
        val request = PositionAnalysisRequest(fen, SearchLimit.Depth(14), multiPv = 3)
        AnalysisJson.position(ChessAnalysis(backend).analysePosition(request))
    }
```

Call `ChessAnalysis.analyseGame` with an `onProgress` callback to receive a snapshot after each completed ply. Keep the latest snapshot and pass it as `resume` to continue with matching inputs. The service reuses a process across the game and avoids a separate played-move search when the same-depth MultiPV result already contains it. It runs one search at a time per adapter. Cached session results remain tied to the engine binary and the profile that produced them.

## Optional explanations

From a reviewed move, open **AI explanation settings**. The local option runs the project’s `scp-infer` executable with a supported Granite, Qwen2, or Qwen3 GGUF. Use absolute paths when running the packaged app. [Native runtime and supported checkpoints](GRANITE.MD)

For streaming services, choose a provider and fill in its model ID. Paste an API key for the session or provide the provider’s environment variable before launching. Only clicking **Explain this move** sends the selected move’s verified facts to the configured endpoint. API keys are absent from history and exports.

| Provider | Key environment variable |
| --- | --- |
| OpenAI | `OPENAI_API_KEY` |
| Anthropic | `ANTHROPIC_API_KEY` |
| DeepSeek | `DEEPSEEK_API_KEY` |
| Kimi / Moonshot | `MOONSHOT_API_KEY` |
| xAI | `XAI_API_KEY` |
| OpenRouter | `OPENROUTER_API_KEY` |
| SiliconFlow | `SILICONFLOW_API_KEY` |
| Custom OpenAI-compatible endpoint | `SCP_AI_API_KEY` (optional for local servers) |

`analysis-ai` exposes the text deltas as a Kotlin Flow. In game review the model streams fact IDs, and the app renders only the corresponding engine-backed sentences. An invalid or unavailable response falls back to the deterministic explanation. The Anthropic Messages and OpenAI-compatible Chat Completions stream readers are exercised with a local server. Live provider accounts require the user's credentials. [OpenAI streaming](https://developers.openai.com/api/reference/resources/chat/subresources/completions/streaming-events/) · [Anthropic streaming](https://platform.claude.com/docs/en/build-with-claude/streaming) · [DeepSeek API](https://api-docs.deepseek.com/api/create-chat-completion/) · [OpenRouter API](https://openrouter.ai/docs/api/api-reference/chat/send-chat-completion-request) · [SiliconFlow API](https://docs.siliconflow.com/en/api-reference/chat-completions/chat-completions)

## Dependencies and verification

The analysis library depends on the shared chess core and PGN parser. UCI transport, AI, SQLite history, and the Compose app sit outside the analysis core. The analysis modules have no Gradle dependency on the gameplay engine or on Chess Ception Desktop. Kotlin, kotlinx.coroutines, kotlinx.serialization, Compose Multiplatform, and SQLite JDBC use Apache 2.0. The opening data carries its bundled CC0 notice and the shared Noto font has its bundled SIL Open Font License. Stockfish is a separately installed GPLv3 program. The project app image includes no Stockfish executable. Keep the license and the corresponding source information with any Stockfish binaries you redistribute. [Stockfish license and distribution terms](https://github.com/official-stockfish/Stockfish/blob/master/README.md#terms-of-use)

```sh
./gradlew test build
./gradlew :analysis-app:createDistributable publishAnalysis
cmake --build inference/build --parallel
ctest --test-dir inference/build --output-on-failure
```

The native app image and live Stockfish integration were exercised on Linux x86-64. The benchmark measures Quick and Standard position and PGN review with Stockfish 19. [Analysis benchmark results](BENCHMARKS.MD#scp-1875-a-analysis) The OpenJDK launcher on this test system emitted a native stderr diagnostic during startup. The GUI opened and the independent CLI runs through the standard Java launcher. Windows and macOS engine discovery and supported download names are implemented, and their native app launches need separate verification. The first release has no opening-transposition search, tablebase WDL/DTZ adjudication, or remote engine daemon.
