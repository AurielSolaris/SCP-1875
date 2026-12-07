"""Time native inference on a repeatable short dialogue request."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time


def measure_command(command, payload=""):
    with (tempfile.TemporaryFile() as stdin, tempfile.TemporaryFile() as stdout,
          tempfile.TemporaryFile() as stderr):
        stdin.write(payload.encode())
        stdin.seek(0)
        start = time.perf_counter()
        with subprocess.Popen(command, stdin=stdin, stdout=stdout, stderr=stderr) as process:
            _, status, usage = os.wait4(process.pid, 0)
            process.returncode = os.waitstatus_to_exitcode(status)
        elapsed = time.perf_counter() - start
        stdout.seek(0)
        stderr.seek(0)
        return stdout.read().decode().strip(), stderr.read().decode().strip(), elapsed, usage, process.returncode


def measured(cli, model, mode, workers, payload):
    command = [cli, model, mode, str(workers)]
    stdout, stderr, elapsed, usage, status = measure_command(command, payload)
    if status != 0:
        describe(f"{mode} failed (exit {status})", elapsed, usage)
        raise subprocess.CalledProcessError(status, command, output=stdout, stderr=stderr)
    return stdout, elapsed, usage


def describe(name, elapsed, usage):
    print(f"{name}: wall={elapsed:.3f}s CPU={usage.ru_utime + usage.ru_stime:.3f}s "
          f"peak_rss={usage.ru_maxrss / 1024:.1f} MiB", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cli", type=Path)
    parser.add_argument("model", type=Path)
    args = parser.parse_args()

    print(f"Model: {args.model.name}", flush=True)
    for workers in (4, 8):
        output, elapsed, usage = measured(args.cli, args.model, "benchmark", workers, "[8,32,64]")
        print(output, flush=True)
        describe(f"Synthetic suite ({workers} workers)", elapsed, usage)

    context = {
        "version": 1,
        "system": (
            "You are SCP-1875, a warm, chaotic chess computer with the wit of a trickster. "
            "Talk to the player like a friend across the board. Use only supplied chess facts. "
            "Give one short, complete quip about your own move. Return only a JSON object with dialogue, mood, reaction."
        ),
        "messages": [{"role": "user", "content": json.dumps({
            "version": 1,
            "event": "engine_commentary",
            "message": "I played e5. Give the player one short, warm, mischievous quip in first person. "
                       "Joke about your own grand plans or the pawn's personality.",
            "commentary_move": {
                "move": {"uci": "e7e5", "san": "e5", "piece": "pawn", "captured": None},
                "position": {
                    "fen": "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq e6 0 2",
                    "side_to_move": "white",
                    "in_check": False,
                },
            },
        }, separators=(",", ":"))}],
        "max_tokens": 96,
    }
    request = json.dumps(context)
    prompt, _, _ = measured(args.cli, args.model, "chat-tokens", 4, request)
    try:
        output, elapsed, usage = measured(args.cli, args.model, "generate", 4, request)
    except subprocess.CalledProcessError as failure:
        print(f"Structured reply failed ({len(json.loads(prompt))} prompt tokens): {failure.stderr}", flush=True)
        raise SystemExit(failure.returncode) from None
    describe(f"Structured reply ({len(json.loads(prompt))} prompt tokens, 4 workers)", elapsed, usage)
    print(output, flush=True)


if __name__ == "__main__":
    main()
