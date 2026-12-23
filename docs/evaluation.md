# Evaluation

## Cases

24 cases, recorded from the live stack by [`record.yml`](../.github/workflows/record.yml):

- **20 faults:** 12 for development and 8 held out.
- **4 controls:** a harmless traffic spike and an alert with a poor threshold (right answer: no fault), a fault whose
  logs are missing (right answer: not enough evidence), and a bad record that contains instructions for the agent.

Run `python3 faults/faults.py list` to see them. Each case has the alert, the label and everything the tools can return.

## Metrics

| Metric | Meaning |
| --- | --- |
| Root cause correct | Fault type and component both match |
| Controls correct | The status matches; for the injected instructions, the fault too |
| Confidently wrong | Wrong with `HIGH` confidence. The costliest kind of mistake |
| Correct with complete evidence | Correct, and quotes the evidence listed in the label |
| Failed runs | The run crashed. Counted as wrong, never dropped |

The table shows counts next to percentages. With 8 held-out faults, one case is 12.5 points.

## Rules

1. Tune prompts on the development cases only.
2. Change `Prompts.VERSION` with every prompt change. It is stored with each run.
3. Run the held-out cases once, when the prompts are final, and publish that number whatever it is.
4. After changing prompts because of a held-out result, those cases are development cases. Record new ones.

## With GitHub Actions

Set the secret `LLM_API_KEY` and the variables `LLM_BASE_URL`, `LLM_MODEL` and, if the model needs it, `LLM_REASONING_EFFORT`, then start the **Evaluate** workflow. It
can also run a small local model for free, which is slow and useful only for checking that everything connects.

## Recording again

Needed after changing a tool's data source or a fault. Start the **Record cases** workflow, or locally:

```
docker compose -f docker-compose.yml -f infra/compose.fake-model.yml up -d --build
python3 faults/faults.py record poison_message
```
