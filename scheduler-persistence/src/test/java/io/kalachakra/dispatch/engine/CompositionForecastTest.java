package io.kalachakra.dispatch.engine;

import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.domain.ScheduleSettings;
import io.kalachakra.dispatch.domain.calendar.BusinessCalendar;
import io.kalachakra.dispatch.domain.calendar.CalendarComposition;
import io.kalachakra.dispatch.domain.calendar.CompositeBusinessCalendar;
import io.kalachakra.dispatch.domain.calendar.SingleBusinessCalendar;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CompositionForecastTest {
    private static JdbcStore store()throws Exception {
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new JdbcStore(ds);db.initialize();return db;
    }
    private static LocalDate futureMonday(JdbcStore db)throws Exception{
        return db.now().atOffset(ZoneOffset.UTC).toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY)).plusWeeks(1);
    }
    private static Instant at(LocalDate d,int hour){return d.atTime(hour,0).toInstant(ZoneOffset.UTC);}
    private static SingleBusinessCalendar cal(String id,LocalDate start,LocalDate end,Set<LocalDate> holidays){
        return new SingleBusinessCalendar(id,EnumSet.range(DayOfWeek.MONDAY,DayOfWeek.FRIDAY),holidays,Set.of(),1,id,1,id,start,end,Map.of());
    }
    private static List<Instant> times(Scheduler.Forecast forecast){return forecast.occurrences().stream().map(Scheduler.ForecastOccurrence::scheduledAt).toList();}
    @Test void andOrExclusionPersistenceAndActualFire()throws Exception {
        var db=store();var monday=futureMonday(db);var end=monday.plusDays(6);
        db.createCalendar(cal("finance.india",monday,end,Set.of(monday.plusDays(1))));
        db.createCalendar(cal("finance.uk",monday,end,Set.of(monday.plusDays(2))));
        db.createCalendar(cal("finance.blackout",monday,end,Set.of(monday)));
        var s=new Scheduler(db,Duration.ZERO);s.create("finance.job","0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,3);
        var and=new CalendarComposition(CalendarComposition.Mode.AND,List.of("finance.india","finance.uk"),List.of("finance.blackout"));
        var job=s.assignCalendars("finance.job",and,BusinessCalendar.Rule.BUSINESS_DAY);
        assertEquals(at(monday.plusDays(3),9),job.nextFire());
        db.initialize();assertEquals(and,db.get(job.id()).orElseThrow().calendarComposition());
        assertEquals(1,db.calendarAssignments("finance.blackout").size());
        assertEquals(3,db.expiringAssignedCalendars(end));
        var snapshot=db.get(job.id()).orElseThrow();
        var forecast=s.forecast(List.of(snapshot),at(monday,0),at(end.plusDays(1),0),100);
        assertEquals(List.of(at(monday.plusDays(3),9),at(monday.plusDays(4),9)),times(forecast));
        assertEquals(snapshot,db.get(job.id()).orElseThrow());assertTrue(db.fires(job.id()).isEmpty());
        assertEquals(1,s.tickAt(job.nextFire(),10));assertEquals(0,s.tickAt(job.nextFire(),10));
        assertEquals(at(monday.plusDays(4),9),db.get(job.id()).orElseThrow().nextFire());
        assertEquals(and,s.setOverlap(job.id(),ScheduleSettings.Overlap.WAIT,1).calendarComposition());
        s.pause(job.id());s.resume(job.id());assertEquals(and,db.get(job.id()).orElseThrow().calendarComposition());
        var or=new CalendarComposition(CalendarComposition.Mode.OR,and.include(),and.exclude());
        var changed=s.assignCalendars(job.id(),or,BusinessCalendar.Rule.BUSINESS_DAY);
        assertEquals(or,changed.calendarComposition());
        assertEquals(List.of(at(monday.plusDays(1),9),at(monday.plusDays(2),9),at(monday.plusDays(3),9),at(monday.plusDays(4),9)),
            times(s.forecast(List.of(changed),at(monday,0),at(end.plusDays(1),0),100)));
        var cleared=s.assignCalendars(job.id(),null,null);
        assertNull(cleared.calendarComposition());assertTrue(db.calendarAssignments("finance.blackout").isEmpty());
        assertEquals(0,db.expiringAssignedCalendars(end));
        assertThrows(NoSuchElementException.class,()->s.assignCalendars(job.id(),new CalendarComposition(CalendarComposition.Mode.AND,List.of("missing"),List.of()),BusinessCalendar.Rule.BUSINESS_DAY));
        assertThrows(IllegalArgumentException.class,()->new CalendarComposition(CalendarComposition.Mode.AND,List.of("finance.india"),List.of("finance.india")));
        assertEquals(cleared,db.get(job.id()).orElseThrow());
    }
    @Test void combinedRulesAndValidity(){
        var jan=LocalDate.of(2027,1,1);var end=jan.withDayOfMonth(31);
        var a=cal("a",jan,end,Set.of(LocalDate.of(2027,1,29)));
        var b=cal("b",jan,end,Set.of(LocalDate.of(2027,1,28)));
        var combined=new CompositeBusinessCalendar(CalendarComposition.Mode.AND,List.of(a,b),List.of(),BusinessCalendar.Rule.LAST_BUSINESS_DAY);
        assertTrue(combined.allows(LocalDate.of(2027,1,27),BusinessCalendar.Rule.LAST_BUSINESS_DAY));
        assertEquals(Optional.of(LocalDate.of(2027,1,27)),combined.adjustedDate(end,BusinessCalendar.Rule.PRECEDING_BUSINESS_DAY));
        var disjoint=cal("c",jan.plusMonths(1),end.plusMonths(1),Set.of());
        var any=new CompositeBusinessCalendar(CalendarComposition.Mode.OR,List.of(a,disjoint),List.of(),BusinessCalendar.Rule.BUSINESS_DAY);
        assertTrue(any.isBusinessDay(LocalDate.of(2027,2,1)));
        assertFalse(combined.validOn(LocalDate.of(2027,2,1)));
        var blackout=cal("x",jan,jan.plusDays(5),Set.of());
        var covered=new CompositeBusinessCalendar(CalendarComposition.Mode.OR,List.of(a,b),List.of(blackout),BusinessCalendar.Rule.BUSINESS_DAY);
        assertFalse(covered.validOn(jan.plusDays(6)));
    }
    @Test void aggregateLimitWindowAndFixedDelayForecast()throws Exception {
        var db=store();var monday=futureMonday(db);var s=new Scheduler(db,Duration.ZERO);
        for(var id:List.of("a","b","delay","paused","once")){
            s.create(id,"0 9,10 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.CATCH_UP,3);
        }
        s.setWindow("a",LocalTime.of(10,0),LocalTime.of(11,0));
        s.setTrigger("delay",ScheduleSettings.Trigger.FIXED_DELAY,at(monday,8),3600000);
        s.setTrigger("once",ScheduleSettings.Trigger.ONCE,at(monday,8),0);
        s.pause("paused");
        var snapshots=db.list();var report=s.forecast(snapshots,at(monday,0),at(monday.plusDays(2),0),4);
        assertEquals(List.of("delay","once","b","a"),report.occurrences().stream().map(Scheduler.ForecastOccurrence::scheduleId).toList());
        assertTrue(report.truncated());assertEquals(4,report.hourlyUtcCounts().values().stream().mapToInt(Integer::intValue).sum());
        assertTrue(report.notes().stream().anyMatch(n->n.status().equals("PAUSED")));
        assertTrue(report.notes().stream().anyMatch(n->n.status().equals("FIXED_DELAY_NEXT_ONLY")));
        assertEquals(snapshots,db.list());
        assertEquals(1,s.forecast(List.of(db.get("delay").orElseThrow()),at(monday,0),at(monday.plusDays(2),0),100).occurrences().size());
        assertTrue(db.fires("a").isEmpty());assertTrue(db.audit("a",10).isEmpty());
    }
    @Test void assignmentCasPreservesSnapshot()throws Exception{
        var db=store();var monday=futureMonday(db);
        db.createCalendar(cal("a",monday,monday.plusDays(30),Set.of()));
        db.createCalendar(cal("b",monday,monday.plusDays(30),Set.of()));
        var s=new Scheduler(db,Duration.ZERO);s.create("job","0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1);
        var a=s.assignCalendars("job",new CalendarComposition(CalendarComposition.Mode.AND,List.of("a"),List.of()),BusinessCalendar.Rule.BUSINESS_DAY);
        var b=s.assignCalendars("job",new CalendarComposition(CalendarComposition.Mode.OR,List.of("b"),List.of()),BusinessCalendar.Rule.BUSINESS_DAY);
        var stale=new Schedule(a.id(),a.cron(),a.zone(),a.policy(),a.catchUpLimit(),true,a.nextFire(),a.version()+1,a.calendarId(),a.calendarRule(),a.settings(),a.calendarComposition());
        assertFalse(db.change(a,stale,List.of()));
        assertEquals(b,db.get("job").orElseThrow());
        assertTrue(db.calendarAssignments("a").isEmpty());
        assertEquals(1,db.calendarAssignments("b").size());
    }
    @Test void forecastRespectsDaylightSavingAndComposition()throws Exception{
        var db=store();var s=new Scheduler(db,Duration.ZERO);
        int year=db.now().atOffset(ZoneOffset.UTC).getYear()+1;
        var spring=LocalDate.of(year,3,31).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
        var autumn=LocalDate.of(year,10,31).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
        for(var id:List.of("a","b"))db.createCalendar(new SingleBusinessCalendar(id,EnumSet.allOf(DayOfWeek.class),Set.of(),Set.of(),1));
        s.create("dst","30 2 * * *",ZoneId.of("Europe/Berlin"),Schedule.MisfirePolicy.SKIP,1);
        var x=s.assignCalendars("dst",new CalendarComposition(CalendarComposition.Mode.AND,List.of("a","b"),List.of()),BusinessCalendar.Rule.BUSINESS_DAY);
        var a=s.forecast(List.of(x),at(spring.minusDays(1),0),at(spring.plusDays(2),0),10);
        assertEquals(2,a.occurrences().size());assertFalse(a.occurrences().stream().anyMatch(o->o.localTime().startsWith(spring.toString())));
        var b=s.forecast(List.of(x),at(autumn.minusDays(1),0),at(autumn.plusDays(2),0),10);
        assertEquals(3,b.occurrences().size());
        assertEquals(autumn.atTime(2,30).toInstant(ZoneOffset.ofHours(2)),b.occurrences().get(1).scheduledAt());
    }
    @Test void h2RepeatedInitializationPreservesSingleCalendarAssignment()throws Exception{
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");
        var db=new JdbcStore(ds);db.initialize();
        var s=new Scheduler(db,Duration.ZERO);s.create("job","0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1);
        db.createCalendar(new SingleBusinessCalendar("legacy",EnumSet.allOf(DayOfWeek.class),Set.of(),Set.of(),1));
        var assigned=s.assignCalendar("job","legacy",BusinessCalendar.Rule.BUSINESS_DAY);
        db.initialize();assertEquals(assigned,db.get("job").orElseThrow());
        assertEquals(1,db.calendarAssignments("legacy").size());
    }
}
