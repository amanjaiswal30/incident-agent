"""A stand-in for a language model, used only to test the plumbing in CI.

It also reports made-up cached tokens, so CI can follow them from the reply to the web page. For Claude it does that only
if the request marks what to cache, which is what the real API needs.

It speaks enough of the OpenAI, Claude and Gemini APIs to drive one investigation with fixed rules. It recognises a
poison message and a slow payments service and nothing else, so its scores mean nothing.
"""
import json
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

STUCK = re.compile(r"partition=(\d+) offset=(\d+) (Order processing failed: InvalidOrderException[^\n\[]{0,60})")

SLOW_PAYMENTS = re.compile(r"payments did not answer within \d+ ms")


def decide(body: dict) -> tuple:
    offered = {tool["function"]["name"] for tool in body.get("tools", [])}
    messages = body["messages"]
    asked = {call["function"]["name"] for m in messages for call in m.get("tool_calls") or []}
    for tool, args in (("search_logs", {"level": "ERROR"}), ("get_consumer_group", {})):
        if tool in offered and tool not in asked:
            return tool, {"why": "Nothing is known yet, so this shows where to look.", **args}
    text = "\n".join(content_of(m) for m in messages if m["role"] in ("tool", "user"))
    found = STUCK.search(text)
    slow = SLOW_PAYMENTS.search(text)
    if not found and not slow and "run_step" in offered and "Every step has been run" not in text:
        return "run_step", {"why": "No rule matches so far."}
    if not found and slow:
        return "submit_diagnosis", {
            "status": "DIAGNOSED", "component": "payments", "faultType": "DEPENDENCY_TIMEOUT",
            "summary": "payments answers too slowly, so orders fail.", "confidence": "HIGH",
            "evidence": [{"id": re.findall(r"\[(E\d+)\]", text[:slow.start()])[-1], "quote": slow[0]}]}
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


def texts(value) -> str:
    """Every string inside a JSON value, one per line."""
    if isinstance(value, str):
        return value
    items = value.values() if isinstance(value, dict) else value if isinstance(value, list) else []
    return "\n".join(texts(item) for item in items)


def claude(body: dict) -> tuple:
    messages = []
    for message in body["messages"]:
        parts = message["content"]
        parts = [{"type": "text", "text": parts}] if isinstance(parts, str) else parts
        calls = [{"function": {"name": p["name"]}} for p in parts if p["type"] == "tool_use"]
        messages.append({"role": message["role"], "tool_calls": calls, "content": texts(
            [p.get("text") or p.get("content") or "" for p in parts])})
    tools = [{"function": {"name": tool["name"]}} for tool in body.get("tools", [])]
    name, args = decide({"messages": messages, "tools": tools})
    return 200, {"id": "msg_fake", "type": "message", "role": "assistant", "model": body["model"],
                 "content": [{"type": "tool_use", "id": f"toolu_{len(messages)}", "name": name, "input": args}],
                 "stop_reason": "tool_use", "stop_sequence": None, "usage": claude_usage(body)}


def claude_usage(body: dict) -> dict:
    """The first call fills the cache. Later ones read it, but only if the newest message is marked too."""
    marked = all('"cache_control"' in json.dumps(part) for part in (body["tools"], body.get("system"), body["messages"][-1]))
    if not marked:
        return {"input_tokens": 100, "output_tokens": 20}
    if len(body["messages"]) == 1:
        return {"input_tokens": 10, "cache_creation_input_tokens": 90, "cache_read_input_tokens": 0, "output_tokens": 20}
    return {"input_tokens": 10, "cache_creation_input_tokens": 30, "cache_read_input_tokens": 60, "output_tokens": 20}


def gemini(body: dict) -> tuple:
    messages = []
    for content in body["contents"]:
        parts = content["parts"]
        if any("functionCall" in p and not p.get("thoughtSignature") for p in parts):
            # Newer Gemini models refuse a call that comes back without its signature.
            return 400, {"error": {"code": 400, "message": "Function call is missing a thought_signature",
                                   "status": "INVALID_ARGUMENT"}}
        messages.append({"role": "assistant" if content.get("role") == "model" else "user",
                         "tool_calls": [{"function": p["functionCall"]} for p in parts if "functionCall" in p],
                         "content": texts([p.get("text") or p.get("functionResponse", {}).get("response") or "" for p in parts])})
    tools = [{"function": {"name": f["name"]}} for t in body.get("tools", []) for f in t.get("functionDeclarations", [])]
    name, args = decide({"messages": messages, "tools": tools})
    return 200, {"candidates": [{"index": 0, "finishReason": "STOP", "content": {"role": "model", "parts": [
        {"functionCall": {"name": name, "args": args}, "thoughtSignature": "ZmFrZQ=="}]}}],
        "usageMetadata": {"promptTokenCount": 100, "cachedContentTokenCount": 60, "candidatesTokenCount": 20, "totalTokenCount": 120}}


class Handler(BaseHTTPRequestHandler):
    def do_POST(self) -> None:
        if self.headers.get("Transfer-Encoding") == "chunked":
            data = b""
            while size := int(self.rfile.readline().strip(), 16):
                data += self.rfile.read(size)
                self.rfile.readline()
            body = json.loads(data)
        else:
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.path.startswith("/v1/messages"):
            return self.reply(*claude(body))
        if ":generateContent" in self.path:
            return self.reply(*gemini(body))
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
            "usage": {"prompt_tokens": 100, "completion_tokens": 20, "total_tokens": 120,
                      "prompt_tokens_details": {"cached_tokens": 60, "cache_write_tokens": 30}}})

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
