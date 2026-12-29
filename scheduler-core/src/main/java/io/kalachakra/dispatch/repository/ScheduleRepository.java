package io.kalachakra.dispatch.repository;

import io.kalachakra.dispatch.domain.*;
import io.kalachakra.dispatch.domain.calendar.SingleBusinessCalendar;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Scheduling storage contract. A change must atomically compare the version, advance the schedule, and persist fires and audit. */
public interface ScheduleRepository {
    Instant now();
    void insert(Schedule schedule);
    Optional<Schedule> get(String id);
    List<Schedule> due(Instant now,int limit);
    Optional<SingleBusinessCalendar> calendar(String id);
    boolean change(Schedule before,Schedule after,List<Fire> fires,List<MisfireAudit> audit);
    default boolean change(Schedule before,Schedule after,List<Fire> fires) {
        return change(before,after,fires,List.of());
    }
}
