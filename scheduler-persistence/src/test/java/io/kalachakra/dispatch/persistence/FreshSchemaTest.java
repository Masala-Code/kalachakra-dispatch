package io.kalachakra.dispatch.persistence;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import java.time.Duration;
import static org.junit.jupiter.api.Assertions.*;

class FreshSchemaTest {
    @Test void completeH2SchemaCanInitializeTwice() throws Exception {
        JdbcDataSource ds=new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:fresh-h2;DB_CLOSE_DELAY=-1");
        var store=new PlatformStore(ds,Duration.ZERO);
        store.initializeH2();store.createTenant("finance");store.initializeH2();
        store.requireTenant("finance");
        try(var c=ds.getConnection()){check(c);}
    }
    @Test void postgresAndOracleDdlLoadInH2DialectModes()throws Exception{
        for(String dialect:List.of("postgresql","oracle")){
            JdbcDataSource ds=new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:fresh-"+dialect+";MODE="+(dialect.equals("oracle")?"Oracle":"PostgreSQL"));
            try(var c=ds.getConnection();var st=c.createStatement()){
                for(String sql:ddl(dialect).split(";"))if(!sql.isBlank())st.execute(sql.strip());
                check(c);
            }
        }
    }
    @Test void noMigrationStatementsInAnySchema()throws Exception{
        for(var d:List.of("h2","postgresql","oracle"))
            assertFalse(ddl(d).matches("(?is).*(?:\\bALTER\\s+TABLE\\b|\\bUPDATE\\s+\\w+\\s+SET\\b).*"),d);
    }
    private static String ddl(String d)throws Exception{
        try(var in=Objects.requireNonNull(FreshSchemaTest.class.getResourceAsStream("/db/"+d+".sql"))){
            return new String(in.readAllBytes(),StandardCharsets.UTF_8).replaceAll("(?m)^--[^\\n]*","");
        }
    }
    private static void check(Connection c)throws SQLException{
        Set<String> tables=new HashSet<>();
        try(var r=c.getMetaData().getTables(null,"PUBLIC",null,new String[]{"BASE TABLE","TABLE"})){
            while(r.next())tables.add(r.getString("TABLE_NAME").toUpperCase(Locale.ROOT));
        }
        assertEquals(Set.of("SCHEDULES","FIRES","TENANTS","EXECUTION_GROUPS","JOBS","EXECUTIONS","EVENT_OUTBOX","EXECUTORS","BUSINESS_CALENDARS","CALENDAR_DATES","MISFIRE_AUDIT","SCHEDULE_CALENDAR_MEMBERS","EXECUTION_ATTEMPTS","EVENT_RECEIPTS","DEADLINE_ALERTS","JOB_DEPENDENCIES","EXECUTION_DEPENDENCIES"),tables);
        try(var s=c.createStatement()){
            s.executeQuery("SELECT calendar_set_version FROM schedules").close();
            s.executeQuery("SELECT logical_id,revision_no,display_name,valid_from,valid_to FROM business_calendars").close();
            s.executeQuery("SELECT description FROM calendar_dates").close();
        }
    }
}
