package io.kalachakra.dispatch.domain;

import java.time.Instant;

/** A committed tenant notification; its external ID is the idempotency key. */
public record EventReceipt(String id,String tenantId,String eventId,String eventName,String source,
                           Instant receivedAt,int matchedJobs,int triggeredJobs,int skippedJobs) {}
