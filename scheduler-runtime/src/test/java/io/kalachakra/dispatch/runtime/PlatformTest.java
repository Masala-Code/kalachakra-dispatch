package io.kalachakra.dispatch.runtime;

import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.domain.ScheduleSettings;
import io.kalachakra.dispatch.executor.CommandJobHandler;
import io.kalachakra.dispatch.executor.JobHandler;
import io.kalachakra.dispatch.executor.Worker;
import io.kalachakra.dispatch.persistence.PlatformStore;
import io.kalachakra.dispatch.runtime.publishing.OutboxPublisher;
import io.kalachakra.dispatch.transport.ExecutionGateway;


import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static io.kalachakra.dispatch.domain.Schedule.MisfirePolicy.*;

class PlatformTest {
    record Fixture(JdbcDataSource ds,PlatformStore db,MemoryBroker broker){}
    Fixture fixture()throws Exception{
        var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        var db=new PlatformStore(ds,Duration.ofMinutes(5));db.initializeH2();
        db.createTenant("finance");db.createGroup("finance","linux");db.createGroup("finance","windows");
        return new Fixture(ds,db,new MemoryBroker());
    }
    Schedule job(PlatformStore db,String id,String group,String handler,int attempts)throws Exception{
        return db.createJob(new PlatformStore.Job("finance",id,group,handler,"hello",attempts),"* * * * *",ZoneOffset.UTC,FIRE_ONCE,5);
    }
    OutboxPublisher publisher(Fixture f){return new OutboxPublisher(f.db,f.broker,Duration.ofSeconds(60));}
    Worker worker(Fixture f,String group,Map<String,JobHandler> handlers){
        var db=f.db;
        var gateway=new ExecutionGateway(){
            public Claim claim(String id,String queue,String token,long lease)throws Exception{
                var row=db.execution(id);if(row.isEmpty()||!row.get().queue().equals(queue))return new Claim(Decision.REJECTED,id,null,null,null,0,0,null);
                var result=db.claimExecution(id,queue,Duration.ofSeconds(lease),token);
                if(result.isPresent()){var x=result.get();return new Claim(Decision.CLAIMED,x.id(),x.scheduleId(),x.handler(),x.payload(),x.maxAttempts(),x.attempts(),x.token());}
                String status=db.execution(id).orElseThrow().status();
                boolean terminal=Set.of("SUCCEEDED","FAILED","SKIPPED").contains(status);
                return new Claim(terminal?Decision.TERMINAL:Decision.BUSY,id,null,null,null,0,0,null,terminal?status:null);
            }
            public boolean renew(String id,String token,long lease)throws Exception{var x=db.execution(id).orElseThrow();return token.equals(x.token())&&db.renew(x,Duration.ofSeconds(lease));}
            public boolean complete(String id,String token,int attempt,Completion completion,String result)throws Exception{return db.complete(id,token,attempt,PlatformStore.Completion.valueOf(completion.name()),result);}
            public void heartbeat(String id,String q)throws Exception{db.heartbeat(id,q);}
        };
        return new Worker(gateway,PlatformStore.queue("finance",group),handlers,Duration.ofSeconds(10),1);
    }
    Worker.Outcome deliver(Fixture f,Worker w)throws Exception{
        var next=f.broker.receive(w.queue());
        if(next.isEmpty())return Worker.Outcome.EMPTY;
        try(var delivery=next.get()){return w.handle(delivery);}
    }
    void sql(Fixture f,String sql)throws Exception{try(var c=f.ds.getConnection();var s=c.createStatement()){s.executeUpdate(sql);}}
    @Test void operationalLogsCorrelateWithoutLeakingPayloadOrTokens()throws Exception{
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger("io.kalachakra.dispatch");
        var old=logger.getLevel();
        var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();logger.addAppender(appender);logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        try{
            var f=fixture();
            var schedule=f.db.createJob(new PlatformStore.Job("finance","log-test","linux","broken","SENSITIVE_PAYLOAD_DO_NOT_LOG",1),
                "0 0 1 1 *",ZoneOffset.UTC,FIRE_ONCE,5);
            var pub=publisher(f);
            int before=appender.list.size();
            assertEquals(0,pub.tick(10).published());
            assertEquals(0,new io.kalachakra.dispatch.runtime.scheduling.SchedulerCycle(f.db).tick(10));
            assertEquals(before,appender.list.size(),"empty cycles must be quiet");
            var fire=f.db.scheduler.trigger(schedule.id());
            f.broker.fail=true;assertEquals(1,pub.tick(10).failed());
            f.broker.fail=false;sql(f,"UPDATE event_outbox SET available_at=0");
            assertEquals(1,pub.tick(10).published());
            try(var w=worker(f,"linux",Map.of("broken",ctx->{throw new IllegalStateException("SENSITIVE_EXCEPTION_MESSAGE");}))){
                assertEquals(Worker.Outcome.COMPLETED,deliver(f,w));
            }
            String output=appender.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining("\n"));
            assertTrue(output.contains("manual_trigger_committed scheduleId="+schedule.id()+" executionId="+fire.id()));
            assertTrue(output.contains("outbox_publish_retry executionId="+fire.id()));
            assertTrue(output.contains("outbox_sent executionId="+fire.id()));
            assertTrue(output.contains("execution_outcome_committed executionId="+fire.id()));
            assertTrue(output.contains("outcome=FAILED"));
            assertFalse(output.contains("SENSITIVE_PAYLOAD_DO_NOT_LOG"));
            assertFalse(output.contains("SENSITIVE_EXCEPTION_MESSAGE"));
            try(var c=f.ds.getConnection();var stmt=c.createStatement();var rows=stmt.executeQuery("SELECT claim_token FROM execution_attempts")){
                assertTrue(rows.next());assertFalse(output.contains(rows.getString(1)));
            }
            assertTrue(appender.list.stream().noneMatch(e->e.getThrowableProxy()!=null),"application logs must not attach raw exceptions");
        }finally{logger.detachAppender(appender);logger.setLevel(old);appender.stop();}
    }
    @Test void routeAndExecuteExactlyOneLedgerSuccess()throws Exception{
        var f=fixture();var a=job(f.db,"a","linux","echo",3);var b=job(f.db,"b","windows","echo",3);
        var first=f.db.scheduler.trigger(a.id());var second=f.db.scheduler.trigger(b.id());
        assertEquals(2,f.db.pendingOutbox());
        assertEquals(2,publisher(f).tick(100).published());
        assertEquals(0,f.db.pendingOutbox());
        var runs=new AtomicInteger();
        try(var w=worker(f,"linux",Map.of("echo",ctx->{runs.incrementAndGet();return ctx.payload();}))){
            assertEquals(Worker.Outcome.COMPLETED,deliver(f,w));
            assertEquals(Worker.Outcome.EMPTY,deliver(f,w));
            f.broker.publish(w.queue(),first.id());assertEquals(Worker.Outcome.DUPLICATE,deliver(f,w));
            f.broker.publish(w.queue(),second.id());assertEquals(Worker.Outcome.REJECTED,deliver(f,w));
        }
        assertEquals(1,runs.get());assertEquals("SUCCEEDED",f.db.execution(first.id()).orElseThrow().status());
        assertEquals("PENDING",f.db.execution(second.id()).orElseThrow().status());
        try(var w=worker(f,"windows",Map.of("echo",JobHandler.Context::payload))){assertEquals(Worker.Outcome.COMPLETED,deliver(f,w));}
    }
    @Test void brokerFailureDurableRetry()throws Exception{
        var f=fixture();var j=job(f.db,"a","linux","echo",3);var fire=f.db.scheduler.trigger(j.id());
        f.broker.fail=true;assertEquals(1,publisher(f).tick(10).failed());assertEquals(1,f.db.pendingOutbox());
        f.broker.fail=false;sql(f,"UPDATE event_outbox SET available_at=0");
        assertEquals(1,publisher(f).tick(10).published());
        try(var w=worker(f,"linux",Map.of("echo",JobHandler.Context::payload))){deliver(f,w);}
        assertEquals("SUCCEEDED",f.db.execution(fire.id()).orElseThrow().status());
    }
    @Test void publisherCrashAfterSendRecoversAndDeduplicates()throws Exception{
        var f=fixture();var j=job(f.db,"a","linux","echo",2);var fire=f.db.scheduler.trigger(j.id());
        var claim=f.db.claimOutbox(fire.id(),Duration.ofSeconds(60)).orElseThrow();
        f.broker.publish(claim.queue(),claim.id()); // confirmation succeeded, publisher crashed before DB update
        sql(f,"UPDATE event_outbox SET lease_until=0");
        assertEquals(1,publisher(f).tick(10).published());
        var runs=new AtomicInteger();
        try(var w=worker(f,"linux",Map.of("echo",ctx->{runs.incrementAndGet();return "done";}))){
            assertEquals(Worker.Outcome.COMPLETED,deliver(f,w));assertEquals(Worker.Outcome.DUPLICATE,deliver(f,w));
        }
        assertEquals(1,runs.get());
        assertFalse(f.db.published(claim)); // stale token fenced
    }
    @Test void retriesAndTerminalFailure()throws Exception{
        var f=fixture();var j=job(f.db,"a","linux","broken",2);var fire=f.db.scheduler.trigger(j.id());
        publisher(f).tick(10);
        try(var w=worker(f,"linux",Map.of("broken",ctx->{throw new IllegalArgumentException("secret");}))){
            assertEquals(Worker.Outcome.RETRY,deliver(f,w));assertEquals("PENDING",f.db.execution(fire.id()).orElseThrow().status());
            assertEquals(Worker.Outcome.COMPLETED,deliver(f,w));
        }
        var e=f.db.execution(fire.id()).orElseThrow();assertEquals("FAILED",e.status());assertEquals(2,e.attempts());assertEquals("IllegalArgumentException",e.result());
        assertEquals(fire.id(),f.broker.queues.get(e.queue()+".dlq").poll());
        // A terminal failure replay must still reach DLQ if the original transfer was uncertain.
        f.broker.publish(e.queue(),fire.id());
        try(var w=worker(f,"linux",Map.of())){assertEquals(Worker.Outcome.DUPLICATE,deliver(f,w));}
        assertEquals(fire.id(),f.broker.queues.get(e.queue()+".dlq").poll());
    }
    @Test void failedDeadLetterTransferDoesNotLoseExecution()throws Exception{
        var f=fixture();var j=job(f.db,"a","linux","broken",1);var fire=f.db.scheduler.trigger(j.id());
        publisher(f).tick(10);
        try(var w=worker(f,"linux",Map.of("broken",ctx->{f.broker.fail=true;throw new IllegalStateException();}))){
            assertThrows(IllegalStateException.class,()->deliver(f,w));
            assertEquals("FAILED",f.db.execution(fire.id()).orElseThrow().status());
            f.broker.fail=false;
            assertEquals(Worker.Outcome.DUPLICATE,deliver(f,w));
            assertEquals(fire.id(),f.broker.queues.get(w.queue()+".dlq").poll());
        }
    }
    @Test void unavailableExecutionApiDefersWithoutExecuting()throws Exception{
        var broker=new MemoryBroker();
        String queue=PlatformStore.queue("finance","linux");
        broker.publish(queue,"unknown");
        var gateway=new ExecutionGateway(){
            public Claim claim(String id,String q,String token,long seconds)throws Exception{throw new java.io.IOException("API unavailable");}
            public boolean renew(String id,String token,long seconds){throw new AssertionError("No ownership");}
            public boolean complete(String id,String token,int attempt,Completion outcome,String result){throw new AssertionError("No ownership");}
            public void heartbeat(String id,String q){}
        };
        try(var worker=new Worker(gateway,queue,Map.of(),Duration.ofSeconds(10),1)){
            try(var delivery=broker.receive(queue).orElseThrow()){
                assertEquals(Worker.Outcome.RETRY,worker.handle(delivery));
            }
            assertEquals("unknown",broker.queues.get(queue).peek());
            assertEquals(1,broker.queues.get(queue).size());
            broker.fail=true;
            try(var delivery=broker.receive(queue).orElseThrow()){
                assertThrows(IllegalStateException.class,()->worker.handle(delivery));
            }
            assertEquals("unknown",broker.queues.get(queue).peek());
        }
    }
    @Test void busyDeliveryDoesNotConsumeAnotherAttempt()throws Exception{
        var f=fixture();var j=job(f.db,"a","linux","echo",2);var fire=f.db.scheduler.trigger(j.id());
        publisher(f).tick(10);
        var lease=f.db.claimExecution(fire.id(),PlatformStore.queue("finance","linux"),Duration.ofSeconds(60)).orElseThrow();
        try(var w=worker(f,"linux",Map.of("echo",ctx->{fail("Busy delivery must not execute");return "";}))){
            assertEquals(Worker.Outcome.BUSY,deliver(f,w));
            assertEquals(1,f.db.execution(fire.id()).orElseThrow().attempts());
            assertEquals(fire.id(),f.broker.queues.get(w.queue()).peek());
        }
    }
    @Test void expiredLeaseFencesOldWorker()throws Exception{
        var f=fixture();var j=job(f.db,"a","linux","echo",2);var fire=f.db.scheduler.trigger(j.id());
        var old=f.db.claimExecution(fire.id(),PlatformStore.queue("finance","linux"),Duration.ofSeconds(60)).orElseThrow();
        assertTrue(f.db.claimExecution(fire.id(),old.queue(),Duration.ofSeconds(60)).isEmpty());
        sql(f,"UPDATE executions SET lease_until=0");
        var fresh=f.db.claimExecution(fire.id(),old.queue(),Duration.ofSeconds(60)).orElseThrow();
        assertFalse(f.db.finish(old,true,"stale"));
        assertTrue(f.db.finish(fresh,true,"fresh"));assertEquals("fresh",f.db.execution(fire.id()).orElseThrow().result());
    }
    @Test void atomicJobAndRouteCreation()throws Exception{
        var f=fixture();
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->job(f.db,"invalid","missing","echo",2));
        assertTrue(f.db.schedules.get("finance.invalid").isEmpty());
    }
    @Test void atomicFireAndOutboxRollback()throws Exception{
        var f=fixture();var j=job(f.db,"a","linux","echo",2);
        sql(f,"DROP TABLE event_outbox");
        assertThrows(org.springframework.dao.DataAccessException.class,()->f.db.scheduler.trigger(j.id()));
        assertTrue(f.db.schedules.fires(j.id()).isEmpty());assertTrue(f.db.executions("finance","a",10).isEmpty());
        assertEquals(j.version(),f.db.schedules.get(j.id()).orElseThrow().version());
    }
    @Test void tenantIsolationAndHeartbeat()throws Exception{
        var f=fixture();f.db.createTenant("risk");f.db.createGroup("risk","linux");
        job(f.db,"same","linux","echo",1);
        f.db.createJob(new PlatformStore.Job("risk","same","linux","echo","payload",1),"* * * * *",ZoneOffset.UTC,SKIP,1);
        assertEquals(List.of("finance.same"),f.db.jobs("finance").stream().map(Schedule::id).toList());
        assertEquals(List.of("risk.same"),f.db.jobs("risk").stream().map(Schedule::id).toList());
        try(var w=worker(f,"linux",Map.of("echo",JobHandler.Context::payload))){w.heartbeat();assertEquals(1,f.db.executors("finance").size());assertTrue(f.db.executors("risk").isEmpty());}
    }
    @Test void concurrentOverlapAdmission()throws Exception{
        var f=fixture();var j=job(f.db,"overlap","linux","echo",2);
        f.db.scheduler.setOverlap(j.id(),ScheduleSettings.Overlap.WAIT,1);
        var a=f.db.scheduler.trigger(j.id());var b=f.db.scheduler.trigger(j.id());
        var q=PlatformStore.queue("finance","linux");
        try(var pool=Executors.newFixedThreadPool(2)){
            var barrier=new CyclicBarrier(2);var first=pool.submit(()->{barrier.await();return f.db.claimExecution(a.id(),q,Duration.ofSeconds(30));});
            var second=pool.submit(()->{barrier.await();return f.db.claimExecution(b.id(),q,Duration.ofSeconds(30));});
            var x=first.get();var y=second.get();assertEquals(1,(x.isPresent()?1:0)+(y.isPresent()?1:0));
            assertTrue(f.db.finish(x.orElseGet(y::orElseThrow),true,"ok"));
        }
        f.db.scheduler.setOverlap(j.id(),ScheduleSettings.Overlap.SKIP,1);
        var c=f.db.scheduler.trigger(j.id());var d=f.db.scheduler.trigger(j.id());
        var running=f.db.claimExecution(c.id(),q,Duration.ofSeconds(30));assertTrue(running.isPresent());
        assertTrue(f.db.claimExecution(d.id(),q,Duration.ofSeconds(30)).isEmpty());
        assertEquals("SKIPPED",f.db.execution(d.id()).orElseThrow().status());
    }
    @Test void heldRecoveryReleaseAndDiscard()throws Exception{
        var f=fixture();var j=job(f.db,"held","linux","echo",2);
        f.db.scheduler.setRecovery(j.id(),Schedule.MisfirePolicy.HOLD,2,0);
        sql(f,"UPDATE schedules SET next_fire=0 WHERE id='finance.held'");
        assertEquals(2,f.db.scheduler.tick(10));
        var held=f.db.executions("finance","held",10);assertEquals(2,held.size());
        assertTrue(held.stream().allMatch(e->e.status().equals("HELD")));
        assertEquals(0,publisher(f).tick(10).published());
        assertTrue(f.db.resolveHeld("finance","held",held.getFirst().id(),true));
        assertFalse(f.db.resolveHeld("risk","held",held.getLast().id(),true));
        assertTrue(f.db.resolveHeld("finance","held",held.getLast().id(),false));
        assertEquals(1,publisher(f).tick(10).published());
        assertEquals("SKIPPED",f.db.execution(held.getLast().id()).orElseThrow().status());
    }
    @Test void groupDoesNotRestrictIndependentJobs()throws Exception{
        var f=fixture();var a=job(f.db,"a","linux","echo",2);var b=job(f.db,"b","linux","echo",2);
        var first=f.db.scheduler.trigger(a.id());var second=f.db.scheduler.trigger(b.id());
        var q=PlatformStore.queue("finance","linux");
        assertTrue(f.db.claimExecution(first.id(),q,Duration.ofSeconds(30)).isPresent());
        assertTrue(f.db.claimExecution(second.id(),q,Duration.ofSeconds(30)).isPresent());
    }
    @Test void attemptAuditAndIdempotentCompletion()throws Exception{
        var f=fixture();var j=job(f.db,"audit","linux","echo",2);var fire=f.db.scheduler.trigger(j.id());
        var q=PlatformStore.queue("finance","linux");var token=UUID.randomUUID().toString();
        var first=f.db.claimExecution(fire.id(),q,Duration.ofSeconds(30),token).orElseThrow();
        assertEquals(first,f.db.claimExecution(fire.id(),q,Duration.ofSeconds(30),token).orElseThrow());
        assertTrue(f.db.complete(fire.id(),token,1,PlatformStore.Completion.RETRY,"error"));
        assertTrue(f.db.complete(fire.id(),token,1,PlatformStore.Completion.RETRY,"error"));
        assertFalse(f.db.complete(fire.id(),token,1,PlatformStore.Completion.SUCCEEDED,"changed"));
        var second=f.db.claimExecution(fire.id(),q,Duration.ofSeconds(30)).orElseThrow();
        assertFalse(f.db.complete(fire.id(),second.token(),2,PlatformStore.Completion.RETRY,"limit"));
        assertTrue(f.db.complete(fire.id(),second.token(),2,PlatformStore.Completion.SUCCEEDED,"ok"));
        assertTrue(f.db.complete(fire.id(),token,1,PlatformStore.Completion.RETRY,"error"));
        assertEquals(List.of("RETRY","SUCCEEDED"),f.db.attempts(fire.id()).stream().map(PlatformStore.Attempt::status).toList());
        assertEquals("SUCCEEDED",f.db.execution(fire.id()).orElseThrow().status());
    }
    @Test void fixedDelayReconcilesOnlyTerminalScheduledExecution()throws Exception{
        var f=fixture();var j=job(f.db,"delay","linux","echo",2);
        var start=f.db.schedules.now().minusSeconds(2);
        f.db.scheduler.setTrigger(j.id(),ScheduleSettings.Trigger.FIXED_DELAY,start,60_000);
        assertEquals(1,f.db.scheduler.tick(10));
        var waiting=f.db.schedules.get(j.id()).orElseThrow();
        assertEquals(ScheduleSettings.NEVER,waiting.nextFire());
        assertEquals(0,f.db.recoverFixedDelay());
        var scheduled=waiting.settings().waitingFire();
        var q=PlatformStore.queue("finance","linux");
        var e=f.db.claimExecution(scheduled,q,Duration.ofSeconds(30)).orElseThrow();
        assertTrue(f.db.finish(e,true,"ok"));
        assertEquals(1,f.db.recoverFixedDelay());
        var next=f.db.schedules.get(j.id()).orElseThrow();
        assertTrue(next.nextFire().isAfter(f.db.schedules.now().plusSeconds(58)));
        assertNull(next.settings().waitingFire());
        assertEquals(0,f.db.recoverFixedDelay());
    }
    @Test void executionOutsideWindowIsSkipped()throws Exception{
        var f=fixture();var j=job(f.db,"window","linux","echo",2);
        var now=f.db.schedules.now().atZone(ZoneOffset.UTC).toLocalTime();
        f.db.scheduler.setWindow(j.id(),now.plusHours(1),now.plusHours(2));
        var fire=f.db.scheduler.trigger(j.id());
        assertTrue(f.db.claimExecution(fire.id(),PlatformStore.queue("finance","linux"),Duration.ofSeconds(30)).isEmpty());
        assertEquals("SKIPPED",f.db.execution(fire.id()).orElseThrow().status());
    }
    @Test void trustedLocalCommand()throws Exception{
        var javaBinary=java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString();
        var handler=new CommandJobHandler(List.of(javaBinary,"-version"),Duration.ofSeconds(10));
        assertEquals("Exit code 0",handler.execute(new JobHandler.Context("id","schedule","untrusted payload",1)));
    }
    @Test void activeActiveAndThousandLogicalQueues()throws Exception{
        var f=fixture();int jobs=1000;
        long started=System.nanoTime();
        // Choose a daily cron well outside this test window. The forced due time below
        // represents one occurrence only; a minute cron could legitimately fire again.
        int hour=(f.db.schedules.now().atOffset(ZoneOffset.UTC).getHour()+12)%24;
        String cron="0 "+hour+" * * *";
        for(int i=0;i<jobs;i++){
            String group="g"+i;f.db.createGroup("finance",group);
            f.db.createJob(new PlatformStore.Job("finance","j"+i,group,"echo","hello",2),
                cron,ZoneOffset.UTC,FIRE_ONCE,5);
        }
        assertEquals(jobs+2,f.db.groups("finance").size());
        // Make all schedules due together without sleeping until a minute boundary.
        long now=f.db.schedules.now().toEpochMilli();
        sql(f,"UPDATE schedules SET next_fire="+now);
        var nodes=new ArrayList<PlatformStore>();for(int i=0;i<4;i++)nodes.add(new PlatformStore(f.ds,Duration.ofMinutes(5)));
        int count=0;
        try(var pool=Executors.newFixedThreadPool(4)){
            for(int round=0;round<30&&count<jobs;round++){
                var tasks=new ArrayList<Callable<Integer>>();for(var node:nodes)tasks.add(()->node.scheduler.tick(100));
                for(var result:pool.invokeAll(tasks))count+=result.get();
            }
        }
        assertEquals(jobs,count);assertEquals(jobs,f.db.pendingOutbox());
        try(var c=f.ds.getConnection();var s=c.createStatement();var r=s.executeQuery("SELECT COUNT(*),COUNT(DISTINCT schedule_id) FROM fires")){
            r.next();assertEquals(jobs,r.getInt(1));assertEquals(jobs,r.getInt(2));
        }
        System.out.printf("Local H2 1000 groups + 1000 job registrations + 4-node acquisition: %.2f ms%n",(System.nanoTime()-started)/1e6);
    }
}
