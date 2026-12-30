package io.kalachakra.dispatch.domain;
import java.time.Instant;

public record Fire(String id, String scheduleId, Instant scheduledAt, Instant recordedAt, Kind kind,String eventReceiptId) {
    public Fire(String id,String scheduleId,Instant scheduledAt,Instant recordedAt,Kind kind){this(id,scheduleId,scheduledAt,recordedAt,kind,null);}
    public enum Kind { SCHEDULED, MISFIRE, MANUAL, HELD, EVENT }
}
