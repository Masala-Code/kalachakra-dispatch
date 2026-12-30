package io.kalachakra.dispatch.domain;
import java.time.*;

/** Immutable policy snapshot stored with the schedule CAS version. */
public record ScheduleSettings(LocalTime windowStart,LocalTime windowEnd,Overlap overlap,int concurrency,
        Trigger trigger,Instant anchor,long intervalMs,String waitingFire,long maxLatenessMs,String eventName) {
    public ScheduleSettings(LocalTime windowStart,LocalTime windowEnd,Overlap overlap,int concurrency,Trigger trigger,Instant anchor,long intervalMs,String waitingFire,long maxLatenessMs){this(windowStart,windowEnd,overlap,concurrency,trigger,anchor,intervalMs,waitingFire,maxLatenessMs,null);}
    public enum Overlap { ALLOW, WAIT, SKIP }
    public enum Trigger { CRON, ONCE, FIXED_RATE, FIXED_DELAY, EVENT }
    public static final Instant NEVER=Instant.ofEpochMilli(Long.MAX_VALUE);
    public ScheduleSettings(LocalTime start,LocalTime end){this(start,end,Overlap.ALLOW,0,Trigger.CRON,null,0,null,0);}
    public ScheduleSettings(LocalTime start,LocalTime end,Overlap overlap,int concurrency){this(start,end,overlap,concurrency,Trigger.CRON,null,0,null,0);}
    public ScheduleSettings {
        if((windowStart==null)!=(windowEnd==null)||windowStart!=null&&windowStart.equals(windowEnd))
            throw new IllegalArgumentException("Window requires two different local times; null/null means unrestricted");
        if(overlap==null||concurrency<0||concurrency>1000||overlap!=Overlap.ALLOW&&concurrency!=1)
            throw new IllegalArgumentException("WAIT/SKIP require concurrency=1; ALLOW limit 0..1000 (0 unlimited)");
        if(maxLatenessMs<0||maxLatenessMs>Duration.ofDays(365).toMillis())throw new IllegalArgumentException("Maximum lateness must be 0..365 days");
        if(trigger==null||(trigger!=Trigger.CRON&&trigger!=Trigger.EVENT)&&anchor==null||(trigger==Trigger.CRON||trigger==Trigger.EVENT)&&anchor!=null||
           (trigger==Trigger.FIXED_RATE||trigger==Trigger.FIXED_DELAY)&&(intervalMs<1000||intervalMs>Duration.ofDays(365).toMillis())||
           (trigger==Trigger.CRON||trigger==Trigger.ONCE||trigger==Trigger.EVENT)&&intervalMs!=0||waitingFire!=null&&trigger!=Trigger.FIXED_DELAY)
            throw new IllegalArgumentException("Invalid trigger or interval (1s..365d)");
        if(trigger==Trigger.EVENT)Identifiers.identifier(eventName);
        else if(eventName!=null)throw new IllegalArgumentException("Event name requires EVENT trigger");
    }
    public static ScheduleSettings defaults(){return new ScheduleSettings(null,null);}
    public ScheduleSettings window(LocalTime start,LocalTime end){return new ScheduleSettings(start,end,overlap,concurrency,trigger,anchor,intervalMs,waitingFire,maxLatenessMs,eventName);}
    public ScheduleSettings overlap(Overlap policy,int limit){return new ScheduleSettings(windowStart,windowEnd,policy,limit,trigger,anchor,intervalMs,waitingFire,maxLatenessMs,eventName);}
    public ScheduleSettings trigger(Trigger type,Instant start,long interval){return new ScheduleSettings(windowStart,windowEnd,overlap,concurrency,type,start==null?null:Instant.ofEpochMilli(start.toEpochMilli()),interval,null,maxLatenessMs);}
    public ScheduleSettings event(String name){return new ScheduleSettings(windowStart,windowEnd,overlap,concurrency,Trigger.EVENT,null,0,null,maxLatenessMs,name);}
    public ScheduleSettings waiting(String fire){return new ScheduleSettings(windowStart,windowEnd,overlap,concurrency,trigger,anchor,intervalMs,fire,maxLatenessMs,eventName);}
    public ScheduleSettings recovery(long max){return new ScheduleSettings(windowStart,windowEnd,overlap,concurrency,trigger,anchor,intervalMs,waitingFire,max,eventName);}
    public int effectiveLimit(){return concurrency==0?Integer.MAX_VALUE:concurrency;}
    public boolean withinWindow(Instant instant,ZoneId zone){
        if(windowStart==null)return true;
        var time=instant.atZone(zone).toLocalTime();
        return windowStart.isBefore(windowEnd)?!time.isBefore(windowStart)&&time.isBefore(windowEnd):
            !time.isBefore(windowStart)||time.isBefore(windowEnd);
    }
    private static String text(Object x){return x==null?"":x.toString();}
    public String encode(){return text(windowStart)+"|"+text(windowEnd)+"|"+overlap+"|"+concurrency+"|"+trigger+"|"+text(anchor)+"|"+intervalMs+"|"+text(waitingFire)+"|"+maxLatenessMs+(eventName==null?"":"|"+eventName);}
    public static ScheduleSettings decode(String value){
        if(value==null)return defaults();String[] v=value.split("\\|",-1);
        if(v.length!=2&&v.length!=4&&v.length!=8&&v.length!=9&&v.length!=10)throw new IllegalArgumentException("Unknown schedule settings format");
        var start=v[0].isEmpty()?null:LocalTime.parse(v[0]);var end=v[1].isEmpty()?null:LocalTime.parse(v[1]);
        if(v.length==2)return new ScheduleSettings(start,end);
        if(v.length==4)return new ScheduleSettings(start,end,Overlap.valueOf(v[2]),Integer.parseInt(v[3]));
        return new ScheduleSettings(start,end,Overlap.valueOf(v[2]),Integer.parseInt(v[3]),Trigger.valueOf(v[4]),v[5].isEmpty()?null:Instant.parse(v[5]),Long.parseLong(v[6]),v[7].isEmpty()?null:v[7],v.length>=9?Long.parseLong(v[8]):0,v.length==10&&!v[9].isEmpty()?v[9]:null);
    }
}
