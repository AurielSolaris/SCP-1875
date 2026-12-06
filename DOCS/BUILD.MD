# Build and run Chess Ception on Linux

Run these commands from the repository root. Use a full JDK 21 with `java`, `jlink`, and `jpackage` available. Check `java -version` and `jpackage --version` before building.

## Run directly from Gradle

```sh
./gradlew :desktop:run
```

Gradle builds the application and runs it with the project dependencies. The window and home screen display the Chess Ception knight.

## Build the native executable

```sh
./gradlew :desktop:createDistributable
```

The build creates a Linux app image in `desktop/build/compose/binaries/main/app/ChessCeption/`. Its native launcher is `bin/ChessCeption`. Keep the entire directory together if you move or share it. The `lib/` directory contains the bundled Java runtime, the app's JARs, and its launcher icon. The app image includes the Java runtime needed to launch Chess Ception. [Compose native distribution tasks](https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html#basic-tasks)

Run the executable directly from the project root.

```sh
./desktop/build/compose/binaries/main/app/ChessCeption/bin/ChessCeption
```

The packaged window and home screen use the same knight artwork as the development build. The bundled `java` command also lets the app launch exported UCI engine JARs.

## Add Chess Ception to your Linux app menu

The following commands register a shortcut for the current user using the packaged icon. For a persistent shortcut, move the complete app image out of the build directory and set `app_image` to its new path.

```sh
app_image="$(realpath desktop/build/compose/binaries/main/app/ChessCeption)"
applications_dir="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
mkdir -p "$applications_dir"
cat > "$applications_dir/chess-ception.desktop" <<EOF_ENTRY
[Desktop Entry]
Type=Application
Name=Chess Ception
Exec="$app_image/bin/ChessCeption"
Icon=$app_image/lib/ChessCeption.png
Terminal=false
Categories=Game;BoardGame;
EOF_ENTRY
```

## Game data and optional commentary

Both launch methods use `~/.chess-ception/` for saved games, training settings, and dialogue storage. Chess works immediately with the built-in engine. Stockfish is a separate executable.

For optional Granite commentary, build the [CPU runtime](GRANITE.MD) or [CUDA backend](CUDA.MD) and download a supported GGUF. When launching the native executable, set `CHESS_INFERENCE_LIBRARY` to the absolute path of the native library. Select the model in **SCP dialogue**. The development run automatically finds the CPU library under `inference/build/`.
