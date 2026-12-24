#!/usr/bin/env python3
"""Checks the production settings on the running stack. Needs docker-compose.yml, infra/compose.fake-model.yml and
infra/compose.prod.yml, and the secrets in .env.
"""
import re
import subprocess
import sys
import urllib.error

import run  # noqa: F401  (adds the faults folder to the path)
import stack
from catalog import BY_NAME

SECRETS = dict(re.findall(r"^([A-Z_]+)=(.+)$", (stack.ROOT / ".env").read_text(), re.M))
AGENT = {"Authorization": "Bearer " + SECRETS["AGENT_API_TOKEN"]}
APPROVER = {"X-Approver-Token": SECRETS["APPROVER_TOKEN"]}


def status(method: str, url: str, headers=None, body=None) -> int:
    try:
        stack.request(method, url, body, headers)
        return 200
    except urllib.error.HTTPError as error:
        return error.code


def expect(code: int, what: str, *request) -> None:
    got = status(*request)
    assert got == code, f"{what}: expected HTTP {code}, got {got}"
    print(f"ok: {what}")


def inside(service: str, request: str) -> str:
    """The first line of an HTTP answer, asked from another container."""
    host, port, method, path = request.split()
    script = f"exec 3<>/dev/tcp/{host}/{port} && printf '{method} {path} HTTP/1.0\\r\\nContent-Length: 0\\r\\n\\r\\n' >&3 && head -1 <&3"
    return stack.compose("exec", "-T", service, "bash", "-c", script, check=False)


def main() -> int:
    stack.wait_healthy(420)
    runs = f"{stack.AGENT}/api/investigations"
    expect(401, "investigations need the access token", "GET", runs)
    expect(401, "a wrong access token is refused", "GET", runs, {"Authorization": "Bearer wrong"})
    expect(401, "an alert without the token is refused", "POST", f"{stack.AGENT}/api/alerts", {}, {"alerts": []})
    expect(200, "the right access token works", "GET", runs, AGENT)
    expect(200, "the web page itself is open", "GET", f"{stack.AGENT}/ui-settings")
    expect(401, "the analytics need the token", "GET", f"{stack.AGENT}/api/analytics")
    expect(404, "evaluations are off", "POST", f"{stack.AGENT}/api/evaluations", AGENT, {})
    expect(403, "approvals need the approver token", "GET", f"{stack.GATEWAY}/api/approvals")
    expect(200, "the approver can see them", "GET", f"{stack.GATEWAY}/api/approvals", APPROVER)
    expect(401, "the gateway's tools need the agent's token", "POST", f"{stack.GATEWAY}/mcp", {}, {})
    try:
        stack.request("GET", f"{stack.TOOLS}/admin/mode", timeout=5)
        raise AssertionError("the tools server is published")
    except urllib.error.HTTPError as error:
        raise AssertionError("the tools server is published") from error
    except OSError:
        print("ok: the tools server can't be reached from outside")
    assert "401" in inside("gateway", "tools-server 8082 POST /mcp"), "the tools server must ask for its token"
    assert "401" in inside("gateway", "tools-server 8082 DELETE /admin/changes")
    print("ok: inside the network it asks for a token")

    weak = subprocess.run(["docker", "compose", "run", "--rm", "--no-deps", "-e", "APPROVER_TOKEN=local-demo", "gateway"],
                          cwd=stack.ROOT, capture_output=True, text=True, timeout=180)
    said = weak.stdout + weak.stderr
    assert weak.returncode != 0 and "Production needs secrets" in said and "APPROVER_TOKEN" in said, said[-2000:]
    print("ok: the gateway refuses to start with the published approver token")

    before = {r["id"] for r in stack.request("GET", runs, headers=AGENT)}
    BY_NAME["poison_message"].inject()
    finished = stack.wait_for("Alertmanager to start an investigation", lambda: next(
        (r for r in stack.request("GET", runs, headers=AGENT) if r["id"] not in before and r["finishedAt"]), None), 420)
    assert finished["status"] == "DIAGNOSED" and finished["diagnosis"]["faultType"] == "POISON_MESSAGE", finished
    print("ok: Alertmanager signs in, and the alert leads to a diagnosis")
    approval = next(a for a in stack.request("GET", f"{stack.GATEWAY}/api/approvals", headers=APPROVER)
                    if a["investigationId"] == finished["id"])
    done = stack.request("POST", f"{stack.GATEWAY}/api/approvals/{approval['id']}/approve", {"person": "test"}, APPROVER)
    assert done["status"] == "EXECUTED", done
    print("ok: the approved action runs through both tokens")
    return 0


if __name__ == "__main__":
    sys.exit(main())
