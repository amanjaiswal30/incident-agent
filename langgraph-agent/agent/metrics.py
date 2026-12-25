"""Numbers for Prometheus, with the names that agent-service uses."""
from prometheus_client import Counter, Gauge, Histogram

FINISHED = Counter("investigation_finished", "Investigations that ended", ["strategy", "status"])
DURATION = Histogram("investigation_duration_seconds", "From the start of the work to the end", ["strategy", "status"])
STEP = Histogram("investigation_step_seconds", "Model and tool calls", ["kind", "name"])
TOKENS = Counter("investigation_tokens", "Tokens sent and received", ["type"])
COST = Counter("investigation_cost_usd", "What the model calls cost")
DEGRADED = Counter("investigation_degraded", "Investigations with a source that didn't answer")
WAITING = Gauge("investigation_waiting", "Investigations that haven't started")
SOURCE_UP = Gauge("source_up", "1 if the source answers", ["source"])
