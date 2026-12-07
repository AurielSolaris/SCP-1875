# SCP-1875 · Chess Ception

<p align="center">
  <img src="DOCS/logo/chess-ception-128.png" alt="Chess Ception knight logo" width="128" height="128">
</p>

Chess Ception is a Kotlin and Compose Desktop project for playing, training, and reviewing standard chess. Play against the built-in engine or a UCI engine, save your games, and train a custom opponent from selected local and imported moves. Review a position or a full PGN in the independent analysis app. The project is inspired by the fictional chess automaton in SCP-1875. [SCP-1875 by TheMadStork](https://scp-wiki.wikidot.com/scp-1875) · [GitHub repository](https://github.com/AurielSolaris/SCP-1875)

[Quick start](#quick-start) · [Play and train](#play-and-train) · [Analysis](#analysis-with-scp-1875-a) · [Commentary](#optional-dialogue-and-ai-explanations) · [Benchmarks](#benchmarks-and-verification) · [Documentation](#documentation)

## Components

| Component | What it does |
| --- | --- |
| **SCP-1875-U** | Chess Ception’s desktop app for playing, replaying, importing, exporting, and training |
| **SCP-1875-E** | Built-in gameplay engine with positional evaluation and trainable move preferences. Also available as a standalone UCI JAR. |
| **SCP-1875-A** | Independent chess analysis library, CLI, and desktop app. Uses Stockfish by default and accepts another compatible UCI engine. |
| **Native dialogue runtime** | Optional C++ and JNI integration for Granite and dense Qwen2 and Qwen3 GGUFs, with CPU and CUDA backends |

Chess and analysis work without an AI model, GPU, or API key. Basic gameplay uses the built-in Reference engine. For analysis, use an installed UCI engine or install a verified Stockfish release from the analysis app. [Module architecture](DOCS/ARCHITECTURE.MD) · [Analysis engine setup](DOCS/ANALYSIS.MD)

## Quick start

Download a Linux or Windows x64 portable archive by commentary backend and whether it includes the built-in Analyse button. Each archive contains a Java runtime. For a Windows development build, [build from source](#build-and-run-on-windows). [Release downloads](https://github.com/AurielSolaris/SCP-1875/releases) · [Which edition to choose](DOCS/BUILD.MD#download-a-release)

Use a full **JDK 21** and run Gradle from the repository root. The wrapper is included.

| Task | Command |
| --- | --- |
| Launch Chess Ception | `./gradlew :desktop:run` |
| Launch the independent analysis app | `./gradlew :analysis-app:run` |
| Install the independent analysis CLI locally | `./gradlew :analysis-cli:installDist` |
| Build SCP-1875-E as a standalone engine | `./gradlew :gameplay-engine:standaloneJar` |

### Build the Linux desktop executables

```sh
./gradlew :desktop:createDistributable :analysis-app:createDistributable
```

Launch either app using its executable.

```sh
./desktop/build/compose/binaries/main/app/ChessCeption/bin/ChessCeption
./analysis-app/build/compose/binaries/main/app/SCP-1875-A/bin/SCP-1875-A
```

Each app image includes its Java runtime and knight icon. Keep the whole app-image directory together when you move it. The Gradle development run also displays the knight icon. The Linux builds were verified on x86-64. [Build details and app-menu shortcut](DOCS/BUILD.MD) · [Analysis packaging and platform coverage](DOCS/ANALYSIS.MD)

### Build and run on Windows

Use x64 Windows, a full **JDK 21** on `JAVA_HOME` and `PATH`, Git, and PowerShell. Clone the repository and open it in PowerShell.

```powershell
git clone https://github.com/AurielSolaris/SCP-1875.git
cd SCP-1875
java -version
jpackage --version
.\gradlew.bat :desktop:createDistributable
.\desktop\build\compose\binaries\main\app\ChessCeption\ChessCeption.exe
```

The launcher includes the Chess Ception icon and a bundled Java runtime. Keep the whole `ChessCeption` folder together. Use `.\gradlew.bat -PwithAnalyzer=false :desktop:createDistributable` for an image that omits the Analyse button and its code. The two commands write to the same directory, so move or copy the first image before building the other. For a development launch, run `.\gradlew.bat :desktop:run`.

Gameplay uses the bundled engine. To use Analyse, install a Windows Stockfish executable or configure another UCI engine. To enable local commentary, use the native build instructions below and select a supported Granite or Qwen GGUF in **SCP dialogue**.

<details>
<summary>Build the optional Windows commentary DLL</summary>

Install Visual Studio 2022 or its Build Tools with the C++ desktop workload, CMake, and vcpkg. Set `VCPKG_INSTALLATION_ROOT` to your vcpkg folder and add its executable to `PATH`. Run these commands from the repository root.

```powershell
vcpkg install pcre2:x64-windows-static nlohmann-json:x64-windows-static
cmake -S inference -B inference/build/windows -G "Visual Studio 17 2022" -A x64 `
  "-DCMAKE_TOOLCHAIN_FILE=$env:VCPKG_INSTALLATION_ROOT/scripts/buildsystems/vcpkg.cmake" `
  -DVCPKG_TARGET_TRIPLET=x64-windows-static -DCMAKE_MSVC_RUNTIME_LIBRARY=MultiThreaded
cmake --build inference/build/windows --config Release --parallel
ctest --test-dir inference/build/windows -C Release --output-on-failure
$env:CHESS_INFERENCE_LIBRARY = (Resolve-Path inference/build/windows/Release/chessception_inference.dll).Path
.\desktop\build\compose\binaries\main\app\ChessCeption\ChessCeption.exe
```

For CPU plus NVIDIA CUDA, install a compatible NVIDIA driver and CUDA toolkit with Visual Studio integration. Reuse the CMake command with a fresh directory such as `inference/build/windows-cuda` and add `-DSCP_ENABLE_CUDA=ON`. Build, test, and point `CHESS_INFERENCE_LIBRARY` at that directory's DLL instead. CUDA is tried automatically and falls back to CPU when initialization fails. [Windows build workflow](.github/workflows/windows-release.yml) · [Model setup](DOCS/GRANITE.MD)

</details>

## Play and train

### Play and replay

From **Home**, start a game or resume an unfinished one. **Reference** uses the built-in opponent. **UCI** accepts an executable or engine JAR. **Detect Stockfish** searches PATH and common install locations. **Easy**, **Standard**, and **Hard** set the built-in search depth or the external engine’s time budget. The app sets Skill Level when the UCI engine advertises it.

Select a piece and its destination. With **Move hints** enabled, dots show legal destinations and rings mark captures. To castle, select the king and click its marked destination or the corresponding rook. The app automatically declares threefold-repetition and fifty-move draws. Each move is saved, and completed games can be replayed from the **Game library**.

If the window leaves black margins when resized, open **Display settings**, choose a startup preset, and select **Apply and reopen**. **Lock window size** keeps the chosen dimensions.

### Train the custom engine

1. Complete **10 reference or UCI games** to unlock the Custom opponent. A resignation counts once the engine has made a move. The unlock is a data milestone.
2. Open **Custom engine** on Home. Choose an imported dataset and a local player, then set separate limits for imported games, your completed games, and reference opponents’ games.
3. Select **Train now** to save the settings and see the imported progress and move counts by source. A blank limit uses all available games, zero skips a source, and a positive limit selects the newest records first.
4. Choose **Custom** when starting your next game, or select **Export engine** to save the currently selected model as a UCI JAR.

Training learns move preferences from the chosen observations and incorporates them into the engine’s alpha-beta search. Built-in piece values and positional heuristics give the engine a starting evaluation. Unscoped imports omit moves credited to the app’s Custom engine. Choose that player explicitly to include them.

### Import, export, and review data

- **Import PGN or CSV** in the Game library accepts standard PGN, CSV with a multiline `pgn` column, or Chess Ception’s own `uci_moves` CSV. The app validates the main line and skips duplicates within each dataset. Its gameplay importer expects the standard starting position.
- **Username for imports** groups games for a case-insensitive player name. Training on that dataset uses that player’s moves as White and Black. Leave the username blank to use both sides.
- **Export PGN** saves one game. **Export dataset (CSV)** saves the current library filter, including unfinished games and available import provenance.
- **Review move attempts** lets you label rejected moves by player as accidental moves, misclicks, or experiments. **Export attempts (CSV)** includes accepted and rejected attempts. Reviewed geometry mistakes can be marked for future training experiments. Standard chess rejects these moves and preserves the board.

Chess Ception stores games and training settings at `~/.chess-ception/games.sqlite`. Dialogue settings and memory use `~/.chess-ception/dialogue.json`. SCP-1875-A keeps its history and managed engines under `~/.scp-1875-analysis/`. [Data compatibility and module boundaries](DOCS/ARCHITECTURE.MD)

### Run a standalone gameplay engine

The default SCP-1875-E JAR uses built-in evaluation and an empty preference model. A JAR exported from **Custom engine** carries the trained preferences and runs independently of the desktop app and its database.

```sh
java -jar gameplay-engine/build/libs/scp-1875-e.jar
java -jar chess-ception-engine.jar
```

Use the appropriate JAR with JDK 21 or newer. In another UCI client, configure `java -jar` followed by the JAR path. Supported UCI inputs include FEN, start-position move lists, move and clock budgets, depth and node limits, root move restrictions, and readiness and stop commands. The exported engine’s search is capped at four plies. [Engine builds, UCI compatibility, and optional R8](DOCS/ARCHITECTURE.MD)

## Analysis with SCP-1875-A

Choose **Analyse** above the board in Chess Ception for a snapshot of your position. Use the standalone app to enter a FEN or import a PGN, compare multiple candidate lines, step through variations, and review scores and move classifications. **Quick**, **Standard**, and **Deep** use depths 10, 16, and 22. A custom profile can set depth, time, or node limits. Saved reviews can resume with the same engine and settings.

The analysis app exports annotated PGN, JSON, text reports, and SVG evaluation graphs. It also preserves the original PGN. Evaluations use White’s perspective, with explicit centipawn or mate score types and bounds. The analysis guide explains how classifications handle forced moves, mate lines, search depth, and score changes. [Analysis workflow and data formats](DOCS/ANALYSIS.MD)

For an independent CLI with JDK 21, run the executable from the installed distribution.

```sh
./gradlew :analysis-cli:installDist
./analysis-cli/build/install/analysis-cli/bin/analysis-cli engines
```

For a third-party Kotlin application, `./gradlew publishAnalysis` writes the analysis libraries and their shared dependencies to `build/analysis-maven`. [CLI examples and Kotlin API](DOCS/ANALYSIS.MD#cli-and-integration)

## Optional dialogue and AI explanations

**SCP dialogue** in Chess Ception configures local commentary. The panel below the board can comment after the opponent’s move or answer a question about the game. **Auto** toggles automatic commentary. **Restore default prompt** resets the prompt and preserves the conversation. The native runtime handles compatible Granite and dense Qwen2 and Qwen3 GGUFs. The default build runs on the CPU. An optional CUDA build offloads projections while retaining CPU attention and tokenization. [Native models and build](DOCS/GRANITE.MD) · [CUDA setup](DOCS/CUDA.MD)

SCP-1875-A generates deterministic explanations from its chess analysis. You can also choose local GGUF inference or stream optional explanations through OpenAI, Anthropic, DeepSeek, Kimi, xAI, OpenRouter, or SiliconFlow. Hosted requests send the selected move’s verified facts only when you ask for an explanation. Keys entered in the app are held for that session. The analysis UI renders sentences backed by the supplied facts. [Provider configuration and streaming behavior](DOCS/ANALYSIS.MD#optional-explanations)

## Benchmarks and verification

On the HP ZBook test laptop, SCP-1875-A reviewed a 24-ply PGN in **1.57 s** on Quick and **10.95 s** on Standard. The RTX A500 Laptop GPU cut Granite 4.2’s structured-reply time from **68.54 s** on CPU to **40.90 s** on CUDA, with its display output disabled. The full report includes depth-four gameplay searches, six paired games, four model comparisons, and reproduction commands. [Latest benchmark report](DOCS/BENCHMARKS.MD) · [Linux test system](DOCS/SYSTEM-SPECS.MD)

Run the JVM checks and builds from the repository root.

```sh
./gradlew test build
```

For native tests, first configure and build the C++ runtime, then run `ctest --test-dir inference/build --output-on-failure`. Compatibility checks cover the existing SQLite data and an archived trained UCI export. [Native verification](DOCS/GRANITE.MD#verification) · [Compatibility fixtures](DOCS/ARCHITECTURE.MD#checks)

## Documentation

| Guide | Covers |
| --- | --- |
| [Documentation index](DOCS/README.MD) | All project guides |
| [Build and run](DOCS/BUILD.MD) | Development launcher, packaged executables, and app-menu icon |
| [SCP-1875-A](DOCS/ANALYSIS.MD) | Position and game review, Stockfish, CLI, API, and AI providers |
| [Architecture and compatibility](DOCS/ARCHITECTURE.MD) | Gradle module boundaries, persisted formats, engine export, and R8 |
| [Native inference](DOCS/GRANITE.MD) | Granite and Qwen checkpoints, CPU build, and verification |
| [CUDA](DOCS/CUDA.MD) | Compute-only NVIDIA setup, CUDA kernels, and backend selection |
| [Benchmarks](DOCS/BENCHMARKS.MD) | Search, game, analysis, and local inference measurements |
| [Test-system specs](DOCS/SYSTEM-SPECS.MD) | Hardware and Linux configuration |
| [Icon assets](DOCS/ICONS.MD) | Transparent knight PNGs from 32 to 1024 pixels |

## License and credits

Project code uses the MIT License. Open Sans and Noto Sans Symbols 2 carry their own SIL Open Font Licenses. The analysis opening catalogue uses Lichess’s CC0 data. Stockfish is separately installed under GPLv3. [MIT License](LICENSE) · [Open Sans license](desktop/src/main/resources/fonts/OpenSans-OFL.txt) · [Noto license](assets/fonts/OFL.txt) · [Opening catalogue license](analysis-core/src/main/resources/scp1875/openings/COPYING.txt) · [Stockfish terms](https://github.com/official-stockfish/Stockfish/blob/master/README.md#terms-of-use)
