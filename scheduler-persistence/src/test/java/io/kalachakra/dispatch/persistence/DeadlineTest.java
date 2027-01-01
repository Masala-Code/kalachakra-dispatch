package io.kalachakra.dispatch.persistence;

import io.kalachakra.dispatch.domain.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class DeadlineTest {
    private final JdbcDataSource ds=new JdbcDataSource();
    private final PlatformStore db;
    private final JdbcTemplate jdbc;
    DeadlineTest(){
        ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        db=new PlatformStore(ds,Duration.ofSeconds(30));db.initializeH2();
        jdbc=new JdbcTemplate(ds);db.createTenant("finance");db.createGroup("finance","batch");
    }
    private DeadlinePolicy policy(DeadlinePolicy.Reference ref){
        return new DeadlinePolicy(ref,1800,DeadlinePolicy.AlertType.EMAIL,"ops@example.com",null);
    }
    private String fire(DeadlinePolicy policy){
        db.createJob(new PlatformStore.Job("finance","report","batch","echo","hello",3,DispatchType.MQ,null,policy),
            "0 9 * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.FIRE_ONCE,1);
        return db.scheduler.trigger("finance.report").id();
    }
    private PlatformStore.Execution claim(String id){return db.claimExecution(id,"kalachakra.finance.batch",Duration.ofSeconds(60)).orElseThrow();}
    private void overdue(String id){jdbc.update("UPDATE executions SET deadline_at=0 WHERE id=?",id);}
    @Test void noDeadlineAndOnTimeCompletion(){
        String id=fire(policy(DeadlinePolicy.Reference.SCHEDULED_TIME));
        var e=claim(id);assertTrue(db.complete(id,e.token(),e.attempts(),PlatformStore.Completion.SUCCEEDED,"ok"));
        assertEquals("COMPLETED_ON_TIME",db.execution(id).orElseThrow().deadlineStatus());
        assertNotNull(db.execution(id).orElseThrow().completedAt());assertEquals(0,db.deadlines.monitor(100));
    }
    @Test void disabledDoesNotCreateAlerts(){
        String id=fire(null);var e=claim(id);assertTrue(db.finish(e,true,"ok"));
        assertEquals("DISABLED",db.execution(id).orElseThrow().deadlineStatus());assertEquals(0,db.deadlines.monitor(10));
    }
    @Test void activeActiveAndLateCompletionAreAuditedExactlyOnce()throws Exception{
        String id=fire(policy(DeadlinePolicy.Reference.SCHEDULED_TIME));overdue(id);
        var secondary=new PlatformStore(ds,Duration.ZERO);
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()){
            var a=threads.submit(()->db.deadlines.monitor(10));var b=threads.submit(()->secondary.deadlines.monitor(10));
            assertEquals(1,a.get()+b.get());
        }
        var claim=claim(id);assertTrue(db.finish(claim,true,"done"));
        assertEquals("BREACHED",db.execution(id).orElseThrow().deadlineStatus());
        assertEquals(1,db.deadlines.alerts("finance","report",10).size());
    }
    @Test void lateCompletionWhileMonitorOffline(){
        String id=fire(policy(DeadlinePolicy.Reference.TRIGGER_TIME));var e=claim(id);overdue(id);
        assertTrue(db.complete(id,e.token(),e.attempts(),PlatformStore.Completion.FAILED,"failed"));
        assertEquals("BREACHED",db.execution(id).orElseThrow().deadlineStatus());
        assertEquals("FAILED",db.deadlines.alerts("finance","report",10).getFirst().executionStatus());
        assertEquals(0,db.deadlines.monitor(10));
    }
    @Test void startReferenceAndRetryAndPolicySnapshot(){
        String id=fire(policy(DeadlinePolicy.Reference.EXECUTION_START_TIME));
        assertNull(db.execution(id).orElseThrow().deadlineAt());assertEquals(0,db.deadlines.monitor(10));
        db.deadlines.configure("finance","report",null);
        var first=claim(id);Long deadline=first.deadlineAt();assertNotNull(deadline);
        assertTrue(db.complete(id,first.token(),1,PlatformStore.Completion.RETRY,"try later"));
        var second=claim(id);assertEquals(deadline,second.deadlineAt());
        overdue(id);assertEquals(1,db.deadlines.monitor(10));
        var next=db.scheduler.trigger("finance.report");
        assertEquals("DISABLED",db.execution(next.id()).orElseThrow().deadlineStatus());
        assertThrows(NoSuchElementException.class,()->db.deadlines.alerts("other","report",10));
    }
    @Test void alertClaimLeaseAndRetryAreFenced(){
        String id=fire(policy(DeadlinePolicy.Reference.SCHEDULED_TIME));overdue(id);db.deadlines.monitor(10);
        var first=db.deadlines.claim(id).orElseThrow();assertTrue(db.deadlines.claim(id).isEmpty());
        assertTrue(db.deadlines.failed(first,true,"TEST"));assertTrue(db.deadlines.dueAlerts(10).isEmpty());
        jdbc.update("UPDATE deadline_alerts SET available_at=0 WHERE id=?",id);
        var second=db.deadlines.claim(id).orElseThrow();assertFalse(db.deadlines.delivered(first));
        jdbc.update("UPDATE deadline_alerts SET lease_until=0 WHERE id=?",id);
        var third=db.deadlines.claim(id).orElseThrow();assertFalse(db.deadlines.delivered(second));
        assertTrue(db.deadlines.delivered(third));assertEquals("SENT",db.deadlines.alerts("finance","report",10).getFirst().deliveryStatus());
    }
    @Test void directHttpCompletionAndEventTriggerUseSameLedger(){
        var policy=policy(DeadlinePolicy.Reference.TRIGGER_TIME);
        db.createJob(new PlatformStore.Job("finance","http",null,null,"{}",1,DispatchType.HTTP,
            new HttpDispatch("https://example.org/run","POST",10,null,false,0),policy),
            "* * * * *",ZoneOffset.UTC,Schedule.MisfirePolicy.FIRE_ONCE,1);
        String id=db.scheduler.trigger("finance.http").id();
        var c=db.claimHttp(id,Duration.ofSeconds(60)).orElseThrow();
        overdue(id);assertTrue(db.completeHttp(c,PlatformStore.Completion.SUCCEEDED,"ok",true));
        assertEquals("BREACHED",db.execution(id).orElseThrow().deadlineStatus());
        assertEquals(1,db.deadlines.alerts("finance","http",10).size());
        db.createJob(new PlatformStore.Job("finance","event","batch","echo","hello",1,DispatchType.MQ,null,policy),
            null,ZoneOffset.UTC,Schedule.MisfirePolicy.SKIP,1,false,"FILE");
        var receipt=db.submitEvent("finance","event-1","FILE","source").receipt();
        var e=db.event("finance",receipt.eventId()).executions().getFirst();
        assertEquals(receipt.receivedAt().toEpochMilli()+1_800_000,db.execution(e.executionId()).orElseThrow().deadlineAt());
    }
    @Test void exhaustedAlertsRemainFailedAndNeverChangeExecution(){
        String id=fire(policy(DeadlinePolicy.Reference.SCHEDULED_TIME));overdue(id);db.deadlines.monitor(10);
        for(int i=1;i<=5;i++){
            jdbc.update("UPDATE deadline_alerts SET available_at=0 WHERE id=?",id);
            var c=db.deadlines.claim(id).orElseThrow();assertEquals(i,c.alert().attempts());
            assertTrue(db.deadlines.failed(c,true,"HTTP_503"));
        }
        assertEquals("FAILED",db.deadlines.alerts("finance","report",10).getFirst().deliveryStatus());
        assertTrue(db.deadlines.dueAlerts(10).isEmpty());
        assertEquals("PENDING",db.execution(id).orElseThrow().status());
    }
    @Test void badDestinationsRejected(){
        assertThrows(IllegalArgumentException.class,()->new DeadlinePolicy(DeadlinePolicy.Reference.SCHEDULED_TIME,1,DeadlinePolicy.AlertType.EMAIL,"a@example.org\r\nBcc: b@example.org",null));
        assertThrows(IllegalArgumentException.class,()->new DeadlinePolicy(DeadlinePolicy.Reference.SCHEDULED_TIME,1,DeadlinePolicy.AlertType.WEBHOOK,"file:///etc/passwd",null));
    }
}
