package io.kalachakra.dispatch.domain;
import java.time.Instant;

/** A decision record or bounded range (range need not contain a fire on every instant). */
public record MisfireAudit(String id,String scheduleId,Instant from,Instant through,Instant observedAt,Action action,String fireId) {
    public enum Action { SKIPPED, FIRED_LATE, COALESCED, CATCH_UP_LIMIT, HELD, TOO_LATE, PAUSED_SKIPPED, RELEASED, DROPPED }
}
