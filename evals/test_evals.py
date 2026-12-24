import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "infra"))

import fake_model
import run  # noqa: F401  (adds the faults folder to the path)
import make_secrets
import ollama
import stack
from catalog import FAULTS
from scoring import score, summarize, table, team_score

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


class CatalogTest(unittest.TestCase):
    def test_split_matches_the_plan(self):
        faults = [f for f in FAULTS if not f.name.startswith("control_")]
        controls = [f for f in FAULTS if f.name.startswith("control_")]
        self.assertEqual((sum(f.split == "dev" for f in faults), sum(f.split == "heldout" for f in faults)), (12, 8))
        self.assertEqual((sum(f.split == "dev" for f in controls), sum(f.split == "heldout" for f in controls)), (2, 2))

    def test_recorded_labels_match_the_catalog(self):
        for fault in FAULTS:
            path = Path(run.HERE, "cases", fault.name, "label.json")
            if path.exists():
                self.assertEqual(json.loads(path.read_text()), fault.label(), fault.name)

    def test_names_do_not_reach_the_agent(self):
        for fault in FAULTS:
            path = Path(run.HERE, "cases", fault.name, "alert.json")
            if path.exists() and fault.fault_type:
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
