package io.kalachakra.dispatch.persistence;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.domain.*;
import io.kalachakra.dispatch.engine.Scheduler;
import io.kalachakra.dispatch.persistence.jdbc.JdbcStore;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.dao.DuplicateKeyException;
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
    public final DeadlineStore deadlines;
    public final DependencyStore dependencies;

    public PlatformStore(DataSource data,Duration grace) {
        jdbc = new JdbcTemplate(data);
        named = new NamedParameterJdbcTemplate(jdbc);
        transactions = new TransactionTemplate(new JdbcTransactionManager(data));
        schedules = new JdbcStore(jdbc,transactions,this::onFire);
        scheduler = new Scheduler(schedules,grace);
        deadlines = new DeadlineStore(jdbc,transactions,this::now);
        dependencies = new DependencyStore(jdbc,transactions,this::now,deadlines);
    }
    public void initializeH2() { schedules.initialize(); }
    public record Group(String tenantId,String groupId,String queueName){}
    public record Job(String tenantId,String jobId,String groupId,String handler,String payload,int maxAttempts,
                      DispatchType dispatchType,HttpDispatch http,DeadlinePolicy deadline){
        public Job(String tenantId,String jobId,String groupId,String handler,String payload,int maxAttempts,DispatchType dispatchType,HttpDispatch http){
            this(tenantId,jobId,groupId,handler,payload,maxAttempts,dispatchType,http,null);
        }
        public Job(String tenantId,String jobId,String groupId,String handler,String payload,int maxAttempts){
            this(tenantId,jobId,groupId,handler,payload,maxAttempts,DispatchType.MQ,null);
        }
        public Job { if(dispatchType==null)dispatchType=DispatchType.MQ; }
    }
    public record DispatchConfiguration(DispatchType dispatchType,String groupId,HttpDispatch http){}
    public record Execution(String id,String scheduleId,String queue,String handler,String payload,int maxAttempts,
                            String status,int attempts,String token,long leaseUntil,String result,DispatchType dispatchType,HttpDispatch http,
                            Long deadlineAt,String deadlineStatus,Long completedAt){
        public Execution(String id,String scheduleId,String queue,String handler,String payload,int maxAttempts,String status,int attempts,String token,long leaseUntil,String result,DispatchType dispatchType,HttpDispatch http){
            this(id,scheduleId,queue,handler,payload,maxAttempts,status,attempts,token,leaseUntil,result,dispatchType,http,null,"DISABLED",null);
        }
        public Execution(String id,String scheduleId,String queue,String handler,String payload,int maxAttempts,
                         String status,int attempts,String token,long leaseUntil,String result){
            this(id,scheduleId,queue,handler,payload,maxAttempts,status,attempts,token,leaseUntil,result,DispatchType.MQ,null);
        }
    }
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
        return createJob(job,cron,zone,policy,catchUp,startPaused,null);
    }
    public Schedule createJob(Job job,String cron,ZoneId zone,Schedule.MisfirePolicy policy,int catchUp,boolean startPaused,String eventName) {
        if(eventName!=null&&cron!=null)throw new IllegalArgumentException("EVENT and cron are mutually exclusive");
        String id=scheduleId(job.tenantId(),job.jobId());
        boolean http=job.dispatchType()==DispatchType.HTTP;
        if(http){
            requireTenant(job.tenantId());
            if(job.http()==null||job.groupId()!=null||job.handler()!=null)
                throw new IllegalArgumentException("HTTP requires http settings, without MQ group or handler");
            if(job.maxAttempts()>1&&!job.http().idempotent())throw new IllegalArgumentException("HTTP retries require idempotent endpoint");
        }else{
            identifier(job.groupId());
            if(job.http()!=null||job.handler()==null||!job.handler().matches("[A-Za-z0-9_.-]{1,80}"))
                throw new IllegalArgumentException("MQ requires group and handler, without HTTP settings");
        }
        String payload=http&&job.payload()==null?"{}":job.payload();
        if(payload==null||payload.isEmpty()||payload.length()>2000||job.maxAttempts()<1||job.maxAttempts()>10)
            throw new IllegalArgumentException("Invalid payload (1-2000 characters), or maxAttempts (1-10)");
        var spec=job.http();var deadline=job.deadline();
        var schedule=eventName==null?scheduler.prepare(id,cron,zone,policy,catchUp,startPaused):scheduler.prepareEvent(id,eventName,zone,startPaused);
        schedules.insert(schedule,s -> named.update("""
            INSERT INTO jobs(schedule_id,tenant_id,job_id,group_id,handler,payload,max_attempts,
                dispatch_type,http_url,http_method,http_timeout_seconds,http_auth_ref,http_idempotent,http_callback_seconds,
                deadline_reference,deadline_interval_seconds,alert_type,alert_destination,alert_auth_ref)
            VALUES(:id,:tenant,:job,:groupId,:handler,:payload,:attempts,:type,:url,:method,:timeout,:auth,:safe,:callback,:deadlineRef,:deadlineInterval,:alertType,:destination,:alertAuth)
            """,new MapSqlParameterSource().addValue("id",id).addValue("tenant",job.tenantId())
                .addValue("job",job.jobId()).addValue("groupId",job.groupId()).addValue("handler",http?"http":job.handler())
                .addValue("payload",payload).addValue("attempts",job.maxAttempts())
                .addValue("type",job.dispatchType().name()).addValue("url",spec==null?null:spec.url())
                .addValue("method",spec==null?null:spec.method()).addValue("timeout",spec==null?null:spec.timeoutSeconds())
                .addValue("auth",spec==null?null:spec.authenticationRef()).addValue("safe",spec==null?null:spec.idempotent()?1:0)
                .addValue("callback",spec==null?null:spec.callbackTimeoutSeconds())
                .addValue("deadlineRef",deadline==null?null:deadline.reference().name()).addValue("deadlineInterval",deadline==null?null:deadline.intervalSeconds())
                .addValue("alertType",deadline==null?null:deadline.alertType().name()).addValue("destination",deadline==null?null:deadline.alertDestination())
                .addValue("alertAuth",deadline==null?null:deadline.authenticationRef())));
        LOG.info("job_created scheduleId={} dispatchType={} maxAttempts={} paused={}",id,job.dispatchType(),job.maxAttempts(),startPaused);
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
    public record EventResult(EventReceipt receipt,boolean duplicate){}
    public record EventExecution(String executionId,String scheduleId,String status,DispatchType dispatchType){}
    public record EventDetails(EventReceipt receipt,List<EventExecution> executions){}
    private EventReceipt readReceipt(ResultSet r,int row)throws SQLException{
        return new EventReceipt(r.getString("id"),r.getString("tenant_id"),r.getString("event_id"),r.getString("event_name"),r.getString("source"),
            Instant.ofEpochMilli(r.getLong("received_at")),r.getInt("matched_jobs"),r.getInt("triggered_jobs"),r.getInt("skipped_jobs"));
    }
    private Optional<EventReceipt> receipt(String tenant,String eventId){
        return optionalResult(jdbc.query("SELECT * FROM event_receipts WHERE tenant_id=? AND event_id=?",this::readReceipt,tenant,eventId));
    }
    private EventResult duplicate(EventReceipt receipt,String name,String source){
        if(!receipt.eventName().equals(name)||!receipt.source().equals(source))
            throw new ConcurrentModificationException("Event ID already used with different content");
        return new EventResult(receipt,true);
    }
    /** The receipt, matched fires and existing outbox hooks commit as one transaction. */
    public EventResult submitEvent(String tenant,String eventId,String name,String source){
        identifier(tenant);identifier(eventId);identifier(name);identifier(source);
        requireTenant(tenant);
        try {
            EventResult result=transactions.execute(tx -> {
                var previous=receipt(tenant,eventId);
                if(previous.isPresent())return duplicate(previous.get(),name,source);
                var id=UUID.randomUUID().toString();
                Instant received=Instant.ofEpochMilli(now());
                jdbc.update("INSERT INTO event_receipts(id,tenant_id,event_id,event_name,source,received_at,matched_jobs,triggered_jobs,skipped_jobs) VALUES(?,?,?,?,?,?,0,0,0)",
                    id,tenant,eventId,name,source,received.toEpochMilli());
                var matches=schedules.eventSchedules(tenant,name,1001);
                if(matches.size()>1000)throw new IllegalArgumentException("Maximum 1000 matching jobs per event");
                int fired=0;
                for(var schedule:matches)if(scheduler.triggerEvent(schedule,id,received).isPresent())fired++;
                jdbc.update("UPDATE event_receipts SET matched_jobs=?,triggered_jobs=?,skipped_jobs=? WHERE id=?",matches.size(),fired,matches.size()-fired,id);
                return new EventResult(new EventReceipt(id,tenant,eventId,name,source,received,matches.size(),fired,matches.size()-fired),false);
            });
            LOG.info("event_received tenant={} eventId={} eventName={} duplicate={} matched={} triggered={} skipped={}",tenant,eventId,name,result.duplicate(),result.receipt().matchedJobs(),result.receipt().triggeredJobs(),result.receipt().skippedJobs());
            return result;
        }catch(DuplicateKeyException ex){
            // Another node may have committed the same ID. Read only AFTER rollback.
            return receipt(tenant,eventId).map(r->duplicate(r,name,source)).orElseThrow(()->ex);
        }
    }
    public List<EventReceipt> events(String tenant,int limit){
        requireTenant(tenant);
        if(limit<1||limit>1000)throw new IllegalArgumentException("limit 1..1000");
        return jdbc.query("SELECT * FROM event_receipts WHERE tenant_id=? ORDER BY received_at DESC,id",
            ps->{ps.setString(1,tenant);ps.setMaxRows(limit);},this::readReceipt);
    }
    public EventDetails event(String tenant,String eventId){
        requireTenant(tenant);identifier(eventId);
        var receipt=receipt(tenant,eventId).orElseThrow(NoSuchElementException::new);
        var executions=jdbc.query("SELECT e.id,e.schedule_id,e.status,e.dispatch_type FROM fires f JOIN executions e ON e.id=f.id WHERE f.event_receipt_id=? ORDER BY e.schedule_id",
            (r,n)->new EventExecution(r.getString(1),r.getString(2),r.getString(3),DispatchType.valueOf(r.getString(4))),receipt.id());
        return new EventDetails(receipt,executions);
    }
    private void onFire(Fire f) {
        // Hook runs inside JdbcStore.change's transaction, on the same DataSource.
        int n=jdbc.update("""
            INSERT INTO executions(id,schedule_id,queue_name,handler,payload,max_attempts,status,attempts,lease_until,updated_at,
              dispatch_type,http_url,http_method,http_timeout_seconds,http_auth_ref,http_idempotent,http_callback_seconds,
              deadline_reference,deadline_interval_seconds,alert_type,alert_destination,alert_auth_ref,deadline_at,deadline_status,dependency_wait_seconds)
            SELECT ?,j.schedule_id,CASE WHEN j.dispatch_type='HTTP' THEN 'http.' || j.schedule_id ELSE g.queue_name END,
              j.handler,j.payload,j.max_attempts,?,0,0,?,j.dispatch_type,j.http_url,j.http_method,j.http_timeout_seconds,
              j.http_auth_ref,j.http_idempotent,j.http_callback_seconds,
              j.deadline_reference,j.deadline_interval_seconds,j.alert_type,j.alert_destination,j.alert_auth_ref,
              CASE j.deadline_reference WHEN 'SCHEDULED_TIME' THEN ?+j.deadline_interval_seconds*1000.0
                WHEN 'TRIGGER_TIME' THEN ?+j.deadline_interval_seconds*1000.0 ELSE NULL END,
              CASE WHEN j.deadline_reference IS NULL THEN 'DISABLED' WHEN j.deadline_reference='EXECUTION_START_TIME' THEN 'WAITING_START' ELSE 'PENDING' END,j.dependency_wait_seconds
            FROM jobs j LEFT JOIN execution_groups g ON g.tenant_id=j.tenant_id AND g.group_id=j.group_id
            WHERE j.schedule_id=?
            """,f.id(),f.kind()==Fire.Kind.HELD?"HELD":"PENDING",f.recordedAt().toEpochMilli(),f.scheduledAt().toEpochMilli(),f.recordedAt().toEpochMilli(),f.scheduleId());
        if(n!=1)throw new DataRetrievalFailureException("No execution route for schedule "+f.scheduleId());
        boolean gated=dependencies.stage(f);
        jdbc.update("INSERT INTO event_outbox(id,queue_name,state,available_at,lease_until,attempts,dispatch_type) SELECT e.id,e.queue_name,?, ?,0,0,e.dispatch_type FROM executions e WHERE e.id=?",
            f.kind()==Fire.Kind.HELD?"HELD":gated?"BLOCKED":"READY",f.recordedAt().toEpochMilli(),f.id());
    }
    private Execution readExecution(ResultSet r,int rowNum) throws SQLException {
        return new Execution(r.getString("id"),r.getString("schedule_id"),r.getString("queue_name"),r.getString("handler"),r.getString("payload"),r.getInt("max_attempts"),r.getString("status"),r.getInt("attempts"),r.getString("claim_token"),r.getLong("lease_until"),r.getString("result"),DispatchType.valueOf(r.getString("dispatch_type")),readHttp(r),nullableLong(r,"deadline_at"),r.getString("deadline_status"),nullableLong(r,"completed_at"));
    }
    private static Long nullableLong(ResultSet r,String column)throws SQLException{long value=r.getLong(column);return r.wasNull()?null:value;}
    private HttpDispatch readHttp(ResultSet r)throws SQLException{
        return "HTTP".equals(r.getString("dispatch_type"))?new HttpDispatch(r.getString("http_url"),
            r.getString("http_method"),r.getInt("http_timeout_seconds"),r.getString("http_auth_ref"),
            r.getInt("http_idempotent")==1,r.getInt("http_callback_seconds")):null;
    }
    public Optional<DispatchConfiguration> dispatchConfiguration(String tenant,String job){
        return optionalResult(jdbc.query("SELECT * FROM jobs WHERE schedule_id=?",
            (r,n)->new DispatchConfiguration(DispatchType.valueOf(r.getString("dispatch_type")),r.getString("group_id"),readHttp(r)),
            scheduleId(tenant,job)));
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
    public List<String> outboxDue(int limit) {return outboxDue(limit,DispatchType.MQ);}
    public List<String> outboxDue(int limit,DispatchType type) {
        long now=now();
        if (limit < 0) throw new IllegalArgumentException("Negative row limit");
        return jdbc.query("SELECT id FROM event_outbox WHERE dispatch_type=? AND ((state='READY' AND available_at<=?) OR (state='SENDING' AND lease_until<=?)) ORDER BY available_at,id",
            ps -> { ps.setString(1,type.name()); ps.setLong(2,now); ps.setLong(3,now); ps.setMaxRows(limit); }, (r,n) -> r.getString(1));
    }
    public Optional<Outbox> claimOutbox(String id,Duration lease) {return claimOutbox(id,lease,DispatchType.MQ);}
    private Optional<Outbox> claimOutbox(String id,Duration lease,DispatchType type) {
        long now=now();String token=UUID.randomUUID().toString();
        return transactions.execute(status -> {
            int n=named.update("""
                UPDATE event_outbox SET state='SENDING',claim_token=:token,lease_until=:until,attempts=attempts+1
                WHERE id=:id AND dispatch_type=:type AND ((state='READY' AND available_at<=:now) OR (state='SENDING' AND lease_until<=:now))
                """,new MapSqlParameterSource().addValue("token",token).addValue("until",now+lease.toMillis()).addValue("id",id).addValue("now",now).addValue("type",type.name()));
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
        return claimExecution(id,queue,lease,token,DispatchType.MQ);
    }
    private Optional<Execution> claimExecution(String id,String queue,Duration lease,String token,DispatchType type) {
        if(lease.compareTo(Duration.ofSeconds(3))<0||lease.compareTo(Duration.ofHours(1))>0||token==null||!token.matches("[a-zA-Z0-9_-]{32,64}"))throw new IllegalArgumentException("Invalid lease or claim token");
        var candidate=execution(id);
        if(candidate.isEmpty()||candidate.get().dispatchType()!=type||!queue.equals(candidate.get().queue()))return Optional.empty();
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
            int finalExpired=jdbc.update("""
                UPDATE executions SET status='FAILED',result='Final attempt lease expired; outcome unknown',claim_token=NULL,lease_until=0,updated_at=?
                WHERE id=? AND queue_name=? AND status='RUNNING' AND lease_until<=? AND attempts>=max_attempts
                """,now,id,queue,now);
            if(finalExpired==1){deadlines.finish(id,now,"FAILED");return Optional.empty();}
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
            deadlines.start(id,now);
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
        if(skipped==1){deadlines.finish(id,now,"SKIPPED");LOG.debug("execution_skip_staged executionId={} queue={} reason={}",id,queue,reason);}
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
            if(outcome!=Completion.RETRY)deadlines.finish(id,now,outcome.name());
            return true;
        });
        if(accepted)LOG.info("completion_accepted executionId={} attempt={} outcome={}",id,attempt,outcome);
        else LOG.debug("completion_rejected executionId={} attempt={}",id,attempt);
        return accepted;
    }
    public record HttpClaim(Outbox event,Execution execution){}
    private static boolean terminal(Execution e){return Set.of("SUCCEEDED","FAILED","SKIPPED").contains(e.status());}

    /** Claim the durable HTTP intent and execution attempt in one transaction. */
    public Optional<HttpClaim> claimHttp(String id,Duration lease){
        return transactions.execute(tx -> {
            var event=claimOutbox(id,lease,DispatchType.HTTP);
            if(event.isEmpty())return Optional.empty();
            var o=event.get();
            var before=execution(id).orElseThrow();
            if(before.status().equals("RUNNING")&&!before.http().idempotent()){
                expireHttpAttempt(id);
                var current=execution(id).orElseThrow();
                if(terminal(current))finishHttpOutbox(o,current.status().equals("SUCCEEDED")?"SENT":"CANCELLED");
                else deferHttp(o);
                return Optional.empty();
            }
            if(terminal(before)){finishHttpOutbox(o,before.status().equals("SUCCEEDED")?"SENT":"CANCELLED");return Optional.empty();}
            var claim=claimExecution(id,before.queue(),lease,UUID.randomUUID().toString(),DispatchType.HTTP);
            if(claim.isPresent())return Optional.of(new HttpClaim(o,claim.get()));
            var current=execution(id).orElseThrow();
            if(terminal(current))finishHttpOutbox(o,current.status().equals("SUCCEEDED")?"SENT":"CANCELLED");else deferHttp(o);
            return Optional.empty();
        });
    }
    private void deferHttp(Outbox o){
        jdbc.update("UPDATE event_outbox SET state='READY',claim_token=NULL,lease_until=0,available_at=? WHERE id=? AND state='SENDING' AND claim_token=?",
            now()+1000,o.id(),o.token());
    }
    private boolean finishHttpOutbox(Outbox o,String state){
        return jdbc.update("UPDATE event_outbox SET state=?,claim_token=NULL,lease_until=0 WHERE id=? AND state='SENDING' AND claim_token=?",
            state,o.id(),o.token())==1;
    }
    /** Commit HTTP outcome and the outbox transition together. Stale attempts cannot overwrite a new claim. */
    public boolean completeHttp(HttpClaim claim,Completion outcome,String result,boolean responseReceived){
        return transactions.execute(tx -> {
            var o=claim.event();var e=claim.execution();
            if(!lockHttpOutbox(o))return false;
            var current=lockExecution(e.id());
            if(current.attempts()!=e.attempts())return false;
            // A callback might have completed while the HTTP response was in flight.
            if(terminal(current)){return finishHttpOutbox(o,current.status().equals("SKIPPED")?"CANCELLED":"SENT");}
            if(!complete(e.id(),e.token(),e.attempts(),outcome,result))return false;
            if(outcome==Completion.RETRY){retryOutbox(o);return true;}
            if(!finishHttpOutbox(o,responseReceived?"SENT":"CANCELLED"))throw new DataRetrievalFailureException("HTTP outbox claim lost");
            return true;
        });
    }
    private Execution lockExecution(String id){
        return optionalResult(jdbc.query("SELECT * FROM executions WHERE id=? FOR UPDATE",this::readExecution,id)).orElseThrow();
    }
    private boolean lockHttpOutbox(Outbox o){
        return optionalResult(jdbc.query("SELECT id FROM event_outbox WHERE id=? AND dispatch_type='HTTP' AND state='SENDING' AND claim_token=? FOR UPDATE",
            (r,n)->r.getString(1),o.id(),o.token())).isPresent();
    }
    /** 202 is acceptance only; a tenant callback must report the terminal result. */
    public boolean acceptHttp(HttpClaim claim){
        return transactions.execute(tx -> {
            var o=claim.event();var e=claim.execution();
            if(!lockHttpOutbox(o))return false;
            var current=lockExecution(e.id());
            if(current.attempts()!=e.attempts())return false;
            if(!terminal(current)){
                long now=now();
                if(jdbc.update("UPDATE executions SET lease_until=?,updated_at=?,result='HTTP 202 accepted; awaiting callback' WHERE id=? AND status='RUNNING' AND claim_token=? AND lease_until>?",
                    now+e.http().callbackTimeoutSeconds()*1000L,now,e.id(),e.token(),now)!=1)return false;
            }
            return finishHttpOutbox(o,"SENT");
        });
    }
    /** An accepted HTTP invocation never gets retransmitted just because its callback is missing. */
    public int recoverHttpCallbacks(int limit){
        long now=now();
        var ids=jdbc.query("""
            SELECT e.id FROM executions e JOIN event_outbox o ON o.id=e.id
            WHERE e.dispatch_type='HTTP' AND e.status='RUNNING' AND e.lease_until<=? AND o.state='SENT'
            ORDER BY e.lease_until,e.id
            """,ps->{ps.setLong(1,now);ps.setMaxRows(limit);},(r,n)->r.getString(1));
        int count=0;for(String id:ids)if(Boolean.TRUE.equals(transactions.execute(tx->expireHttpAttempt(id))))count++;
        return count;
    }
    private boolean expireHttpAttempt(String id){
        var e=lockExecution(id);long now=now();
        if(e.dispatchType()!=DispatchType.HTTP||!e.status().equals("RUNNING")||e.leaseUntil()>now)return false;
        String reason="HTTP execution lease expired; outcome unknown";
        jdbc.update("UPDATE execution_attempts SET status='EXPIRED',finished_at=?,result=? WHERE execution_id=? AND attempt_no=? AND status='RUNNING'",
            now,reason,id,e.attempts());
        jdbc.update("UPDATE executions SET status='FAILED',result=?,claim_token=NULL,lease_until=0,updated_at=? WHERE id=?",
            reason,now,id);
        deadlines.finish(id,now,"FAILED");
        LOG.warn("http_execution_expired executionId={} attempt={}",id,e.attempts());return true;
    }
    /** Only HTTP jobs configured for callbacks accept external terminal completion. */
    public boolean completeHttpCallback(String id,String token,int attempt,Completion outcome,String result){
        var e=execution(id).orElseThrow();
        return e.dispatchType()==DispatchType.HTTP&&e.http().callbackTimeoutSeconds()>0&&outcome!=Completion.RETRY
            &&complete(id,token,attempt,outcome,result);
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
            boolean gated=release && jdbc.queryForObject("SELECT COUNT(*) FROM execution_dependencies WHERE execution_id=?",Integer.class,executionId)>0;
            if(gated)dependencies.activate(executionId,now);
            if(!release)deadlines.finish(executionId,now,"SKIPPED");
            if(jdbc.update("UPDATE event_outbox SET state=?,available_at=? WHERE id=? AND state='HELD'",
                release?(gated?"BLOCKED":"READY"):"CANCELLED",now,executionId)!=1)throw new DataRetrievalFailureException("Held outbox missing");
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
