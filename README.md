# SCP-1875 · Chess Ception

<p align="center">
  <img src="DOCS/logo/chess-ception-128.png" alt="Chess Ception knight logo" width="128" height="128">
</p>

Chess Ception is a Kotlin and Compose Desktop chess app inspired by the fictional chess automaton in [SCP-1875 by TheMadStork](https://scp-wiki.wikidot.com/scp-1875). Play against the built-in engine or a UCI engine, then use saved and imported games to train a custom opponent. The app plays standard chess and can record rejected moves for future experiments with alternate rules.

[GitHub repository](https://github.com/AurielSolaris/SCP-1875)

## Run

From the project root, use JDK 21 to launch the development build.

```sh
./gradlew :desktop:run
```

To build and run the Linux executable with its bundled Java runtime and knight icon, run these commands from the project root.

```sh
./gradlew :desktop:createDistributable
./desktop/build/compose/binaries/main/app/ChessCeption/bin/ChessCeption
```

See the [Linux build guide](DOCS/BUILD.MD) for the output layout, app menu shortcut, and optional Granite setup.

From **Home**, set up a new game, resume your current game, or open the **Game library**. The home screen also shows your progress toward unlocking the custom engine.

Open **Display settings** from Home or **Display** above the board to choose a startup size. **Apply and reopen** recreates the window and remembers the setting. If manual resizing gives you black margins, choose a fixed preset and enable **Lock window size**.

Select **Reference** to play the built-in opponent immediately. Select **UCI** to use an installed engine and enter its executable path. The app preselects Stockfish when it finds it on PATH, in a common executable directory, or in a release extracted under `~/.local/opt/stockfish-19`. Use **Detect Stockfish** in UCI setup to rescan after installation. Choose **Easy**, **Standard**, or **Hard** before starting. Difficulty changes the built-in search depth and the UCI time budget. The app also sets Skill Level when the UCI engine advertises that option. Existing games are labeled Standard.

Click a piece and a highlighted destination to move. With **Move hints** enabled, dots mark legal moves and rings mark captures. To castle, select the king and click its marked destination or the corresponding rook. Select a completed game in the **Game library** and use **Previous** and **Next** to replay it. The app saves every move in `~/.chess-ception/games.sqlite` and resumes an unfinished game when reopened.

## SCP-1875-A analysis

Run the independent analysis app with `./gradlew :analysis-app:run`, or use **Analyse** above the board in Chess Ception to review the current position. The standalone app reviews FEN and PGN with Stockfish, shows candidate lines and move classifications, and exports annotated PGN, JSON, text, and SVG graphs. AI explanations are optional. [Build, CLI, Kotlin API, and AI setup](DOCS/ANALYSIS.MD)

## SCP-1875 commentary

The optional dialogue runtime runs IBM Granite 4.2 3B, Granite 4.0 Micro, and supported dense Qwen2 and Qwen3 GGUFs locally on the CPU or through the optional CUDA backend. Once configured, the app restores the saved model at launch. The panel below the board automatically gives SCP-1875’s playful take after each opponent move. Use **Auto** to mute it or ask about the position yourself. Open **SCP dialogue** from Home or above the board to configure the model, edit its system prompt, and read the conversation. Dialogue sees saved game events and has no access to chess move execution.

Chess runs with the normal JDK 21 setup. Build the optional native library once in `inference/build` and the Gradle launcher finds it automatically. Select your GGUF file on the dialogue page. [Granite CPU setup](DOCS/GRANITE.MD) · [Optional CUDA setup](DOCS/CUDA.MD)

Use **Restore default prompt** in **SCP dialogue** to restore SCP-1875’s built-in prompt and keep your conversation history.

## Import external games

Choose **Game library → Import PGN or CSV**. PGN supports one or more standard games. CSV supports multiline PGN in a `pgn` column, including Chess.com exports, or Chess Ception’s own `uci_moves` column. The importer validates the main line and skips repeat imports within each dataset. CSV rows for variants, alternate starting positions, or missing moves are skipped.

Enter a **Username for imports** to keep games involving that player. Usernames are case-insensitive. Filter the library by username and select **Train from <username>** to train immediately and select that dataset for your next Custom game. The **Custom engine** page also lets you choose a dataset. For a named dataset, the engine learns only that player’s moves, across both colors. Leave the username blank to import games for both sides.

## Export

In **Game library**, choose **Export PGN** next to a game to save it in standard Portable Game Notation, or **Export dataset (CSV)** to save the games in the current library filter, including unfinished games. The CSV includes the opponent, human side, result, termination reason, training eligibility, difficulty, and the ordered moves in UCI notation. Imported games retain their dataset and source link when the input supplies one.

## Review move attempts

Open **Review move attempts** from Home to label rejected moves as accidental moves, misclicks, or experiments. Set a player ID before starting a game to distinguish move attempts made by different people. Selecting another friendly piece counts as selecting a new piece. Attempts at empty or opposing squares are recorded with the position before the move, including in unfinished games.

Use **Export attempts (CSV)** to export both accepted and rejected human moves. Confirmed accidental moves that violate piece geometry are marked as eligible for future anomaly training. Standard chess still rejects them and keeps the position intact.

## Custom engine

Click the **Custom engine** card on Home to open training settings. Choose an imported dataset and the local player whose moves to use. Set separate game limits for imported data, your moves in completed games, and reference opponent moves. Blank uses all available games, zero disables a source, and positive limits use the newest game records first. **Train now** saves your choices and shows how many moves each source contributed.

Complete 10 reference or UCI games to unlock **Custom**. A resignation counts once the opponent has made at least one move. The app declares draws automatically at threefold repetition or after 50 moves by each side without a pawn move or capture.

The custom engine starts with embedded piece values and positional heuristics and searches with alpha-beta pruning. Training can use imported moves, your own moves in completed games, and reference opponents’ moves. It learns which moves were played in specific positions and which types of moves were favored across positions. These preferences influence the engine’s search scores. The app rebuilds the model from the selected games in SQLite. Unscoped reimports omit moves attributed to the app’s Custom engine. Select that player explicitly to include them. Games against the custom engine are saved for replay.

The app and both built-in opponents run on the JVM.

Use **Custom engine → Export engine** to save the model for the currently selected training sources and game limits as a standalone UCI JAR. Run it with JDK 21 or newer:

```sh
java -jar chess-ception-engine.jar
```

In Chess Ception, select **UCI** and enter the JAR path. For other UCI clients, launch `java` with `-jar` and the path to the JAR. The export contains the engine and learned move preferences, and does not need Chess Ception or its game database.

## Standalone gameplay engine

SCP-1875-E can also be built and run directly with JDK 21 or newer. This build uses the engine’s built-in evaluation with an empty preference model. Use the desktop export to package a trained model.

```sh
./gradlew :gameplay-engine:standaloneJar
java -jar gameplay-engine/build/libs/scp-1875-e.jar
```

## Documentation and tests

The [documentation index](DOCS/README.MD) covers module boundaries, build commands, Granite setup, and measurements.

The [Linux test-system snapshot](DOCS/SYSTEM-SPECS.MD) records the hardware, fractional display scaling, graphics stack, and why NVIDIA was disabled on this laptop.

The [device benchmarks](DOCS/BENCHMARKS.MD) report Stockfish, Reference, and Custom search times, six paired games, and Granite CPU latency and memory use.

```sh
./gradlew test
./gradlew build
```

The exported engine supports standard FEN and start-position move lists, move and clock budgets, depth and node limits, root move restrictions, and stop and readiness commands. Search is capped at four plies. See [the architecture guide](DOCS/ARCHITECTURE.MD) for the engine build, compatibility fixtures, and regression checks.

## License

The original project code is licensed under the [MIT License](LICENSE). The bundled [Open Sans](desktop/src/main/resources/fonts/OpenSans-OFL.txt) and [Noto Sans Symbols 2](assets/fonts/OFL.txt) fonts carry their own SIL Open Font Licenses.

## Logo assets

The original knight artwork is also available as transparent PNGs at [32](DOCS/logo/chess-ception-32.png), [64](DOCS/logo/chess-ception-64.png), [128](DOCS/logo/chess-ception-128.png), [256](DOCS/logo/chess-ception-256.png), [512](DOCS/logo/chess-ception-512.png), and [1024](DOCS/logo/chess-ception-1024.png) pixels.
