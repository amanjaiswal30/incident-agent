#!/usr/bin/env python3
"""Checks runbook steps, further rounds and paging on the live system. Needs the stack with infra/compose.fake-model.yml."""
import json
import os
import sys
import uuid

import run
import stack
from catalog import BY_NAME

TOKEN = {"X-Approver-Token": os.environ.get("APPROVER_TOKEN", "local-demo")}
RUNS = f"{stack.AGENT}/api/investigations"


def approvals(incident: str, tool: str) -> list:
    return [a for a in stack.request("GET", f"{stack.GATEWAY}/api/approvals")
            if a["investigationId"] == incident and a["tool"] == tool]


def steps(run_id: str) -> list:
    return stack.request("GET", f"{RUNS}/{run_id}/steps")


def new_run(before: set, what: str) -> dict:
    return stack.wait_for(what, lambda: next((r for r in stack.request("GET", RUNS)
                                              if r["id"] not in before and r["finishedAt"]), None), 420)


def known_ids() -> set:
    return {r["id"] for r in stack.request("GET", RUNS)}


def check_owner_is_paged() -> dict:
    before = known_ids()
    BY_NAME["dependency_timeout"].inject()
    found = new_run(before, "the alert about slow payments")
    assert found["status"] == "DIAGNOSED" and found["diagnosis"]["component"] == "payments", found
    assert [s["kind"] for s in steps(found["id"])][0] == "SOURCE_CHECK" and found["degraded"] is None, steps(found["id"])[0]
    assert found["evaluation"] is False, "a live incident must not count as an evaluation"
    assert steps(found["id"])[1]["kind"] in ("RUNBOOK", "KNOWN_INCIDENTS"), steps(found["id"])[1]
    page = approvals(found["id"], "page_team")
    assert len(page) == 1 and page[0]["status"] == "PENDING", page
    args = json.loads(page[0]["args"])
    assert args["team"] == "payments-team" and "did not answer within" in args["message"], args
    print("ok: the runbook led to the cause, and paging its owner waits for a person")
    done = stack.request("POST", f"{stack.GATEWAY}/api/approvals/{page[0]['id']}/approve", {"person": "test"}, TOKEN)
    assert done["status"] == "EXECUTED" and "inbox of payments-team" in done["result"], done
    print("ok: after the approval the page is delivered")
    return found


def check_next_round(first: dict) -> None:
    """Pretends that a fix was approved long ago. The alert still fires, so the agent must try again."""
    tried = {"tool": "restart_service", "service": "order-api"}
    stack.sql(f"""UPDATE investigation SET follow_up = 'VERIFYING', follow_up_at = now() - interval '1 hour',
                  diagnosis = diagnosis || '{json.dumps({"proposedAction": tried})}' WHERE id = '{first["id"]}'""")
    second = stack.wait_for("the second round", lambda: next((r for r in stack.request("GET", RUNS)
                            if r["incident"] == first["id"] and r["round"] == 2 and r["finishedAt"]), None), 120)
    assert stack.request("GET", f"{RUNS}/{first['id']}")["followUp"] == "NOT_RESOLVED"
    told = [s["response"] for s in steps(second["id"]) if s["kind"] == "EARLIER_ROUNDS"]
    assert told and "restart_service" in told[0], steps(second["id"])
    print("ok: a fix that didn't help starts a second round that knows what was tried")
    assert len(approvals(first["id"], "page_team")) == 1, "one incident must page a team once"
    print("ok: the second round doesn't page the same team again")

    stack.sql(f"""UPDATE investigation SET follow_up = 'VERIFYING', follow_up_at = now() - interval '1 hour', round = 3,
                  diagnosis = diagnosis || '{json.dumps({"proposedAction": tried})}' WHERE id = '{second["id"]}'""")
    stack.wait_for("the last round to end", lambda: stack.request("GET", f"{RUNS}/{second['id']}")["followUp"] == "NOT_RESOLVED", 60)
    teams = stack.wait_for("the page to the on-call team", lambda: {json.loads(a["args"])["team"]: a["status"]
                           for a in approvals(first["id"], "page_team") if "orders-team" in a["args"]}, 60)
    assert teams == {"orders-team": "EXECUTED"}, teams
    print("ok: after the last round the on-call team is paged, without a click, as teams.yml says")


def check_giving_up() -> None:
    """Every step must run before the agent may say that it doesn't know."""
    alert = {"status": "firing", "labels": {"alertname": "OrderTrafficHigh", "check": str(uuid.uuid4())}, "annotations": {}}
    run_id = stack.request("POST", f"{stack.AGENT}/api/alerts", {"alerts": [alert]})["investigations"][0]
    result = run.finish(run_id, 120)
    assert result["status"] == "INSUFFICIENT_EVIDENCE", result
    ran = [s["name"] for s in steps(run_id) if s["kind"] == "RUNBOOK"]
    assert ran == ["step 1", "step 2"], ran
    assert [a["status"] for a in approvals(run_id, "page_team")] == ["EXECUTED"]
    print("ok: it gives up only after every step, and then tells the on-call team")


def main() -> int:
    stack.reset()
    stack.wait_healthy(420)
    check_giving_up()
    first = check_owner_is_paged()
    check_next_round(first)
    stack.reset()
    return 0


if __name__ == "__main__":
    sys.exit(main())
