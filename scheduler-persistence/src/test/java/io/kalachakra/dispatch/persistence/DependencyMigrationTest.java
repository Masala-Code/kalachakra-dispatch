package io.kalachakra.dispatch.persistence;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DependencyMigrationTest {
    @Test void migrationKeepsExistingRowsIndependent() throws Exception {
        for (var dialect:List.of("h2","postgresql","oracle")) {
            var ds=new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:dep-upgrade-"+dialect+(dialect.equals("h2")?"":";MODE="+(dialect.equals("oracle")?"Oracle":"PostgreSQL")));
            try(var c=ds.getConnection();var s=c.createStatement()){
                s.execute("CREATE TABLE jobs(schedule_id VARCHAR(128) PRIMARY KEY)");
                s.execute("CREATE TABLE executions(id VARCHAR(64) PRIMARY KEY,status VARCHAR(20))");
                s.execute("INSERT INTO jobs VALUES('finance.a')");
                s.execute("INSERT INTO executions VALUES('old','SUCCEEDED')");
                try(var in=Objects.requireNonNull(getClass().getResourceAsStream("/db/upgrade-dependency/"+dialect+".sql"))){
                    String ddl=new String(in.readAllBytes(),StandardCharsets.UTF_8).replaceAll("(?m)^--[^\\n]*","");
                    for(String sql:ddl.split(";"))if(!sql.isBlank())s.execute(sql.strip());
                }
                try(var r=s.executeQuery("SELECT status,dependency_wait_seconds,dependency_timeout_at,dependency_check_at FROM executions")){
                    assertTrue(r.next());assertEquals("SUCCEEDED",r.getString(1));
                    assertNull(r.getObject(2));assertNull(r.getObject(3));assertNull(r.getObject(4));
                }
                try(var r=s.executeQuery("SELECT dependency_wait_seconds FROM jobs")){
                    assertTrue(r.next());assertNull(r.getObject(1));
                }
            }
        }
    }
}
