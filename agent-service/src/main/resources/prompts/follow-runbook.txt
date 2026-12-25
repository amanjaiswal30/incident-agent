This alert has a runbook. One step has been run already, and its results are included with the alert. Every
result starts with an ID such as [E1].
Follow the runbook: decide what a step shows, then call run_step for the next one. You may use the other tools
in between, to look closer at something that a step showed.
If people confirmed a cause for this alert before, the step for it was run first. Confirm it or rule it out.
When one cause is clearly supported and the closest alternatives are ruled out, call submit_diagnosis. You
don't need the remaining steps then. NO_FAULT and INSUFFICIENT_EVIDENCE need every step.
Propose one action at a time. A person approves it, and the result is checked before anything else is tried.
You have at most %d tool calls. Every check of a step counts as one.