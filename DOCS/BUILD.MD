# Build and run Chess Ception

Run these commands from the repository root. Use a full JDK 21 with `java`, `jlink`, and `jpackage` available. Check `java -version` and `jpackage --version` before building.

## Download a release

Choose a Linux or Windows x64 archive and extract the full `ChessCeption/` folder. Launch `bin/ChessCeption` on Linux or `ChessCeption.exe` on Windows. For Windows source builds, follow the [Windows instructions in the README](../README.md#build-and-run-on-windows). A Java runtime is included. The v0.1.0 Linux archives were built and tested on Arch Linux. The native inference library requires glibc 2.43 or newer, a C++ runtime providing `GLIBCXX_3.4.31`, and PCRE2 (`libpcre2-8.so.0`). The desktop launcher also needs the host graphics libraries. [GitHub releases](https://github.com/AurielSolaris/SCP-1875/releases)

| Edition | Commentary runtime | Position analysis |
| --- | --- | --- |
| `cpu-analyzer` | CPU | Analyse button in Chess Ception |
| `cpu-no-analyzer` | CPU | Use the independent SCP-1875-A app or CLI |
| `cpu-cuda-analyzer` | CPU and NVIDIA CUDA | Analyse button in Chess Ception |
| `cpu-cuda-no-analyzer` | CPU and NVIDIA CUDA | Use the independent SCP-1875-A app or CLI |

In the CUDA archives, the packaged runtime tries CUDA and falls back to CPU if GPU initialization fails. Set `CHESS_INFERENCE_BACKEND=cpu` to force CPU inference. Use a separately installed NVIDIA driver for GPU inference. In any edition, choose a compatible Granite or Qwen GGUF for commentary. The built-in Analyse button uses a separately installed UCI engine such as Stockfish. The independent analysis app is built separately. [Supported models](GRANITE.MD) · [CUDA setup](CUDA.MD) · [Independent analysis app](ANALYSIS.MD)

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

For optional Granite commentary, build the [CPU runtime](GRANITE.MD) or [CUDA backend](CUDA.MD) and download a supported GGUF. For an app image you built with Gradle, set `CHESS_INFERENCE_LIBRARY` to the absolute path of the native library. Downloadable release archives discover their bundled library automatically. Select the model in **SCP dialogue**. The development run automatically finds the CPU library under `inference/build/`.

## Build both editions for a release

Use the release packager on the target x64 operating system after building and testing the CPU or CUDA native runtime. Pass the library, the synthetic GGUF created by the native reference test, and the applicable native dependency licenses. The packager invokes Gradle once with the analyzer and once with its sources and dependencies excluded. It tests JNI loading through each bundled Java runtime before archiving the app images.

```sh
python tools/package_release.py 0.1.0 cpu inference/build/libchessception_inference.so \
  --test-model inference/build/test-granite.gguf --output release \
  --notice /usr/share/doc/pcre2/COPYING \
  --notice /usr/share/licenses/nlohmann-json/LICENSE.MIT
```

For Linux CUDA archives, select `cuda` and the CUDA build's library and test model, include its toolkit EULA with `--notice`, and pass `--require-cuda` on a host with a usable GPU. For Windows, run the [Windows release workflow](../.github/workflows/windows-release.yml), which builds the x64 JNI DLL with MSVC and packages both desktop editions on Windows.
