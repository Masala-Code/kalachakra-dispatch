package io.kalachakra.dispatch.persistence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.domain.*;
import io.kalachakra.dispatch.engine.Scheduler;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.springframework.dao.support.DataAccessUtils.optionalResult;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

/** The execution ledger and transactional outbox share the scheduling database and Spring transaction manager. */
public final class PlatformStore {
    private static final Logger LOG=LoggerFactory.getLogger(PlatformStore.class);
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final TransactionTemplate transactions;
    public final JdbcStore schedules;
    public final Scheduler scheduler;

    public PlatformStore(DataSource data,Duration grace) {
        jdbc = new JdbcTemplate(data);
        named = new NamedParameterJdbcTemplate(jdbc);
        transactions = new TransactionTemplate(new JdbcTransactionManager(data));
        schedules = new JdbcStore(jdbc,transactions,this::onFire);
        scheduler = new Scheduler(schedules,grace);
    }
    public void initializeH2() { schedules.initialize(); }
    public record Group(String tenantId,String groupId,String queueName){}
    public record Job(String tenantId,String jobId,String groupId,String handler,String payload,int maxAttempts){}
    public record Execution(String id,String scheduleId,String queue,String handler,String payload,int maxAttempts,
                            String status,int attempts,String token,long leaseUntil,String result){}
    public record Outbox(String id,String queue,String token,int attempts){}
    public record ExecutorInfo(String id,String queue,long lastSeen){}
    public static String identifier(String value) {return Identifiers.identifier(value);}
    public static String scheduleId(String tenant,String job){return Identifiers.scheduleId(tenant,job);}
    public static String queue(String tenant,String group){return "kalachakra."+identifier(tenant)+"."+identifier(group);}
    private long now() { return schedules.now().toEpochMilli(); }

    public void requireTenant(String tenant) {
        if (optionalResult(jdbc.query("SELECT id FROM tenants WHERE id=?", (r,n) -> r.getString(1),identifier(tenant))).isEmpty())
            throw new NoSuchElementException(tenant);
    }
    public void createTenant(String tenant) {
        jdbc.update("INSERT INTO tenants(id) VALUES(?)",identifier(tenant));
        LOG.info("tenant_created tenant={}",tenant);
    }
    public Group createGroup(String tenant,String group) {
        String q=queue(tenant,group);
        jdbc.update("INSERT INTO execution_groups(tenant_id,group_id,queue_name) VALUES(?,?,?)",tenant,group,q);
        LOG.info("execution_group_created tenant={} group={} queue={}",tenant,group,q);return new Group(tenant,group,q);
    }
    public List<Group> groups(String tenant) {
        return jdbc.query("SELECT * FROM execution_groups WHERE tenant_id=? ORDER BY group_id",
            (r,n) -> new Group(tenant,r.getString("group_id"),r.getString("queue_name")),identifier(tenant));
    }
    public Schedule createJob(Job job,String cron,ZoneId zone,Schedule.MisfirePolicy policy,int catchUp) {
        return createJob(job,cron,zone,policy,catchUp,false);
    }
    public Schedule createJob(Job job,String cron,ZoneId zone,Schedule.MisfirePolicy policy,int catchUp,boolean startPaused) {
        String id=scheduleId(job.tenantId(),job.jobId());identifier(job.groupId());
        if(job.handler()==null||!job.handler().matches("[A-Za-z0-9_.-]{1,80}")||job.payload()==null||job.payload().isEmpty()||job.payload().length()>2000||job.maxAttempts()<1||job.maxAttempts()>10)
            throw new IllegalArgumentException("Invalid handler, payload (1-2000 characters), or maxAttempts (1-10)");
        var schedule=scheduler.prepare(id,cron,zone,policy,catchUp,startPaused);
        schedules.insert(schedule,s -> named.update("""
            INSERT INTO jobs(schedule_id,tenant_id,job_id,group_id,handler,payload,max_attempts)
            VALUES(:id,:tenant,:job,:groupId,:handler,:payload,:attempts)
            """,new MapSqlParameterSource().addValue("id",id).addValue("tenant",job.tenantId())
                .addValue("job",job.jobId()).addValue("groupId",job.groupId()).addValue("handler",job.handler())
                .addValue("payload",job.payload()).addValue("attempts",job.maxAttempts())));
        LOG.info("job_created scheduleId={} queue={} maxAttempts={} paused={}",id,queue(job.tenantId(),job.groupId()),job.maxAttempts(),startPaused);
        return schedule;
    }
    public List<Schedule> jobs(String tenant) { return jobs(tenant,0); }
    /** Positive bound limits the number of tenant jobs loaded (zero means unbounded). */
    public List<Schedule> jobs(String tenant,int maxRows) {
        if (maxRows < 0) throw new IllegalArgumentException("Negative row limit");
        String tenantId=identifier(tenant);
        var ids=jdbc.query("SELECT schedule_id FROM jobs WHERE tenant_id=? ORDER BY job_id",
            ps -> { ps.setString(1,tenantId); ps.setMaxRows(maxRows); }, (r,n) -> r.getString(1));
        var result=new ArrayList<Schedule>();for(var id:ids)schedules.get(id).ifPresent(result::add);return result;
    }
    private void onFire(Fire f) {
        // Hook runs inside JdbcStore.change's transaction, on the same DataSource.
        int n=jdbc.update("""
            INSERT INTO executions(id,schedule_id,queue_name,handler,payload,max_attempts,status,attempts,lease_until,updated_at)
            SELECT ?,j.schedule_id,g.queue_name,j.handler,j.payload,j.max_attempts,?,0,0,?
            FROM jobs j JOIN execution_groups g ON g.tenant_id=j.tenant_id AND g.group_id=j.group_id
            WHERE j.schedule_id=?
            """,f.id(),f.kind()==Fire.Kind.HELD?"HELD":"PENDING",f.recordedAt().toEpochMilli(),f.scheduleId());
        if(n!=1)throw new DataRetrievalFailureException("No execution route for schedule "+f.scheduleId());
        jdbc.update("INSERT INTO event_outbox(id,queue_name,state,available_at,lease_until,attempts) SELECT e.id,e.queue_name,?, ?,0,0 FROM executions e WHERE e.id=?",
            f.kind()==Fire.Kind.HELD?"HELD":"READY",f.recordedAt().toEpochMilli(),f.id());
    }
    private Execution readExecution(ResultSet r,int rowNum) throws SQLException {
        return new Execution(r.getString("id"),r.getString("schedule_id"),r.getString("queue_name"),r.getString("handler"),r.getString("payload"),r.getInt("max_attempts"),r.getString("status"),r.getInt("attempts"),r.getString("claim_token"),r.getLong("lease_until"),r.getString("result"));
    }
    public Optional<Execution> execution(String id) {
        return optionalResult(jdbc.query("SELECT * FROM executions WHERE id=?",this::readExecution,id));
    }
    public List<Execution> executions(String tenant,String job,int limit) {
        if(limit<1||limit>1000)throw new IllegalArgumentException("limit 1..1000");
        String id=scheduleId(tenant,job);
        return jdbc.query("SELECT * FROM executions WHERE schedule_id=? ORDER BY updated_at DESC,id",
            ps -> { ps.setString(1,id); ps.setMaxRows(limit); },this::readExecution);
    }
    public List<String> outboxDue(int limit) {
        long now=now();
        if (limit < 0) throw new IllegalArgumentException("Negative row limit");
        return jdbc.query("SELECT id FROM event_outbox WHERE (state='READY' AND available_at<=?) OR (state='SENDING' AND lease_until<=?) ORDER BY available_at,id",
            ps -> { ps.setLong(1,now); ps.setLong(2,now); ps.setMaxRows(limit); }, (r,n) -> r.getString(1));
    }
    public Optional<Outbox> claimOutbox(String id,Duration lease) {
        long now=now();String token=UUID.randomUUID().toString();
        return transactions.execute(status -> {
            int n=named.update("""
                UPDATE event_outbox SET state='SENDING',claim_token=:token,lease_until=:until,attempts=attempts+1
                WHERE id=:id AND ((state='READY' AND available_at<=:now) OR (state='SENDING' AND lease_until<=:now))
                """,new MapSqlParameterSource().addValue("token",token).addValue("until",now+lease.toMillis()).addValue("id",id).addValue("now",now));
            if(n!=1)return Optional.empty();
            return optionalResult(jdbc.query("SELECT queue_name,attempts FROM event_outbox WHERE id=? AND claim_token=?",
                (r,i) -> new Outbox(id,r.getString(1),token,r.getInt(2)),id,token));
        });
    }
    public boolean published(Outbox event) {
        return jdbc.update("UPDATE event_outbox SET state='SENT',claim_token=NULL,lease_until=0 WHERE id=? AND state='SENDING' AND claim_token=?",event.id(),event.token())==1;
    }
    public void retryOutbox(Outbox event) {
        long next=now()+Math.min(60_000L,1000L*(1L<<Math.min(6,event.attempts())));
        jdbc.update("UPDATE event_outbox SET state='READY',claim_token=NULL,available_at=?,lease_until=0 WHERE id=? AND state='SENDING' AND claim_token=?",next,event.id(),event.token());
    }
    public Optional<Execution> claimExecution(String id,String queue,Duration lease) {
        return claimExecution(id,queue,lease,UUID.randomUUID().toString());
    }
    private record Admission(ScheduleSettings settings,ZoneId zone){}
    public Optional<Execution> claimExecution(String id,String queue,Duration lease,String token) {
        if(lease.compareTo(Duration.ofSeconds(3))<0||lease.compareTo(Duration.ofHours(1))>0||token==null||!token.matches("[a-zA-Z0-9_-]{32,64}"))throw new IllegalArgumentException("Invalid lease or claim token");
        var candidate=execution(id);
        if(candidate.isEmpty()||!queue.equals(candidate.get().queue()))return Optional.empty();
        Optional<Execution> claimed=transactions.execute(status -> {
            var admission=optionalResult(jdbc.query("SELECT settings,zone_id FROM schedules WHERE id=? FOR UPDATE",
                (r,n) -> new Admission(ScheduleSettings.decode(r.getString(1)),ZoneId.of(r.getString(2))),candidate.get().scheduleId()));
            if(admission.isEmpty())return Optional.empty();
            // Preserve lock order: schedule first, execution second.
            if(optionalResult(jdbc.query("SELECT id FROM executions WHERE id=? FOR UPDATE",(r,n) -> r.getString(1),id)).isEmpty())return Optional.empty();
            long now=now();
            var settings=admission.get().settings();
            var zone=admission.get().zone();
            var current=optionalResult(jdbc.query("SELECT * FROM executions WHERE id=? AND queue_name=? AND status='RUNNING' AND claim_token=? AND lease_until>?",this::readExecution,id,queue,token,now));
            if(current.isPresent())return current;
            if(optionalResult(jdbc.query("SELECT execution_id FROM execution_attempts WHERE claim_token=?",(r,n) -> r.getString(1),token)).isPresent())return Optional.empty();
            int expired=jdbc.update("""
                UPDATE execution_attempts SET status='EXPIRED',finished_at=?,result='Lease expired; outcome unknown'
                WHERE execution_id=? AND status='RUNNING' AND EXISTS
                (SELECT 1 FROM executions e WHERE e.id=? AND e.status='RUNNING' AND e.lease_until<=?)
                """,now,id,id,now);
            if(expired>0)LOG.warn("execution_lease_expired executionId={} queue={} recovery=attempted",id,queue);
            jdbc.update("""
                UPDATE executions SET status='FAILED',result='Final attempt lease expired; outcome unknown',claim_token=NULL,lease_until=0,updated_at=?
                WHERE id=? AND queue_name=? AND status='RUNNING' AND lease_until<=? AND attempts>=max_attempts
                """,now,id,queue,now);
            if(!settings.withinWindow(Instant.ofEpochMilli(now),zone)){
                terminalSkip(id,queue,now,"Execution window closed");return Optional.empty();
            }
            int running=jdbc.queryForObject("SELECT COUNT(*) FROM executions WHERE schedule_id=? AND id<>? AND status='RUNNING' AND lease_until>?",
                Integer.class,candidate.get().scheduleId(),id,now);
            if(running>=settings.effectiveLimit()){
                if(settings.overlap()==ScheduleSettings.Overlap.SKIP)terminalSkip(id,queue,now,"Overlap policy skipped execution");
                return Optional.empty();
            }
            int n=named.update("""
                UPDATE executions SET status='RUNNING',attempts=attempts+1,claim_token=:token,lease_until=:until,updated_at=:now
                WHERE id=:id AND queue_name=:queue AND attempts<max_attempts AND (status='PENDING' OR (status='RUNNING' AND lease_until<=:now))
                """,new MapSqlParameterSource().addValue("token",token).addValue("until",now+lease.toMillis())
                .addValue("now",now).addValue("id",id).addValue("queue",queue));
            if(n!=1)return Optional.empty();
            var result=execution(id).orElseThrow(() -> new DataRetrievalFailureException("Claimed execution missing"));
            jdbc.update("INSERT INTO execution_attempts(execution_id,attempt_no,claim_token,status,started_at) VALUES(?,?,?,'RUNNING',?)",id,result.attempts(),token,now);
            return Optional.of(result);
        });
        if(claimed.isPresent()){var e=claimed.get();LOG.debug("execution_claim_accepted executionId={} scheduleId={} queue={} attempt={}",e.id(),e.scheduleId(),e.queue(),e.attempts());}
        return claimed;
    }
    private void terminalSkip(String id,String queue,long now,String reason) {
        int skipped=jdbc.update("UPDATE executions SET status='SKIPPED',result=?,updated_at=?,claim_token=NULL,lease_until=0 WHERE id=? AND queue_name=? AND (status='PENDING' OR (status='RUNNING' AND lease_until<=?))",
            reason,now,id,queue,now);
        if(skipped==1)LOG.debug("execution_skip_staged executionId={} queue={} reason={}",id,queue,reason);
    }
    public boolean renew(Execution e,Duration lease) {
        long now=now();
        return jdbc.update("UPDATE executions SET lease_until=?,updated_at=? WHERE id=? AND status='RUNNING' AND claim_token=? AND lease_until>?",
            now+lease.toMillis(),now,e.id(),e.token(),now)==1;
    }
    public enum Completion { SUCCEEDED, RETRY, FAILED }
    public record Attempt(int attemptNo,String status,long startedAt,Long finishedAt,String result){}
    public List<Attempt> attempts(String executionId) {
        return jdbc.query("SELECT * FROM execution_attempts WHERE execution_id=? ORDER BY attempt_no",(r,n) -> {
            long done=r.getLong("finished_at");Long finish=r.wasNull()?null:done;
            return new Attempt(r.getInt("attempt_no"),r.getString("status"),r.getLong("started_at"),finish,r.getString("result"));
        },executionId);
    }
    public boolean finish(Execution e,boolean success,String result) {
        return complete(e.id(),e.token(),e.attempts(),success?Completion.SUCCEEDED:e.attempts()>=e.maxAttempts()?Completion.FAILED:Completion.RETRY,result);
    }
    private record PreviousAttempt(String status,String result){}
    public boolean complete(String id,String token,int attempt,Completion outcome,String result) {
        Objects.requireNonNull(outcome);if(token==null||attempt<1)throw new IllegalArgumentException("Claim token and attempt required");
        String bounded=result==null||result.isEmpty()?"(no result)":result.substring(0,Math.min(2000,result.length()));
        boolean accepted=transactions.execute(status -> {
            var locked=optionalResult(jdbc.query("SELECT * FROM executions WHERE id=? FOR UPDATE",this::readExecution,id));
            if(locked.isEmpty())return false;
            long now=now();
            var current=locked.get();
            var previous=optionalResult(jdbc.query("SELECT status,result FROM execution_attempts WHERE execution_id=? AND attempt_no=? AND claim_token=?",
                (r,n) -> new PreviousAttempt(r.getString(1),r.getString(2)),id,attempt,token));
            if(previous.isEmpty())return false;
            var p=previous.get();
            // Duplicate completion of an already recorded attempt is a no-op.
            if(!p.status().equals("RUNNING"))return p.status().equals(outcome.name())&&Objects.equals(p.result(),bounded);
            if(!"RUNNING".equals(current.status())||!Objects.equals(token,current.token())||attempt!=current.attempts()||current.leaseUntil()<=now||
                outcome==Completion.RETRY&&attempt>=current.maxAttempts())return false;
            if(named.update("""
                UPDATE executions SET status=:status,result=:result,claim_token=NULL,lease_until=0,updated_at=:now
                WHERE id=:id AND claim_token=:token AND status='RUNNING' AND lease_until>:now
                """,new MapSqlParameterSource().addValue("status",outcome==Completion.RETRY?"PENDING":outcome.name())
                .addValue("result",bounded).addValue("now",now).addValue("id",id).addValue("token",token))!=1)return false;
            if(jdbc.update("UPDATE execution_attempts SET status=?,finished_at=?,result=? WHERE execution_id=? AND attempt_no=? AND claim_token=? AND status='RUNNING'",
                outcome.name(),now,bounded,id,attempt,token)!=1)throw new DataRetrievalFailureException("Attempt record missing");
            return true;
        });
        if(accepted)LOG.info("completion_accepted executionId={} attempt={} outcome={}",id,attempt,outcome);
        else LOG.debug("completion_rejected executionId={} attempt={}",id,attempt);
        return accepted;
    }
    public void heartbeat(String id,String queue) {
        long now=now();
        if(jdbc.update("UPDATE executors SET last_seen=? WHERE id=? AND queue_name=?",now,id,queue)==0){
            jdbc.update("INSERT INTO executors(id,queue_name,last_seen) VALUES(?,?,?)",id,queue,now);
            LOG.info("executor_registered workerId={} queue={}",id,queue);
        }
    }
    public List<ExecutorInfo> executors(String tenant) {
        return jdbc.query("SELECT e.* FROM executors e JOIN execution_groups g ON g.queue_name=e.queue_name WHERE g.tenant_id=? ORDER BY e.id",
            (r,n) -> new ExecutorInfo(r.getString("id"),r.getString("queue_name"),r.getLong("last_seen")),identifier(tenant));
    }
    /** Reconcile terminal fixed-delay execution records; restart-safe and CAS protected. */
    public int recoverFixedDelay() {
        int count=0;
        for(var schedule:schedules.waitingFixedDelay()){
            var terminal=execution(schedule.settings().waitingFire());
            if(terminal.isPresent()&&Set.of("SUCCEEDED","FAILED","SKIPPED").contains(terminal.get().status())){
                var finished=optionalResult(jdbc.query("SELECT updated_at FROM executions WHERE id=?",(r,n) -> r.getLong(1),terminal.get().id()));
                if(finished.isPresent()&&scheduler.completeFixedDelay(schedule.id(),terminal.get().id(),Instant.ofEpochMilli(finished.get())))count++;
            }
        }
        return count;
    }
    /** A held occurrence has never been published; release/drop is atomic with its outbox. */
    public boolean resolveHeld(String tenant,String job,String executionId,boolean release) {
        String scheduleId=scheduleId(tenant,job);
        boolean resolved=transactions.execute(status -> {
            long now=now();
            if(jdbc.update("UPDATE executions SET status=?,result=?,updated_at=? WHERE id=? AND schedule_id=? AND status='HELD'",
                release?"PENDING":"SKIPPED",release?"Recovery released":"Recovery dropped",now,executionId,scheduleId)!=1)return false;
            if(jdbc.update("UPDATE event_outbox SET state=?,available_at=? WHERE id=? AND state='HELD'",
                release?"READY":"CANCELLED",now,executionId)!=1)throw new DataRetrievalFailureException("Held outbox missing");
            jdbc.update("INSERT INTO misfire_audit(id,schedule_id,from_time,through_time,observed_at,action,fire_id) SELECT ?,schedule_id,scheduled_at,scheduled_at,?,?,id FROM fires WHERE id=?",
                UUID.randomUUID().toString(),now,release?"RELEASED":"DROPPED",executionId);
            return true;
        });
        if(resolved)LOG.info("held_execution_resolved scheduleId={} executionId={} action={}",scheduleId,executionId,release?"RELEASE":"DROP");
        return resolved;
    }
    public long pendingOutbox() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM event_outbox WHERE state NOT IN ('SENT','CANCELLED')",Long.class);
    }
}
