"""The settings. They come from the files of agent-service, so both agents work under the same rules."""
import hashlib
import json
import os
import re
from dataclasses import dataclass, replace
from pathlib import Path

import yaml

from .model import Model

ROOT = Path(__file__).resolve().parents[2]
UNITS = {"ms": 0.001, "s": 1, "m": 60, "h": 3600, "d": 86400}
PUBLISHED = {"local-demo", "demo", "agent", "gateway", "tools", "langgraph"}

# Every setting there is. A name that isn't here is a typing mistake, and the service says so and stops.
KEYS = {
    "limits": ["max-tool-calls", "max-tokens", "max-duration", "local-max-duration", "max-result-length", "max-rejections",
               "extra-turns", "tool-retries"],
    "queue": ["workers", "max-waiting", "max-attempts", "lease", "poll", "shutdown-wait"],
    "permission": ["poll", "max-wait"], "follow-up": ["poll", "stable-for", "verify-for", "max-rounds"],
    "source-checks": ["every", "notify-after"], "checks": ["agent", "single-prompt", "script"],
    "system": ["description", "components", "restartable", "fault-types"],
    "daily-budget-usd": None, "repeat-after": None, "max-lessons": None, "retention": None, "evaluations-enabled": None,
    "gateway-timeout": None, "prices": None}


def seconds(text) -> float:
    """'2m' as 120."""
    number, unit = re.fullmatch(r"(\d+)([a-z]+)", str(text)).groups()
    return int(number) * UNITS[unit]


def env(name: str, default: str = "") -> str:
    """Docker Compose passes unset variables as empty text."""
    return os.environ.get(name, "").strip() or default


def check_names(agent: dict) -> None:
    unknown = [name for name in agent if name not in KEYS]
    for part, names in KEYS.items():
        if part not in agent:
            raise SystemExit(f"agent.yml: the setting {part} is missing")
        if names:
            unknown += [f"{part}.{name}" for name in agent[part] if name not in names]
            missing = [f"{part}.{name}" for name in names if name not in agent[part]]
            if missing and not unknown:
                raise SystemExit("agent.yml: missing " + ", ".join(missing))
    if unknown:
        raise SystemExit("agent.yml: unknown setting " + ", ".join(unknown))


@dataclass(frozen=True)
class Settings:
    agent: dict
    runbooks: dict
    teams: dict
    prompts: dict
    model: Model

    @staticmethod
    def load(model: Model | None = None) -> "Settings":
        config = Path(env("CONFIG_DIR", str(ROOT / "agent-service/config")))
        shared = Path(env("SHARED_CONFIG_DIR", str(ROOT / "config")))
        prompts = Path(env("PROMPTS_DIR", str(ROOT / "agent-service/src/main/resources/prompts")))

        def read(path):
            return yaml.safe_load(path.read_text())
        agent = read(config / "agent.yml")["agent"]
        if production():
            agent |= read(config / "agent-prod.yml")["agent"]
        check_names(agent)
        faults = [fault["name"] for fault in agent["system"]["fault-types"]]
        books = read(config / "runbooks.yml")["agent"]["runbooks"]
        for book in books:
            for cause in (cause for step in book["steps"] for cause in step.get("causes", [])):
                if cause not in faults:
                    raise SystemExit(f"Runbook {book['alert']} names the unknown cause {cause}")
        return Settings(agent=agent, runbooks={book["alert"]: book["steps"] for book in books}, teams=read(shared / "teams.yml")["paging"],
                        prompts={file.stem: file.read_text(encoding="utf-8") for file in prompts.iterdir()},
                        model=model or Model.from_env())

    def hiding(self, cause: str | None, unlisted: bool) -> "Settings":
        """The same settings with less help, for an evaluation that asks what the agent does with a cause nobody prepared it for.
        The runbook steps that cover the cause are left out. Unlisted also takes it off the list the model chooses from."""
        if not cause:
            return self
        books = {alert: [step for step in steps if cause not in step.get("causes", [])] for alert, steps in self.runbooks.items()}
        system = self.agent["system"]
        if unlisted:
            system = {**system, "fault-types": [fault for fault in system["fault-types"] if fault["name"] != cause]}
        return replace(self, runbooks={alert: steps for alert, steps in books.items() if steps}, agent={**self.agent, "system": system})

    @property
    def limits(self) -> dict:
        return self.agent["limits"]

    @property
    def max_seconds(self) -> float:
        return seconds(env("MAX_DURATION") or self.limits["local-max-duration" if self.model.local else "max-duration"])

    @property
    def fault_names(self) -> list:
        return [fault["name"] for fault in self.agent["system"]["fault-types"]]

    @property
    def version(self) -> str:
        """Stored with every run, so results from different prompts or settings can't be mixed up by accident."""
        parts = [self.prompts, self.limits, self.agent["checks"], self.agent["system"], self.runbooks]
        return "langgraph-" + hashlib.sha256(json.dumps(parts, sort_keys=True).encode()).hexdigest()[:8]

    def system_prompt(self, strategy: str, has_runbook: bool) -> str:
        """The texts are shared with agent-service. '%s' and '%d' mean the same in Java and in Python."""
        most = self.limits["max-tool-calls"]
        how = (self.prompts["conclude"] if strategy != "AGENT" else self.prompts["follow-runbook"] % most if has_runbook
               else self.prompts["investigate"] % (len(self.agent["checks"]["agent"]), most))
        faults = "\n".join(f"{fault['name']}: {fault['meaning']}" for fault in self.agent["system"]["fault-types"])
        return self.prompts["system"] % (self.agent["system"]["description"].strip(), how, faults)

    def diagnosis_form(self) -> dict:
        def quoted(values):
            return ", ".join(json.dumps(value) for value in values)
        return json.loads(self.prompts["diagnosis-form"] % (quoted(self.agent["system"]["components"]), quoted(self.fault_names)))

    def cost(self, tokens: dict):
        """In US dollars. None if the price isn't known, because a wrong price would be worse than none."""
        prices = self.model.prices
        if prices == "listed":
            row = next((p for p in self.agent["prices"] if p["model"] == self.model.name), None)
            numbers = row and [float(row[k]) for k in ("input", "cached-input", "cache-write", "output")]
        else:
            numbers = [float(n) for n in prices.split(",")] if prices else None
        if not numbers:
            return None
        fresh = max(0, tokens["input"] - tokens["cached"] - tokens["cache_write"])
        parts = (fresh, tokens["cached"], tokens["cache_write"], tokens["output"])
        return round(sum(price * count for price, count in zip(numbers, parts)) / 1_000_000, 8)


def production() -> bool:
    return env("SPRING_PROFILES_ACTIVE") == "prod"


def require_strong_secrets() -> None:
    """Refuses to start a production service with missing, short or published secrets."""
    weak = [name for name in ("AGENT_API_TOKEN", "DB_PASSWORD", "GATEWAY_TOKEN")
            if len(env(name)) < 16 or env(name) in PUBLISHED]
    if production() and weak:
        raise SystemExit("Production needs secrets of at least 16 characters. Set: " + ", ".join(weak))
