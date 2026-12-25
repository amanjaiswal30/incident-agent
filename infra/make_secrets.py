#!/usr/bin/env python3
"""Adds a random value to .env for every production secret that is missing or still has its published default.

Existing values are kept, so running it again is safe. Nothing is printed except the names.
"""
import os
import re
import secrets
from pathlib import Path

ENV = Path(__file__).resolve().parents[1] / ".env"
NAMES = ["AGENT_API_TOKEN", "GATEWAY_TOKEN", "TOOLS_TOKEN", "APPROVER_TOKEN",
         "AGENT_DB_PASSWORD", "GATEWAY_DB_PASSWORD", "TOOLS_DB_PASSWORD", "LANGGRAPH_DB_PASSWORD"]
# The database keeps the password it was created with, so a new one would lock an existing installation out.
ONLY_FOR_A_NEW_DATABASE = "POSTGRES_PASSWORD"
PUBLISHED = {"", "local-demo", "demo", "agent", "gateway", "tools", "langgraph"}


def fill(text: str) -> tuple:
    """Returns the new file content and the names that were added."""
    current = dict(re.findall(r"^([A-Z_]+)=(.*)$", text, re.M))
    weak = [name for name in NAMES if current.get(name, "").strip() in PUBLISHED]
    for name in weak:
        text = re.sub(rf"^{name}=.*\n?", "", text, flags=re.M)
    if weak and text and not text.endswith("\n"):
        text += "\n"
    return text + "".join(f"{name}={secrets.token_hex(24)}\n" for name in weak), weak


def main() -> None:
    text, added = fill(ENV.read_text() if ENV.exists() else "")
    if added:
        ENV.touch(mode=0o600)
        os.chmod(ENV, 0o600)
        ENV.write_text(text)
    print("Added to .env: " + ", ".join(added) if added else "Every secret is set already.")
    if not re.search(rf"^{ONLY_FOR_A_NEW_DATABASE}=.", text, re.M):
        print(f"Set {ONLY_FOR_A_NEW_DATABASE} yourself. A new database takes any value you choose. An existing demo database "
              "still has 'demo'; docs/production.md shows how to change it.")


if __name__ == "__main__":
    main()
