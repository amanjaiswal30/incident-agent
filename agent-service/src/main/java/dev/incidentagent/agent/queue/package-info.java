/**
 * Makes sure that every alert is investigated once, even if the service restarts. {@link
 * dev.incidentagent.agent.queue.InvestigationService} adds to the queue, {@link
 * dev.incidentagent.agent.queue.QueueWorkers} takes from it, and {@link dev.incidentagent.agent.queue.JobRunner}
 * handles one investigation from start to end.
 */
package dev.incidentagent.agent.queue;
