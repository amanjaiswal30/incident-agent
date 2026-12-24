#!/usr/bin/env python3
"""Prepares the free model in the Ollama that runs on your own machine. Run it once, and again after changing LOCAL_MODEL.

    python3 infra/ollama.py

It downloads the model and makes a variant with room for a whole investigation. Ollama's own default on most laptops is
4,096 tokens, and it silently drops the beginning of anything longer: the rules and the alert.
"""
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

URL = os.environ.get("OLLAMA_URL", "http://localhost:11434")
DEFAULT_MODEL = "qwen3.5:4b"
# The same rule as in ModelChoice.java.
CONTEXT, SUFFIX = 32768, "-32k"
INSTALL = """Ollama doesn't answer at {url}.

1. Install it from https://ollama.com/download (on a Mac also: brew install ollama)
2. Start it: open the app, or run: ollama serve
3. Run this script again.

To use a hosted model instead, set LLM_API_KEY in .env. You don't need Ollama then."""


def setting(name: str) -> str:
    """From the environment or .env, like Docker Compose."""
    if os.environ.get(name):
        return os.environ[name]
    file = Path(__file__).resolve().parents[1] / ".env"
    for line in file.read_text().splitlines() if file.exists() else []:
        key, found, value = line.partition("=")
        if found and key.strip() == name:
            return value.split(" #")[0].strip().strip("\"'")
    return ""


def variant(model: str) -> str:
    if model.endswith(SUFFIX):
        return model
    return (model if ":" in model else model + ":latest") + SUFFIX


def call(path: str, body: dict):
    """Yields each line of the answer. A download reports its progress this way."""
    request = urllib.request.Request(URL + path, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=600) as response:
        for line in response:
            part = json.loads(line)
            if "error" in part:
                raise RuntimeError(part["error"])
            yield part


def download(model: str) -> None:
    shown = None
    for part in call("/api/pull", {"model": model}):
        total = part.get("total")
        text = f"{100 * part.get('completed', 0) // total}% of {total / 1e9:.1f} GB" if total and total > 1e8 else ""
        if text and text != shown:
            print(f"\r  {text}   ", end="", flush=True)
            shown = text
    print("\r  done                 ")


def main() -> int:
    for name in ("LLM_API_KEY", "LLM_BASE_URL"):
        if setting(name):
            print(f"Note: {name} is set in .env, so the agent will not use this model. Remove that line to use it.\n")
    try:
        with urllib.request.urlopen(URL + "/api/tags", timeout=5) as response:
            installed = {model["name"] for model in json.load(response)["models"]}
    except OSError:
        print(INSTALL.format(url=URL))
        return 1
    target = variant(setting("LOCAL_MODEL") or DEFAULT_MODEL)
    base = target.removesuffix(SUFFIX)
    try:
        if base not in installed:
            print(f"Downloading {base}. This happens once.")
            download(base)
        abilities = next(call("/api/show", {"model": base})).get("capabilities", [])
        if "tools" not in abilities:
            print(f"{base} can't call tools, so the agent can't use it. Choose another model for LOCAL_MODEL.")
            return 1
        print(f"Preparing {target} with room for {CONTEXT:,} tokens")
        for _ in call("/api/create", {"model": target, "from": base, "parameters": {"num_ctx": CONTEXT}}):
            pass
    except urllib.error.HTTPError as error:
        print(f"Ollama refused: {error.read().decode(errors='replace')[:300]}")
        return 1
    except (OSError, RuntimeError) as error:
        print(f"Ollama failed: {error}")
        return 1
    print("Ready. Next: docker compose up -d --build")
    return 0


if __name__ == "__main__":
    sys.exit(main())
