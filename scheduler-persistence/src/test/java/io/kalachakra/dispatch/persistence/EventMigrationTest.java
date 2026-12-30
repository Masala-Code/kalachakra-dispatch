package io.kalachakra.dispatch.persistence;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EventMigrationTest {
    @Test void incrementalMigrationsPreserveExistingRows()throws Exception{
        for(String dialect:List.of("h2","postgresql","oracle")){
            var ds=new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:event-migration-"+dialect+(dialect.equals("h2")?"":";MODE="+(dialect.equals("oracle")?"Oracle":"PostgreSQL")));
            try(var connection=ds.getConnection();var stmt=connection.createStatement()){
                stmt.execute("CREATE TABLE tenants(id VARCHAR(63) PRIMARY KEY)");
                stmt.execute("CREATE TABLE schedules(id VARCHAR(128) PRIMARY KEY,cron VARCHAR(256) NOT NULL)");
                stmt.execute("CREATE TABLE fires(id VARCHAR(64) PRIMARY KEY,schedule_id VARCHAR(128) NOT NULL REFERENCES schedules(id))");
                stmt.execute("INSERT INTO tenants VALUES('finance')");
                stmt.execute("INSERT INTO schedules VALUES('finance.old','0 9 * * *')");
                stmt.execute("INSERT INTO fires VALUES('old-fire','finance.old')");
                try(var in=Objects.requireNonNull(getClass().getResourceAsStream("/db/upgrade-event/"+dialect+".sql"))){
                    String ddl=new String(in.readAllBytes(),StandardCharsets.UTF_8).replaceAll("(?m)^--[^\\n]*","");
                    for(String sql:ddl.split(";"))if(!sql.isBlank())stmt.execute(sql.strip());
                }
                try(var rows=stmt.executeQuery("SELECT cron,event_name FROM schedules WHERE id='finance.old'")){
                    assertTrue(rows.next());assertEquals("0 9 * * *",rows.getString(1));assertNull(rows.getString(2));
                }
                try(var rows=stmt.executeQuery("SELECT event_receipt_id FROM fires WHERE id='old-fire'")){
                    assertTrue(rows.next());assertNull(rows.getString(1));
                }
                stmt.execute("INSERT INTO schedules(id,cron,event_name) VALUES('finance.event',NULL,'FILE_RECEIVED')");
                stmt.execute("INSERT INTO event_receipts VALUES('receipt','finance','evt','FILE_RECEIVED','file',0,1,1,0)");
                stmt.execute("INSERT INTO fires(id,schedule_id,event_receipt_id) VALUES('event-fire','finance.event','receipt')");
                assertThrows(java.sql.SQLException.class,()->stmt.execute("INSERT INTO event_receipts VALUES('duplicate','finance','evt','FILE_RECEIVED','file',0,0,0,0)"));
            }
        }
    }
}
