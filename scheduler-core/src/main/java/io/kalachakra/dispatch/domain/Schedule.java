package io.kalachakra.dispatch.domain;

import io.kalachakra.dispatch.domain.calendar.BusinessCalendar;
import io.kalachakra.dispatch.domain.calendar.CalendarComposition;
import java.time.*;

public record Schedule(String id, String cron, ZoneId zone, MisfirePolicy policy,
                       int catchUpLimit, boolean paused, Instant nextFire, long version,
                       String calendarId, BusinessCalendar.Rule calendarRule, ScheduleSettings settings, CalendarComposition calendarComposition) {
    public Schedule(String id,String cron,ZoneId zone,MisfirePolicy policy,int catchUpLimit,boolean paused,Instant nextFire,long version,String calendarId,BusinessCalendar.Rule calendarRule,ScheduleSettings settings){this(id,cron,zone,policy,catchUpLimit,paused,nextFire,version,calendarId,calendarRule,settings,null);}
    public Schedule {
        if(calendarComposition!=null&&(calendarId!=null||calendarRule==null))throw new IllegalArgumentException("Use single or composed calendars, with a rule");
    }
    public Schedule(String id,String cron,ZoneId zone,MisfirePolicy policy,int catchUpLimit,boolean paused,Instant nextFire,long version,String calendarId,BusinessCalendar.Rule calendarRule){this(id,cron,zone,policy,catchUpLimit,paused,nextFire,version,calendarId,calendarRule,ScheduleSettings.defaults());}
    public Schedule(String id,String cron,ZoneId zone,MisfirePolicy policy,int catchUpLimit,boolean paused,Instant nextFire,long version){
        this(id,cron,zone,policy,catchUpLimit,paused,nextFire,version,null,null);
    }
    public enum MisfirePolicy { SKIP, FIRE_ONCE, CATCH_UP, HOLD }
}
