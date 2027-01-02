package io.kalachakra.dispatch.persistence;

import io.kalachakra.dispatch.domain.DependencyPolicy;
import io.kalachakra.dispatch.domain.Fire;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.function.LongSupplier;

import static org.springframework.dao.support.DataAccessUtils.optionalResult;

/** Durable dispatch gates. Configuration is tenant-serialized; evaluation is execution-serialized. */
public final class DependencyStore {
    private static final Logger LOG = LoggerFactory.getLogger(DependencyStore.class);
    private static final long POLL_MS = 1000;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final LongSupplier clock;
    private final DeadlineStore deadlines;

    DependencyStore(JdbcTemplate jdbc, TransactionTemplate transactions, LongSupplier clock, DeadlineStore deadlines) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
        this.deadlines = deadlines;
    }

    private record ConfigurationRow(Integer waitSeconds, String prerequisite) {}
    public DependencyPolicy configuration(String tenant, String job) {
        String id = PlatformStore.scheduleId(tenant, job);
        var rows = jdbc.query("""
            SELECT j.dependency_wait_seconds,p.job_id FROM jobs j
            LEFT JOIN job_dependencies d ON d.schedule_id=j.schedule_id
            LEFT JOIN jobs p ON p.schedule_id=d.prerequisite_id
            WHERE j.schedule_id=? ORDER BY p.job_id
            """, (r,n) -> new ConfigurationRow(r.getObject(1,Integer.class),r.getString(2)), id);
        if (rows.isEmpty()) throw new NoSuchElementException();
        var prerequisites = rows.stream().map(ConfigurationRow::prerequisite).filter(Objects::nonNull).toList();
        return new DependencyPolicy(prerequisites, Objects.requireNonNullElse(rows.getFirst().waitSeconds(),0));
    }

    private record Edge(String dependent, String prerequisite) {}
    public DependencyPolicy configure(String tenant, String job, DependencyPolicy policy) {
        Objects.requireNonNull(policy);
        String id = PlatformStore.scheduleId(tenant,job);
        var parents = policy.prerequisiteJobIds().stream().map(p -> PlatformStore.scheduleId(tenant,p)).toList();
        if (parents.contains(id)) throw new IllegalArgumentException("Self dependency");
        return transactions.execute(tx -> {
            // All graph writers for this tenant serialize. Lock target schedule as well:
            // JdbcStore.change holds this lock while firing, so configuration cannot split a snapshot.
            if (jdbc.query("SELECT id FROM tenants WHERE id=? FOR UPDATE",(r,n)->r.getString(1),tenant).isEmpty())
                throw new NoSuchElementException();
            if (jdbc.query("SELECT id FROM schedules WHERE id=? FOR UPDATE",(r,n)->r.getString(1),id).isEmpty())
                throw new NoSuchElementException();
            var jobs = new HashSet<>(jdbc.query("SELECT schedule_id FROM jobs WHERE tenant_id=?",(r,n)->r.getString(1),tenant));
            if (!jobs.contains(id) || !jobs.containsAll(parents)) throw new NoSuchElementException();
            var graph = new HashMap<String,List<String>>();
            for (var edge : jdbc.query("""
                SELECT d.schedule_id,d.prerequisite_id FROM job_dependencies d
                JOIN jobs j ON j.schedule_id=d.schedule_id WHERE j.tenant_id=?
                """,(r,n)->new Edge(r.getString(1),r.getString(2)),tenant)) {
                graph.computeIfAbsent(edge.dependent(),k->new ArrayList<>()).add(edge.prerequisite());
            }
            graph.put(id,parents);
            var visited = new HashSet<String>();
            var pending = new ArrayDeque<>(parents);
            while (!pending.isEmpty()) {
                var next = pending.removeFirst();
                if (next.equals(id)) throw new IllegalArgumentException("Circular dependency");
                if (visited.add(next)) pending.addAll(graph.getOrDefault(next,List.of()));
            }
            jdbc.update("DELETE FROM job_dependencies WHERE schedule_id=?",id);
            if (!parents.isEmpty())
                jdbc.batchUpdate("INSERT INTO job_dependencies(schedule_id,prerequisite_id) VALUES(?,?)",
                    parents.stream().map(p -> new Object[]{id,p}).toList());
            jdbc.update("UPDATE jobs SET dependency_wait_seconds=? WHERE schedule_id=?",
                parents.isEmpty()?null:policy.maxWaitSeconds(),id);
            LOG.info("dependency_policy_changed scheduleId={} prerequisites={} maxWaitSeconds={}",id,parents.size(),policy.maxWaitSeconds());
            return configuration(tenant,job);
        });
    }

    private record Snapshot(Integer waitSeconds, String zone) {}
    /** Invoked in the same transaction as fire/execution creation, including held fires. */
    boolean stage(Fire fire) {
        var snapshot = jdbc.queryForObject("""
            SELECT e.dependency_wait_seconds,s.zone_id FROM executions e
            JOIN schedules s ON s.id=e.schedule_id WHERE e.id=?
            """,(r,n)->new Snapshot(r.getObject(1,Integer.class),r.getString(2)),fire.id());
        if (snapshot == null || snapshot.waitSeconds()==null) return false;
        var zone = ZoneId.of(snapshot.zone());
        var day = fire.scheduledAt().atZone(zone).toLocalDate();
        long from = day.atStartOfDay(zone).toInstant().toEpochMilli();
        long until = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        int count = jdbc.update("""
            INSERT INTO execution_dependencies(execution_id,prerequisite_id,match_from,match_until)
            SELECT ?,prerequisite_id,?,? FROM job_dependencies WHERE schedule_id=?
            """,fire.id(),from,until,fire.scheduleId());
        if (count==0) throw new DataRetrievalFailureException("Configured prerequisites missing");
        if (fire.kind()!=Fire.Kind.HELD) activate(fire.id(),fire.recordedAt().toEpochMilli());
        LOG.debug("dependency_snapshot_created executionId={} prerequisites={}",fire.id(),count);
        return true;
    }

    /** Called under the existing execution lock, or before the new row becomes visible. */
    void activate(String executionId,long now) {
        if(jdbc.update("""
            UPDATE executions SET status='WAITING_DEPENDENCY',
                dependency_timeout_at=?+dependency_wait_seconds*1000.0,dependency_check_at=?
            WHERE id=? AND dependency_wait_seconds IS NOT NULL AND status='PENDING'
            """,now,now,executionId)!=1)
            throw new DataRetrievalFailureException("Dependency activation failed");
    }

    public record Requirement(String prerequisiteJobId,long matchFrom,long matchUntil,String matchedExecutionId) {}
    public record Evaluation(String executionId,String status,Long timeoutAt,List<Requirement> requirements) {}
    private record Gate(String status,Long timeout,Long checkAt) {}
    private Gate gate(String id,boolean lock) {
        return optionalResult(jdbc.query(
            "SELECT status,dependency_timeout_at,dependency_check_at FROM executions WHERE id=?"+(lock?" FOR UPDATE":""),
            (r,n)->new Gate(r.getString(1),r.getObject(2,Long.class),r.getObject(3,Long.class)),id))
            .orElseThrow(NoSuchElementException::new);
    }
    private record Evidence(String prerequisite,long from,long until,String matched) {}
    private List<Evidence> evidence(String id) {
        return jdbc.query("""
            SELECT prerequisite_id,match_from,match_until,matched_execution_id
            FROM execution_dependencies WHERE execution_id=? ORDER BY prerequisite_id
            """,(r,n)->new Evidence(r.getString(1),r.getLong(2),r.getLong(3),r.getString(4)),id);
    }
    public Evaluation evaluation(String tenant,String job,String id) {
        String scheduleId=PlatformStore.scheduleId(tenant,job);
        return transactions.execute(tx -> {
            if(jdbc.query("SELECT id FROM executions WHERE id=? AND schedule_id=? FOR UPDATE",
                (r,n)->r.getString(1),id,scheduleId).isEmpty()) throw new NoSuchElementException();
            var g=gate(id,false);
            var requirements=evidence(id).stream().map(e->new Requirement(e.prerequisite().substring(tenant.length()+1),
                e.from(),e.until(),e.matched())).toList();
            return new Evaluation(id,g.status(),g.timeout(),requirements);
        });
    }

    /** Bounded indexed scan of waiting occurrences only; no job/table-wide polling. */
    public int reconcile(int limit) {
        if(limit<1||limit>1000)throw new IllegalArgumentException("Limit 1..1000");
        long now=clock.getAsLong();
        var ids=jdbc.query("""
            SELECT id FROM executions WHERE status='WAITING_DEPENDENCY' AND dependency_check_at<=?
            ORDER BY dependency_check_at,id
            """,ps->{ps.setLong(1,now);ps.setMaxRows(limit);},(r,n)->r.getString(1));
        int count=0;
        for(var id:ids) if(Boolean.TRUE.equals(transactions.execute(tx->evaluate(id)))) count++;
        return count;
    }

    private boolean evaluate(String id) {
        var gate=gate(id,true);
        long now=clock.getAsLong();
        if(!"WAITING_DEPENDENCY".equals(gate.status())||gate.checkAt()==null||gate.checkAt()>now)return false;
        long cutoff=Objects.requireNonNull(gate.timeout());
        var requirements=evidence(id);
        if(requirements.isEmpty())throw new DataRetrievalFailureException("Waiting execution has no prerequisites");
        boolean all=true;
        for(var req:requirements) {
            if(req.matched()!=null)continue;
            var match=optionalResult(jdbc.query("""
                SELECT e.id FROM fires f JOIN executions e ON e.id=f.id
                WHERE f.schedule_id=? AND f.scheduled_at>=? AND f.scheduled_at<?
                AND e.status='SUCCEEDED' AND e.completed_at<=?
                ORDER BY e.completed_at,e.id
                """,ps->{ps.setString(1,req.prerequisite());ps.setLong(2,req.from());
                    ps.setLong(3,req.until());ps.setLong(4,Math.min(now,cutoff));ps.setMaxRows(1);},(r,n)->r.getString(1)));
            if(match.isPresent()) {
                jdbc.update("UPDATE execution_dependencies SET matched_execution_id=? WHERE execution_id=? AND prerequisite_id=?",
                    match.get(),id,req.prerequisite());
            } else all=false;
        }
        if(!all && now<cutoff) {
            jdbc.update("UPDATE executions SET dependency_check_at=? WHERE id=?",Math.min(now+POLL_MS,cutoff),id);
            return false;
        }
        String status=all?"PENDING":"SKIPPED";
        String result=all?"Dependencies satisfied":"Dependency timeout; prerequisite success missing";
        jdbc.update("UPDATE executions SET status=?,result=?,updated_at=?,dependency_check_at=NULL WHERE id=?",status,result,now,id);
        if(jdbc.update("UPDATE event_outbox SET state=?,available_at=? WHERE id=? AND state='BLOCKED'",
            all?"READY":"CANCELLED",now,id)!=1) throw new DataRetrievalFailureException("Blocked outbox missing");
        if(!all)deadlines.finish(id,now,"SKIPPED");
        LOG.info("dependency_gate_resolved executionId={} status={}",id,all?"RELEASED":"TIMED_OUT");
        return true;
    }
}
