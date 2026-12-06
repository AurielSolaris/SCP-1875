# SCP-1875 dialogue and Granite CPU setup

Chess Ception supports IBM Granite 4.2 3B and Granite 4.0 Micro as local dialogue models. The C++20 runtime reads GGUF directly and runs on the CPU without an inference-library dependency. Chess starts and plays normally when the model or native library is missing. An [optional CUDA backend](CUDA.MD) offloads the packed matrix operations while the CPU retains the KV cache and attention.

## Model and build

Both supported GGUF files are separate downloads. Choose `granite-4.2-3b-Q6_K.gguf` for **Granite 4.2 3B**, or use the example below to download and verify **Granite 4.0 Micro Q6_K** at revision `55cded3`. IBM distributes both models under Apache 2.0. [Granite 4.2 3B files](https://huggingface.co/ibm-granite/granite-4.2-3b-GGUF) · [Granite 4.0 Micro files](https://huggingface.co/ibm-granite/granite-4.0-micro-GGUF/tree/55cded3)

Build on Linux with JDK 21, CMake 3.20 or newer, a C++20 compiler, pkg-config, the PCRE2 8-bit development library, and nlohmann-json. PCRE2 handles the tokenizer's Unicode splitting and nlohmann-json handles JSON. Install Python 3 to run the optional independent transformer reference test.

```sh
model_dir="$HOME/.cache/chess-ception/granite-micro"
mkdir -p "$model_dir"
curl -fL -o "$model_dir/granite-4.0-micro-Q6_K.gguf" \
  https://huggingface.co/ibm-granite/granite-4.0-micro-GGUF/resolve/55cded3/granite-4.0-micro-Q6_K.gguf
printf '%s  %s\n' \
  7c876ac7fbe717216aafe43b4c19a4aa6333f4e56986562edabe0bfa7c95a07d \
  "$model_dir/granite-4.0-micro-Q6_K.gguf" | sha256sum -c -

cmake -S inference -B inference/build -DCMAKE_BUILD_TYPE=Release
cmake --build inference/build --parallel
ctest --test-dir inference/build --output-on-failure

export CHESS_INFERENCE_MODEL="$model_dir/granite-4.0-micro-Q6_K.gguf"
./gradlew :desktop:run
```

Open **SCP dialogue**, select either GGUF, and click **Load model**. The app reopens the configured model on subsequent launches. A worker count of zero picks half the detected logical CPUs capped at four. The text field accepts 1–64 workers for manual tuning. In a game the commentary panel is below the board on the left. Automatic commentary starts enabled and responds to the opponent's own moves. When several moves arrive during an inference call, commentary resumes with the latest opponent move. Use **Auto** to mute it. The full conversation and editable system prompt are on the dialogue page. `./gradlew :desktop:run` discovers the native library built in `inference/build`. If you built it elsewhere or launched the desktop app outside Gradle, set `CHESS_INFERENCE_LIBRARY` to the absolute path of the shared library.

## Runtime and dialogue

- Loads little-endian GGUF v3, memory-maps the weights, and validates tensor bounds, dimensions, dtype, and Granite metadata. Q6_K uses the model's packed 256-weight blocks with signed group scales. The selected file also has F32 tensors. The scalar path is portable across supported little-endian POSIX builds. AVX2 is selected at runtime on supported x86 processors. [GGUF specification](https://github.com/ggml-org/ggml/blob/master/docs/gguf.md)
- Implements Granite's tokenizer with GPT-2 byte-level BPE, the checkpoint's chat markers and supported system/user/assistant template, RMS normalization, grouped-query causal attention, RoPE, SwiGLU, and GGUF model-specific multipliers. Prefill processes up to eight tokens per batch and reuses each dequantized weight row within the batch. Incremental generation uses packed Q6_K matrix-vector kernels and a reusable worker pool.
- Reserves generation tokens within a 32,768-token limit. Identical prompt prefixes reuse the session's FP32 key/value cache. The cache grows on demand and a reset invalidates its contents for reuse. If needed, oldest dialogue turns are dropped from the prompt. An oversized system prompt and latest message produce an error. At 32K the selected model's K/V storage alone is 5 GiB, before mapped weights and inference scratch buffers.
- JNI keeps the loaded model alive across generations and lets the app cancel, reset, or unload it. A session accepts one generation at a time. An in-flight call retains its own native reference during shutdown. The app does loading, generation, and persistence on background dispatchers.
- Version 1 events carry the current board and recent saved chess activity. Observed moves include UCI, SAN, moving piece, and captured piece when applicable. Rejected attempts carry the prior FEN, violation, review classification, and anomaly eligibility from the chess application. The reserved anomalous event is available for future rule sets. The app supplies versioned message context, and the model emits `dialogue`, `mood`, and `reaction`. Native grammar-constrained greedy decoding and Kotlin validation enforce the response shape. The application only displays the response as text.
- Conversation settings and player memory are local in `~/.chess-ception/dialogue.json`. Memory keeps eight recent turns per player, the number of older turns, and the most recent finished-game event seen during dialogue. It retains up to 24 recently updated profiles. Older turn text is discarded after eviction. **Clear conversation** removes the selected player's memory. Recent event buffering is in memory for the current app session.

## Verification

The native tests cover packed Q6_K scales and values against a higher-precision calculation, scalar and AVX2 output, worker recovery, and response syntax. The Python fixture constructs a tiny Granite GGUF and independently computes attention and logits. It verifies scalar, batched, and stepwise inference, invalid token IDs, context overflow, and truncated-model rejection.

The desktop tests verify saved event capture, review eligibility, player memory separation, handling of bad replies and incompatible memory files, and preservation of chess state when dialogue fails. The optional JNI test runs against the official Q6_K model and checks structured replies, repeated generations, concurrent-call rejection, cancellation, reset, and unload during generation.

```sh
CHESS_INFERENCE_LIBRARY="$PWD/inference/build/libchessception_inference.so" \
  CHESS_INFERENCE_TEST_MODEL="$CHESS_INFERENCE_MODEL" ./gradlew test
./gradlew build
```

To compare with IBM's tokenizer, download `tokenizer.json` and `chat_template.jinja` from the matching checkpoint repository into the same model directory. Install `tokenizers` and `jinja2` in a Python virtual environment and run the parity tool. Seven Unicode, whitespace, and special-token round trips and a multi-turn conversation matched the IBM reference for both models. Granite 4.2 uses its non-thinking chat format for dialogue.

```sh
python inference/tests/tokenizer_parity.py \
  --cli inference/build/scp-infer --model "$CHESS_INFERENCE_MODEL" --reference "$model_dir"
```

## CPU measurements

Single runs on an Intel Core Ultra 7 155H Linux host with 30 GiB RAM, using a release build. The model load timings include header parsing and mapping. Pages are read into memory on demand, so prefill includes weight access. Decode is the time for one cached next token.

| Backend | Workers | 8-token prefill | 32-token prefill | 64-token prefill | Decode after 32 tokens |
| --- | ---: | ---: | ---: | ---: | ---: |
| Scalar | 1 | 19.95 s | 60.32 s | — | 2.30 s |
| AVX2 | 1 | 3.29 s | 12.53 s | — | 0.64 s |
| AVX2 | 4 | 1.64 s | 6.29 s | 12.51 s | 0.30 s |
| AVX2 | 8 | 1.44 s | 5.36 s | 11.15 s | 0.44 s |

Model mapping took 64–111 ms. Peak RSS across the short-prompt runs was about 2.66 GiB. Four workers gave the best decode time among the tested counts. One JNI cancellation during early prefill returned in under 1 ms at the test timer's precision. Reproduce the throughput measurements with this command, varying the worker count and adding `scalar` to force the reference backend.

```sh
printf '[8,32,64]' | inference/build/scp-infer "$CHESS_INFERENCE_MODEL" benchmark 4
```

The tiny reference model completed 4,096, 8,192, 16,384, and 32,768 token prefill in 0.47, 1.65, 5.92, and 21.62 seconds at four workers. The 32K run fills the cache, leaving no room for a further token. These times exercise the context implementation. Real-model prefill at 4K–32K, peak memory at long contexts, CPU utilisation, and sustained cancellation latency require further profiling.

```sh
printf '[4096,8192,16384,32768]' | inference/build/scp-infer inference/build/test-granite.gguf benchmark 4
```

## Limits

Validated on Linux x86-64 with the two specified checkpoints. Broader Granite variants, Windows and macOS packaging, Granite tool templates, and physical hardware integration are outside the verified scope. The short context benchmarks do not establish the practicality of a 32K conversation on this host. Greedy generation can still misread position details or end a dialogue sentence early under the output budget. Chess state and results always come from the engine.
