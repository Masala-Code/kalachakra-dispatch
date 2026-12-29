package io.kalachakra.dispatch.engine;

import io.kalachakra.dispatch.domain.*;
import io.kalachakra.dispatch.domain.calendar.*;
import io.kalachakra.dispatch.repository.ScheduleRepository;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RepositoryBoundaryTest {
    private static final class InMemoryRepository implements ScheduleRepository {
        final Map<String,Schedule> values=new HashMap<>();
        final List<Fire> fires=new ArrayList<>();
        Instant clock=Instant.parse("2027-01-01T00:00:00Z");
        public Instant now(){return clock;}
        public void insert(Schedule schedule){values.put(schedule.id(),schedule);}
        public Optional<Schedule> get(String id){return Optional.ofNullable(values.get(id));}
        public List<Schedule> due(Instant now,int limit){return values.values().stream().filter(s->!s.paused()&&!s.nextFire().isAfter(now)).limit(limit).toList();}
        public Optional<SingleBusinessCalendar> calendar(String id){return Optional.empty();}
        public boolean change(Schedule before,Schedule after,List<Fire> newFires,List<MisfireAudit> audit){
            if(!Objects.equals(values.get(before.id()),before))return false;
            values.put(after.id(),after);fires.addAll(newFires);return true;
        }
    }
    @Test void engineWorksWithoutJdbcImplementation()throws Exception{
        var repo=new InMemoryRepository();var scheduler=new Scheduler(repo,Duration.ZERO);
        var schedule=scheduler.create("tenant.job","* * * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1);
        repo.clock=schedule.nextFire();
        assertEquals(1,scheduler.tick(10));
        assertEquals(1,repo.fires.size());
        assertEquals(0,scheduler.tick(10));
        assertTrue(repo.get("tenant.job").orElseThrow().nextFire().isAfter(repo.clock));
    }
    @Test void calendarInputUsesDomainIdentifiers(){
        var input=new CalendarInput("india",2,"India",null,null,EnumSet.range(DayOfWeek.MONDAY,DayOfWeek.FRIDAY),4,List.of());
        var calendar=input.toCalendar("finance");
        assertEquals("finance.india-v2",calendar.id());
        assertEquals("finance.india",calendar.logicalId());
        assertEquals(input,CalendarInput.from("finance",calendar));
        assertThrows(IllegalArgumentException.class,()->input.toCalendar("bad.tenant"));
    }
}
