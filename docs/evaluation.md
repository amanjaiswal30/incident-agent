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
| Right team | The team that would be paged owns the cause. Paging nobody is right if the on-call team owns it |
| Wrong team paged | Another team would have been woken for nothing |
| Input from the cache | Share of the input tokens charged at the lower price |
| Mean cost | Average per run. "unknown" if any run has no known price; see [Tokens and cost](cost.md) |
| Cost per correct answer | The cost of all runs, wrong ones included, divided by the correct ones |

The table shows counts next to percentages. With 8 held-out faults, one case is 12.5 points.

## Rules

1. Tune prompts on the development cases only.
2. The version changes by itself with every prompt or setting that matters, and is stored with each run.
3. Run the held-out cases once, when the prompts are final, and publish that number whatever it is.
4. After changing prompts because of a held-out result, those cases are development cases. Record new ones.

## Did a cost change hurt accuracy?

Score the development cases before and after, with the same model, and choose the first run under **Compare with** in the report. Compare **Root cause correct** first and **Cost per correct answer**
second. Results from different prompt versions are different experiments. The version ends in a
checksum of the settings in `agent-service/config/agent.yml` that influence a result, so changing a limit changes it too.

## Read the report

`evals/run.py` prints a table and saves it under `evals/results/`. The same result is on http://localhost:8083 under **Evaluation report**, with
more detail, and it fills in while the evaluation runs:

1. **The result**, and how much one single case changes it.
2. **Compared with an earlier report:** which cases became better or worse. This is the answer to "did my change help?".
3. **What went wrong:** the right answer, what the agent said and why, with a link to the whole investigation.
4. **Every case**, with each run.

**Print or save as PDF** makes a copy to share. Read the mistakes before the percentage. They show what to improve.

## Practice faults and evaluations

| | `faults.py inject random` and `drill` | `evals/run.py` |
| --- | --- | --- |
| Where | The live demo system | Recorded incidents |
| Shows | That everything works together: alert, tools, model, fix | How accurate the agent is |
| Repeatable | No. Every run differs a little | Yes. The same data each time, so two versions can be compared |
| Speed | Several minutes per fault | As fast as the model |

Practice faults come only from the development cases, so nobody tunes the agent on a held-out one by accident. Both store their
result with the investigation. The **Analytics** page counts them separately, by model and prompt version.

## Do the runbooks help?

Run the development cases with and without `--no-runbook`. The runbooks were written by the author of the faults, so expect a larger effect
here than in real life. Never change a runbook because of a held-out case.

## Do lessons help?

```
python3 evals/run.py --learn --strategies AGENT    # save every wrong development answer as a lesson
python3 evals/run.py --split heldout               # without lessons
python3 evals/run.py --split heldout --lessons     # with them
```

Development scores with lessons only show that the agent can look up an answer it was given. The held-out comparison shows
whether it learned something general. The runner refuses to learn from held-out cases. Both held-out runs together count as
the one final look.

With a hosted model the runner asks before it sends anything. `--allow-outside` answers yes in advance.

## With GitHub Actions

Start the **Evaluate** workflow. Without the secret `LLM_API_KEY` it uses the free local model on GitHub's CPU, which is slow:
choose a few cases. With the secret it uses a hosted model; the variables `LLM_PROVIDER`, `LLM_BASE_URL` and `LLM_MODEL` are optional.

## Recording again

Needed after changing a tool's data source or a fault. Start the **Record cases** workflow, or locally:

```
docker compose -f docker-compose.yml -f infra/compose.fake-model.yml up -d --build
python3 faults/faults.py record poison_message
```
