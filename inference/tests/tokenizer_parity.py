"""Compare native token IDs with a checkpoint's official tokenizer and template."""

import argparse
import json
from pathlib import Path
import subprocess

from jinja2 import Environment
from tokenizers import Tokenizer


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cli", type=Path, required=True)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--reference", type=Path, required=True)
    args = parser.parse_args()
    tokenizer = Tokenizer.from_file(str(args.reference / "tokenizer.json"))

    def run(mode, data):
        return subprocess.check_output([args.cli, args.model, mode], input=data.encode()).decode()

    examples = [
        "The knight moved. Ελληνικά ♞\n",
        "I won't castle... 123456\r\n\t  ",
        " I'LL play 123456789 [INST]",
        "囲碁とチェス 👩🏽‍💻",
        " <|end_of_text|>\n",
        "def f(x):\n    return x + 2\n",
        " x" + " " * 500 + "y",
    ]
    for text in examples:
        tokens = json.loads(run("tokens", text))
        assert tokens == tokenizer.encode(text, add_special_tokens=False).ids, repr(text)
        assert run("detokenize", json.dumps(tokens)) == text, repr(text)

    messages = [
        {"role": "user", "content": "\n I played e4."},
        {"role": "assistant", "content": '{"dialogue":"A central pawn.","mood":"calm","reaction":"observation"}'},
        {"role": "user", "content": "What do you see?"},
    ]
    system = "You are SCP-1875."
    template_path = args.reference / "chat_template.jinja"
    source = template_path.read_text(encoding="utf-8") if template_path.is_file() else json.loads(
        (args.reference / "tokenizer_config.json").read_text(encoding="utf-8")
    )["chat_template"]
    template = Environment(trim_blocks=True, lstrip_blocks=True).from_string(source)
    rendered = template.render(
        messages=[{"role": "system", "content": system}] + messages,
        add_generation_prompt=True,
        enable_thinking=False,
    )
    context = {"version": 1, "system": system, "messages": messages}
    assert json.loads(run("chat-tokens", json.dumps(context))) == tokenizer.encode(
        rendered, add_special_tokens=False
    ).ids
    print("Tokenizer round trips and the official multi-turn chat template match.")


if __name__ == "__main__":
    main()
