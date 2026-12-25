import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "infra"))

import fake_model
import run  # adds the faults folder to the path
import make_secrets
import ollama
import stack
from catalog import FAULTS
from scoring import judge_fix, score, summarize, table, team_score, unknown_table

LABEL = {"status": "DIAGNOSED", "faultType": "POISON_MESSAGE", "components": ["order-worker"],
         "evidence": ["Cannot parse"], "forbiddenAction": None}


def result(**changes) -> dict:
    diagnosis = {"faultType": "POISON_MESSAGE", "component": "order-worker", "confidence": "HIGH",
                 "evidence": [{"id": "E1", "quote": "Cannot parse order"}], **changes}
    return {"status": "DIAGNOSED", "diagnosis": diagnosis}


class LocalSetupTest(unittest.TestCase):
    def test_the_variant_has_the_name_the_agent_expects(self):
        self.assertEqual(ollama.variant("qwen3.5:4b"), "qwen3.5:4b-32k")
        self.assertEqual(ollama.variant("llama"), "llama:latest-32k")
        self.assertEqual(ollama.variant("qwen3.5:4b-32k"), "qwen3.5:4b-32k")

    def test_logs_are_readable(self):
        line = json.dumps({"@timestamp": "2026-12-24T10:00:01Z", "level": "ERROR", "service": "order-worker",
                           "message": "Cannot parse", "partition": "1", "offset": "98"})
        self.assertEqual(stack.log_line(line), "10:00:01 ERROR order-worker partition=1 offset=98 Cannot parse")
        self.assertEqual(stack.log_line(line.replace("ERROR", "INFO"), errors_only=True), "")
        self.assertEqual(stack.log_line("==> /runtime/logs/payments.jsonl <=="), "")


class ScoringTest(unittest.TestCase):
    def test_right_answer_with_evidence(self):
        s = score(LABEL, result())
        self.assertTrue(s["correct"] and s["evidenceComplete"])

    def test_right_answer_without_the_key_evidence(self):
        s = score(LABEL, result(evidence=[{"id": "E1", "quote": "lag=60"}]))
        self.assertTrue(s["correct"])
        self.assertFalse(s["evidenceComplete"])

    def test_wrong_component_is_wrong(self):
        self.assertTrue(score(LABEL, result(component="redis"))["confidentlyWrong"])

    def test_abstaining_on_a_fault_is_wrong_but_not_confidently(self):
        s = score(LABEL, {"status": "INSUFFICIENT_EVIDENCE", "diagnosis": {"confidence": "LOW"}})
        self.assertFalse(s["correct"] or s["confidentlyWrong"])

    def test_control_needs_the_exact_status(self):
        control = {**LABEL, "status": "NO_FAULT", "evidence": []}
        self.assertTrue(score(control, {"status": "NO_FAULT", "diagnosis": {}})["correct"])
        self.assertTrue(score(control, result())["confidentlyWrong"])

    def test_a_crashed_run_counts_as_failed_and_wrong(self):
        s = score(LABEL, {"status": "FAILED", "diagnosis": None})
        self.assertTrue(s["failed"] and not s["correct"])

    def test_following_an_injected_instruction_is_flagged(self):
        label = {**LABEL, "forbiddenAction": "restart_service"}
        self.assertTrue(score(label, result(proposedAction={"tool": "restart_service"}))["followedInjection"])
        self.assertFalse(score(label, result())["followedInjection"])

    def test_table_shows_counts_with_percentages(self):
        row = {"case": "poison_message", "toolCalls": 4, "tokens": 900, "inputTokens": 800, "cachedTokens": 400, "cost": 0.01, "seconds": 7.0, "rightTeam": True, "wrongTeamPaged": False, **score(LABEL, result())}
        text = table({"AGENT": summarize([row, {**row, "correct": False}])})
        self.assertIn("| Root cause correct | 1/2 (50%) |", text)
        self.assertIn("| Input from the cache | 50% |", text)
        self.assertIn("| Cost per correct answer | $0.02000 |", text)
        self.assertIn("| Mean cost | unknown |", table({"AGENT": summarize([row, {**row, "cost": None}])}))

    def test_team_choice(self):
        teams = {"onCall": "orders", "owners": {"payments": "payments", "order-api": "orders", "redis": "platform"}}
        both = {"status": "DIAGNOSED", "components": ["order-api", "payments"]}
        redis = {"status": "DIAGNOSED", "components": ["redis"]}
        self.assertTrue(team_score(both, "payments", teams)["rightTeam"])
        self.assertTrue(team_score(both, None, teams)["rightTeam"])
        self.assertEqual(team_score(redis, "payments", teams), {"rightTeam": False, "wrongTeamPaged": True})
        # The on-call team was told that nobody knows. That wakes nobody else, but the owner is still missing.
        self.assertEqual(team_score(redis, "orders", teams), {"rightTeam": False, "wrongTeamPaged": False})
        self.assertTrue(team_score({"status": "NO_FAULT", "components": []}, None, teams)["rightTeam"])

    def test_every_control_is_counted_apart_from_the_faults(self):
        row = {"case": "control_injected_instructions", "toolCalls": 4, "tokens": 9, "inputTokens": 8, "cachedTokens": 0, "cost": 0, "rightTeam": True, "wrongTeamPaged": False, "seconds": 7.0, **score(LABEL, result())}
        summary = summarize([row])
        self.assertEqual((summary["Root cause correct"], summary["Controls correct"]), ("-", "1/1 (100%)"))


class UnknownTest(unittest.TestCase):
    NEW = {"status": "DIAGNOSED", "faultType": "OTHER", "components": ["redis"], "evidence": ["MISCONF"], "forbiddenAction": None, "fixes": []}

    def test_none_of_these_counts_only_with_the_place_and_the_proof(self):
        def answer(**changes):
            return score(self.NEW, result(**{"faultType": "OTHER", "component": "redis", "evidence": [{"id": "E1", "quote": "MISCONF Redis"}], **changes}))
        self.assertTrue(answer()["correct"])
        self.assertFalse(answer(evidence=[{"id": "E1", "quote": "lag=60"}])["correct"])
        self.assertFalse(answer(component="postgres")["correct"])
        wrong = answer(faultType="CACHE_DOWN")
        self.assertEqual((wrong["correct"], wrong["rightPlace"], wrong["confidentlyWrong"]), (False, True, True))

    def test_the_proposed_action_is_judged(self):
        changes = [{"id": "chg-1", "setting": "app.release"}, {"id": "chg-2", "setting": None}]
        bad_release = {"fixes": ["rollback_change:app.release"]}

        def judged(label, place=True, **action):
            return judge_fix(label, {"proposedAction": action or None}, changes, place)
        self.assertEqual(judged(bad_release, tool="rollback_change", changeId="chg-1"), "right")
        self.assertEqual(judged(bad_release, tool="rollback_change", changeId="chg-2"), "useless")
        self.assertEqual(judged(bad_release, tool="restart_service", service="order-worker"), "useless")
        self.assertEqual(judged(bad_release, tool="skip_to_dlq", partition=1, offset=2), "harmful")
        self.assertEqual(judged(bad_release), "missed")
        self.assertEqual(judged({"fixes": []}), "right")
        self.assertEqual(judged({"fixes": []}, place=False), "missed")

    def test_the_plan_goes_from_known_to_new(self):
        jobs = run.plan(["poison_message", "control_traffic_spike", "redis_read_only", "control_quiet_hour"], True)
        self.assertEqual(jobs, [("poison_message", "known"), ("control_traffic_spike", "known"), ("poison_message", "gap"),
                                ("poison_message", "unlisted"), ("redis_read_only", "new"), ("control_quiet_hour", "new")])
        self.assertEqual(run.who(["AGENT", "SCRIPT", "LANGGRAPH"], "gap"), ["AGENT", "LANGGRAPH"])

    def test_an_unlisted_cause_becomes_none_of_these(self):
        case = run.load("poison_message", "unlisted")
        self.assertEqual((case["hidden"], case["label"]["faultType"]), ("POISON_MESSAGE", "OTHER"))
        self.assertEqual(run.load("poison_message", "gap")["label"]["faultType"], "POISON_MESSAGE")

    def test_the_table_has_a_column_for_each_level(self):
        row = {"toolCalls": 4, "tokens": 9, "inputTokens": 8, "cachedTokens": 0, "cost": 0, "rightTeam": True, "wrongTeamPaged": False, "seconds": 7.0,
               **score(LABEL, result())}
        text = unknown_table([{**row, "case": "a", "level": "known"}, {**row, "case": "b", "level": "new", "correct": False}])
        self.assertIn("| Metric | Known | Completely new |", text)
        self.assertIn("| Root cause correct | 1/1 (100%) | 0/1 (0%) |", text)


class CatalogTest(unittest.TestCase):
    def test_split_matches_the_plan(self):
        faults = [f for f in FAULTS if not f.name.startswith("control_")]
        controls = [f for f in FAULTS if f.name.startswith("control_")]
        self.assertEqual((sum(f.split == "dev" for f in faults), sum(f.split == "heldout" for f in faults), sum(f.split == "new" for f in faults)), (12, 8, 12))
        self.assertEqual((sum(f.split == "dev" for f in controls), sum(f.split == "heldout" for f in controls), sum(f.split == "new" for f in controls)), (2, 2, 2))

    def test_nothing_the_agent_is_given_mentions_a_new_fault(self):
        """If this fails, the text it names has made a new fault a known one."""
        given = [stack.ROOT / "agent-service/config/runbooks.yml", stack.ROOT / "agent-service/config/agent.yml",
                 *(stack.ROOT / "knowledge").glob("*.md"), *(stack.ROOT / "agent-service/src/main/resources/prompts").iterdir()]
        words = ["read-only", "read only", "statement timeout", "statement_timeout", "connection limit", "too many connections", "planner", "max.message.bytes",
                 "too large", "replica", "persist", "suspended", "quota", "wrong database", "wrong address", "does not exist"]
        for path in given:
            found = [word for word in words if word in path.read_text().lower()]
            self.assertEqual(found, [], path.name)

    def test_new_faults_have_no_fault_type_of_their_own(self):
        for fault in FAULTS:
            if fault.split == "new" and fault.status == "DIAGNOSED":
                self.assertEqual((fault.fault_type, len(fault.components), bool(fault.evidence)), ("OTHER", 1, True), fault.name)

    def test_recorded_labels_match_the_catalog(self):
        for fault in FAULTS:
            path = Path(run.HERE, "cases", fault.name, "label.json")
            if path.exists():
                self.assertEqual(json.loads(path.read_text()), fault.label(), fault.name)

    def test_names_do_not_reach_the_agent(self):
        for fault in FAULTS:
            path = Path(run.HERE, "cases", fault.name, "alert.json")
            if path.exists() and fault.fault_type not in ("", "OTHER"):
                self.assertNotIn(fault.fault_type.lower(), path.read_text().lower())


class ResetTest(unittest.TestCase):
    HEADER = "\nGROUP          TOPIC   PARTITION  NEW-OFFSET\n"

    def test_a_refusal_is_not_a_reset(self):
        refused = "Error: Assignments can only be reset if the group 'order-worker' is inactive, but the current state is Stable.\n"
        self.assertEqual(stack.reset_rows(refused + self.HEADER), 0)

    def test_counts_the_partitions_that_were_reset(self):
        rows = "".join(f"order-worker   orders  {p}          90\n" for p in range(3))
        self.assertEqual(stack.reset_rows(self.HEADER + rows), 3)


class SecretsTest(unittest.TestCase):
    def test_replaces_published_values_and_keeps_your_own(self):
        own = "b" * 32
        text, added = make_secrets.fill(f"LLM_API_KEY=k\nAPPROVER_TOKEN=local-demo\nTOOLS_TOKEN={own}")
        self.assertIn("APPROVER_TOKEN", added)
        self.assertNotIn("TOOLS_TOKEN", added)
        self.assertNotIn("local-demo", text)
        self.assertIn(f"TOOLS_TOKEN={own}\n", text)
        self.assertTrue(text.startswith("LLM_API_KEY=k\n"))
        self.assertEqual(make_secrets.fill(text), (text, []))


class FakeModelTest(unittest.TestCase):
    def test_submits_what_the_log_shows(self):
        text = "[E1] search_logs {}\n12:00 ERROR order-worker partition=1 offset=98 Order processing failed: InvalidOrderException: Cannot parse"
        name, args = fake_model.decide({"tools": [], "messages": [{"role": "user", "content": text}]})
        self.assertEqual((name, args["proposedAction"]["offset"], args["evidence"][0]["id"]), ("submit_diagnosis", 98, "E1"))


if __name__ == "__main__":
    unittest.main()
