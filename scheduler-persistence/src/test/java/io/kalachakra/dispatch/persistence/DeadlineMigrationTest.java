package io.kalachakra.dispatch.persistence;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DeadlineMigrationTest {
    @Test void additiveUpgradePreservesExistingExecutionAndDisablesDeadline()throws Exception{
        for(var dialect:List.of("h2","postgresql","oracle")){
            var ds=new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:deadline-migration-"+dialect+(dialect.equals("h2")?"":";MODE="+(dialect.equals("oracle")?"Oracle":"PostgreSQL")));
            try(var c=ds.getConnection();var stmt=c.createStatement()){
                stmt.execute("CREATE TABLE jobs(schedule_id VARCHAR(128) PRIMARY KEY)");
                stmt.execute("CREATE TABLE executions(id VARCHAR(64) PRIMARY KEY,status VARCHAR(20))");
                stmt.execute("INSERT INTO jobs VALUES('finance.report')");
                stmt.execute("INSERT INTO executions VALUES('old','SUCCEEDED')");
                try(var in=Objects.requireNonNull(getClass().getResourceAsStream("/db/upgrade-deadline/"+dialect+".sql"))){
                    String ddl=new String(in.readAllBytes(),StandardCharsets.UTF_8).replaceAll("(?m)^--[^\\n]*","");
                    for(String sql:ddl.split(";"))if(!sql.isBlank())stmt.execute(sql.strip());
                }
                try(var rows=stmt.executeQuery("SELECT status,deadline_status,deadline_at,completed_at FROM executions")){
                    assertTrue(rows.next());assertEquals("SUCCEEDED",rows.getString(1));assertEquals("DISABLED",rows.getString(2));
                    assertNull(rows.getObject(3));assertNull(rows.getObject(4));
                }
                try(var rows=stmt.executeQuery("SELECT deadline_reference FROM jobs")){assertTrue(rows.next());assertNull(rows.getString(1));}
            }
        }
    }
}
