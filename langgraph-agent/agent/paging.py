"""Which team should hear about an incident. The team comes from config/teams.yml and never from the model, so text in a log
can't redirect a page."""
import json
import time


class Paging:
    def __init__(self, teams: dict, gateway):
        self.teams, self.gateway = teams, gateway

    @property
    def on_call(self) -> str:
        return self.teams["on-call"]

    def decide(self, diagnosis: dict) -> tuple:
        """The team and the reason. The team is None if nobody needs a page."""
        if not self.teams["enabled"] or diagnosis["status"] == "NO_FAULT":
            return None, ""
        if diagnosis["status"] == "INSUFFICIENT_EVIDENCE":
            return self.on_call, "The agent could not find the cause."
        component = diagnosis.get("component")
        owner = next((team["name"] for team in self.teams["teams"] if component in team["owns"]), None)
        if owner in (None, self.on_call):
            return None, ""  # The alert has reached the on-call team already.
        if diagnosis.get("confidence") not in self.teams["confidence"]:
            return self.on_call, f"The cause may be in {component}, but the agent is not sure enough to page {owner}."
        return owner, f"Your team owns {component}."

    def send(self, incident: str, alert: dict, diagnosis: dict, team: str, reason: str) -> tuple:
        """`incident` is the first round, so that every round together pages a team only once. Returns what the step should show."""
        if not self.teams["enabled"]:
            return "", "Paging is off", 0
        args, started = message(incident, alert, diagnosis, team, reason), time.monotonic()
        text, error = self.gateway.call("page_team", args, incident)
        return json.dumps(args), f"ERROR: {text}" if error else text, int((time.monotonic() - started) * 1000)

    def tell_on_call(self, notice: str, title: str, text: str) -> bool:
        """A message about the agent itself. False if it should be tried again."""
        if not self.teams["enabled"]:
            return True  # The web page and the metric still show it.
        _text, error = self.gateway.call("page_team", {"message": text, "team": self.on_call, "title": title}, notice)
        return not error


def message(incident: str, alert: dict, diagnosis: dict, team: str, reason: str) -> dict:
    """Written by code from the checked diagnosis. The quotes went through the gateway's redaction."""
    found = diagnosis["status"] == "DIAGNOSED"
    lines, summary = [reason], (alert.get("annotations") or {}).get("summary")
    if summary:
        lines.append(f"Alert: {summary}")
    if diagnosis.get("summary"):
        lines.append(("Cause: " if found else "Result: ") + diagnosis["summary"])
    if found and diagnosis.get("evidence"):
        lines += ["Evidence:", *("- " + item["quote"] for item in diagnosis["evidence"][:3])]
    if diagnosis.get("notChecked"):
        lines.append("DEGRADED investigation. Could not check, no answer: " + ", ".join(diagnosis["notChecked"]))
    lines += [f"Confidence: {diagnosis.get('confidence') if found else 'none'}", f"Incident: {incident}"]
    title = alert["labels"].get("alertname", "Alert") + ": " + (
        f"{diagnosis.get('faultType')} in {diagnosis.get('component')}" if found else "needs a person")
    return {"message": "\n".join(lines), "team": team, "title": title}
