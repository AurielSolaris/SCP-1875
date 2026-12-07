# SCP-1875 device benchmarks · 2026-12-07

These measurements cover gameplay, game review, and local dialogue at revision `97b4fd7`. The run spanned approximately 07:21–07:32 IST. The HP ZBook Firefly 14 G11 used its Intel Core Ultra 7 155H for chess and CPU inference, and its 4 GiB NVIDIA RTX A500 Laptop GPU for CUDA projections. The laptop was on AC with the Linux `powersave` governor. The NVIDIA display output was disabled. The runs were sequential on a regular desktop session, with warm file caches and without CPU affinity, fixed clocks, or thermal control. [Test-system details](SYSTEM-SPECS.MD) · [December 6 benchmark archive](BENCHMARKS-2026-12-06.MD)

## Gameplay engines

The table gives median wall time and range over seven measured depth-four searches after three warmups. Stockfish 19 used one thread and 32 MiB hash, with a fresh search for each sample. Reference and Custom each used one JVM search thread. Stockfish wall time includes the UCI position and reply.

| Position | Stockfish 19 | Built-in Reference | Trained Custom |
| --- | ---: | ---: | ---: |
| Initial | 1.657 ms (1.534–1.939) | 110.927 ms (104.463–114.175) | 153.632 ms (148.836–163.344) |
| Kiwipete | 1.257 ms (0.796–1.320) | 41.259 ms (40.190–48.085) | 277.939 ms (272.745–281.511) |
| Endgame | 0.518 ms (0.473–0.920) | 1.559 ms (1.483–3.290) | 7.420 ms (7.266–7.793) |

| Search nodes in median run | Stockfish 19 | Reference | Custom |
| --- | ---: | ---: | ---: |
| Initial | 1,262 | 60,808 | 88,459 |
| Kiwipete | 356 | 6,953 | 92,678 |
| Endgame | 404 | 798 | 6,377 |

Stockfish reports UCI nodes. Reference and Custom count visits to the Kotlin search function. Across the three positions, Custom made about 1.5–13.3 times as many visits as Reference. The Custom root applies learned move bonuses and searches candidates independently for scoring.

Stockfish reached `readyok` in **426.88 ms**. Reading and selecting from a temporary copy of the 34,307-game SQLite database took **981.12 ms**. Custom trained in **116.41 ms** from 15 imported games with 1,503 observations, 15 human games with 336 observations, and 11 reference games with 244 observations. One saved game can contribute moves from both the human and reference sides. The December 6 run used different training selections, so changes in Custom play or wall time do not isolate a code change.

### Six paired games

Each pairing played both colors from `1. e4 e5 2. Nf3 Nc6`. Reference and Custom used depth 4. Stockfish used 150 ms per move and full skill on one thread. Each game stopped at a terminal result or a cap of 100 plies. Wall time excludes the fixed opening, and ply counts include it.

| White | Black | Result | Plies | Wall time | White mean move | Black mean move |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| Reference | Custom | Unfinished at the ply cap | 100 | 2.855 s | 19.16 ms | 40.21 ms |
| Custom | Reference | ½–½, threefold repetition | 58 | 5.616 s | 168.75 ms | 39.18 ms |
| Reference | Stockfish | 0–1, checkmate | 46 | 3.826 s | 48.86 ms | 133.15 ms |
| Stockfish | Reference | 1–0, checkmate | 41 | 2.953 s | 130.56 ms | 26.11 ms |
| Custom | Stockfish | 0–1, checkmate | 44 | 4.902 s | 110.84 ms | 134.12 ms |
| Stockfish | Custom | 1–0, checkmate | 49 | 5.475 s | 133.54 ms | 109.11 ms |

Stockfish won all four of its games. The two Kotlin pairings yielded one draw and one unfinished game. This single-opening sample records the observed results and timings. An Elo estimate would need a larger, balanced match suite. Game wall times totaled **25.627 s**. Across the full chess run, Stockfish used **11.55 CPU-seconds** and peaked at **318 MiB RSS**. The Kotlin benchmark JVM used **30.29 CPU-seconds** and peaked at **583 MiB RSS**, including training and match coordination.

## SCP-1875-A analysis

The independent CLI used Stockfish 19 with its default adapter settings of one search thread and 16 MiB hash. A fresh CLI process and engine were used for each sample, with one preliminary position request per profile and three measured runs per case. Wall time includes launching both programs, UCI setup, engine fingerprinting, analysis, and JSON output. Position search time comes from the analysis result after UCI setup. The 24-ply PGN uses one engine process throughout the game review.

Quick searched at depth 10 with two lines. Standard used depth 16 with three lines. Values are medians. Parentheses give the observed end-to-end wall-time range. The job RSS column is the median of the peak figures reported by Linux for the waited process, including its reaped child. It is a maximum RSS figure across processes and does not give their combined concurrent memory.

| Input | Quick wall | Quick search | Standard wall | Standard search |
| --- | ---: | ---: | ---: | ---: |
| Initial | 0.829 s (0.821–0.858) | 72 ms | 1.150 s (1.149–1.160) | 401 ms |
| Kiwipete | 0.834 s (0.806–0.856) | 89 ms | 1.392 s (1.386–1.403) | 626 ms |
| Endgame | 0.820 s (0.806–0.839) | 65 ms | 1.472 s (1.470–1.531) | 737 ms |
| PGN, 24 plies | 1.571 s (1.548–1.629) | — | 10.952 s (10.945–10.957) | — |

Quick game review used **3.62 CPU-seconds** and Standard used **14.17 CPU-seconds**. Both profiles reported about **318 MiB peak job RSS** for the PGN. The separate FEN jobs reported **318–320 MiB** across the case medians. Quick spends most of these one-shot FEN calls outside search. The persistent desktop session reuses its engine, and was outside this latency measurement. On this PGN, Standard took about **7.0×** the wall time of Quick.

## Native model inference

The CPU and CUDA runners were Release builds of the same revision. The CPU path used AVX2. The CUDA build used CUDA 13.5 and precompiled SM 86 kernels with NVIDIA driver 620.85.02. CUDA runs were explicitly requested so a backend failure could not be recorded as a CPU fallback. Both runners used the same Q6_K files and the same prompt for each model.

Each prefill size and cached next-token timing is a single sample. Load time includes model parsing and memory mapping. CUDA setup also includes GPU initialization, weight upload, and a test projection. The 2.761 s Qwen2.5 setup was the first timed CUDA process. Its later CUDA setup took 329 ms. Cached decode measures one next token after a 32-token prefix. Host RSS is the peak for the complete synthetic suite at that worker count.

### 4 CPU workers

| Q6_K model | Backend | Load / setup | 8-token prefill | 32-token prefill | 64-token prefill | Cached next token after 32 | Peak host RSS |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Qwen2.5 0.5B Instruct | CPU | 98 ms | 0.521 s | 1.594 s | 2.846 s | 458.0 ms | 537 MiB |
| Qwen2.5 0.5B Instruct | CUDA | 2761 ms | 0.055 s | 0.187 s | 0.362 s | 27.1 ms | 718 MiB |
| Qwen3 0.6B | CPU | 98 ms | 0.234 s | 0.824 s | 1.661 s | 65.5 ms | 555 MiB |
| Qwen3 0.6B | CUDA | 348 ms | 0.070 s | 0.232 s | 0.503 s | 36.1 ms | 737 MiB |
| Granite 4.0 Micro | CPU | 57 ms | 1.603 s | 5.948 s | 11.933 s | 332.5 ms | 2726 MiB |
| Granite 4.0 Micro | CUDA | 689 ms | 0.338 s | 1.386 s | 2.753 s | 182.3 ms | 2907 MiB |
| Granite 4.2 3B | CPU | 69 ms | 1.575 s | 6.353 s | 12.475 s | 302.8 ms | 2728 MiB |
| Granite 4.2 3B | CUDA | 687 ms | 0.362 s | 1.447 s | 2.860 s | 192.3 ms | 2908 MiB |

### 8 CPU workers

| Q6_K model | Backend | Load / setup | 8-token prefill | 32-token prefill | 64-token prefill | Cached next token after 32 | Peak host RSS |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Qwen2.5 0.5B Instruct | CPU | 102 ms | 0.477 s | 1.656 s | 2.888 s | 421.8 ms | 537 MiB |
| Qwen2.5 0.5B Instruct | CUDA | 329 ms | 0.054 s | 0.204 s | 0.392 s | 26.6 ms | 718 MiB |
| Qwen3 0.6B | CPU | 137 ms | 0.265 s | 0.921 s | 2.036 s | 93.1 ms | 552 MiB |
| Qwen3 0.6B | CUDA | 339 ms | 0.086 s | 0.286 s | 0.554 s | 31.6 ms | 737 MiB |
| Granite 4.0 Micro | CPU | 66 ms | 1.367 s | 5.683 s | 10.643 s | 383.3 ms | 2726 MiB |
| Granite 4.0 Micro | CUDA | 688 ms | 0.365 s | 1.540 s | 3.006 s | 186.4 ms | 2907 MiB |
| Granite 4.2 3B | CPU | 72 ms | 1.355 s | 5.497 s | 10.955 s | 464.7 ms | 2727 MiB |
| Granite 4.2 3B | CUDA | 689 ms | 0.380 s | 1.548 s | 3.125 s | 197.8 ms | 2908 MiB |

### Structured dialogue

| Q6_K model | Prompt tokens | CPU wall / CPU time | CUDA wall / CPU time | CPU / CUDA host RSS | Peak device VRAM |
| --- | ---: | ---: | ---: | ---: | ---: |
| Qwen2.5 0.5B Instruct | 213 | 33.13 s / 108.84 s | 3.24 s / 3.45 s | 551 / 732 MiB | 649 MiB |
| Qwen3 0.6B | 217 | 10.22 s / 35.74 s | 5.31 s / 6.39 s | 644 / 828 MiB | 705 MiB |
| Granite 4.0 Micro | 211 | 54.65 s / 176.34 s | 19.80 s / 20.71 s | 2787 / 2968 MiB | 3079 MiB |
| Granite 4.2 3B | 220 | 68.54 s / 222.37 s | 40.90 s / 42.22 s | 2798 / 2979 MiB | 3079 MiB |

The structured run includes process startup, prefill, generation, and validation of one commentary reply. The input text and 96-token output limit were held fixed. Model tokenizers produced the prompt lengths shown. CPU time combines Linux user and system time across the runtime's threads. Peak VRAM is the highest whole-device sample across that model's CUDA suite, including setup and structured generation. The device reported 1 MiB in use at preflight.

CUDA cut 32-token prefill latency by **3.6–8.5× at four workers**. From CPU to CUDA, structured-reply wall time dropped by **10.2×** for Qwen2.5, **1.9×** for Qwen3, **2.8×** for Granite 4.0 Micro, and **1.7×** for Granite 4.2 3B. The A500 reached **87.0 °C** in the hottest sampled run. The two Granite suites both peaked at **3,079 MiB** of the card's 4,096 MiB.

Every backend returned valid JSON, and each model returned identical dialogue, mood, and reaction on CPU and CUDA for this prompt. Qwen2.5 echoed the request, Qwen3 added an unsupported move intention, and Granite 4.2 invented a tactical prediction. This workload measures generation latency and schema completion. Long-context performance and commentary quality require separate measurements. All three native checks in the CUDA build passed, including the projection parity test on the A500.

## Reproduce the run

### Gameplay

Create a disposable SQLite backup containing the Custom training settings. The benchmark simulates games in memory. Use the same database snapshot and settings to reproduce the trained opponent. The local benchmark database stays outside the repository.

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
```

### Analysis

```sh
./gradlew :analysis-cli:installDist
python -B benchmarks/analysis_benchmark.py \
  analysis-cli/build/install/analysis-cli/bin/analysis-cli \
  /absolute/path/to/stockfish
```

### Local inference

Build the CPU and optional CUDA runners and use the same GGUF file for each backend. Re-run the following for each checkpoint. Reading the model before each suite warms the file cache. The benchmark first runs the 8-, 32-, and 64-token synthetic prompts with four and eight workers, then requests one structured reply at four workers with a 96-token output budget. [CPU model and build guide](GRANITE.MD) · [CUDA build](CUDA.MD)

```sh
model=/absolute/path/to/supported-model-Q6_K.gguf

cat "$model" > /dev/null
CHESS_INFERENCE_BACKEND=cpu python benchmarks/dialogue_benchmark.py \
  inference/build/scp-infer "$model"

cat "$model" > /dev/null
CHESS_INFERENCE_BACKEND=cuda python benchmarks/dialogue_benchmark.py \
  inference/build/cuda/scp-infer "$model"
```

To sample GPU residency, start `nvidia-smi --query-gpu=memory.used,temperature.gpu --format=csv,noheader,nounits --loop-ms=250` in another terminal during the CUDA suite. This is whole-device memory and can include allocations from other processes.
