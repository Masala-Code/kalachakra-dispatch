package io.kalachakra.dispatch.persistence;

import io.kalachakra.dispatch.domain.DeadlinePolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.function.LongSupplier;
import static org.springframework.dao.support.DataAccessUtils.optionalResult;

/** Deadline audit and its independent durable notification outbox. No remote I/O inside transactions. */
public final class DeadlineStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final LongSupplier clock;
    private static final int MAX_ATTEMPTS=5;

    DeadlineStore(JdbcTemplate jdbc,TransactionTemplate transactions,LongSupplier clock){
        this.jdbc=jdbc;this.transactions=transactions;this.clock=clock;
    }
    public record Configuration(DeadlinePolicy deadline){}
    public record Alert(String id,String tenantId,String jobId,long deadlineAt,long detectedAt,
                        String executionStatus,DeadlinePolicy.AlertType alertType,String deliveryStatus,
                        int attempts,Long deliveredAt,String lastError){}
    public record Claim(Alert alert,String destination,String authenticationRef,String token){}

    public Configuration configuration(String tenant,String job){
        return optionalResult(jdbc.query("SELECT deadline_reference,deadline_interval_seconds,alert_type,alert_destination,alert_auth_ref FROM jobs WHERE schedule_id=?",
            (r,n)->new Configuration(r.getString(1)==null?null:new DeadlinePolicy(DeadlinePolicy.Reference.valueOf(r.getString(1)),
                r.getInt(2),DeadlinePolicy.AlertType.valueOf(r.getString(3)),r.getString(4),r.getString(5))),PlatformStore.scheduleId(tenant,job)))
            .orElseThrow(NoSuchElementException::new);
    }
    public Configuration configure(String tenant,String job,DeadlinePolicy policy){
        if(jdbc.update("UPDATE jobs SET deadline_reference=?,deadline_interval_seconds=?,alert_type=?,alert_destination=?,alert_auth_ref=? WHERE schedule_id=?",
            policy==null?null:policy.reference().name(),policy==null?null:policy.intervalSeconds(),policy==null?null:policy.alertType().name(),
            policy==null?null:policy.alertDestination(),policy==null?null:policy.authenticationRef(),PlatformStore.scheduleId(tenant,job))!=1)
            throw new NoSuchElementException();
        return new Configuration(policy);
    }

    /** Called under the execution row lock in the first successful claim transaction. */
    void start(String id,long now){
        jdbc.update("UPDATE executions SET deadline_at=?+deadline_interval_seconds*1000.0,deadline_status='PENDING' WHERE id=? AND deadline_status='WAITING_START'",now,id);
    }
    /** Called in every terminal transition transaction; late completion cannot hide a breach. */
    void finish(String id,long now,String status){
        jdbc.update("UPDATE executions SET completed_at=? WHERE id=?",now,id);
        if(breach(id,now))return;
        jdbc.update("UPDATE executions SET deadline_status=? WHERE id=? AND deadline_status IN ('PENDING','WAITING_START')",
            status.equals("SKIPPED")?"CANCELLED":"COMPLETED_ON_TIME",id);
    }
    private boolean breach(String id,long now){
        if(jdbc.update("UPDATE executions SET deadline_status='BREACHED' WHERE id=? AND deadline_status='PENDING' AND deadline_at<=?",id,now)!=1)
            return false;
        // One alert per execution, inserted atomically with the CAS. The ID is also the idempotency key.
        if(jdbc.update("""
            INSERT INTO deadline_alerts(id,tenant_id,job_id,deadline_at,detected_at,execution_status,alert_type,alert_destination,
              alert_auth_ref,delivery_status,attempts,available_at,lease_until)
            SELECT e.id,j.tenant_id,j.job_id,e.deadline_at,?,e.status,e.alert_type,e.alert_destination,e.alert_auth_ref,'READY',0,?,0
            FROM executions e JOIN jobs j ON j.schedule_id=e.schedule_id WHERE e.id=?
            """,now,now,id)!=1)throw new IllegalStateException("Deadline alert could not be recorded");
        return true;
    }
    public int monitor(int limit){
        checkLimit(limit);
        long now=clock.getAsLong();
        var ids=jdbc.query("SELECT id FROM executions WHERE deadline_status='PENDING' AND deadline_at<=? ORDER BY deadline_at,id",
            ps->{ps.setLong(1,now);ps.setMaxRows(limit);},(r,n)->r.getString(1));
        int count=0;
        for(String id:ids)if(Boolean.TRUE.equals(transactions.execute(tx->breach(id,clock.getAsLong()))))count++;
        return count;
    }

    private Alert readAlert(java.sql.ResultSet r,int row)throws java.sql.SQLException{
        long delivered=r.getLong("delivered_at");Long at=r.wasNull()?null:delivered;
        return new Alert(r.getString("id"),r.getString("tenant_id"),r.getString("job_id"),r.getLong("deadline_at"),
            r.getLong("detected_at"),r.getString("execution_status"),DeadlinePolicy.AlertType.valueOf(r.getString("alert_type")),
            r.getString("delivery_status"),r.getInt("attempts"),at,r.getString("last_error"));
    }
    public List<Alert> alerts(String tenant,String job,int limit){
        configuration(tenant,job);checkLimit(limit);
        return jdbc.query("SELECT * FROM deadline_alerts WHERE tenant_id=? AND job_id=? ORDER BY detected_at DESC,id",
            ps->{ps.setString(1,tenant);ps.setString(2,job);ps.setMaxRows(limit);},this::readAlert);
    }
    private static void checkLimit(int limit){if(limit<1||limit>1000)throw new IllegalArgumentException("Limit 1..1000");}
    public List<String> dueAlerts(int limit){
        checkLimit(limit);long now=clock.getAsLong();
        return jdbc.query("""
            SELECT id FROM deadline_alerts WHERE (delivery_status='READY' AND available_at<=?)
            OR (delivery_status='SENDING' AND lease_until<=?) ORDER BY available_at,id
            """,ps->{ps.setLong(1,now);ps.setLong(2,now);ps.setMaxRows(limit);},(r,n)->r.getString(1));
    }
    public Optional<Claim> claim(String id){
        return transactions.execute(tx->{
            long now=clock.getAsLong();String token=UUID.randomUUID().toString();
            // Crash during the last send is an uncertain delivery rather than an infinite retry.
            jdbc.update("UPDATE deadline_alerts SET delivery_status='FAILED',last_error='DELIVERY_UNCERTAIN',claim_token=NULL,lease_until=0 WHERE id=? AND delivery_status='SENDING' AND lease_until<=? AND attempts>=?",id,now,MAX_ATTEMPTS);
            if(jdbc.update("""
                UPDATE deadline_alerts SET delivery_status='SENDING',claim_token=?,lease_until=?,attempts=attempts+1
                WHERE id=? AND attempts<? AND ((delivery_status='READY' AND available_at<=?) OR (delivery_status='SENDING' AND lease_until<=?))
                """,token,now+120_000,id,MAX_ATTEMPTS,now,now)!=1)return Optional.empty();
            return optionalResult(jdbc.query("SELECT * FROM deadline_alerts WHERE id=?",
                (r,n)->new Claim(readAlert(r,n),r.getString("alert_destination"),r.getString("alert_auth_ref"),token),id));
        });
    }
    public boolean delivered(Claim c){
        long now=clock.getAsLong();
        return jdbc.update("UPDATE deadline_alerts SET delivery_status='SENT',delivered_at=?,claim_token=NULL,lease_until=0,last_error=NULL WHERE id=? AND delivery_status='SENDING' AND claim_token=? AND lease_until>?",
            now,c.alert().id(),c.token(),now)==1;
    }
    public boolean failed(Claim c,boolean retryable,String error){
        long now=clock.getAsLong();boolean retry=retryable&&c.alert().attempts()<MAX_ATTEMPTS;
        return jdbc.update("""
            UPDATE deadline_alerts SET delivery_status=?,available_at=?,last_error=?,claim_token=NULL,lease_until=0
            WHERE id=? AND delivery_status='SENDING' AND claim_token=? AND lease_until>?
            """,retry?"READY":"FAILED",now+Math.min(300_000,5000L*(1L<<c.alert().attempts())),error,c.alert().id(),c.token(),now)==1;
    }
}
