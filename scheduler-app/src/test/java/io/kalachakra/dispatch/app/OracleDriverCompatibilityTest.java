package io.kalachakra.dispatch.app;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verify the runtime JDBC driver is discoverable without connecting to a database. */
class OracleDriverCompatibilityTest {
    @Test void oracleThinDriverIsAvailable() throws Exception {
        String url = "jdbc:oracle:thin:@//localhost:1521/test";
        var driver = DriverManager.getDriver(url);
        assertTrue(driver.acceptsURL(url));
        assertTrue(driver.getMajorVersion() >= 23);
    }
}
