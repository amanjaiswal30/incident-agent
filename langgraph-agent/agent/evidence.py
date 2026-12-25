"""Checks a diagnosis in code, with the same rules as EvidenceCheck.java. A framework doesn't do this for you."""
from .gateway import is_unavailable

MIN_QUOTE = 6
STATUSES = ("DIAGNOSED", "NO_FAULT", "INSUFFICIENT_EVIDENCE")


def flat(text) -> str:
    return " ".join(str(text or "").split())


def problems(diagnosis: dict, results: dict, system: dict) -> list:
    """Everything that is wrong. Empty if the diagnosis can be accepted. `results` is {evidence ID: {tool, text}}."""
    status = diagnosis.get("status")
    if status not in STATUSES:
        return ["status is missing"]
    if status == "INSUFFICIENT_EVIDENCE":
        return []
    found = []
    evidence = diagnosis.get("evidence") or []
    if not evidence:
        found.append("at least one piece of evidence is required")
    for item in evidence:
        name, quote = item.get("id"), flat(item.get("quote"))
        result = results.get(name)
        if result is None:
            found.append(f"there is no result with ID {name}")
        elif result["tool"] == "search_knowledge":
            found.append(f"{name} is a runbook, which is advice and not evidence")
        elif is_unavailable(result["text"]):
            found.append(f"{name} is not evidence, because the source did not answer")
        elif len(quote) < MIN_QUOTE:
            found.append(f"the quote from {name} is too short")
        elif quote not in flat(result["text"]):
            found.append(f"the quote from {name} does not appear in that result")
    if status == "DIAGNOSED":
        if diagnosis.get("component") not in system["components"]:
            found.append("component must be one of the listed values")
        if diagnosis.get("faultType") not in [fault["name"] for fault in system["fault-types"]]:
            found.append("faultType must be one of the listed values")
    if diagnosis.get("proposedAction"):
        found += action_problems(diagnosis["proposedAction"], results, system)
    return found


def action_problems(action: dict, results: dict, system: dict) -> list:
    """The target of an action must have been seen in a result, so the model can't invent an offset."""
    def seen(text):
        return any(text in flat(result["text"]) for result in results.values())
    tool = action.get("tool")
    if tool == "skip_to_dlq":
        partition, offset = action.get("partition"), action.get("offset")
        if partition is None or offset is None:
            return ["skip_to_dlq needs partition and offset"]
        return [] if seen(f"partition={partition} offset={offset} ") else [f"no result shows partition={partition} offset={offset}"]
    if tool == "restart_service":
        return [] if action.get("service") in system["restartable"] else [
            "restart_service needs one of these services: " + ", ".join(system["restartable"])]
    if tool == "rollback_change":
        return [] if action.get("changeId") and seen(f"id={action['changeId']} ") else [
            "rollback_change needs a changeId from list_changes"]
    return [f"unknown action {tool}"]


def arguments(action: dict) -> dict:
    """Only the fields that belong to the action. The model may have filled in more."""
    fields = {"skip_to_dlq": ("partition", "offset"), "restart_service": ("service",), "rollback_change": ("changeId",)}
    return {name: action[name] for name in fields[action["tool"]]}


def team_to_page(diagnosis: dict, teams: dict):
    """Who should hear about it: the owner of the component, or the on-call team if there is no answer. Never the model's choice."""
    if not teams["enabled"] or diagnosis["status"] == "NO_FAULT":
        return None
    if diagnosis["status"] == "INSUFFICIENT_EVIDENCE":
        return teams["on-call"]
    owner = next((team["name"] for team in teams["teams"] if diagnosis["component"] in team["owns"]), None)
    if owner in (None, teams["on-call"]):
        return None  # The alert has reached the on-call team already.
    return owner if diagnosis.get("confidence") in teams["confidence"] else teams["on-call"]
