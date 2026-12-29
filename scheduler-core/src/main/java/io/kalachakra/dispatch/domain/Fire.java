package io.kalachakra.dispatch.domain;
import java.time.Instant;

public record Fire(String id, String scheduleId, Instant scheduledAt, Instant recordedAt, Kind kind) {
    public enum Kind { SCHEDULED, MISFIRE, MANUAL, HELD }
}
