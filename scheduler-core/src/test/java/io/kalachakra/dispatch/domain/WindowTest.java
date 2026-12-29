package io.kalachakra.dispatch.domain;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class WindowTest {
    @Test void overnightAndBoundary(){
        var p=new ScheduleSettings(LocalTime.of(22,0),LocalTime.of(6,0));
        assertTrue(p.withinWindow(Instant.parse("2026-12-26T22:00:00Z"),ZoneOffset.UTC));
        assertTrue(p.withinWindow(Instant.parse("2026-12-27T05:59:00Z"),ZoneOffset.UTC));
        assertFalse(p.withinWindow(Instant.parse("2026-12-27T06:00:00Z"),ZoneOffset.UTC));
        assertEquals(p,ScheduleSettings.decode(p.encode()));
    }
}
