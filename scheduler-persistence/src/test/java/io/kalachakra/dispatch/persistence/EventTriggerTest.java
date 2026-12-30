package io.kalachakra.dispatch.persistence;

import io.kalachakra.dispatch.domain.*;
import io.kalachakra.dispatch.domain.calendar.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

class EventTriggerTest {
    private JdbcDataSource data(){
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:event-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");return ds;
    }
    private PlatformStore setup(JdbcDataSource ds){
        var db=new PlatformStore(ds,Duration.ZERO);db.initializeH2();
        db.createTenant("finance");db.createGroup("finance","linux");return db;
    }
    private void mq(PlatformStore db,String job,boolean paused){
        db.createJob(new PlatformStore.Job("finance",job,"linux","echo","configured",1),null,ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1,paused,"FILE_RECEIVED");
    }
    @Test void fanoutTenantIsolationAndIdempotency(){
        var ds=data();var db=setup(ds);
        mq(db,"one",false);mq(db,"paused",true);
        db.createJob(new PlatformStore.Job("finance","http",null,null,"{}",1,DispatchType.HTTP,
            new HttpDispatch("https://example.org/run","POST",10,null,false,0)),null,ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1,false,"FILE_RECEIVED");
        db.createTenant("risk");db.createGroup("risk","linux");
        db.createJob(new PlatformStore.Job("risk","other","linux","echo","configured",1),null,ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1,false,"FILE_RECEIVED");
        var first=db.submitEvent("finance","evt-1","FILE_RECEIVED","producer");
        assertFalse(first.duplicate());assertEquals(3,first.receipt().matchedJobs());assertEquals(2,first.receipt().triggeredJobs());assertEquals(1,first.receipt().skippedJobs());
        var duplicate=db.submitEvent("finance","evt-1","FILE_RECEIVED","producer");
        assertTrue(duplicate.duplicate());assertEquals(first.receipt(),duplicate.receipt());
        assertThrows(ConcurrentModificationException.class,()->db.submitEvent("finance","evt-1","DIFFERENT","producer"));
        assertEquals(1,db.outboxDue(10,DispatchType.MQ).size());assertEquals(1,db.outboxDue(10,DispatchType.HTTP).size());
        assertEquals(0,db.schedules.fires("risk.other").size());
        assertEquals(Fire.Kind.EVENT,db.schedules.fires("finance.one").getFirst().kind());
        assertEquals(first.receipt().id(),db.schedules.fires("finance.one").getFirst().eventReceiptId());
        assertEquals(2,db.event("finance","evt-1").executions().size());
        assertEquals(1,db.events("finance",10).size());
        assertEquals(0,db.scheduler.tick(100));
        assertEquals(0,db.submitEvent("finance","no-match","UNKNOWN","producer").receipt().matchedJobs());
        db.scheduler.resume("finance.paused");
        assertEquals(3,db.submitEvent("finance","evt-2","FILE_RECEIVED","producer").receipt().triggeredJobs());
        assertEquals(2,db.schedules.fires("finance.one").size());
    }
    @Test void twoInstancesAndConcurrentDuplicate() throws Exception {
        var ds=data();var first=setup(ds);mq(first,"one",false);
        var second=new PlatformStore(ds,Duration.ZERO);
        try(var executor=Executors.newFixedThreadPool(2)){
            var start=new CountDownLatch(1);
            var a=executor.submit(()->{start.await();return first.submitEvent("finance","same","FILE_RECEIVED","producer");});
            var b=executor.submit(()->{start.await();return second.submitEvent("finance","same","FILE_RECEIVED","producer");});
            start.countDown();var x=a.get(10,TimeUnit.SECONDS);var y=b.get(10,TimeUnit.SECONDS);
            assertEquals(x.receipt(),y.receipt());assertNotEquals(x.duplicate(),y.duplicate());
        }
        assertEquals(1,first.schedules.fires("finance.one").size());assertEquals(1,first.events("finance",10).size());
        assertEquals(1,first.outboxDue(10).size());
    }
    @Test void rollbackAndRetry(){
        var ds=data();var db=setup(ds);mq(db,"one",false);mq(db,"two",false);
        var jdbc=new JdbcTemplate(ds);
        jdbc.execute("ALTER TABLE executions ADD CONSTRAINT reject_two CHECK (schedule_id <> 'finance.two')");
        assertThrows(RuntimeException.class,()->db.submitEvent("finance","retry","FILE_RECEIVED","producer"));
        assertTrue(db.events("finance",10).isEmpty());assertTrue(db.schedules.fires("finance.one").isEmpty());assertTrue(db.outboxDue(10).isEmpty());
        jdbc.execute("ALTER TABLE executions DROP CONSTRAINT reject_two");
        assertEquals(2,db.submitEvent("finance","retry","FILE_RECEIVED","producer").receipt().triggeredJobs());
    }
    @Test void calendarsForecastManualAndReplacement(){
        var ds=data();var db=setup(ds);mq(db,"one",false);
        var today=db.schedules.now().atZone(ZoneOffset.UTC).toLocalDate();
        db.schedules.createCalendar(new SingleBusinessCalendar("finance.closed",EnumSet.allOf(DayOfWeek.class),Set.of(today),Set.of(),1));
        db.scheduler.assignCalendar("finance.one","finance.closed",BusinessCalendar.Rule.BUSINESS_DAY);
        assertEquals(1,db.submitEvent("finance","closed","FILE_RECEIVED","producer").receipt().skippedJobs());
        var s=db.schedules.get("finance.one").orElseThrow();
        assertNull(s.cron());assertEquals(ScheduleSettings.NEVER,s.nextFire());
        assertEquals("FILE_RECEIVED",s.settings().eventName());
        var forecast=db.scheduler.forecast(List.of(s),null,db.schedules.now().plus(Duration.ofDays(1)),10);
        assertTrue(forecast.notes().stream().anyMatch(n->n.status().equals("WAITING_FOR_EVENT")));
        db.scheduler.pause("finance.one");
        assertEquals(Fire.Kind.MANUAL,db.scheduler.trigger("finance.one").kind());
        db.scheduler.assignCalendar("finance.one",null,null);
        db.scheduler.update("finance.one","0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1);
        assertNull(db.schedules.get("finance.one").orElseThrow().settings().eventName());
        assertEquals(0,db.submitEvent("finance","converted","FILE_RECEIVED","producer").receipt().matchedJobs());
        db.scheduler.setTrigger("finance.one",ScheduleSettings.Trigger.EVENT,null,0,"FILE_RECEIVED");
        assertEquals("FILE_RECEIVED",db.schedules.get("finance.one").orElseThrow().settings().eventName());
    }
}
