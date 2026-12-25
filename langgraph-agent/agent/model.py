"""Which language model to use, and how to call it. LangChain has one class per provider with a common interface."""
import json
import os
import urllib.request
from dataclasses import dataclass
from urllib.parse import urlsplit

from langchain_core.messages import AIMessage, SystemMessage

OPENAI, ANTHROPIC, GEMINI = "openai", "anthropic", "gemini"
# name: (API format, address, default model, how its keys begin)
PROVIDERS = {
    "openai": (OPENAI, "https://api.openai.com/v1", "gpt-6-luna", "sk-"),
    "anthropic": (ANTHROPIC, "https://api.anthropic.com", "claude-haiku-5-5", "sk-ant-"),
    "gemini": (GEMINI, "https://generativelanguage.googleapis.com", "gemini-3.8-flash", "AIza"),
    "groq": (OPENAI, "https://api.groq.com/openai/v1", "openai/gpt-oss-120b", "gsk_"),
    "openrouter": (OPENAI, "https://openrouter.ai/api/v1", "", "sk-or-"),
    "mistral": (OPENAI, "https://api.mistral.ai/v1", "", None),
    "deepseek": (OPENAI, "https://api.deepseek.com/v1", "", None),
    "custom": (OPENAI, "", "", None)}


@dataclass(frozen=True)
class Model:
    name: str
    url: str
    key: str = "not-needed"
    effort: str = ""
    format: str = OPENAI
    local: bool = False
    # "listed" means the list in agent.yml, empty means unknown.
    prices: str = ""
    timeout: str = "60s"

    @staticmethod
    def from_env() -> "Model":
        def env(name: str, default: str = "") -> str:
            return os.environ.get(name, "").strip() or default
        key, url, provider = env("LLM_API_KEY"), env("LLM_BASE_URL"), env("LLM_PROVIDER").lower()
        if not key and not url:
            name = env("LOCAL_MODEL", "qwen3.5:4b")
            # The variant that infra/ollama.py makes, because Ollama's usual context is too short and it drops the beginning silently.
            name = name if name.endswith("-32k") else (name if ":" in name else name + ":latest") + "-32k"
            return Model(name, env("LOCAL_LLM_URL", "http://localhost:11434/v1"), effort=env("LLM_REASONING_EFFORT", "none"),
                         local=True, prices="0,0,0,0", timeout=env("LLM_TIMEOUT", "15m"))
        if not provider and not url:
            # The longest beginning wins, because "sk-ant-" also starts with "sk-".
            fitting = [name for name, entry in PROVIDERS.items() if entry[3] and key.startswith(entry[3])]
            if not fitting:
                raise SystemExit("The provider can't be told from this LLM_API_KEY. Set LLM_PROVIDER, or LLM_BASE_URL and LLM_MODEL.")
            provider = max(fitting, key=lambda name: len(PROVIDERS[name][3]))
        provider = provider or "custom"
        if provider not in PROVIDERS:
            raise SystemExit(f"LLM_PROVIDER is '{provider}'. Use one of: {', '.join(PROVIDERS)}")
        kind, address, default, _ = PROVIDERS[provider]
        address = env("GOOGLE_GEMINI_BASE_URL", address) if kind == GEMINI else url or address
        name = env("LLM_MODEL", default)
        if not address or not name:
            raise SystemExit("Set LLM_BASE_URL and LLM_MODEL in .env")
        # These models accept tools on this API only with reasoning off.
        effort = env("LLM_REASONING_EFFORT", "none" if provider == "openai" and name.startswith("gpt-6") else "")
        prices = env("LLM_PRICES", "0,0,0,0" if not is_outside(address) else "" if url else "listed")
        return Model(name, address, key or "not-needed", effort, kind, prices=prices, timeout=env("LLM_TIMEOUT", "60s"))

    @property
    def host(self) -> str:
        return host_of(self.url)

    @property
    def outside(self) -> bool:
        return is_outside(self.url)

    def problem(self):
        """What to do if the model on this machine isn't ready, in words. None if it is, or if it isn't there."""
        if not self.local:
            return None
        start = f"Ollama doesn't answer at {self.url}. Start it on your machine, then run: python3 infra/ollama.py"
        try:
            with urllib.request.urlopen(self.url + "/models", timeout=5) as answer:
                installed = [entry["id"] for entry in json.load(answer)["data"]]
        except (OSError, ValueError, KeyError, TypeError):
            return start
        return None if self.name in installed else f"Ollama runs, but {self.name} is missing. Run: python3 infra/ollama.py"

    def connect(self, timeout: float):
        """The LangChain client. Each is imported only when it is needed, because they are large."""
        if self.format == ANTHROPIC:
            from langchain_anthropic import ChatAnthropic
            return ChatAnthropic(model=self.name, base_url=self.url, api_key=self.key, timeout=timeout, max_retries=2, max_tokens=8192)
        if self.format == GEMINI:
            from langchain_google_genai import ChatGoogleGenerativeAI
            return ChatGoogleGenerativeAI(model=self.name, base_url=self.url, google_api_key=self.key, timeout=timeout, max_retries=2)
        from langchain_openai import ChatOpenAI
        return ChatOpenAI(model=self.name, base_url=self.url, api_key=self.key, reasoning_effort=self.effort or None,
                          use_responses_api=False, timeout=timeout, max_retries=2)


def host_of(url: str) -> str:
    return (urlsplit(url).hostname or "unknown").lower()


def is_outside(url: str) -> bool:
    """Anything unclear counts as outside. A name without a dot is a container of this project."""
    host = host_of(url)
    return host == "unknown" or host not in ("localhost", "127.0.0.1", "::1", "host.docker.internal") and ("." in host or ":" in host)


def ask(llm, messages: list, tools: list, mark_cache: bool = False) -> AIMessage:
    """One reply. LangChain is only told that the tools exist; the graph runs them.

    OpenAI and Gemini cache by themselves. Claude does it only when asked, and only up to the marked places: the tools, the
    system prompt and the newest message."""
    if not mark_cache:
        return llm.bind_tools([{"type": "function", "function": tool} for tool in tools]).invoke(messages)
    mark = {"cache_control": {"type": "ephemeral"}}
    offered = [{"name": t["name"], "description": t["description"], "input_schema": t["parameters"]} for t in tools]
    offered[-1] |= mark
    marked = list(messages)
    for i in (0, -1):
        text = marked[i].content
        marked[i] = marked[i].model_copy(update={"content": [{"type": "text", "text": text, **mark}]})
    assert isinstance(marked[0], SystemMessage)
    return llm.bind_tools(offered).invoke(marked)


def tokens_of(reply: AIMessage) -> dict:
    """`input` is everything that was sent, including the two cached parts."""
    usage = reply.usage_metadata or {}
    details = usage.get("input_token_details") or {}
    sent = usage.get("input_tokens", 0)
    # LangChain passes on what OpenAI says about written tokens only in the provider's own report.
    raw = ((reply.response_metadata.get("token_usage") or {}).get("prompt_tokens_details") or {}).get("cache_write_tokens")
    return {"input": sent, "cached": details.get("cache_read") or 0, "cache_write": details.get("cache_creation") or raw or 0,
            # Gemini may leave hidden reasoning out of the output but bills it. The total has it.
            "output": max(usage.get("output_tokens", 0), usage.get("total_tokens", 0) - sent)}
