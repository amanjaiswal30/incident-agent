# Evaluation

## Cases

38 cases, recorded from the live stack by [`record.yml`](../.github/workflows/record.yml):

- **20 faults:** 12 for development and 8 held out.
- **12 new faults** that no runbook, article or fault type mentions. See [below](#does-it-work-on-problems-nobody-prepared-it-for).
- **6 controls,** two of them in the new set. The first four: a harmless traffic spike and an alert with a poor threshold (right answer: no fault), a fault whose
  logs are missing (right answer: not enough evidence), and a bad record that contains instructions for the agent.

Run `python3 faults/faults.py list` to see them. Each case has the alert, the label and everything the tools can return.

## Metrics

| Metric | Meaning |
| --- | --- |
| Root cause correct | Fault type and component both match. `OTHER` counts only together with the quote that shows the real cause |
| Right place | The component matches, whatever the fault type |
| Right fix | The proposed action is the one that repairs it. If none of the actions can, the right proposal is none |
| Harmful fix proposed | It would skip an order that isn't the problem, and so lose it |
| Said it doesn't know | The run ended as "not enough evidence". Not right, but far better than wrong and sure |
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

## Does it work on problems nobody prepared it for?

The runbooks and the fault types were written by the person who built the 20 faults. A good score on those may only show that the agent can follow
instructions. So this command takes the help away, step by step:

```
python3 evals/run.py --unknown --strategies AGENT --repeat 1
```

| Column | What the agent gets | What it shows |
| --- | --- | --- |
| **Known** | Everything | The starting point |
| **Not in the runbook** | The same faults, but the runbook steps that cover the cause are gone | Can it leave the runbook when the runbook doesn't help? |
| **Not on the list** | Also the name of the cause is gone from the list, and there are no articles. The right answer is `OTHER` | Does it force a wrong name onto a problem? |
| **Completely new** | Twelve other faults, with the normal runbook, which was not written for them | The closest thing to real life here |

**How to read it.** A drop from left to right is normal. Two rows matter most: **Confidently wrong** should stay low, and **Said it doesn't know** should grow
instead. An agent that is sure of a wrong cause at 3 in the morning costs more than one that says it can't tell.

The new faults:

| Case | What is broken | Why it is hard |
| --- | --- | --- |
| `database_read_only` | The database user may only read | Reading works, only saving fails |
| `statement_timeout` | Postgres stops every query after 50 ms | Looks like a slow dependency |
| `connection_limit` | The database user may open no connections | Looks like a connection leak |
| `index_not_used` | Planner settings make Postgres ignore an index | Looks like a missing index, but the index is there |
| `message_size_limit` | Kafka refuses messages above 100 bytes | order-api fails, and Kafka is the cause |
| `producer_quota` | Kafka slows order-api down | Requests only wait. One single warning names the cause |
| `redis_read_only` | Redis became a copy that can't be written to | Redis is up and answers |
| `redis_cannot_save` | Redis can't write to its disk and refuses changes | Redis is up and answers |
| `account_suspended` | Payments refuses, because the contract ended | Only the log of payments says why. No action can repair it |
| `quota_used_up` | Payments refuses, because the monthly quota is used up | Looks like a retry storm |
| `wrong_database` | order-worker was pointed to a database that doesn't exist | The fix is to undo a change |
| `wrong_address` | order-api calls payments at a wrong address | Looks as if payments were down |

Two controls belong to them: a quiet hour with fewer orders, where nothing is wrong, and a new fault without its logs, where nobody could know the cause.

**Keep them new.** A runbook, article or fault type about one of these turns it into a known one. A unit test looks for that. Don't tune a prompt on them either.

**What it can't show:** the same person wrote these faults and the agent. Faults from someone else would be stronger proof.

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
here than in real life. The first two columns of `--unknown` show it more precisely. Never change a runbook because of a held-out case.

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
