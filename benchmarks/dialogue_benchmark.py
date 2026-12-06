"""Time warm-file Granite CPU inference on a repeatable dialogue request."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time


def measured(cli, model, mode, workers, payload):
    with tempfile.TemporaryFile() as stdin, tempfile.TemporaryFile() as stdout:
        stdin.write(payload.encode())
        stdin.seek(0)
        start = time.perf_counter()
        with subprocess.Popen([cli, model, mode, str(workers)], stdin=stdin, stdout=stdout) as process:
            _, status, usage = os.wait4(process.pid, 0)
            process.returncode = os.waitstatus_to_exitcode(status)
            if process.returncode:
                raise subprocess.CalledProcessError(process.returncode, process.args)
        elapsed = time.perf_counter() - start
        stdout.seek(0)
        return stdout.read().decode().strip(), elapsed, usage


def describe(name, elapsed, usage):
    print(f"{name}: wall={elapsed:.3f}s CPU={usage.ru_utime + usage.ru_stime:.3f}s "
          f"peak_rss={usage.ru_maxrss / 1024:.1f} MiB", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cli", type=Path)
    parser.add_argument("model", type=Path)
    args = parser.parse_args()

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
    output, elapsed, usage = measured(args.cli, args.model, "generate", 4, request)
    describe(f"Structured reply ({len(json.loads(prompt))} prompt tokens, 4 workers)", elapsed, usage)
    print(output, flush=True)


if __name__ == "__main__":
    main()
