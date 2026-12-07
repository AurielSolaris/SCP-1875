"""Measure SCP-1875-A CLI latency on fixed standard-chess inputs on Linux."""

import argparse
import json
from pathlib import Path
from statistics import median

from dialogue_benchmark import measure_command

FENS = {
    "Initial": "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
    "Kiwipete": "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1",
    "Endgame": "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1",
}
PGN = (
    "1. e4 e5 2. Nf3 Nc6 3. Bb5 a6 4. Ba4 Nf6 5. O-O Be7 6. Re1 b5 "
    "7. Bb3 d6 8. c3 O-O 9. h3 Nb8 10. d4 Nbd7 11. c4 c6 12. Nc3 Qc7 *"
)


def read_case(cli, engine, profile, verb, value):
    command = [cli, verb, value if verb == "fen" else "-", profile, engine]
    output, diagnostics, wall, usage, status = measure_command(command, "" if verb == "fen" else value)
    if status:
        raise SystemExit(f"{profile} {verb} failed: {diagnostics}")
    return json.loads(output), wall, usage


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cli", type=Path)
    parser.add_argument("engine", type=Path)
    args = parser.parse_args()

    for profile in ("quick", "standard"):
        read_case(args.cli, args.engine, profile, "fen", FENS["Initial"])
        cases = [(name, "fen", fen) for name, fen in FENS.items()] + [("PGN (24 plies)", "pgn", PGN)]
        for name, verb, value in cases:
            runs = [read_case(args.cli, args.engine, profile, verb, value) for _ in range(3)]
            walls = [wall for _, wall, _ in runs]
            rss = [usage.ru_maxrss / 1024 for _, _, usage in runs]
            cpu = [usage.ru_utime + usage.ru_stime for _, _, usage in runs]
            result = {
                "profile": profile,
                "case": name,
                "wall_s": median(walls),
                "wall_range_s": [min(walls), max(walls)],
                "cpu_s": median(cpu),
                "peak_rss_mib": median(rss),
            }
            if verb == "fen":
                positions = [report["analysis"] for report, _, _ in runs]
                lines = positions[0]["variations"]
                if not lines or any(len(pos["variations"]) != len(lines) for pos in positions):
                    raise SystemExit(f"{profile} {name}: inconsistent candidate counts.")
                result.update(search_ms=median(pos["elapsedMillis"] for pos in positions),
                              candidates=len(lines), depth=lines[0]["depth"])
            else:
                if any(len(report["plies"]) != 24 or len(report["mainLine"]) != 24 for report, _, _ in runs):
                    raise SystemExit("The PGN review did not complete all 24 plies.")
                result["reviewed_plies"] = 24
            print(json.dumps(result), flush=True)


if __name__ == "__main__":
    main()
