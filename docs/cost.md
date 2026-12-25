# Tokens and cost

A hosted model charges per token. This page explains where the tokens go, what the agent does about it, and what was left
out on purpose.

## Where the tokens go

The model remembers nothing between calls. Every call sends the instructions, the tool list and all earlier results again.
In a typical investigation that fixed part, about 1,800 tokens, was sent 7 times and made up most of the input.

## What the agent does

| Change | How | Where |
| --- | --- | --- |
| **Measures** | Stores input, cached and output tokens and the cost after every model call, so crashed runs count too | `Tokens`, `Prices`, `InvestigationStore` |
| **Caches the prompt** | The provider charges less for the start of a request it has just seen | `ModelClient` |
| **Keeps the start identical** | The tool list has a fixed order and doesn't change at a limit | `InvestigationTools`, `InvestigationRun` |
| **Runs a whole step at once** | The checks of a runbook step need no model call each. The first step is included with the alert | `Runbook`, `RunbookProgress` |
| **Asks for several results at once** | The prompt allows it when the checks don't depend on each other | `Prompts` |
| **Shortens results** | Log lines that differ only in numbers or IDs become one line with a count. So do identical idle database sessions | `LogTools`, `DatabaseTools` |

Limits on calls, tokens, time and result length cap one investigation. `daily-budget-usd` caps all of them together: once it is
reached, new investigations are declined for the rest of the 24 hours. It counts only models with a known price.

### Caching differs per provider

| Provider | Caching | What we do |
| --- | --- | --- |
| OpenAI, Gemini, Groq | Automatic | Keep the start of the request identical |
| Claude | Only when the request marks what to cache | Mark the tools, the instructions, the opening message and the newest tool result |
| Others | Depends on the provider | Nothing. Cached tokens are shown if the provider reports them |
| Local model | No bill | Nothing |

### What must not be lost

Merging log lines could hide the difference between one bad record and many. So partitions are never merged, and the line says
how many different offsets it covers. A blocked database session is never folded into the idle ones. CI checks that every
recorded case still shows the evidence its label asks for.

## Look at your own numbers

The **Analytics** page on http://localhost:8083 shows cost over time, cost per investigation, how the input grows with each model call, how
much came from the cache, and which tool returns the most text. `GET /api/analytics?days=7&evaluations=false` returns the same numbers.

They come from the database of the agent. A separate analytics service would only copy them. That is worth it once other systems need the
data, or once heavy queries slow the agent down.

## Estimated effect

| | Input tokens per investigation | 1,000 investigations at $0.10 / $0.50 | At $2 / $10 |
| --- | --- | --- | --- |
| Before, no caching | 18,400 | $2.20 | $43.90 |
| Before, with caching | 18,400 | $0.94 | $17.40 |
| **Now, with caching** | **10,600** | **$0.72** | **$13.60** |

Prices are dollars per million input and output tokens. OpenAI cached automatically before this change too, so its starting
point is the second row. Claude's was the first.

**The estimate was made before runbooks existed.** A step brings two or three results at once, so an incident that is found early
costs less, and one that needs every step costs more.

**These are estimates, not bills.** They replay the first 24 recorded cases with six fixed checks, count one token per 3.6
characters, and assume that every possible cache hit happens. No hosted model was called. A real model chooses its own checks, so
measure with your own.

**The effect on accuracy hasn't been measured.** Fewer tokens are only a saving if the answers stay right.

## See the real numbers

- **One investigation:** the top of its page shows tokens and cost, and each model call in the story shows its own.
- **Many of them:** the **Analytics** page, with the cached share and the input of each model call.
- **Saying why** costs a few dozen output tokens for each check. It is there for people and not for the model.
- **An evaluation:** the results table has the cached share, the mean cost and the **cost per correct answer**. Wrong runs cost
  money too, so they count towards it. It is the number to compare models with: a cheap model that is often wrong can cost more.

Prices for the four default models are in [`agent-service/config/agent.yml`](../agent-service/config/agent.yml) and were checked in December 2026. Gemini's is the one that starts in January
2027. For another model, or after a price change, edit that list, or set `LLM_PRICES` in `.env`: four numbers in dollars per million tokens, for
input, cached input, cache write and output.

```
LLM_PRICES=2.00,0.10,2.50,10.00
```

Without a known price the cost shows as unknown, never as zero. Surcharges for very long prompts and storage fees for caches
aren't included.

## Why the history isn't summarized

Replacing old messages with a summary is called **context compaction**. It helps in long conversations, such as a coding agent
with hundreds of steps. Here it was tried on the same recordings and made each investigation about 20% more expensive:

- **The history is short.** With at most 15 tool calls, the fixed part is larger, and a summary doesn't shrink it.
- **Writing the summary costs a call**, and output tokens cost five times as much as input here.
- **It breaks the cache.** Everything after the change is charged at the full price again.
- **It loses evidence.** The diagnosis must quote results exactly, and a summary no longer contains them.

The agent shortens each result once, before it enters the history. That gives the benefit without these costs. Compaction would be
worth another look if investigations grew to dozens of steps.

## Also left out

| Idea | Why not |
| --- | --- |
| Reuse an old answer for a similar alert | The same lag alert has many possible causes. A fast wrong answer is worse than none |
| Fine-tune a small model | 38 cases are far too few, and it would learn the test |
| Send easy cases to a cheap model and hard ones to a strong one | Promising, but choosing well needs accuracy numbers first |
| Batch prices | Batches can take hours. An alert can't wait |
