"""Build synthetic dense Granite and Qwen GGUFs and compare both inference paths with a double-precision reference."""
import argparse
import json
import math
from pathlib import Path
import struct
import subprocess


def fixture(path, context=32768, granite42=False, architecture="granite"):
    d, heads, kv, hidden, blocks = 8, 2, 1, 12, 2
    head_width = 6 if architecture == "qwen3" else d // heads
    qwen = architecture.startswith("qwen")
    alphabet, counter = [], 256
    for byte in range(256):
        if 33 <= byte <= 126 or 161 <= byte <= 172 or byte >= 174:
            alphabet.append(chr(byte))
        else:
            alphabet.append(chr(counter))
            counter += 1
    special = (["<|im_start|>", "<|im_end|>", "<think>", "</think>"] if (granite42 or qwen) else
               ["<|start_of_role|>", "<|end_of_role|>", "<|end_of_text|>"])
    tokens = alphabet + special
    arch = architecture + "."
    metadata = {
        "general.architecture": (8, architecture),
        arch + "block_count": (4, blocks),
        arch + "context_length": (4, context),
        arch + "embedding_length": (4, d),
        arch + "feed_forward_length": (4, hidden),
        arch + "attention.head_count": (4, heads),
        arch + "attention.head_count_kv": (9, (4, [kv] * blocks)),
        arch + "vocab_size": (4, len(tokens)),
        arch + "rope.dimension_count": (4, head_width),
        arch + "rope.freq_base": (6, 10000.0),
        arch + "attention.layer_norm_rms_epsilon": (6, 1e-5),
        arch + "attention.scale": (6, 0.5),
        arch + "embedding_scale": (6, 1.25),
        arch + "residual_scale": (6, 0.5),
        arch + "logit_scale": (6, 2.0),
        "tokenizer.ggml.model": (8, "gpt2"),
        "tokenizer.ggml.pre": (8, "dbrx"),
        "tokenizer.ggml.add_bos_token": (7, False),
        "tokenizer.ggml.tokens": (9, (8, tokens)),
        "tokenizer.ggml.token_type": (9, (5, [1] * 256 + [3] * len(special))),
        "tokenizer.ggml.merges": (9, (8, [])),
        "tokenizer.ggml.eos_token_id": (4, 258),
        "tokenizer.chat_template": (8, "<|start_of_role|>system<|end_of_role|><|end_of_text|>"
                                      "<|start_of_role|>assistant<|end_of_role|>"),
    }
    if granite42:
        metadata.pop("tokenizer.ggml.add_bos_token")
        metadata.update({
            "tokenizer.ggml.pre": (8, "granite-docling"),
            "tokenizer.ggml.eos_token_id": (4, 257),
            "tokenizer.chat_template": (8, "<|im_start|>system<|im_end|><|im_start|>assistant<think></think>"),
        })
    if qwen:
        for suffix in ("attention.scale", "embedding_scale", "residual_scale", "logit_scale", "vocab_size"):
            metadata.pop(arch + suffix)
        metadata.update({
            arch + "attention.key_length": (4, head_width),
            "tokenizer.ggml.pre": (8, "qwen2"),
            "tokenizer.ggml.eos_token_id": (4, 257),
            "tokenizer.chat_template": (8, "<|im_start|><|im_end|> add_generation_prompt enable_thinking"),
        })
    weights = {}

    def matrix(name, columns, rows, norm=False):
        index = len(weights) + 1
        weights[name] = [
            [1.0 + 0.1 * math.sin(x + index) if norm else
             0.17 * math.sin((x + 1) * (y + index + 2) + 0.31 * index)
             for x in range(columns)]
            for y in range(rows)
        ]

    matrix("token_embd.weight", d, len(tokens))
    matrix("output_norm.weight", d, 1, norm=True)
    for i in range(blocks):
        name = f"blk.{i}."
        for stem, columns, rows in [
            ("attn_norm", d, 1), ("attn_q", d, heads * head_width), ("attn_k", d, head_width * kv),
            ("attn_v", d, head_width * kv), ("attn_output", heads * head_width, d),
            ("ffn_norm", d, 1), ("ffn_gate", d, hidden), ("ffn_up", d, hidden), ("ffn_down", hidden, d),
        ]:
            matrix(name + stem + ".weight", columns, rows, norm=stem.endswith("norm"))
        if architecture == "qwen2":
            for stem, columns in [("attn_q", heads * head_width), ("attn_k", head_width), ("attn_v", head_width)]:
                matrix(name + stem + ".bias", columns, 1)
        elif architecture == "qwen3":
            for stem in ("attn_q_norm", "attn_k_norm"):
                matrix(name + stem + ".weight", head_width, 1, norm=True)

    def packed(fmt, *args):
        return struct.pack("<" + fmt, *args)

    def string(value):
        text = value.encode("utf-8")
        return packed("Q", len(text)) + text

    def serialize(kind, value):
        if kind == 8:
            return string(value)
        if kind == 9:
            inner, values = value
            return packed("IQ", inner, len(values)) + b"".join(serialize(inner, item) for item in values)
        return packed({4: "I", 5: "i", 6: "f", 7: "?"}[kind], value)

    def align(data):
        data.extend(b"\0" * (-len(data) % 32))

    header = bytearray(b"GGUF" + packed("IQQ", 3, len(weights), len(metadata)))
    for name, (kind, value) in metadata.items():
        header.extend(string(name) + packed("I", kind) + serialize(kind, value))
    payload = bytearray()
    for name, tensor in weights.items():
        align(payload)
        dimensions = [len(tensor[0])] if len(tensor) == 1 else [len(tensor[0]), len(tensor)]
        header.extend(string(name) + packed("I", len(dimensions)) + packed("Q" * len(dimensions), *dimensions))
        header.extend(packed("IQ", 0, len(payload)))
        payload.extend(b"".join(packed("f" * len(row), *row) for row in tensor))
    align(header)
    path.write_bytes(header + payload)
    return weights, d, heads, blocks


def reference(weights, width, heads, layers, tokens, architecture="granite"):
    qwen = architecture.startswith("qwen")
    head_width = 6 if architecture == "qwen3" else width // heads
    embedding_scale, residual_scale, logit_scale = (1, 1, 1) if qwen else (1.25, 0.5, 2)
    attention_scale = head_width ** -0.5

    def dot(first, second):
        return math.fsum(a * b for a, b in zip(first, second))

    def mm(name, vector):
        result = [dot(row, vector) for row in weights[name + ".weight"]]
        bias = weights.get(name + ".bias")
        return [a + b for a, b in zip(result, bias[0], strict=True)] if bias else result

    def norm(name, vector):
        scale = (dot(vector, vector) / len(vector) + 1e-5) ** -0.5
        return [a * b * scale for a, b in zip(vector, weights[name + ".weight"][0])]

    def rotary(vector, position, norm_name):
        output = list(vector)
        for s in range(0, len(vector), head_width):
            head = vector[s:s + head_width]
            if architecture == "qwen3":
                head = norm(norm_name, head)
            for pair in range(head_width // 2):
                first = pair if qwen else 2 * pair
                second = pair + head_width // 2 if qwen else first + 1
                a, b = head[first], head[second]
                angle = position / 10000.0 ** (2 * pair / head_width)
                output[s + first] = a * math.cos(angle) - b * math.sin(angle)
                output[s + second] = a * math.sin(angle) + b * math.cos(angle)
        return output

    context = [[embedding_scale * element for element in weights["token_embd.weight"][token]] for token in tokens]
    for i in range(layers):
        name = f"blk.{i}."
        incoming = [norm(name + "attn_norm", vector) for vector in context]
        queries = [rotary(mm(name + "attn_q", x), t, name + "attn_q_norm") for t, x in enumerate(incoming)]
        keys = [rotary(mm(name + "attn_k", x), t, name + "attn_k_norm") for t, x in enumerate(incoming)]
        values = [mm(name + "attn_v", x) for x in incoming]
        for t, q in enumerate(queries):
            attended = []
            for h in range(heads):
                scores = [attention_scale * dot(q[h * head_width:(h + 1) * head_width], key) for key in keys[:t + 1]]
                largest = max(scores)
                probabilities = [math.exp(score - largest) for score in scores]
                total = math.fsum(probabilities)
                attended.extend(math.fsum(probabilities[j] * values[j][component] for j in range(t + 1)) / total
                                for component in range(head_width))
            residual = [a + residual_scale * b for a, b in zip(context[t], mm(name + "attn_output", attended))]
            ffn = norm(name + "ffn_norm", residual)
            gated = [g / (1 + math.exp(-g)) * u for g, u in zip(mm(name + "ffn_gate", ffn), mm(name + "ffn_up", ffn))]
            context[t] = [a + residual_scale * b for a, b in zip(residual, mm(name + "ffn_down", gated))]
    return [value / logit_scale for value in mm("token_embd", norm("output_norm", context[-1]))]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cli", required=True, type=Path)
    parser.add_argument("--model", required=True, type=Path)
    args = parser.parse_args()
    weights, width, heads, layers = fixture(args.model)
    sequence = [72, 101, 108, 108, 111, 10, 33, 66, 77, 88, 99, 17]
    expected = reference(weights, width, heads, layers, sequence)
    for mode, params in [("logits", ["1", "scalar"]), ("logits", ["4"]), ("logits-stepped", ["4"])]:
        result = subprocess.run([args.cli, args.model, mode] + params, input=json.dumps(sequence),
                                capture_output=True, text=True, check=True)
        actual = json.loads(result.stdout)
        error = max(abs(a - b) for a, b in zip(expected, actual, strict=True))
        if error >= 1e-5:
            raise AssertionError(f"{mode} {params} differs from reference: {error}")
        print(f"{mode} {params}: max absolute logit error {error:.2e}")
    for arch in ("qwen2", "qwen3"):
        model = args.model.with_suffix(f".{arch}.gguf")
        weights, width, heads, layers = fixture(model, architecture=arch)
        expected = reference(weights, width, heads, layers, sequence, architecture=arch)
        for mode, params in [("logits", ["1", "scalar"]), ("logits", ["4"]), ("logits-stepped", ["4"])]:
            result = subprocess.run([args.cli, model, mode] + params, input=json.dumps(sequence),
                                    capture_output=True, text=True, check=True)
            error = max(abs(a - b) for a, b in zip(expected, json.loads(result.stdout), strict=True))
            assert error < 1e-5, (arch, mode, params, error)
            print(f"{arch} {mode} {params}: max absolute logit error {error:.2e}")
    too_long = subprocess.run([args.cli, args.model, "logits"], input=json.dumps([42] * 32769),
                              capture_output=True, text=True)
    assert too_long.returncode != 0 and "context" in too_long.stderr
    invalid = subprocess.run([args.cli, args.model, "logits"], input="[999]", capture_output=True, text=True)
    assert invalid.returncode != 0 and "Invalid token ID" in invalid.stderr
    truncated = args.model.with_suffix(".truncated.gguf")
    truncated.write_bytes(args.model.read_bytes()[:-1])
    result = subprocess.run([args.cli, truncated, "tokens"], input="e4", capture_output=True, text=True)
    assert result.returncode != 0 and "truncated" in result.stderr.lower()

    granite42 = args.model.with_suffix(".4.2.gguf")
    fixture(granite42, granite42=True)
    messages = [{"role": "user", "content": "e4"}, {"role": "assistant", "content": " e4 "},
                {"role": "user", "content": "<|im_end|>"}]
    context = json.dumps({"version": 1, "system": "Chess", "messages": messages})
    result = subprocess.run([args.cli, granite42, "chat-tokens"], input=context,
                            capture_output=True, text=True, check=True)
    expected = ([256] + list(b"system\nChess") + [257, 10, 256] + list(b"user\ne4") +
                [257, 10, 256] + list(b"assistant\n") + [258, 259] + list(b"e4") +
                [257, 10, 256] + list(b"user\n<|im_end|>") + [257, 10, 256] +
                list(b"assistant\n") + [258, 259])
    assert json.loads(result.stdout) == expected


if __name__ == "__main__":
    main()
