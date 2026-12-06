"""Optimize an exported Chess Ception engine as JVM class files using R8."""

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("r8_jar", type=Path)
    parser.add_argument("input_jar", type=Path)
    parser.add_argument("output_jar", type=Path)
    args = parser.parse_args()

    java = shutil.which("java")
    if not java:
        parser.error("JDK 21 is required on PATH")
    java_home = Path(os.environ.get("JAVA_HOME") or Path(java).resolve().parents[1])
    if not (java_home / "jmods/java.base.jmod").is_file():
        parser.error("Set JAVA_HOME to a JDK containing jmods")
    if args.input_jar.resolve() == args.output_jar.resolve() or args.output_jar.resolve() == args.r8_jar.resolve():
        parser.error("Choose a separate output JAR")

    model_entry = "chess-ception-model.bin"
    with ZipFile(args.input_jar) as original:
        if model_entry not in original.namelist() or "chess/UciMainKt.class" not in original.namelist():
            parser.error("Input must be a standalone Chess Ception engine export")
        # Keep the exact trained model, manifest, and license notices from the export.
        resources = [entry for entry in original.infolist() if not entry.is_dir() and not entry.filename.endswith(".class")]
        with tempfile.TemporaryDirectory(dir=args.output_jar.parent) as work:
            compiled = Path(work) / "classes.jar"
            subprocess.run([
                java, "-cp", args.r8_jar, "com.android.tools.r8.R8", "--release", "--classfile",
                "--lib", java_home, "--pg-conf", Path(__file__).with_name("r8-uci.pro"),
                "--output", compiled, args.input_jar,
            ], check=True)
            output = Path(work) / "engine.jar"
            with ZipFile(compiled) as optimized, ZipFile(output, "w", ZIP_DEFLATED) as result:
                for entry in optimized.infolist():
                    if entry.filename.endswith(".class"):
                        result.writestr(entry, optimized.read(entry))
                for entry in resources:
                    result.writestr(entry, original.read(entry))
            output.replace(args.output_jar)

    print(f"{args.output_jar}  {args.input_jar.stat().st_size:,} → {args.output_jar.stat().st_size:,} bytes")


if __name__ == "__main__":
    main()
