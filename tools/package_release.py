"""Build portable x64 Chess Ception release archives on the target operating system."""

import argparse
import os
import re
import platform
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile

ROOT = Path(__file__).resolve().parents[1]


def smoke(app, app_dir, windows, model, require_cuda):
    java = app / ("runtime/bin/java.exe" if windows else "lib/runtime/bin/java")
    resources = app / app_dir / "resources"
    env = dict(os.environ)
    env.pop("CHESS_INFERENCE_LIBRARY", None)
    env.pop("CHESS_INFERENCE_BACKEND", None)
    with tempfile.TemporaryDirectory() as scratch:
        probe = Path(scratch) / "ReleaseProbe.java"
        probe.write_text("""
import chess.NativeInference;
public class ReleaseProbe {
    public static void main(String[] args) {
        var bridge = NativeInference.INSTANCE;
        long handle = bridge.loadModel(args[0], 1);
        try {
            String backend = bridge.backend(handle);
            if (backend == null || !backend.startsWith(args[1])) throw new AssertionError(backend);
            bridge.resetContext(handle);
            System.out.println("Packaged JNI backend: " + backend);
        } finally { bridge.unloadModel(handle); }
    }
}
""", encoding="utf-8")
        jars = str(app / app_dir / "*")
        subprocess.run(["javac", "-cp", jars, str(probe)], check=True)
        command = [java, f"-Dcompose.application.resources.dir={resources}", "-cp",
                   scratch + os.pathsep + jars, "ReleaseProbe", model.resolve()]
        subprocess.run(command + (["CUDA"] if require_cuda else ["CPU"]), env=env, check=True, timeout=60)
        if require_cuda:
            env["CHESS_INFERENCE_BACKEND"] = "cpu"
            subprocess.run(command + ["CPU"], env=env, check=True, timeout=60)


def package(args, analyzer, windows):
    gradle = ["cmd", "/c", "gradlew.bat"] if windows else ["./gradlew"]
    subprocess.run(gradle + [f"-PwithAnalyzer={str(analyzer).lower()}", f"-PreleaseVersion={args.version}",
                            ":desktop:createDistributable"], cwd=ROOT, check=True)
    image = ROOT / "desktop/build/compose/binaries/main/app/ChessCeption"
    app_dir = Path("app") if windows else Path("lib/app")
    libraries = {jar.name for jar in (image / app_dir).glob("*.jar")}
    for module in ("analysis-core-", "analysis-uci-"):
        if any(name.startswith(module) for name in libraries) != analyzer:
            raise RuntimeError(f"The distributable has the wrong analyzer dependencies: {module}")
    launcher = image / "ChessCeption.exe" if windows else image / "bin/ChessCeption"
    java = image / ("runtime/bin/java.exe" if windows else "lib/runtime/bin/java")
    for required in (launcher, java):
        if not required.is_file():
            raise FileNotFoundError(required)
    backend = "cpu-cuda" if args.backend == "cuda" else "cpu"
    edition = "analyzer" if analyzer else "no-analyzer"
    system = "windows" if windows else "linux"
    name = f"ChessCeption-{args.version}-{system}-x64-{backend}-{edition}"
    with tempfile.TemporaryDirectory() as staging:
        app = Path(staging) / "ChessCeption"
        shutil.copytree(image, app, symlinks=not windows)
        resources = app / app_dir / "resources"
        resources.mkdir(exist_ok=True)
        shutil.copy2(args.library, resources)
        smoke(app, app_dir, windows, args.test_model, args.require_cuda)
        shutil.copy2(ROOT / "LICENSE", app / "LICENSE.txt")
        notices = app / "licenses"
        notices.mkdir()
        for path in args.notice:
            shutil.copy2(path, notices / path.name)
        if analyzer:
            shutil.copy2(ROOT / "analysis-core/src/main/resources/scp1875/openings/COPYING.txt",
                         notices / "Lichess-Openings-CC0.txt")
        (app / "START-HERE.txt").write_text(
            f"Chess Ception {args.version} | {system} x64 | {backend} | {edition}\n\n"
            f"Run {'ChessCeption.exe' if windows else 'bin/ChessCeption'} from this folder. "
            "Keep the entire folder together. A Java runtime is included.\n"
            "Chess works immediately. For commentary, select a supported Granite or Qwen GGUF in SCP dialogue.\n"
            + ("CUDA is tried automatically and falls back to CPU if initialization fails. "
               "An NVIDIA driver is needed for GPU inference. CHESS_INFERENCE_BACKEND=cpu forces CPU.\n"
               if args.backend == "cuda" else "")
            + ("Analyse appears above the board and uses a separately installed UCI engine such as Stockfish.\n"
               if analyzer else "")
            + ("Linux uses the system glibc, GCC runtime, graphics libraries and PCRE2 (libpcre2-8.so.0).\n"
               if not windows else "")
            + "\nBuild and usage: https://github.com/AurielSolaris/SCP-1875/blob/main/DOCS/BUILD.MD\n",
            encoding="utf-8",
        )
        if windows:
            shutil.make_archive(str(args.output / name), "zip", staging, app.name)
        else:
            with tarfile.open(args.output / f"{name}.tar.gz", "w:gz", compresslevel=6) as archive:
                archive.add(app, arcname=app.name)
    print(f"Packaged {name}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version")
    parser.add_argument("backend", choices=["cpu", "cuda"])
    parser.add_argument("library", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--test-model", type=Path, required=True)
    parser.add_argument("--require-cuda", action="store_true")
    parser.add_argument("--notice", type=Path, action="append", default=[])
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", args.version):
        parser.error("Specify a numeric major.minor.patch version.")
    if platform.system() not in {"Linux", "Windows"} or platform.machine().lower() not in {"amd64", "x86_64"}:
        parser.error("Build these releases on an x64 Linux or Windows machine.")
    windows = platform.system() == "Windows"
    required = "chessception_inference.dll" if windows else "libchessception_inference.so"
    if args.library.name != required or not args.library.is_file():
        parser.error(f"Provide the built {required}.")
    args.output = args.output.resolve()
    args.output.mkdir(parents=True, exist_ok=True)
    for analyzer in (True, False):
        package(args, analyzer, windows)


if __name__ == "__main__":
    main()
