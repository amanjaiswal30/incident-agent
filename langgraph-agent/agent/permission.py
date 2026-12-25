"""Asks a person before an investigation uses a model outside this machine, because everything it reads is then sent there."""
from .gateway import is_unavailable

YES, NO, NOT_YET = "YES", "NO", "NOT_YET"


def check(gateway, model, run_id: str) -> tuple:
    """Asks once; the gateway returns the same request each time, with its current state. The request names the model and its address,
    so a permission is worth nothing after a change to another model."""
    if not model.outside:
        return YES, ""
    text, error = gateway.call("use_outside_model", {"destination": model.host, "model": model.name}, run_id)
    state = text.split(" ")[0]
    if is_unavailable(text) or not error and state in ("PENDING_APPROVAL", "ALREADY_APPROVED"):
        return NOT_YET, ""  # The gateway may be restarting. No answer is never a yes.
    if not error and state == "ALREADY_EXECUTED":
        return YES, ""
    return NO, {"ALREADY_REJECTED": f"A person declined to use {model.host}", "ALREADY_EXPIRED": "Nobody gave permission in time"}.get(state, text)
