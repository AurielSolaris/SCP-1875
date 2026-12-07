# Chess Ception device benchmarks · 2026-12-06

Measured on December 6, 2026 on the [HP ZBook Linux test system](SYSTEM-SPECS.MD). The CPU is an Intel Core Ultra 7 155H with 32 GiB of installed DDR5 memory. The laptop's NVIDIA GPU was disabled. The chess engines and Granite ran on the CPU. These are wall-clock measurements from a running desktop session with warm filesystem caches, no CPU affinity, and no thermal or power-profile control.

## Chess search latency

Each position had three warmups and seven measured searches. Values are median wall time at requested depth 4. Parentheses give the measured range. Stockfish 19 used one search thread and 32 MiB hash with a fresh search for each sample. Reference and Custom used the desktop engine's direct search path on one JVM thread. Stockfish timings include sending the position and receiving its UCI reply.

| Position | Stockfish 19 | Built-in Reference | Trained Custom |
| --- | ---: | ---: | ---: |
| Initial | 1.482 ms (1.283–1.568) | 105.819 ms (101.785–109.911) | 149.035 ms (141.856–240.831) |
| Kiwipete | 1.570 ms (1.224–2.732) | 34.755 ms (32.623–93.414) | 424.341 ms (304.339–430.484) |
| Endgame | 1.161 ms (0.982–1.217) | 2.336 ms (2.273–2.860) | 11.486 ms (11.414–11.745) |

| Position | Stockfish nodes | Reference nodes | Custom nodes |
| --- | ---: | ---: | ---: |
| Initial | 1,262 | 60,808 | 88,459 |
| Kiwipete | 356 | 6,953 | 92,678 |
| Endgame | 404 | 798 | 6,377 |

Each node count comes from the median-latency run. Stockfish counts UCI search nodes and uses a different search and pruning strategy. The two Kotlin columns count visits to the recursive search function. On Kiwipete, Custom visited about 13.3 times as many nodes as Reference because its root move bonus requires independent scores for candidate moves, which reduces pruning at the root.

Stockfish took **605 ms** to start and return `readyok`. Reading the SQLite snapshot and selecting training inputs took **1.10 s**. Building the Custom model took **88.6 ms** from 10 imported games (786 observations), 10 human games (203), and 11 reference games (244). A game can contribute to both the human and reference categories through different sides.

## Six paired games

Each pairing used both colors from the same opening, `1. e4 e5 2. Nf3 Nc6`. Both Kotlin engines searched at depth 4, and Stockfish received a 150 ms move budget on one thread at full skill. Games stopped at a terminal result or at 100 total plies. Wall times start after the four opening plies, which are included in the ply counts.

| White | Black | Result | Plies | Game wall time | White mean move | Black mean move |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| Reference | Custom | 1–0, checkmate | 81 | 2.992 s | 26.89 ms | 50.97 ms |
| Custom | Reference | 1–0, checkmate | 51 | 6.127 s | 216.19 ms | 40.64 ms |
| Reference | Stockfish | 0–1, checkmate | 44 | 3.764 s | 51.83 ms | 136.14 ms |
| Stockfish | Reference | 1–0, checkmate | 41 | 3.051 s | 133.68 ms | 28.14 ms |
| Custom | Stockfish | 0–1, checkmate | 48 | 5.565 s | 119.45 ms | 133.29 ms |
| Stockfish | Custom | 1–0, checkmate | 41 | 4.018 s | 131.65 ms | 84.02 ms |

Stockfish won all four games. Reference and Custom split their two games. This six-game, single-opening sample measures this run's outcomes and latencies. A strength or Elo estimate would require many more openings and games.

All six games took **25.5 s** of game wall time combined. Across the full chess benchmark, the Stockfish process peaked at **319 MiB RSS** and used **11.4 CPU-seconds**. The JVM running both Kotlin engines, loading the database, and coordinating the games peaked at **602 MiB RSS** and used **33.7 CPU-seconds**. The JVM figure includes shared overhead.

## Granite 4.2 3B Q6_K

| Metric | 4 CPU workers | 8 CPU workers |
| --- | ---: | ---: |
| Model setup and mapping | 108 ms | 111 ms |
| Process 8 prompt tokens | 1.56 s | 1.18 s |
| Process 32 prompt tokens | 6.05 s | 4.49 s |
| Process 64 prompt tokens | 11.75 s | 9.37 s |
| One cached next token after 32 prompt tokens | 289 ms | 352 ms |
| Peak process RSS during the short suite | 2,726 MiB | 2,726 MiB |

A separate run with a **220-token commentary prompt** and four workers returned a validated JSON reply in **71.9 s wall time**, using **228.7 CPU-seconds** and peaking at **2,794 MiB RSS**. The process started with an empty conversation cache and had a 96-token output budget. The filesystem cache was warm. The reply passed schema validation but improvised an unsupported tactical prediction. The measured cached next-token times are single samples and do not represent end-to-end dialogue throughput. Eight workers processed the short prompts faster, while four delivered the faster cached next token at 32 tokens in this run.

## Run again

Make a disposable SQLite backup that includes saved Custom training settings. The benchmark only simulates games in memory. Reusing the same game snapshot and settings keeps the Custom model comparable.

```sh
snapshot="$(mktemp /tmp/chess-ception-benchmark.XXXXXX.sqlite)"
python - "$snapshot" <<'PY'
from contextlib import closing
from pathlib import Path
import sqlite3
import sys

live = (Path.home() / ".chess-ception/games.sqlite").as_uri() + "?mode=ro"
with closing(sqlite3.connect(live, uri=True)) as source:
    with closing(sqlite3.connect(sys.argv[1])) as copy:
        source.backup(copy)
PY

./gradlew :desktop:benchmarkDevice \
  -PbenchmarkStockfish=/absolute/path/to/stockfish \
  -PbenchmarkSnapshot="$snapshot"

python benchmarks/dialogue_benchmark.py inference/build/scp-infer \
  /absolute/path/to/granite-4.2-3b-Q6_K.gguf
```
