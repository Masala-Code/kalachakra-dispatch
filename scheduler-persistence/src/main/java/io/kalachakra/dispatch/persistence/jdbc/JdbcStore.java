package io.kalachakra.dispatch.persistence.jdbc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.repository.ScheduleRepository;
import io.kalachakra.dispatch.domain.*;
import io.kalachakra.dispatch.domain.calendar.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.springframework.dao.support.DataAccessUtils.optionalResult;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.*;
import java.util.*;

public final class JdbcStore implements ScheduleRepository {
    private static final Logger LOG=LoggerFactory.getLogger(JdbcStore.class);
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final TransactionTemplate transactions;
    private volatile String clockSql;
    @FunctionalInterface public interface FireHook { void persist(Fire fire); }
    @FunctionalInterface public interface InsertHook { void persist(Schedule schedule); }
    private final FireHook fireHook;

    public JdbcStore(DataSource data) {
        this(new JdbcTemplate(data), new TransactionTemplate(new JdbcTransactionManager(data)), f -> {});
    }
    public JdbcStore(JdbcTemplate jdbc, TransactionTemplate transactions, FireHook fireHook) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.transactions = Objects.requireNonNull(transactions);
        this.fireHook = Objects.requireNonNull(fireHook);
    }

    public void initialize() {
        String product = jdbc.execute((ConnectionCallback<String>) c -> c.getMetaData().getDatabaseProductName());
        if (!"H2".equalsIgnoreCase(product)) throw new IllegalStateException("Automatic schema setup is H2-only");
        new ResourceDatabasePopulator(new ClassPathResource("db/h2.sql")).execute(Objects.requireNonNull(jdbc.getDataSource()));
        LOG.info("schema_initialized database=H2");
    }

    public void createCalendar(SingleBusinessCalendar calendar) {
        transactions.executeWithoutResult(status -> {
            int mask = 0;
            for (var day : calendar.workingDays()) mask |= 1 << (day.getValue()-1);
            named.update("""
                INSERT INTO business_calendars(id,fiscal_start,weekday_mask,logical_id,revision_no,display_name,valid_from,valid_to)
                VALUES(:id,:fiscal,:mask,:logical,:revision,:display,:fromDate,:toDate)
                """, new MapSqlParameterSource()
                .addValue("id", calendar.id()).addValue("fiscal", calendar.fiscalYearStartMonth())
                .addValue("mask", mask).addValue("logical", calendar.logicalId())
                .addValue("revision", calendar.revision()).addValue("display", calendar.displayName())
                .addValue("fromDate", text(calendar.validFrom()), Types.VARCHAR)
                .addValue("toDate", text(calendar.validTo()), Types.VARCHAR));
            List<Object[]> rows = new ArrayList<>();
            for (var date : calendar.holidays()) rows.add(new Object[]{calendar.id(), date.toString(), 0, varchar(calendar.descriptions().get(date))});
            for (var date : calendar.workingOverrides()) rows.add(new Object[]{calendar.id(), date.toString(), 1, varchar(calendar.descriptions().get(date))});
            if (!rows.isEmpty()) jdbc.batchUpdate("INSERT INTO calendar_dates(calendar_id,date_text,is_workday,description) VALUES(?,?,?,?)", rows);
        });
        LOG.info("calendar_revision_created calendarId={} revision={} holidays={} overrides={}",calendar.id(),calendar.revision(),calendar.holidays().size(),calendar.workingOverrides().size());
    }
    private record CalendarHeader(int mask, int fiscal, String logicalId, int revision,
                                  String displayName, LocalDate from, LocalDate to) {}
    private record CalendarDay(LocalDate date, boolean workday, String description) {}
    public Optional<SingleBusinessCalendar> calendar(String id) {
        var header = optionalResult(jdbc.query("SELECT * FROM business_calendars WHERE id=?", (r,n) ->
            new CalendarHeader(r.getInt("weekday_mask"), r.getInt("fiscal_start"), r.getString("logical_id"),
                r.getInt("revision_no"), r.getString("display_name"), date(r.getString("valid_from")), date(r.getString("valid_to"))), id));
        if (header.isEmpty()) return Optional.empty();
        var h = header.get();
        var days = EnumSet.noneOf(DayOfWeek.class);
        for (var day : DayOfWeek.values()) if ((h.mask() & (1 << (day.getValue()-1))) != 0) days.add(day);
        var holidays = new HashSet<LocalDate>();
        var overrides = new HashSet<LocalDate>();
        var descriptions = new HashMap<LocalDate,String>();
        for (var d : jdbc.query("SELECT date_text,is_workday,description FROM calendar_dates WHERE calendar_id=?",
            (r,n) -> new CalendarDay(LocalDate.parse(r.getString(1)), r.getInt(2)==1, r.getString(3)), id)) {
            (d.workday() ? overrides : holidays).add(d.date());
            if (d.description()!=null) descriptions.put(d.date(), d.description());
        }
        // Calendar revisions and their dates are immutable and inserted atomically.
        return Optional.of(new SingleBusinessCalendar(id,days,holidays,overrides,h.fiscal(),h.logicalId(),h.revision(),h.displayName(),h.from(),h.to(),descriptions));
    }
    private static LocalDate date(String value) { return value==null ? null : LocalDate.parse(value); }
    private static String text(LocalDate value) { return value==null ? null : value.toString(); }
    private static SqlParameterValue varchar(String value) { return new SqlParameterValue(Types.VARCHAR,value); }

    public List<SingleBusinessCalendar> calendars(String tenantPrefix) {
        var ids = jdbc.query("SELECT id FROM business_calendars WHERE SUBSTR(id,1,?)=? ORDER BY logical_id,revision_no",
            (r,n) -> r.getString(1), tenantPrefix.length(), tenantPrefix);
        var result = new ArrayList<SingleBusinessCalendar>();
        for (var id : ids) calendar(id).ifPresent(result::add);
        return result;
    }
    public List<Schedule> calendarAssignments(String calendarId) {
        return hydrate(jdbc.query("""
            SELECT s.* FROM schedules s WHERE s.calendar_id=? OR EXISTS
            (SELECT 1 FROM schedule_calendar_members m WHERE m.schedule_id=s.id AND m.set_version=s.calendar_set_version AND m.calendar_id=?) ORDER BY s.id
            """, this::read, calendarId, calendarId));
    }
    public long expiringAssignedCalendars(LocalDate cutoff) {
        return jdbc.queryForObject("""
            SELECT COUNT(*) FROM business_calendars b WHERE b.valid_to<=? AND
            (EXISTS (SELECT 1 FROM schedules s WHERE s.calendar_id=b.id) OR EXISTS
            (SELECT 1 FROM schedule_calendar_members m JOIN schedules s ON s.id=m.schedule_id AND s.calendar_set_version=m.set_version WHERE m.calendar_id=b.id))
            """, Long.class, cutoff.toString());
    }
    public Instant now() {
        String sql = clockSql;
        if (sql == null) {
            String product = jdbc.execute((ConnectionCallback<String>) c ->
                c.getMetaData().getDatabaseProductName()).toLowerCase(Locale.ROOT);
            sql = product.contains("oracle") ? "SELECT CURRENT_TIMESTAMP FROM dual" :
                product.contains("postgresql") ? "SELECT clock_timestamp()" : "SELECT CURRENT_TIMESTAMP";
            clockSql = sql;
            LOG.debug("database_clock_selected product={}",product);
        }
        return jdbc.queryForObject(sql, (r,n) -> r.getObject(1, OffsetDateTime.class).toInstant());
    }

    private MapSqlParameterSource parameters(Schedule x) {
        return new MapSqlParameterSource().addValue("id",x.id()).addValue("cron",x.cron(),Types.VARCHAR)
            .addValue("zone",x.zone().getId()).addValue("policy",x.policy().name())
            .addValue("catchUp",x.catchUpLimit()).addValue("paused",x.paused()?1:0)
            .addValue("nextFire",x.nextFire().toEpochMilli()).addValue("version",x.version())
            .addValue("calendarId",x.calendarId(),Types.VARCHAR)
            .addValue("rule",x.calendarRule()==null?null:x.calendarRule().name(),Types.VARCHAR)
            .addValue("settings",x.settings().encode())
            .addValue("setVersion",x.calendarComposition()==null?null:x.version(),Types.BIGINT)
            .addValue("eventName",x.settings().eventName(),Types.VARCHAR);
    }
    public void insert(Schedule x) { insert(x,s -> {}); }
    public void insert(Schedule x, InsertHook hook) {
        transactions.executeWithoutResult(status -> {
            named.update("""
                INSERT INTO schedules(id,cron,zone_id,policy,catch_up_limit,paused,next_fire,version,calendar_id,calendar_rule,settings,calendar_set_version,event_name)
                VALUES(:id,:cron,:zone,:policy,:catchUp,:paused,:nextFire,:version,:calendarId,:rule,:settings,:setVersion,:eventName)
                """, parameters(x));
            if (x.calendarComposition()!=null) writeCalendarMembers(x);
            hook.persist(x);
        });
        LOG.debug("schedule_insert_committed scheduleId={} version={}",x.id(),x.version());
    }
    private record ScheduleRow(Schedule schedule, Long setVersion) {}
    private ScheduleRow read(ResultSet r, int rowNum) throws SQLException {
        var x = new Schedule(r.getString("id"),r.getString("cron"),ZoneId.of(r.getString("zone_id")),
            Schedule.MisfirePolicy.valueOf(r.getString("policy")),r.getInt("catch_up_limit"),r.getBoolean("paused"),
            Instant.ofEpochMilli(r.getLong("next_fire")),r.getLong("version"),r.getString("calendar_id"),
            r.getString("calendar_rule")==null?null:BusinessCalendar.Rule.valueOf(r.getString("calendar_rule")),ScheduleSettings.decode(r.getString("settings")));
        long version = r.getLong("calendar_set_version");
        return new ScheduleRow(x,r.wasNull()?null:version);
    }
    private record Member(String id, String type, CalendarComposition.Mode mode) {}
    private Schedule hydrate(ScheduleRow row) {
        var x = row.schedule();
        if (row.setVersion()==null) return x;
        // Read after closing the original result set. The referenced version is immutable.
        var members = jdbc.query("SELECT calendar_id,member_type,combine_mode FROM schedule_calendar_members WHERE schedule_id=? AND set_version=?",
            (r,n) -> new Member(r.getString(1),r.getString(2),CalendarComposition.Mode.valueOf(r.getString(3))), x.id(),row.setVersion());
        if (members.isEmpty()) throw new DataRetrievalFailureException("Missing calendar set snapshot");
        var include = new ArrayList<String>();
        var exclude = new ArrayList<String>();
        for (var m : members) (m.type().equals("INCLUDE")?include:exclude).add(m.id());
        return new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),x.nextFire(),x.version(),
            x.calendarId(),x.calendarRule(),x.settings(),new CalendarComposition(members.getFirst().mode(),include,exclude));
    }
    private List<Schedule> hydrate(List<ScheduleRow> rows) {
        var result = new ArrayList<Schedule>();
        for (var row : rows) result.add(hydrate(row));
        return result;
    }
    private void writeCalendarMembers(Schedule x) {
        var set = x.calendarComposition();
        var rows = new ArrayList<Object[]>();
        for (var member : set.include()) rows.add(new Object[]{x.id(),x.version(),member,"INCLUDE",set.mode().name()});
        for (var member : set.exclude()) rows.add(new Object[]{x.id(),x.version(),member,"EXCLUDE",set.mode().name()});
        if (!rows.isEmpty()) jdbc.batchUpdate("INSERT INTO schedule_calendar_members(schedule_id,set_version,calendar_id,member_type,combine_mode) VALUES(?,?,?,?,?)",rows);
    }
    public Optional<Schedule> get(String id) {
        var row = optionalResult(jdbc.query("SELECT * FROM schedules WHERE id=?",this::read,id));
        return row.isPresent() ? Optional.of(hydrate(row.get())) : Optional.empty();
    }
    public List<Schedule> list() {
        return hydrate(jdbc.query("SELECT * FROM schedules ORDER BY id",this::read));
    }
    public List<Schedule> waitingFixedDelay() {
        return hydrate(jdbc.query("SELECT * FROM schedules WHERE next_fire=? AND event_name IS NULL",this::read,ScheduleSettings.NEVER.toEpochMilli()))
            .stream().filter(s -> s.settings().waitingFire()!=null).toList();
    }
    public List<Schedule> eventSchedules(String tenant,String eventName,int limit) {
        return hydrate(jdbc.query("SELECT s.* FROM schedules s JOIN jobs j ON j.schedule_id=s.id WHERE j.tenant_id=? AND s.event_name=? ORDER BY s.id",
            ps->{ps.setString(1,tenant);ps.setString(2,eventName);ps.setMaxRows(limit);},this::read));
    }
    public List<Schedule> due(Instant now,int limit) {
        if (limit < 0) throw new IllegalArgumentException("Negative row limit");
        return hydrate(jdbc.query("SELECT * FROM schedules WHERE paused=0 AND next_fire<=? ORDER BY next_fire,id",
            ps -> { ps.setLong(1,now.toEpochMilli()); ps.setMaxRows(limit); }, this::read));
    }
    public boolean change(Schedule before,Schedule after,List<Fire> fires) {
        return change(before,after,fires,List.of());
    }
    /** CAS obtains the row lock. Schedule, calendar snapshot, fires, hooks and audit commit together. */
    public boolean change(Schedule before,Schedule after,List<Fire> fires,List<MisfireAudit> audit) {
        if (!before.id().equals(after.id()) || after.version()!=before.version()+1) throw new IllegalArgumentException("Invalid version transition");
        boolean applied=transactions.execute(status -> {
            boolean changed = !Objects.equals(before.calendarComposition(),after.calendarComposition());
            int count = named.update("""
                UPDATE schedules SET cron=:cron,zone_id=:zone,policy=:policy,catch_up_limit=:catchUp,
                paused=:paused,next_fire=:nextFire,version=:version,calendar_id=:calendarId,calendar_rule=:rule,
                settings=:settings,event_name=:eventName,calendar_set_version=CASE WHEN :changed=1 THEN :setVersion ELSE calendar_set_version END
                WHERE id=:id AND version=:previous
                """,parameters(after).addValue("changed",changed?1:0).addValue("previous",before.version()));
            if (count!=1) return false;
            if (changed && after.calendarComposition()!=null) writeCalendarMembers(after);
            var fireRows = new ArrayList<Object[]>();
            for (var f : fires) fireRows.add(new Object[]{f.id(),f.scheduleId(),f.scheduledAt().toEpochMilli(),f.recordedAt().toEpochMilli(),f.kind().name(),varchar(f.eventReceiptId())});
            if (!fireRows.isEmpty()) jdbc.batchUpdate("INSERT INTO fires(id,schedule_id,scheduled_at,recorded_at,kind,event_receipt_id) VALUES(?,?,?,?,?,?)",fireRows);
            for (var f : fires) fireHook.persist(f);
            var auditRows = new ArrayList<Object[]>();
            for (var a : audit) auditRows.add(new Object[]{a.id(),a.scheduleId(),a.from().toEpochMilli(),a.through().toEpochMilli(),a.observedAt().toEpochMilli(),a.action().name(),varchar(a.fireId())});
            if (!auditRows.isEmpty()) jdbc.batchUpdate("INSERT INTO misfire_audit(id,schedule_id,from_time,through_time,observed_at,action,fire_id) VALUES(?,?,?,?,?,?,?)",auditRows);
            return true;
        });
        if(applied)LOG.debug("schedule_transaction_committed scheduleId={} version={} fires={} audits={}",after.id(),after.version(),fires.size(),audit.size());
        return applied;
    }
    public List<MisfireAudit> audit(String id,int limit) {
        if (limit<1 || limit>1000) throw new IllegalArgumentException("limit 1..1000");
        return jdbc.query("SELECT * FROM misfire_audit WHERE schedule_id=? ORDER BY observed_at DESC,id",
            ps -> { ps.setString(1,id); ps.setMaxRows(limit); },
            (r,n) -> new MisfireAudit(r.getString("id"),id,Instant.ofEpochMilli(r.getLong("from_time")),Instant.ofEpochMilli(r.getLong("through_time")),
                Instant.ofEpochMilli(r.getLong("observed_at")),MisfireAudit.Action.valueOf(r.getString("action")),r.getString("fire_id")));
    }
    public List<Fire> fires(String id) {
        return jdbc.query("SELECT * FROM fires WHERE schedule_id=? ORDER BY scheduled_at,id",
            (r,n) -> new Fire(r.getString("id"),r.getString("schedule_id"),Instant.ofEpochMilli(r.getLong("scheduled_at")),
                Instant.ofEpochMilli(r.getLong("recorded_at")),Fire.Kind.valueOf(r.getString("kind")),r.getString("event_receipt_id")),id);
    }
}
