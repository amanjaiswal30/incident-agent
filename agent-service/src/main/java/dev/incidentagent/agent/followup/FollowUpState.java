package dev.incidentagent.agent.followup;

/** Stored with the investigation. The first two are open, the others are final. */
public enum FollowUpState { WAITING_FOR_APPROVAL, VERIFYING, RESOLVED, NOT_RESOLVED, NOT_VERIFIED, CLEARED_ALONE, REJECTED, EXPIRED, FAILED, UNKNOWN }
