package io.kalachakra.dispatch.persistence;

import io.kalachakra.dispatch.domain.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class DependencyTest {
    private final JdbcDataSource ds=new JdbcDataSource();
    private final PlatformStore db;
    private final JdbcTemplate jdbc;
    private static final String QUEUE="kalachakra.finance.batch";
    DependencyTest(){
        ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        db=new PlatformStore(ds,Duration.ofSeconds(30));db.initializeH2();
        jdbc=new JdbcTemplate(ds);db.createTenant("finance");db.createGroup("finance","batch");
        for(String job:List.of("a","b","c"))create(job,null);
    }
    private void create(String job,DeadlinePolicy deadline){
        db.createJob(new PlatformStore.Job("finance",job,"batch","echo","hello",3,DispatchType.MQ,null,deadline),
            "0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.HOLD,1);
    }
    private void configure(String job,String... parents){
        db.dependencies.configure("finance",job,new DependencyPolicy(List.of(parents),60));
    }
    private String fire(String job){return db.scheduler.trigger("finance."+job).id();}
    private String status(String id){return db.execution(id).orElseThrow().status();}
    private String outbox(String id){return jdbc.queryForObject("SELECT state FROM event_outbox WHERE id=?",String.class,id);}
    private void due(String id){jdbc.update("UPDATE executions SET dependency_check_at=0 WHERE id=?",id);}
    private PlatformStore.Execution claim(String id){return db.claimExecution(id,QUEUE,Duration.ofSeconds(60)).orElseThrow();}
    private void success(String id){assertTrue(db.finish(claim(id),true,"ok"));}
    private long now(){return db.schedules.now().toEpochMilli();}
    @Test void allSuccessAndEvidenceWithRetryAndDuplicateCallback(){
        configure("c","a","b");
        String a=fire("a"),b=fire("b"),c=fire("c");
        assertEquals("WAITING_DEPENDENCY",status(c));assertEquals("BLOCKED",outbox(c));
        assertFalse(db.outboxDue(100).contains(c));assertTrue(db.claimOutbox(c,Duration.ofSeconds(30)).isEmpty());
        assertTrue(db.claimExecution(c,QUEUE,Duration.ofSeconds(60)).isEmpty());
        success(a);
        var first=claim(b);assertTrue(db.complete(b,first.token(),first.attempts(),PlatformStore.Completion.RETRY,"retry"));
        assertEquals(0,db.dependencies.reconcile(100));
        var partial=db.dependencies.evaluation("finance","c",c);assertEquals(a,partial.requirements().getFirst().matchedExecutionId());
        assertNull(partial.requirements().getLast().matchedExecutionId());
        var second=claim(b);assertTrue(db.complete(b,second.token(),second.attempts(),PlatformStore.Completion.SUCCEEDED,"ok"));
        assertTrue(db.complete(b,second.token(),second.attempts(),PlatformStore.Completion.SUCCEEDED,"ok"));
        due(c);assertEquals(1,db.dependencies.reconcile(100));
        assertEquals("PENDING",status(c));assertEquals("READY",outbox(c));
        assertEquals(b,db.dependencies.evaluation("finance","c",c).requirements().getLast().matchedExecutionId());
        assertEquals(0,db.dependencies.reconcile(100));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM event_outbox WHERE id=?",Integer.class,c));
        success(c);
    }
    @Test void historicalSuccessRejectedAndLateSuccessDoesNotResurrect(){
        configure("c","a");
        String a=fire("a");success(a);
        jdbc.update("UPDATE fires SET scheduled_at=scheduled_at-172800000 WHERE id=?",a);
        String c=fire("c");assertEquals(0,db.dependencies.reconcile(10));
        jdbc.update("UPDATE executions SET dependency_timeout_at=?,dependency_check_at=0 WHERE id=?",now()-1000,c);
        String late=fire("a");success(late);
        assertEquals(1,db.dependencies.reconcile(10));assertEquals("SKIPPED",status(c));assertEquals("CANCELLED",outbox(c));
        assertTrue(db.execution(c).orElseThrow().result().contains("Dependency timeout"));
        assertNotNull(db.execution(c).orElseThrow().completedAt());
        assertEquals(0,db.dependencies.reconcile(10));
    }
    @Test void timelySuccessSurvivesSchedulerOutageAndConcurrentEvaluators()throws Exception{
        configure("c","a");String c=fire("c"),a=fire("a");success(a);
        long completion=db.execution(a).orElseThrow().completedAt();
        jdbc.update("UPDATE executions SET dependency_timeout_at=?,dependency_check_at=0 WHERE id=?",completion,c);
        var secondary=new PlatformStore(ds,Duration.ZERO);
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()){
            var x=threads.submit(()->db.dependencies.reconcile(10));var y=threads.submit(()->secondary.dependencies.reconcile(10));
            assertEquals(1,x.get()+y.get());
        }
        assertEquals("READY",outbox(c));assertEquals(a,db.dependencies.evaluation("finance","c",c).requirements().getFirst().matchedExecutionId());
    }
    @Test void policyChangeOnlyFutureFiresAndCycleRejected(){
        configure("b","a");configure("c","b");
        assertThrows(IllegalArgumentException.class,()->configure("a","c"));
        assertThrows(IllegalArgumentException.class,()->configure("a","a"));
        assertThrows(IllegalArgumentException.class,()->configure("a","b","b"));
        assertThrows(NoSuchElementException.class,()->configure("a","nonexistent"));
        String c=fire("c");
        db.dependencies.configure("finance","c",new DependencyPolicy(List.of(),0));
        assertEquals("WAITING_DEPENDENCY",status(c));assertEquals("b",db.dependencies.evaluation("finance","c",c).requirements().getFirst().prerequisiteJobId());
        assertEquals("READY",outbox(fire("c")));
        assertThrows(NoSuchElementException.class,()->db.dependencies.evaluation("finance","a",c));
    }
    @Test void concurrentConfigurationCannotCreateCycle()throws Exception{
        var secondary=new PlatformStore(ds,Duration.ZERO);
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()){
            var a=threads.submit(()->{try{configure("a","b");return true;}catch(IllegalArgumentException e){return false;}});
            var b=threads.submit(()->{try{secondary.dependencies.configure("finance","b",new DependencyPolicy(List.of("a"),60));return true;}catch(IllegalArgumentException e){return false;}});
            assertNotEquals(a.get(),b.get());
        }
    }
    @Test void directHttpCannotDispatchUntilPrerequisiteSuccess(){
        db.createJob(new PlatformStore.Job("finance","http",null,null,"{}",1,DispatchType.HTTP,
            new HttpDispatch("https://example.org/run","POST",10,null,false,0)),
            "0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1);
        configure("http","a");String id=fire("http");
        assertFalse(db.outboxDue(10,DispatchType.HTTP).contains(id));assertTrue(db.claimHttp(id,Duration.ofSeconds(30)).isEmpty());
        success(fire("a"));assertEquals(1,db.dependencies.reconcile(10));
        assertTrue(db.outboxDue(10,DispatchType.HTTP).contains(id));assertTrue(db.claimHttp(id,Duration.ofSeconds(30)).isPresent());
    }
    @Test void heldOccurrenceCannotBypassGate(){
        configure("c","a");
        jdbc.update("UPDATE schedules SET next_fire=? WHERE id='finance.c'",now()-120000);
        assertEquals(1,db.scheduler.tick(10));
        var id=db.executions("finance","c",10).getFirst().id();
        assertEquals("HELD",status(id));assertEquals("HELD",outbox(id));
        assertEquals(0,db.dependencies.reconcile(10));
        assertTrue(db.resolveHeld("finance","c",id,true));
        assertEquals("BLOCKED",outbox(id));assertEquals("WAITING_DEPENDENCY",status(id));
        assertEquals(1,db.dependencies.evaluation("finance","c",id).requirements().size());
    }
    @Test void eventTriggerAndIndependentOccurrences(){
        db.createJob(new PlatformStore.Job("finance","event","batch","echo","{}",1),null,ZoneOffset.UTC,
            Schedule.MisfirePolicy.SKIP,1,false,"FILE");
        configure("event","a");
        var receipt=db.submitEvent("finance","e-1","FILE","source").receipt();
        String id=db.event("finance",receipt.eventId()).executions().getFirst().executionId();
        assertEquals("WAITING_DEPENDENCY",status(id));
        db.submitEvent("finance","e-1","FILE","source");
        assertEquals(1,db.executions("finance","event",10).size());
        assertEquals(1,db.dependencies.evaluation("finance","event",id).requirements().size());
    }
    @Test void matchingWindowUsesScheduledLocalDateAndDst(){
        db.scheduler.update("finance.c","0 9 * * *",ZoneId.of("America/New_York"),Schedule.MisfirePolicy.FIRE_ONCE,1);
        configure("c","a");
        var before=db.schedules.get("finance.c").orElseThrow();
        var after=new Schedule(before.id(),before.cron(),before.zone(),before.policy(),before.catchUpLimit(),
            before.paused(),before.nextFire(),before.version()+1,before.calendarId(),before.calendarRule(),before.settings(),before.calendarComposition());
        // Spring-forward day in New York: 23-hour local date, independent of recordedAt.
        var scheduled=Instant.parse("2026-03-08T16:00:00Z");
        var f=new Fire(UUID.randomUUID().toString(),before.id(),scheduled,Instant.ofEpochMilli(now()),Fire.Kind.MISFIRE);
        assertTrue(db.schedules.change(before,after,List.of(f)));
        var req=db.dependencies.evaluation("finance","c",f.id()).requirements().getFirst();
        assertEquals(Instant.parse("2026-03-08T05:00:00Z").toEpochMilli(),req.matchFrom());
        assertEquals(23*3600000L,req.matchUntil()-req.matchFrom());
    }
    @Test void timeoutFinishesExistingDeadlineAndFixedDelayCanRecover(){
        create("delay",new DeadlinePolicy(DeadlinePolicy.Reference.SCHEDULED_TIME,1,DeadlinePolicy.AlertType.EMAIL,"ops@example.com",null));
        configure("delay","a");
        db.scheduler.setTrigger("finance.delay",ScheduleSettings.Trigger.FIXED_DELAY,Instant.ofEpochMilli(now()-10000),60000);
        assertEquals(1,db.scheduler.tick(10));String id=db.executions("finance","delay",10).getFirst().id();
        jdbc.update("UPDATE executions SET dependency_timeout_at=0,dependency_check_at=0,deadline_at=0 WHERE id=?",id);
        // HOLD is not eligible until explicitly released. This fire is within the misfire grace.
        assertEquals(1,db.dependencies.reconcile(10));assertEquals("SKIPPED",status(id));
        assertEquals("BREACHED",db.execution(id).orElseThrow().deadlineStatus());assertEquals(1,db.deadlines.alerts("finance","delay",10).size());
        assertEquals(1,db.recoverFixedDelay());
        assertNotEquals(ScheduleSettings.NEVER,db.schedules.get("finance.delay").orElseThrow().nextFire());
    }
}
