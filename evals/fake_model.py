"""A stand-in for a language model, used only to test the plumbing in CI.

It speaks enough of the OpenAI chat API to drive one investigation with fixed rules. It recognises the
poison message fault and nothing else, so its scores mean nothing.
"""
import json
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

STUCK = re.compile(r"partition=(\d+) offset=(\d+) (Order processing failed: InvalidOrderException[^\n\[]{0,60})")


def decide(body: dict) -> tuple:
    offered = {tool["function"]["name"] for tool in body.get("tools", [])}
    messages = body["messages"]
    asked = {call["function"]["name"] for m in messages for call in m.get("tool_calls") or []}
    for tool, args in (("search_logs", {"level": "ERROR"}), ("get_consumer_group", {})):
        if tool in offered and tool not in asked:
            return tool, args
    text = "\n".join(content_of(m) for m in messages if m["role"] in ("tool", "user"))
    found = STUCK.search(text)
    if not found:
        return "submit_diagnosis", {"status": "INSUFFICIENT_EVIDENCE", "summary": "No rule matches", "evidence": [],
                                    "confidence": "LOW"}
    evidence_id = re.findall(r"\[(E\d+)\]", text[:found.start()])[-1]
    partition, offset = int(found[1]), int(found[2])
    return "submit_diagnosis", {
        "status": "DIAGNOSED", "component": "order-worker", "faultType": "POISON_MESSAGE",
        "summary": f"Partition {partition} is blocked by a record that can't be parsed.",
        "evidence": [{"id": evidence_id, "quote": found[0].strip()}], "confidence": "HIGH",
        "proposedAction": {"tool": "skip_to_dlq", "partition": partition, "offset": offset}}


def content_of(message: dict) -> str:
    content = message.get("content") or ""
    return content if isinstance(content, str) else "\n".join(part.get("text", "") for part in content)


class Handler(BaseHTTPRequestHandler):
    def do_POST(self) -> None:
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if body.get("reasoning_effort") != "none":
            # Real models have this rule too, so CI checks that the setting arrives.
            return self.reply(400, {"error": {"message": "Function tools need reasoning_effort none", "type": "invalid"}})
        name, args = decide(body)
        call = {"id": f"call_{len(body['messages'])}", "type": "function",
                "function": {"name": name, "arguments": json.dumps(args)}}
        self.reply(200, {
            "id": "fake", "object": "chat.completion", "created": 0, "model": body.get("model", "fake"),
            "choices": [{"index": 0, "finish_reason": "tool_calls", "logprobs": None,
                         "message": {"role": "assistant", "content": None, "refusal": None, "tool_calls": [call]}}],
            "usage": {"prompt_tokens": 100, "completion_tokens": 20, "total_tokens": 120}})

    def reply(self, status: int, content: dict) -> None:
        reply = json.dumps(content).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        self.wfile.write(reply)

    def log_message(self, *args) -> None:
        pass


if __name__ == "__main__":
    ThreadingHTTPServer(("", 8099), Handler).serve_forever()
