"""The investigation as a graph.

Each function below that takes a `state` and returns a dictionary is a node. LangGraph calls it, merges what it returns
into the state, saves the state, and follows an edge to the next node. In agent-service the same steps are ordinary Java
in InvestigationRun.java.

    permission -> check_sources -> opening -> model <-> run_tools
                                                |
                                                +-> check_diagnosis -> propose -> verify

Two things come from LangGraph and are not written here: after a crash the run continues with the node that was
interrupted, and `interrupt()` lets a run wait for a person without keeping a thread busy.
"""
import json
import operator
import time
from typing import Annotated, TypedDict

from langchain_core.messages import AIMessage, HumanMessage, SystemMessage, ToolMessage
from langgraph.graph import END, START, StateGraph
from langgraph.graph.message import add_messages
from langgraph.types import interrupt

from . import evidence
from .gateway import SOURCES, is_unavailable, nothing_works, sources_down
from .settings import Settings, seconds

SUBMIT, RUN_STEP, WHY = "submit_diagnosis", "run_step", "why"
NOT_RUN = "Not run: a limit is reached. Call submit_diagnosis."
NO_TOOL = "No tool answered, so nothing could be checked"
REASON = {"type": "string", "description": "One or two short sentences for the person who watches: what the results so far "
                                           "show, and what this call should settle"}
RUN_STEP_TOOL = {"name": RUN_STEP, "description": "Run the checks of one runbook step.", "parameters": {
    "type": "object", "properties": {"step": {
        "type": "integer", "description": "Step number. Leave it out for the next step that hasn't been run"}}}}


def merge(old: dict, new: dict) -> dict:
    return {**old, **new}


class State(TypedDict, total=False):
    """Everything one investigation knows. `Annotated` says how a node's return value is added to what is there already;
    a field without it is replaced."""
    id: str
    alert: dict
    live: bool                                        # False for an evaluation: propose nothing, page nobody
    runbook: list | None
    messages: Annotated[list, add_messages]           # the conversation with the model
    results: Annotated[dict, merge]                   # E1, E2, ...: {tool, text}
    steps: Annotated[list, operator.add]              # what happened, for people
    steps_run: Annotated[list, operator.add]          # runbook steps, counted from 0
    checks_run: Annotated[dict, merge]                # so a check that two steps share runs once
    down: Annotated[list, operator.add]               # sources that didn't answer
    tools: list                                       # what the model is offered; the same in every turn
    input: Annotated[int, operator.add]
    cached: Annotated[int, operator.add]
    cache_write: Annotated[int, operator.add]
    output: Annotated[int, operator.add]
    busy: Annotated[float, operator.add]              # seconds of work, without waiting for a person
    turns: Annotated[int, operator.add]
    rejections: Annotated[int, operator.add]
    warned: bool                                      # told to stop, because a limit is reached
    last_chance: bool                                 # that was already said before this turn
    reminded: bool
    diagnosis: dict | None                            # set at the end
    failure: str | None
    declined: bool
    follow_up: str


def step(kind: str, name: str, request="", response="", evidence_id=None, started: float | None = None) -> dict:
    return {"kind": kind, "name": name, "request": request, "response": response, "evidenceId": evidence_id,
            "latencyMs": int((time.monotonic() - started) * 1000) if started else 0}


def compact(value) -> str:
    return json.dumps(value, separators=(",", ":"))


def pairs(values: dict) -> str:
    """{a=1, b=2}, as agent-service writes it, so both agents start with the same text."""
    return "{" + ", ".join(f"{key}={values[key]}" for key in sorted(values)) + "}"


def with_reason(tool: dict) -> dict:
    """A model that has to fill in why it calls a tool says so far more reliably than one that is asked to."""
    form = tool["parameters"]
    form = {**form, "properties": {WHY: REASON, **form.get("properties", {})}, "required": [WHY, *form.get("required", [])]}
    return {**tool, "parameters": form}


def build(settings: Settings, gateway, llm, checkpointer=None):
    """`llm` is any LangChain chat model that can call tools."""
    limits = settings.limits
    submit_tool = {"name": SUBMIT, "description": "Finish the investigation with a conclusion.",
                   "parameters": settings.diagnosis_form()}

    # --- helpers -----------------------------------------------------------------------------------------------------

    class Collector:
        """Runs read tools inside one node and collects what the node has to return."""

        def __init__(self, state: State):
            self.state, self.new = state, {"results": {}, "steps": [], "down": [], "checks_run": {}, "steps_run": []}
            self.started = time.monotonic()

        @property
        def calls(self) -> int:
            return len(self.state.get("results", {})) + len(self.new["results"])

        @property
        def full(self) -> bool:
            return self.calls >= limits["max-tool-calls"]

        def is_down(self, source: str) -> bool:
            return source in self.state.get("down", []) + self.new["down"]

        def collect(self, tool: str, args: dict) -> str:
            """Runs a tool, files the result under the next evidence ID and returns it as text for the model."""
            source = SOURCES.get(tool, tool)
            if self.is_down(source):
                return f"{tool} was not asked again, because {source} did not answer before."
            name, started = f"E{self.calls + 1}", time.monotonic()
            for _ in range(1 + limits["tool-retries"]):
                text, error = gateway.call(tool, args, self.state["id"])
                if not is_unavailable(text):
                    text = f"ERROR: {text}" if error else text
                    break
            else:
                self.new["down"] += list(dict.fromkeys(SOURCES.values())) if nothing_works(text) else [source]
            most = limits["max-result-length"]
            if len(text) > most:
                text = text[:most] + f"\n[cut: {len(text) - most} more characters]"
            self.new["results"][name] = {"tool": tool, "text": text}
            self.new["steps"].append(step("TOOL_CALL", tool, compact(args), text, name, started))
            return f"[{name}] {tool} {compact(args)}\n{text}"

        def runbook_step(self, index: int) -> str:
            """The checks of one step. They only read, so nobody has to be asked."""
            book = self.state["runbook"]
            part = book[index]
            look_for = part["look-for"].strip()
            self.new["steps_run"].append(index)
            self.new["steps"].append(step("RUNBOOK", f"step {index + 1}", part["name"], look_for))
            text = [f"Runbook step {index + 1}: {part['name']}\nHow to read it: {look_for}"
                    + (f"\nUsual action: {part['action']}" if part.get("action") else "")]
            for check in part["checks"]:
                tool, args = check["tool"], check.get("args") or {}
                key = f"{tool} {compact(args)}"
                earlier = {**self.state.get("checks_run", {}), **self.new["checks_run"]}.get(key)
                if earlier:
                    text.append(f"{key} was run before, see [{earlier}].")
                elif self.full:
                    text.append(f"{tool}: {NOT_RUN}")
                else:
                    name = f"E{self.calls + 1}"
                    text.append(self.collect(tool, args))
                    if not self.is_down(SOURCES.get(tool, tool)):
                        self.new["checks_run"][key] = name
            left = self.steps_left()
            text.append(f"Steps left: {left}" if left else "Every step has been run.")
            return "\n\n".join(text)

        def steps_left(self) -> str:
            return numbers(steps_left(self.state, self.new["steps_run"]))

        def update(self, **more) -> dict:
            return {**self.new, "busy": time.monotonic() - self.started, **more}

    def steps_left(state: State, more=()) -> list:
        run = [*state.get("steps_run", []), *more]
        return [i for i in range(len(state.get("runbook") or [])) if i not in run]

    def numbers(steps: list) -> str:
        return ", ".join(str(i + 1) for i in steps)

    def limit_reached(state: State):
        if len(state.get("results", {})) >= limits["max-tool-calls"]:
            return "tool call"
        if state.get("input", 0) + state.get("output", 0) >= limits["max-tokens"]:
            return "token"
        return "time" if state.get("busy", 0) >= settings.max_seconds else None

    def inconclusive(reason: str, status: str = "INSUFFICIENT_EVIDENCE") -> dict:
        return {"failure": reason, "diagnosis": {"status": status, "summary": reason, "evidence": [], "confidence": "LOW"}}

    def ask_person(tool: str, args: dict, investigation: str) -> str:
        """Hands a request to the gateway and waits for the person there.

        `interrupt()` ends the run at this point and keeps its state. service.py continues it once the gateway has an
        answer, and then the whole node runs again from its first line. That is safe here, because the gateway returns
        the same request when it is asked twice."""
        text, error = gateway.call(tool, args, investigation)
        if not error and text.split(" ")[0] in ("PENDING_APPROVAL", "ALREADY_APPROVED"):
            text = interrupt({"tool": tool, "args": args})
        return text

    # --- nodes -------------------------------------------------------------------------------------------------------

    def permission(state: State) -> dict:
        """Everything the agent reads is sent to the model, so a person is asked before it leaves this machine."""
        model = settings.model
        if not model.outside:
            return {}
        answer = ask_person("use_outside_model", {"destination": model.host, "model": model.name}, state["id"])
        if answer.startswith("ALREADY_EXECUTED"):
            return {"steps": [step("PERMISSION", model.name, response="allowed")]}
        return {"declined": True, "failure": f"No permission to use {model.host}: {answer}"}

    def check_sources(state: State) -> dict:
        """What can't be seen in this investigation? Asked twice, because many failures last only a moment."""
        started = time.monotonic()
        for _ in range(2):
            text, _error = gateway.call("check_sources", {})
            down = sources_down(text)
            if not down:
                break
        note = step("SOURCE_CHECK", "DEGRADED" if down else "before the start", "check_sources", text, started=started)
        every = list(dict.fromkeys(SOURCES.values()))
        if nothing_works(text) or set(every) <= set(down):
            # Without any tool a model could only guess, and that would cost money.
            return {"down": every, "steps": [note], **inconclusive(NO_TOOL)}
        return {"down": list(down), "steps": [note]}

    def opening(state: State) -> dict:
        """The first message: the alert, and the results of the first checks."""
        alert, book = state["alert"], settings.runbooks.get(state["alert"]["labels"].get("alertname"))
        collector = Collector({**state, "runbook": book})
        text = [f"Alert:\nlabels: {pairs(alert['labels'])}\nannotations: {pairs(alert.get('annotations') or {})}\n"
                f"started: {alert.get('startsAt') or 'unknown'}"]
        if state.get("down"):
            text.append("This investigation is degraded. These sources do not answer, and their tools are not offered: "
                        + ", ".join(state["down"]) + ". What they would have shown is unknown.")
        if book:
            names = "\n".join(f"{i}. {part['name']}" for i, part in enumerate(book, 1))
            text += [f"Runbook for {alert['labels']['alertname']}:\n{names}", collector.runbook_step(0)]
        else:
            text += [collector.collect(c["tool"], c.get("args") or {}) for c in settings.agent["checks"]["agent"]]
        read_tools = [t for t in gateway.read_tools() if not collector.is_down(SOURCES.get(t["name"], t["name"]))]
        tools = [with_reason(t) for t in [*read_tools, *([RUN_STEP_TOOL] if book else [])]] + [submit_tool]
        return collector.update(runbook=book, tools=tools, messages=[
            SystemMessage(settings.system_prompt(bool(book))), HumanMessage("\n\n".join(text))])

    def model(state: State) -> dict:
        """One turn. The whole conversation is sent, because the model remembers nothing."""
        started, new = time.monotonic(), []
        last_chance = state.get("warned", False)
        limit = limit_reached(state)
        if limit and not last_chance:
            new.append(HumanMessage(f"You have reached the {limit} limit. Call submit_diagnosis now, using only what you have."))
        # Changing the list of tools makes the provider's cache useless. So the model is told to stop first, and loses
        # the other tools only if it doesn't listen.
        offered = [submit_tool] if last_chance else state["tools"]
        reply = llm.bind_tools([{"type": "function", "function": tool} for tool in offered]).invoke(state["messages"] + new)
        usage = reply.usage_metadata or {"input_tokens": 0, "output_tokens": 0}
        details = usage.get("input_token_details") or {}
        cached = details.get("cache_read") or 0
        note = step("MODEL_CALL", settings.model.name, f"{len(state['messages']) + len(new)} messages, {usage['input_tokens']} input tokens "
                    f"({cached} from the cache), {usage['output_tokens']} output tokens", started=started)
        return {"messages": [*new, reply], "warned": bool(limit) or last_chance, "last_chance": last_chance, "turns": 1,
                "input": usage["input_tokens"], "cached": cached, "cache_write": cache_write(reply),
                "output": usage["output_tokens"], "steps": [note], "busy": time.monotonic() - started}

    def remind(state: State) -> dict:
        return {"reminded": True, "messages": [HumanMessage("Reply with a tool call. Call submit_diagnosis if you are finished.")]}

    def run_tools(state: State) -> dict:
        """Answers every call in the model's last reply that has no answer yet. An unanswered one would be an error."""
        collector, answers = Collector(state), []
        for call in open_calls(state):
            if call["args"] is None:
                answers.append(ToolMessage("The arguments are not valid JSON.", tool_call_id=call["id"]))
                continue
            args = dict(call["args"])
            why = str(args.pop(WHY, "") or "").strip()  # For the person who watches. The tool never sees it.
            if why:
                collector.new["steps"].append(step("THOUGHT", call["name"], response=why[:500]))
            known = {tool["name"] for tool in state["tools"]} - {SUBMIT}
            if call["name"] == SUBMIT:
                text = "Submit one diagnosis at a time."
            elif state.get("warned") or collector.full:
                text = NOT_RUN
            elif call["name"] not in known:
                text = f"There is no tool named {call['name']}."
            elif call["name"] == RUN_STEP:
                text = next_step(collector, args)
            else:
                text = collector.collect(call["name"], args)
            answers.append(ToolMessage(text, tool_call_id=call["id"]))
        return collector.update(messages=answers)

    def next_step(collector: Collector, args: dict) -> str:
        left = steps_left(collector.state, collector.new["steps_run"])
        if not left:
            return "Every step has been run."
        index = args["step"] - 1 if isinstance(args.get("step"), int) else left[0]
        if not 0 <= index < len(collector.state["runbook"]):
            return f"There is no such step. Steps left: {numbers(left)}"
        if index not in left:
            return f"Step {index + 1} has been run already. Steps left: {numbers(left)}"
        return collector.runbook_step(index)

    def check_diagnosis(state: State) -> dict:
        """The answer of the model is a claim. Code looks up every quote before anyone sees it."""
        call = next(c for c in open_calls(state) if c["name"] == SUBMIT and c["args"] is not None)
        diagnosis, left = call["args"], steps_left(state)
        try:
            found = evidence.problems(diagnosis, state.get("results", {}), settings.agent["system"])
        except (AttributeError, TypeError):
            found = ["the diagnosis does not match the schema"]
        if not found and diagnosis["status"] == "NO_FAULT" and state.get("down"):
            found = ["NO_FAULT is not possible, because these did not answer: " + ", ".join(state["down"])]
        # Too early is not wrong, so it doesn't count as a rejection. At a limit it is allowed.
        early = not found and diagnosis["status"] != "DIAGNOSED" and left and not limit_reached(state)
        if early:
            found = ["these runbook steps have not been run yet: " + numbers(left)]
        problem = "; ".join(found)
        note = step("EVIDENCE_CHECK", SUBMIT, compact(diagnosis), problem or "accepted")
        if not problem:
            return {"diagnosis": {"evidence": [], **diagnosis, "notChecked": state.get("down", [])}, "steps": [note]}
        rejections = 0 if early else 1
        if state.get("rejections", 0) + rejections > limits["max-rejections"] or state.get("last_chance"):
            return {"steps": [note], "rejections": rejections, **inconclusive("Rejected: " + problem)}
        advice = "." if left else ", or submit INSUFFICIENT_EVIDENCE."
        return {"steps": [note], "rejections": rejections, "messages": [
            ToolMessage(f"Rejected: {problem}. Correct it{advice}", tool_call_id=call["id"])]}

    def give_up(state: State) -> dict:
        if not state.get("turns"):
            return inconclusive(NO_TOOL)
        ended = not (isinstance(state["messages"][-1], AIMessage) and state["messages"][-1].tool_calls) and state.get("reminded")
        return inconclusive("The model ended without submitting a diagnosis" if ended
                            else "The model did not submit a diagnosis within its limits")

    def conclude(state: State) -> dict:
        """Who should hear about it. An evaluation tells nobody and proposes nothing."""
        team = evidence.team_to_page(state["diagnosis"], settings.teams)
        return {"steps": [step("PAGE", team, response="Not sent: only agent-service pages teams")]} if team else {}

    def propose(state: State) -> dict:
        """The gateway holds the action. The graph waits, but it is not the graph that protects the system: this agent has
        no other way to the tool."""
        action = state["diagnosis"]["proposedAction"]
        answer = ask_person(action["tool"], evidence.arguments(action), state["id"])
        return {"follow_up": "VERIFYING" if answer.startswith("ALREADY_EXECUTED") else answer.split(" ")[0].removeprefix("ALREADY_"),
                "steps": [step("ACTION", action["tool"], compact(evidence.arguments(action)), answer)]}

    def verify(state: State) -> dict:
        """Did it help? The alert has to stay clear for a while. agent-service would start another round if it doesn't."""
        rules = settings.agent["follow-up"]
        end, clear_since = time.monotonic() + seconds(rules["verify-for"]), None
        while time.monotonic() < end:
            text, _error = gateway.call("check_alert", {"alert": state["alert"]["labels"]["alertname"]})
            clear_since = (clear_since or time.monotonic()) if "state=clear" in text else None
            if clear_since and time.monotonic() - clear_since >= seconds(rules["stable-for"]):
                return {"follow_up": "RESOLVED", "steps": [step("FOLLOW_UP", "RESOLVED", "check_alert", text)]}
            time.sleep(seconds(rules["poll"]))
        return {"follow_up": "NOT_RESOLVED", "steps": [step("FOLLOW_UP", "NOT_RESOLVED", "check_alert", text)]}

    # --- edges: where to go next -------------------------------------------------------------------------------------

    def after_model(state: State) -> str:
        reply = state["messages"][-1]
        if not reply.tool_calls and not reply.invalid_tool_calls:
            return "give_up" if state["last_chance"] or state.get("reminded") else "remind"
        if any(call["name"] == SUBMIT for call in reply.tool_calls):
            return "check_diagnosis"
        return "give_up" if state["last_chance"] else "run_tools"

    def after_check(state: State) -> str:
        if state.get("diagnosis"):
            return "conclude"
        return "run_tools" if open_calls(state) else next_turn(state)

    def next_turn(state: State) -> str:
        return "model" if state["turns"] < limits["max-tool-calls"] + limits["extra-turns"] else "give_up"

    def after_conclusion(state: State) -> str:
        diagnosis = state["diagnosis"]
        return "propose" if state["live"] and diagnosis["status"] == "DIAGNOSED" and diagnosis.get("proposedAction") else END

    def everything_down(state: State) -> bool:
        return set(SOURCES.values()) <= set(state.get("down", []))

    graph = StateGraph(State)
    for node in (permission, check_sources, opening, model, remind, run_tools, check_diagnosis, give_up, conclude, propose, verify):
        graph.add_node(node.__name__, node)
    graph.add_edge(START, "permission")
    graph.add_conditional_edges("permission", lambda s: END if s.get("declined") else "check_sources", ["check_sources", END])
    graph.add_conditional_edges("check_sources", lambda s: "conclude" if s.get("diagnosis") else "opening", ["opening", "conclude"])
    graph.add_conditional_edges("opening", lambda s: "give_up" if everything_down(s) else "model", ["model", "give_up"])
    graph.add_conditional_edges("model", after_model, ["run_tools", "check_diagnosis", "remind", "give_up"])
    graph.add_conditional_edges("remind", next_turn, ["model", "give_up"])
    graph.add_conditional_edges("run_tools", next_turn, ["model", "give_up"])
    graph.add_conditional_edges("check_diagnosis", after_check, ["model", "run_tools", "conclude", "give_up"])
    graph.add_edge("give_up", "conclude")
    graph.add_conditional_edges("conclude", after_conclusion, ["propose", END])
    graph.add_conditional_edges("propose", lambda s: "verify" if s["follow_up"] == "VERIFYING" else END, ["verify", END])
    graph.add_edge("verify", END)
    return graph.compile(checkpointer=checkpointer)


def cache_write(reply: AIMessage) -> int:
    """LangChain passes this number on only in the provider's own report."""
    usage = reply.response_metadata.get("token_usage") or {}
    return (usage.get("prompt_tokens_details") or {}).get("cache_write_tokens") or 0


def open_calls(state: State) -> list:
    """Calls of the model's latest reply that have no answer yet."""
    messages = state["messages"]
    last = max(i for i, message in enumerate(messages) if isinstance(message, AIMessage))
    answered = {message.tool_call_id for message in messages[last:] if isinstance(message, ToolMessage)}
    # LangChain keeps calls whose arguments can't be read in a list of their own.
    calls = messages[last].tool_calls + [{**call, "args": None} for call in messages[last].invalid_tool_calls]
    return [call for call in calls if call["id"] not in answered]
