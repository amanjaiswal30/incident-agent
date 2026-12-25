"""The settings. They come from the files of agent-service, so both agents work under the same rules."""
import json
import os
import re
from dataclasses import dataclass, field
from pathlib import Path
from urllib.parse import urlsplit

import yaml

ROOT = Path(__file__).resolve().parents[2]
UNITS = {"ms": 0.001, "s": 1, "m": 60, "h": 3600, "d": 86400}


def seconds(text) -> float:
    """'2m' as 120."""
    number, unit = re.fullmatch(r"(\d+)([a-z]+)", str(text)).groups()
    return int(number) * UNITS[unit]


def env(name: str, default: str = "") -> str:
    """Docker Compose passes unset variables as empty text."""
    return os.environ.get(name, "").strip() or default


@dataclass(frozen=True)
class Model:
    """Only providers with OpenAI's format. agent-service also speaks to Claude and Gemini directly."""
    name: str
    url: str
    key: str
    effort: str

    @staticmethod
    def from_env() -> "Model":
        key, url, name, provider = (env(n) for n in ("LLM_API_KEY", "LLM_BASE_URL", "LLM_MODEL", "LLM_PROVIDER"))
        if not key and not url:
            local = env("LOCAL_MODEL", "qwen3.5:4b")
            local = local if local.endswith("-32k") else (local if ":" in local else local + ":latest") + "-32k"
            return Model(local, env("LOCAL_LLM_URL", "http://host.docker.internal:11434/v1"), "not-needed",
                         env("LLM_REASONING_EFFORT", "none"))
        if not url:
            is_openai = provider.lower() == "openai" or not provider and re.match(r"sk-(?!ant-|or-)", key)
            if not is_openai:
                raise SystemExit("langgraph-agent knows only OpenAI by its key. For another provider with OpenAI's format, "
                                 "set LLM_BASE_URL and LLM_MODEL in .env")
            url, name = "https://api.openai.com/v1", name or "gpt-6-luna"
        if not name:
            raise SystemExit("Set LLM_MODEL in .env")
        # These models accept tools on this API only with reasoning off.
        return Model(name, url, key or "not-needed", env("LLM_REASONING_EFFORT", "none" if name.startswith("gpt-6") else ""))

    @property
    def host(self) -> str:
        return (urlsplit(self.url).hostname or "unknown").lower()

    @property
    def outside(self) -> bool:
        """Anything unclear counts as outside. A name without a dot is a container of this project."""
        inside = self.host in ("localhost", "127.0.0.1", "::1", "host.docker.internal")
        return self.host == "unknown" or not inside and ("." in self.host or ":" in self.host)


@dataclass(frozen=True)
class Settings:
    agent: dict
    runbooks: dict
    teams: dict
    prompts: dict
    model: Model
    gateway_url: str = field(default_factory=lambda: env("GATEWAY_URL", "http://localhost:8084"))
    gateway_token: str = field(default_factory=lambda: env("GATEWAY_TOKEN"))
    data: Path = field(default_factory=lambda: Path(env("DATA_DIR", "/tmp/langgraph-agent")))

    @staticmethod
    def load(model: Model | None = None) -> "Settings":
        config = Path(env("CONFIG_DIR", str(ROOT / "agent-service/config")))
        shared = Path(env("SHARED_CONFIG_DIR", str(ROOT / "config")))
        prompts = Path(env("PROMPTS_DIR", str(ROOT / "agent-service/src/main/resources/prompts")))

        def read(path):
            return yaml.safe_load(path.read_text())
        return Settings(
            agent=read(config / "agent.yml")["agent"],
            runbooks={book["alert"]: book["steps"] for book in read(config / "runbooks.yml")["agent"]["runbooks"]},
            teams=read(shared / "teams.yml")["paging"],
            prompts={file.stem: file.read_text(encoding="utf-8") for file in prompts.iterdir()},
            model=model or Model.from_env())

    @property
    def limits(self) -> dict:
        return self.agent["limits"]

    @property
    def max_seconds(self) -> float:
        local = self.model.key == "not-needed" and not self.model.outside
        return seconds(env("MAX_DURATION") or self.limits["local-max-duration" if local else "max-duration"])

    @property
    def fault_names(self) -> list:
        return [fault["name"] for fault in self.agent["system"]["fault-types"]]

    def system_prompt(self, has_runbook: bool) -> str:
        """The texts are shared with agent-service. '%s' and '%d' mean the same in Java and in Python."""
        most = self.limits["max-tool-calls"]
        how = (self.prompts["follow-runbook"] % most if has_runbook
               else self.prompts["investigate"] % (len(self.agent["checks"]["agent"]), most))
        faults = "\n".join(f"{fault['name']}: {fault['meaning']}" for fault in self.agent["system"]["fault-types"])
        return self.prompts["system"] % (self.agent["system"]["description"].strip(), how, faults)

    def diagnosis_form(self) -> dict:
        def quoted(values):
            return ", ".join(json.dumps(value) for value in values)
        return json.loads(self.prompts["diagnosis-form"] % (quoted(self.agent["system"]["components"]), quoted(self.fault_names)))

    def cost(self, tokens: dict):
        """In US dollars. None if the price isn't known, because a wrong price would be worse than none."""
        numbers = [float(n) for n in env("LLM_PRICES").split(",")] if env("LLM_PRICES") else None
        if not numbers and self.model.key == "not-needed":
            numbers = [0, 0, 0, 0]
        if not numbers:
            row = next((p for p in self.agent["prices"] if p["model"] == self.model.name), None)
            numbers = row and [float(row[k]) for k in ("input", "cached-input", "cache-write", "output")]
        if not numbers:
            return None
        fresh = max(0, tokens["input"] - tokens["cached"] - tokens["cache_write"])
        parts = (fresh, tokens["cached"], tokens["cache_write"], tokens["output"])
        return round(sum(price * count for price, count in zip(numbers, parts)) / 1_000_000, 8)
