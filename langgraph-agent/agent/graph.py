"""The investigation as a graph.

Each function below that takes a `state` and returns a dictionary is a node. LangGraph calls it, merges what it returns into the
state, saves the state, and follows an edge to the next node. In agent-service the same steps are ordinary Java.

    permission -> check_sources -> opening -> model <-> run_tools
                                                |
                                                +-> check_diagnosis -> propose -> notify -> finish
                                                                                              |
                         next_round or page_on_call <- wait_for_alert <- wait_for_decision <--+

Two things come from LangGraph and are not written here. After a crash the run continues with the node that was interrupted. And
`interrupt()` lets a run wait for a person, or for an alert to clear, without keeping a thread busy.
"""
import json
import operator
import time
from typing import Annotated, TypedDict

from langchain_core.messages import AIMessage, HumanMessage, SystemMessage, ToolMessage
from langgraph.graph import END, START, StateGraph
from langgraph.graph.message import add_messages
from langgraph.types import interrupt

from . import advice, evidence
from . import permission as outside
from .gateway import ALL_SOURCES, SOURCES, SourceReport, is_unavailable, nothing_works
from .model import ANTHROPIC, ask, tokens_of
from .settings import Settings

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
    """Everything one investigation knows. `Annotated` says how a node's return value is added to what is there already; a field
    without it is replaced."""
    id: str
    incident: str                                     # the first round
    round: int
    alert: dict
    strategy: str                                     # AGENT, or a baseline of the evaluation: SCRIPT, SINGLE_PROMPT
    live: bool                                        # False for an evaluation: propose nothing, page nobody
    use_knowledge: bool
    runbook: list | None
    unlisted: str | None                              # a fault type that an evaluation leaves out of the list
    known: list                                       # causes that people confirmed for this alert
    mistakes: list                                    # earlier wrong answers for this alert
    rounds: list                                      # earlier rounds of this incident, whose fix didn't help
    messages: Annotated[list, add_messages]           # the conversation with the model
    results: Annotated[dict, merge]                   # E1, E2, ...: {tool, text}
    steps_run: Annotated[list, operator.add]          # runbook steps, counted from 0
    checks_run: Annotated[dict, merge]                # so a check that two steps share runs once
    down: Annotated[list, operator.add]               # sources that didn't answer
    tools: list                                       # what the model is offered; the same in every turn
    tokens: Annotated[int, operator.add]
    busy: Annotated[float, operator.add]              # seconds of work, without waiting for a person
    turns: Annotated[int, operator.add]
    rejections: Annotated[int, operator.add]
    warned: bool                                      # told to stop, because a limit is reached
    last_chance: bool                                 # that was already said before this turn
    reminded: bool
    diagnosis: dict | None                            # set at the end
    failure: str | None
    declined: bool
    follow_up: str | None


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


def build(settings: Settings, gateway, llm, desk, checkpointer=None):
    """`llm` is any LangChain chat model that can call tools. `desk` is told what happens and passes it on: to the database, the
    metrics, the teams. Notes are written while a node runs, because a person may be watching. So when a node runs again after a
    crash, its notes appear twice."""
    limits = settings.limits

    def allowed(state: State) -> Settings:
        """What this investigation may know. Only an evaluation hides something."""
        return settings.hiding(state.get("unlisted"), unlisted=True)

    def submit_tool(state: State) -> dict:
        return {"name": SUBMIT, "description": "Finish the investigation with a conclusion.", "parameters": allowed(state).diagnosis_form()}

    def note(state: State, kind: str, name: str, request="", response="", evidence_id=None, started: float | None = None) -> None:
        desk.step(state["id"], kind, name, evidence_id, request, response, int((time.monotonic() - started) * 1000) if started else 0)

    # --- helpers -----------------------------------------------------------------------------------------------------

    class Collector:
        """Runs read tools inside one node and collects what the node has to return."""

        def __init__(self, state: State):
            self.state, self.new = state, {"results": {}, "down": [], "checks_run": {}, "steps_run": []}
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
                missing = ALL_SOURCES if nothing_works(text) else [source]
                self.new["down"] += [name for name in missing if not self.is_down(name)]
                desk.degraded(self.state["id"], self.state.get("down", []) + self.new["down"])
            most = limits["max-result-length"]
            if len(text) > most:
                text = text[:most] + f"\n[cut: {len(text) - most} more characters]"
            self.new["results"][name] = {"tool": tool, "text": text}
            note(self.state, "TOOL_CALL", tool, compact(args), text, name, started)
            return f"[{name}] {tool} {compact(args)}\n{text}"

        def runbook_step(self, index: int) -> str:
            """The checks of one step. They only read, so nobody has to be asked."""
            book = self.state["runbook"]
            part = book[index]
            look_for = part["look-for"].strip()
            self.new["steps_run"].append(index)
            note(self.state, "RUNBOOK", f"step {index + 1}", part["name"], look_for)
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
        if state.get("tokens", 0) >= limits["max-tokens"]:
            return "token"
        return "time" if state.get("busy", 0) >= settings.max_seconds else None

    def inconclusive(state: State, reason: str) -> dict:
        return {"failure": reason, "diagnosis": {"status": "INSUFFICIENT_EVIDENCE", "summary": reason, "evidence": [], "confidence": "LOW",
                                                 "notChecked": state.get("down", [])}}

    # --- nodes: before the first question to the model ----------------------------------------------------------------

    def permission(state: State) -> dict:
        """Everything the agent reads is sent to the model, so a person is asked before it leaves this machine.

        `interrupt()` ends the run at this point and keeps its state. The runner continues it when the person has decided, and then the
        whole node runs again from its first line. That is safe here, because the gateway returns the same request when it is asked twice."""
        while (decision := outside.check(gateway, settings.model, state["id"]))[0] == outside.NOT_YET:
            interrupt({"waiting_for": "permission"})
        answer, reason = decision
        if answer == outside.YES:
            return {}
        desk.decline(state["id"], reason)
        return {"declined": True, "failure": reason}

    def check_sources(state: State) -> dict:
        """What can't be seen in this investigation?"""
        started = time.monotonic()
        report = SourceReport.ask(gateway)
        down = ALL_SOURCES if report.nothing_answers else list(report.down)
        note(state, "SOURCE_CHECK", "DEGRADED" if down else "before the start", "check_sources", report.describe(), started=started)
        desk.degraded(state["id"], down)
        if state["live"]:
            desk.sources(report)
        # Without any tool a model could only guess, and that would cost money.
        return {"down": down, **(inconclusive({"down": down}, NO_TOOL) if report.nothing_answers else {})}

    def opening(state: State) -> dict:
        """The first message: the alert, what earlier incidents taught, and the results of the first checks."""
        alert, book, collector = state["alert"], state.get("runbook"), Collector(state)
        text = [f"Alert:\nlabels: {pairs(alert['labels'])}\nannotations: {pairs(alert.get('annotations') or {})}\n"
                f"started: {alert.get('startsAt') or 'unknown'}"]
        if state.get("down"):
            text.append("This investigation is degraded. These sources do not answer, and their tools are not offered: "
                        + ", ".join(state["down"]) + ". What they would have shown is unknown.")
        for kind, title, lines in (
                ("EARLIER_ROUNDS", "Already tried for this incident, without success:", [advice.earlier_round(r) for r in state.get("rounds", [])]),
                ("KNOWN_INCIDENTS", "Causes of this alert in the past, confirmed by a person:", [advice.known_cause(k) for k in state.get("known", [])]),
                ("LESSONS", "Earlier mistakes on this alert, confirmed by a person:", [advice.mistake(m) for m in state.get("mistakes", [])])):
            if lines:
                text.append(title + "\n" + "\n".join(lines))
                note(state, kind, "recall", title, "\n".join(lines))
        if book:
            names = "\n".join(f"{i}. {part['name']}" for i, part in enumerate(book, 1))
            text += [f"Runbook for {alert['labels'].get('alertname')}:\n{names}", collector.runbook_step(first_step(book, state.get("known", [])))]
        else:
            text += [collector.collect(check["tool"], check.get("args") or {}) for check in fixed_checks(state)]
        tools = [submit_tool(state)]
        if state["strategy"] == "AGENT":
            read_tools = [t for t in gateway.read_tools() if not collector.is_down(SOURCES.get(t["name"], t["name"]))
                          and (state["use_knowledge"] or t["name"] != "search_knowledge")]
            tools = [with_reason(t) for t in [*read_tools, *([RUN_STEP_TOOL] if book else [])]] + tools
        return collector.update(tools=tools, messages=[
            SystemMessage(allowed(state).system_prompt(state["strategy"], bool(book))), HumanMessage("\n\n".join(text))])

    def first_step(book: list, known: list) -> int:
        """The step for the cause that people confirmed most often. It is only a first guess."""
        for cause in known:
            for i, part in enumerate(book):
                if cause["actual"].split(" ")[0] in part.get("causes", []):
                    return i
        return 0

    def fixed_checks(state: State) -> list:
        checks = list(settings.agent["checks"][state["strategy"].lower().replace("_", "-")])
        if state["strategy"] == "SCRIPT" and state["use_knowledge"]:
            alert = state["alert"]
            checks.append({"tool": "search_knowledge", "args": {"query": (alert.get("annotations") or {}).get("summary") or pairs(alert["labels"])}})
        return checks

    # --- nodes: the loop ---------------------------------------------------------------------------------------------

    def model(state: State) -> dict:
        """One turn. The whole conversation is sent, because the model remembers nothing."""
        started, new = time.monotonic(), []
        last_chance = state.get("warned", False)
        limit = limit_reached(state) if state["strategy"] == "AGENT" else None
        if limit and not last_chance:
            new.append(HumanMessage(f"You have reached the {limit} limit. Call submit_diagnosis now, using only what you have."))
        # Changing the list of tools makes the provider's cache useless. So the model is told to stop first, and loses
        # the other tools only if it doesn't listen.
        offered = [submit_tool(state)] if last_chance else state["tools"]
        reply = ask(llm, state["messages"] + new, offered, mark_cache=settings.model.format == ANTHROPIC)
        tokens = tokens_of(reply)
        desk.used(state["id"], tokens)
        # The analytics read the token counts from this text.
        note(state, "MODEL_CALL", settings.model.name, f"{len(state['messages']) + len(new)} messages, {tokens['input']} input tokens "
             f"({tokens['cached']} from the cache), {tokens['output']} output tokens",
             compact({"text": reply.text, "toolCalls": reply.tool_calls}), started=started)
        return {"messages": [*new, reply], "warned": bool(limit) or last_chance, "last_chance": last_chance, "turns": 1,
                "tokens": tokens["input"] + tokens["output"], "busy": time.monotonic() - started}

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
                note(state, "THOUGHT", call["name"], response=why[:500])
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
            found = evidence.problems(diagnosis, state.get("results", {}), allowed(state).agent["system"])
        except (AttributeError, TypeError):
            found = ["the diagnosis does not match the schema"]
        if not found and advice.already_tried(diagnosis.get("proposedAction"), state.get("rounds", [])):
            found = ["this exact action was tried in an earlier round and didn't help"]
        if not found and diagnosis["status"] == "NO_FAULT" and state.get("down"):
            found = ["NO_FAULT is not possible, because these did not answer: " + ", ".join(state["down"])]
        # Too early is not wrong, so it doesn't count as a rejection. At a limit it is allowed.
        early = not found and diagnosis["status"] != "DIAGNOSED" and left and not limit_reached(state)
        if early:
            found = ["these runbook steps have not been run yet: " + numbers(left)]
        problem = "; ".join(found)
        note(state, "EVIDENCE_CHECK", SUBMIT, compact(diagnosis), problem or "accepted")
        if not problem:
            return {"diagnosis": {"evidence": [], **diagnosis, "notChecked": state.get("down", [])}, "failure": None}
        rejections = 0 if early else 1
        if state.get("rejections", 0) + rejections > limits["max-rejections"] or state.get("last_chance"):
            return {"rejections": rejections, **inconclusive(state, "Rejected: " + problem)}
        hint = "." if left else ", or submit INSUFFICIENT_EVIDENCE."
        return {"rejections": rejections, "messages": [
            ToolMessage(f"Rejected: {problem}. Correct it{hint}", tool_call_id=call["id"])]}

    def give_up(state: State) -> dict:
        if not state.get("turns"):
            return inconclusive(state, NO_TOOL)
        ended = not (isinstance(state["messages"][-1], AIMessage) and state["messages"][-1].tool_calls) and state.get("reminded")
        return inconclusive(state, "The model ended without submitting a diagnosis" if ended
                            else "The model did not submit a diagnosis within its limits")

    # --- nodes: after the diagnosis ----------------------------------------------------------------------------------

    def propose(state: State) -> dict:
        """Hands the action to the gateway, which holds it until a person approves. It is not the graph that protects the system: this
        agent has no other way to the tool."""
        action, started = state["diagnosis"]["proposedAction"], time.monotonic()
        args = evidence.arguments(action)
        text, error = gateway.call(action["tool"], args, state["id"])
        note(state, "ACTION", action["tool"], compact(args), text, started=started)
        held = not error and text.startswith(("PENDING_APPROVAL", "ALREADY_"))
        return {"follow_up": "WAITING_FOR_APPROVAL" if held else None}

    def notify(state: State) -> dict:
        """Pages the team that owns the cause, or the on-call team if there is none."""
        team, reason = desk.paging.decide(state["diagnosis"])
        if team and not state["live"]:
            note(state, "PAGE", team, reason, "Not sent: this is an evaluation")
        elif team:
            desk.step(state["id"], "PAGE", team, None, *desk.paging.send(state["incident"], state["alert"], state["diagnosis"], team, reason))
        return {}

    def finish(state: State) -> dict:
        """From here on the result is visible. Only the follow-up of an action is still open."""
        kept = desk.finish(state["id"], state["diagnosis"], state.get("failure"), len(state.get("results", {})), state.get("follow_up"))
        return {} if kept else {"follow_up": None}

    def wait_for_decision(state: State) -> dict:
        """followups.py continues the run here, with what the person decided or with CLEARED_ALONE."""
        outcome = interrupt({"waiting_for": "decision"})
        desk.follow_ups.settle(state["id"], outcome)
        return {"follow_up": outcome}

    def wait_for_alert(state: State) -> dict:
        """The action ran. Did it help? followups.py watches the alert and continues the run with the answer."""
        outcome = interrupt({"waiting_for": "alert"})
        desk.follow_ups.settle(state["id"], outcome)
        return {"follow_up": outcome}

    def try_again(state: State) -> dict:
        """Queues another round, which is told what was tried. After the last round, or if nobody can tell whether the action helped,
        the on-call team is paged instead."""
        desk.follow_ups.after_failure(state["id"], state["incident"], state["round"], state["alert"], state["diagnosis"], state["follow_up"])
        return {}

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
            return after_conclusion(state)
        return "run_tools" if open_calls(state) else next_turn(state)

    def next_turn(state: State) -> str:
        return "model" if state["turns"] < limits["max-tool-calls"] + limits["extra-turns"] else "give_up"

    def after_conclusion(state: State) -> str:
        diagnosis = state["diagnosis"]
        return "propose" if state["live"] and diagnosis["status"] == "DIAGNOSED" and diagnosis.get("proposedAction") else "notify"

    def everything_down(state: State) -> bool:
        return set(ALL_SOURCES) <= set(state.get("down", []))

    graph = StateGraph(State)
    for node in (permission, check_sources, opening, model, remind, run_tools, check_diagnosis, give_up, propose, notify, finish,
                 wait_for_decision, wait_for_alert, try_again):
        graph.add_node(node.__name__, node)
    graph.add_edge(START, "permission")
    graph.add_conditional_edges("permission", lambda s: END if s.get("declined") else "check_sources", ["check_sources", END])
    graph.add_conditional_edges("check_sources", lambda s: "notify" if s.get("diagnosis") else "opening", ["opening", "notify"])
    graph.add_conditional_edges("opening", lambda s: "give_up" if everything_down(s) else "model", ["model", "give_up"])
    graph.add_conditional_edges("model", after_model, ["run_tools", "check_diagnosis", "remind", "give_up"])
    graph.add_conditional_edges("remind", next_turn, ["model", "give_up"])
    graph.add_conditional_edges("run_tools", next_turn, ["model", "give_up"])
    graph.add_conditional_edges("check_diagnosis", after_check, ["model", "run_tools", "propose", "notify", "give_up"])
    graph.add_edge("give_up", "notify")
    graph.add_edge("propose", "notify")
    graph.add_edge("notify", "finish")
    graph.add_conditional_edges("finish", lambda s: "wait_for_decision" if s.get("follow_up") else END, ["wait_for_decision", END])
    graph.add_conditional_edges("wait_for_decision", lambda s: "wait_for_alert" if s["follow_up"] == "VERIFYING" else END, ["wait_for_alert", END])
    graph.add_conditional_edges("wait_for_alert", lambda s: END if s["follow_up"] == "RESOLVED" else "try_again", ["try_again", END])
    graph.add_edge("try_again", END)
    return graph.compile(checkpointer=checkpointer)


def open_calls(state: State) -> list:
    """Calls of the model's latest reply that have no answer yet."""
    messages = state["messages"]
    last = max(i for i, message in enumerate(messages) if isinstance(message, AIMessage))
    answered = {message.tool_call_id for message in messages[last:] if isinstance(message, ToolMessage)}
    # LangChain keeps calls whose arguments can't be read in a list of their own.
    calls = messages[last].tool_calls + [{**call, "args": None} for call in messages[last].invalid_tool_calls]
    return [call for call in calls if call["id"] not in answered]
