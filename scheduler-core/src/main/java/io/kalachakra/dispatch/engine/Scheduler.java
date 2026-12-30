package io.kalachakra.dispatch.engine;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.cron.CronEngine;
import io.kalachakra.dispatch.domain.Fire;
import io.kalachakra.dispatch.domain.MisfireAudit;
import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.domain.ScheduleSettings;
import io.kalachakra.dispatch.domain.calendar.BusinessCalendar;
import io.kalachakra.dispatch.domain.calendar.CalendarComposition;
import io.kalachakra.dispatch.domain.calendar.CompositeBusinessCalendar;
import io.kalachakra.dispatch.domain.calendar.SingleBusinessCalendar;
import io.kalachakra.dispatch.repository.ScheduleRepository;
import java.time.*;
import java.util.*;

public final class Scheduler {
    private static final Logger LOG=LoggerFactory.getLogger(Scheduler.class);
    private final ScheduleRepository db;
    private final CronEngine cron=new CronEngine();
    private final Duration grace;
    public Scheduler(ScheduleRepository db,Duration grace){
        this.db=Objects.requireNonNull(db);this.grace=Objects.requireNonNull(grace);
        if(grace.isNegative())throw new IllegalArgumentException("Negative misfire grace");
    }
    public Schedule create(String id,String expression,ZoneId zone,Schedule.MisfirePolicy policy,int limit) {
        var schedule=prepare(id,expression,zone,policy,limit,false);
        db.insert(schedule);LOG.info("schedule_created scheduleId={} nextFire={}",id,schedule.nextFire());return schedule;
    }
    /** Build a validated schedule without writing; persistence may insert it with job metadata in one transaction. */
    public Schedule prepare(String id,String expression,ZoneId zone,Schedule.MisfirePolicy policy,int limit,boolean paused){
        if(id==null||!id.matches("[A-Za-z0-9_.-]{1,128}")||limit<1||limit>1000)throw new IllegalArgumentException("Invalid ID or catch-up limit (1..1000)");
        Objects.requireNonNull(zone);Objects.requireNonNull(policy);
        String normalized=cron.validate(expression);
        return new Schedule(id,normalized,zone,policy,limit,paused,cron.next(normalized,zone,db.now()),0);
    }
    /** Prepare an event-only schedule, with no time-based occurrence. */
    public Schedule prepareEvent(String id,String eventName,ZoneId zone,boolean paused){
        if(id==null||!id.matches("[A-Za-z0-9_.-]{1,128}"))throw new IllegalArgumentException("Invalid schedule ID");
        return new Schedule(id,null,Objects.requireNonNull(zone),Schedule.MisfirePolicy.SKIP,1,paused,
            ScheduleSettings.NEVER,0,null,null,ScheduleSettings.defaults().event(eventName));
    }
    /** Evaluate one received event using the existing calendar and schedule CAS. */
    public Optional<Fire> triggerEvent(Schedule x,String receiptId,Instant receivedAt){
        if(x.settings().trigger()!=ScheduleSettings.Trigger.EVENT)throw new ConcurrentModificationException("Event trigger changed");
        if(x.paused())return Optional.empty();
        var calendar=resolveCalendar(x);
        if(calendar!=null&&!calendar.allows(receivedAt.atZone(x.zone()).toLocalDate(),x.calendarRule()))return Optional.empty();
        var event=new Fire(UUID.randomUUID().toString(),x.id(),receivedAt,receivedAt,Fire.Kind.EVENT,Objects.requireNonNull(receiptId));
        checkedChange(x,advance(x,false,ScheduleSettings.NEVER),List.of(event));
        return Optional.of(event);
    }
    private Schedule get(String id){return db.get(id).orElseThrow(()->new NoSuchElementException(id));}
    private Schedule advance(Schedule x,boolean paused,Instant next){
        return new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),paused,next,x.version()+1,x.calendarId(),x.calendarRule(),x.settings(),x.calendarComposition());
    }
    private void checkedChange(Schedule x,Schedule next,List<Fire> events){
        if(!db.change(x,next,events))throw new ConcurrentModificationException("Schedule changed; retry: "+x.id());
    }
    /** Replaces the recurring schedule; existing fire history remains untouched. */
    public Schedule update(String id,String expression,ZoneId zone,Schedule.MisfirePolicy policy,int limit){
        if(limit<1||limit>1000)throw new IllegalArgumentException("Catch-up limit must be 1..1000");
        Objects.requireNonNull(zone);Objects.requireNonNull(policy);
        var x=get(id);if(x.settings().waitingFire()!=null)throw new IllegalArgumentException("Fixed-delay execution pending");var normalized=cron.validate(expression);
        var replacement=new Schedule(id,normalized,zone,policy,limit,x.paused(),
            cron.next(normalized,zone,db.now()),x.version()+1,x.calendarId(),x.calendarRule(),x.settings().trigger(ScheduleSettings.Trigger.CRON,null,0),x.calendarComposition());
        replacement=advanceWithVersion(replacement,next(replacement,db.now()));
        checkedChange(x,replacement,List.of());LOG.info("schedule_updated scheduleId={} version={} nextFire={}",id,replacement.version(),replacement.nextFire());return replacement;
    }
    public void pause(String id){
        var x=get(id);if(!x.paused()){checkedChange(x,advance(x,true,x.nextFire()),List.of());LOG.info("schedule_paused scheduleId={}",id);}
    }
    /** Resume skips occurrences during the pause. */
    public void resume(String id){
        var x=get(id);if(x.paused()){var changed=advance(x,false,x.nextFire().equals(ScheduleSettings.NEVER)?x.nextFire():next(x,db.now()));checkedChange(x,changed,List.of());LOG.info("schedule_resumed scheduleId={} nextFire={}",id,changed.nextFire());}
    }
    /** Manual runs are allowed while paused and never affect the recurring next fire. */
    public Fire trigger(String id){
        var x=get(id);var now=db.now();var event=fire(x,now,now,Fire.Kind.MANUAL);
        checkedChange(x,advance(x,x.paused(),x.nextFire()),List.of(event));LOG.info("manual_trigger_committed scheduleId={} executionId={}",id,event.id());return event;
    }
    public int tick(int limit){return tickAt(db.now(),limit);}
    // Package scoped for reproducible integration tests.
    int tickAt(Instant now,int limit){
        if(limit<1||limit>10000)throw new IllegalArgumentException("Batch limit must be 1..10000");
        int count=0;
        for(var x:db.due(now,limit)){
            var events=new ArrayList<Fire>();var audit=new ArrayList<MisfireAudit>();
            Instant cursor=x.nextFire();
            boolean tooLate=x.settings().maxLatenessMs()>0&&cursor.plusMillis(x.settings().maxLatenessMs()).isBefore(now);
            if(tooLate){
                var cutoff=now.minusMillis(x.settings().maxLatenessMs());
                audit.add(audit(x,cursor,cutoff.minusMillis(1),now,MisfireAudit.Action.TOO_LATE,null));
                cursor=x.settings().trigger()==ScheduleSettings.Trigger.FIXED_DELAY?next(x,now):next(x,cutoff.minusMillis(1));
            }
            boolean missed=!cursor.isAfter(now)&&cursor.plus(grace).isBefore(now);
            if(cursor.isAfter(now)){
                // Nothing eligible remains in this recovery interval.
            }else if(!missed){
                events.add(fire(x,cursor,now,Fire.Kind.SCHEDULED));cursor=next(x,cursor);
            }else switch(x.policy()){
                case SKIP -> {audit.add(audit(x,cursor,now,now,MisfireAudit.Action.SKIPPED,null));cursor=next(x,now);}
                case FIRE_ONCE -> {
                    var event=fire(x,cursor,now,Fire.Kind.MISFIRE);events.add(event);
                    audit.add(audit(x,cursor,cursor,now,MisfireAudit.Action.FIRED_LATE,event.id()));
                    var omitted=next(x,cursor);
                    if(x.settings().trigger()!=ScheduleSettings.Trigger.FIXED_DELAY&&!omitted.isAfter(now))audit.add(audit(x,omitted,now,now,MisfireAudit.Action.COALESCED,null));
                    cursor=next(x,now);
                }
                case CATCH_UP, HOLD -> {
                    while(!cursor.isAfter(now)&&events.size()<(x.settings().trigger()==ScheduleSettings.Trigger.FIXED_DELAY?1:x.catchUpLimit())){
                        boolean held=x.policy()==Schedule.MisfirePolicy.HOLD;
                        var event=fire(x,cursor,now,held?Fire.Kind.HELD:Fire.Kind.MISFIRE);events.add(event);
                        audit.add(audit(x,cursor,cursor,now,held?MisfireAudit.Action.HELD:MisfireAudit.Action.FIRED_LATE,event.id()));cursor=next(x,cursor);
                    }
                    // Bound recovery after prolonged downtime; skip remaining overdue slots.
                    if(!cursor.isAfter(now)){
                        if(x.settings().trigger()!=ScheduleSettings.Trigger.FIXED_DELAY)audit.add(audit(x,cursor,now,now,MisfireAudit.Action.CATCH_UP_LIMIT,null));
                        cursor=next(x,now);
                    }
                }
            }
            var changed=advance(x,false,cursor);
            if(x.settings().trigger()==ScheduleSettings.Trigger.FIXED_DELAY&&!events.isEmpty()){
                // A fixed-delay trigger has only one outstanding recurring occurrence.
                var event=events.getFirst();events= new ArrayList<>(List.of(event));
                changed=withSettings(changed,x.settings().waiting(event.id()),ScheduleSettings.NEVER);
            }
            if(db.change(x,changed,events,audit)){
                count+=events.size();
                if(!audit.isEmpty())LOG.info("misfire_recovery_committed scheduleId={} policy={} fires={} auditActions={} nextFire={}",
                    x.id(),x.policy(),events.size(),audit.stream().map(MisfireAudit::action).distinct().toList(),changed.nextFire());
                if(LOG.isDebugEnabled())for(var event:events)LOG.debug("fire_committed scheduleId={} executionId={} kind={} scheduledAt={}",x.id(),event.id(),event.kind(),event.scheduledAt());
            }else LOG.debug("schedule_contention scheduleId={} version={}",x.id(),x.version());
        }
        return count;
    }
    public Schedule assignCalendar(String id,String calendarId,BusinessCalendar.Rule rule){
        if((calendarId==null)!=(rule==null))throw new IllegalArgumentException("Calendar and rule must both be supplied or cleared");
        var x=get(id);
        var changed=new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),x.nextFire(),x.version()+1,calendarId,rule,x.settings());
        if(calendarId!=null)db.calendar(calendarId).orElseThrow(()->new NoSuchElementException(calendarId));
        validateAdjustment(changed);
        boolean preserve=x.nextFire().equals(ScheduleSettings.NEVER)&&(x.settings().waitingFire()!=null||x.settings().trigger()==ScheduleSettings.Trigger.ONCE);
        changed=advanceWithVersion(changed,preserve?x.nextFire():next(changed,db.now()));
        checkedChange(x,changed,List.of());LOG.info("calendar_assignment_changed scheduleId={} assigned={} version={}",id,calendarId!=null,changed.version());return changed;
    }
    public Schedule assignCalendars(String id,CalendarComposition composition,BusinessCalendar.Rule rule){
        if(composition==null){if(rule!=null)throw new IllegalArgumentException("Clear rule with composition");return assignCalendar(id,null,null);}
        if(rule==null)throw new IllegalArgumentException("Calendar rule required");
        var x=get(id);
        var changed=new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),x.nextFire(),x.version()+1,null,rule,x.settings(),composition);
        var calendar=resolveCalendar(changed);validateAdjustment(changed);
        boolean preserve=x.nextFire().equals(ScheduleSettings.NEVER)&&(x.settings().waitingFire()!=null||x.settings().trigger()==ScheduleSettings.Trigger.ONCE);
        changed=advanceWithVersion(changed,preserve?x.nextFire():next(changed,db.now(),calendar));
        checkedChange(x,changed,List.of());LOG.info("calendar_composition_changed scheduleId={} included={} excluded={} version={}",id,composition.include().size(),composition.exclude().size(),changed.version());return changed;
    }
    public Schedule setWindow(String id,LocalTime start,LocalTime end){
        var x=get(id);var changed=new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),x.nextFire(),x.version()+1,x.calendarId(),x.calendarRule(),x.settings().window(start,end),x.calendarComposition());
        changed=advanceWithVersion(changed,x.nextFire().equals(ScheduleSettings.NEVER)&&(x.settings().waitingFire()!=null||x.settings().trigger()==ScheduleSettings.Trigger.ONCE)?x.nextFire():next(changed,db.now()));
        checkedChange(x,changed,List.of());LOG.info("execution_window_changed scheduleId={} start={} end={}",id,start,end);return changed;
    }
    public Schedule setOverlap(String id,ScheduleSettings.Overlap policy,int limit){
        var x=get(id);var changed=new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),x.nextFire(),x.version()+1,x.calendarId(),x.calendarRule(),x.settings().overlap(policy,limit),x.calendarComposition());
        checkedChange(x,changed,List.of());LOG.info("overlap_policy_changed scheduleId={} policy={} limit={}",id,policy,limit);return changed;
    }
    public Schedule setRecovery(String id,Schedule.MisfirePolicy policy,int catchUpLimit,long maxLatenessMs){
        if(policy==null||catchUpLimit<1||catchUpLimit>1000)throw new IllegalArgumentException("Invalid recovery policy/limit");
        var x=get(id);if(x.settings().trigger()==ScheduleSettings.Trigger.EVENT)throw new IllegalArgumentException("EVENT has no misfire policy");var changed=new Schedule(x.id(),x.cron(),x.zone(),policy,catchUpLimit,x.paused(),x.nextFire(),x.version()+1,x.calendarId(),x.calendarRule(),x.settings().recovery(maxLatenessMs),x.calendarComposition());
        checkedChange(x,changed,List.of());LOG.info("recovery_policy_changed scheduleId={} policy={} catchUpLimit={} maxLatenessMs={}",id,policy,catchUpLimit,maxLatenessMs);return changed;
    }
    private Schedule withSettings(Schedule x,ScheduleSettings settings,Instant next){
        return new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),next,x.version(),x.calendarId(),x.calendarRule(),settings,x.calendarComposition());
    }
    public Schedule setTrigger(String id,ScheduleSettings.Trigger type,Instant start,long intervalMs){
        return setTrigger(id,type,start,intervalMs,null);
    }
    public Schedule setTrigger(String id,ScheduleSettings.Trigger type,Instant start,long intervalMs,String eventName){
        var x=get(id);
        if(x.settings().waitingFire()!=null)throw new IllegalArgumentException("Cannot replace trigger while fixed delay execution is pending");
        if(type==ScheduleSettings.Trigger.EVENT){
            if(start!=null||intervalMs!=0)throw new IllegalArgumentException("EVENT has no time or interval");
            var event=new Schedule(x.id(),null,x.zone(),Schedule.MisfirePolicy.SKIP,1,x.paused(),ScheduleSettings.NEVER,x.version()+1,
                x.calendarId(),x.calendarRule(),x.settings().event(eventName).recovery(0),x.calendarComposition());
            validateAdjustment(event);checkedChange(x,event,List.of());
            LOG.info("event_trigger_configured scheduleId={} eventName={}",id,eventName);return event;
        }
        if(eventName!=null||type==null)throw new IllegalArgumentException("Invalid trigger");
        if(type==ScheduleSettings.Trigger.CRON&&x.cron()==null)throw new IllegalArgumentException("Supply cron through schedule replacement");
        var changed=withSettings(advance(x,x.paused(),x.nextFire()),x.settings().trigger(type,start,intervalMs),x.nextFire());
        Instant first=type==ScheduleSettings.Trigger.CRON?next(changed,db.now()):next(changed,start.minusMillis(1));
        if(first.equals(ScheduleSettings.NEVER))throw new IllegalArgumentException("Trigger has no eligible first occurrence");
        changed=advanceWithVersion(changed,first);checkedChange(x,changed,List.of());LOG.info("trigger_type_changed scheduleId={} trigger={} nextFire={}",id,type,first);return changed;
    }
    public boolean completeFixedDelay(String id,String fireId,Instant completed){
        var x=get(id);
        if(!Objects.equals(x.settings().waitingFire(),fireId)||fireId==null)return false;
        var changed=withSettings(advance(x,x.paused(),x.nextFire()),x.settings().waiting(null),x.nextFire());
        changed=advanceWithVersion(changed,next(changed,completed));boolean applied=db.change(x,changed,List.of());if(applied)LOG.debug("fixed_delay_reconciled scheduleId={} executionId={} nextFire={}",id,fireId,changed.nextFire());return applied;
    }
    private Instant candidate(Schedule x,Instant after){
        var p=x.settings();return switch(p.trigger()){
            case EVENT -> ScheduleSettings.NEVER;
            case CRON -> cron.next(x.cron(),x.zone(),after);
            case ONCE -> p.anchor().isAfter(after)?p.anchor():ScheduleSettings.NEVER;
            case FIXED_RATE -> {
                if(p.anchor().isAfter(after))yield p.anchor();
                long periods=Math.floorDiv(Math.subtractExact(after.toEpochMilli(),p.anchor().toEpochMilli()),p.intervalMs())+1;
                yield p.anchor().plusMillis(Math.multiplyExact(periods,p.intervalMs()));
            }
            case FIXED_DELAY -> p.anchor().isAfter(after)?p.anchor():after.plusMillis(p.intervalMs());
        };
    }
    private Schedule advanceWithVersion(Schedule x,Instant next){
        return new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),next,x.version(),x.calendarId(),x.calendarRule(),x.settings(),x.calendarComposition());
    }
    private BusinessCalendar resolveCalendar(Schedule x){
        var composition=x.calendarComposition();
        if(composition==null)return x.calendarId()==null?null:db.calendar(x.calendarId()).orElseThrow(()->new NoSuchElementException(x.calendarId()));
        var include=new ArrayList<SingleBusinessCalendar>();var exclude=new ArrayList<SingleBusinessCalendar>();
        for(var id:composition.include())include.add(db.calendar(id).orElseThrow(()->new NoSuchElementException(id)));
        for(var id:composition.exclude())exclude.add(db.calendar(id).orElseThrow(()->new NoSuchElementException(id)));
        return new CompositeBusinessCalendar(composition.mode(),include,exclude,x.calendarRule());
    }
    private Instant next(Schedule x,Instant after){return next(x,after,resolveCalendar(x));}
    private Instant next(Schedule x,Instant after,BusinessCalendar calendar){
        validateAdjustment(x);
        if(x.settings().trigger()==ScheduleSettings.Trigger.EVENT)return ScheduleSettings.NEVER;
        if(calendar!=null&&calendar.expiredOn(after.atZone(x.zone()).toLocalDate()))return ScheduleSettings.NEVER;
        if(calendar!=null&&(x.calendarRule()==BusinessCalendar.Rule.PRECEDING_BUSINESS_DAY||x.calendarRule()==BusinessCalendar.Rule.FOLLOWING_BUSINESS_DAY))
            return adjustedNext(x,calendar,after);
        Instant cursor=after;
        if(calendar!=null&&calendar.validFrom()!=null){
            var start=calendar.validFrom().atStartOfDay(x.zone()).toInstant().minusMillis(1);
            if(cursor.isBefore(start))cursor=start;
        }
        for(int attempts=0;attempts<36600;attempts++){
            var candidate=candidate(x,cursor);
            if(candidate.equals(ScheduleSettings.NEVER))return candidate;
            var date=candidate.atZone(x.zone()).toLocalDate();
            if(calendar!=null&&calendar.expiredOn(date))return ScheduleSettings.NEVER;
            if(candidate.isAfter(after.atZone(x.zone()).plusYears(10).toInstant())){if(x.calendarComposition()!=null)return ScheduleSettings.NEVER;throw new IllegalArgumentException("No eligible occurrence within 10 years");}
            if(calendar!=null&&!calendar.allows(date,x.calendarRule())){
                cursor=date.plusDays(1).atStartOfDay(x.zone()).toInstant().minusMillis(1);continue;
            }
            if(x.settings().withinWindow(candidate,x.zone()))return candidate;
            // Skip to the next window opening (never before the candidate).
            var local=candidate.atZone(x.zone());
            var start=x.settings().windowStart();
            var nextStart=local.toLocalTime().isBefore(start)?date.atTime(start):date.plusDays(1).atTime(start);
            var jump=nextStart.atZone(x.zone()).toInstant().minusMillis(1);
            cursor=jump.isAfter(candidate)?jump:candidate;
        }
        if(x.calendarComposition()!=null)return ScheduleSettings.NEVER;
        throw new IllegalArgumentException("No calendar-eligible occurrence in search horizon");
    }
    private void validateAdjustment(Schedule x){
        if(x.calendarRule()==BusinessCalendar.Rule.PRECEDING_BUSINESS_DAY||x.calendarRule()==BusinessCalendar.Rule.FOLLOWING_BUSINESS_DAY){
            if(x.settings().trigger()!=ScheduleSettings.Trigger.CRON||x.cron()==null)throw new IllegalArgumentException("Business-day adjustment requires cron");
            var fields=x.cron().split(" ");
            if(!fields[0].matches("[0-9]+")||!fields[1].matches("[0-9]+"))
                throw new IllegalArgumentException("Business-day adjustment requires cron with a single daily hour and minute");
        }
    }
    private Instant adjustedNext(Schedule x,BusinessCalendar calendar,Instant after){
        boolean forward=x.calendarRule()==BusinessCalendar.Rule.FOLLOWING_BUSINESS_DAY;
        var localAfter=after.atZone(x.zone()).toLocalDateTime();
        var wall=localAfter.toLocalDate().minusDays(forward?32:1).atStartOfDay().toInstant(ZoneOffset.UTC).minusMillis(1);
        if(calendar.validFrom()!=null){
            var begin=calendar.validFrom().atStartOfDay().toInstant(ZoneOffset.UTC).minusMillis(1);
            if(wall.isBefore(begin))wall=begin;
        }
        Instant best=ScheduleSettings.NEVER;
        for(int n=0;n<4000;n++){
            var raw=cron.next(x.cron(),ZoneOffset.UTC,wall);
            var local=raw.atOffset(ZoneOffset.UTC).toLocalDateTime();
            var rawDate=local.toLocalDate();
            if(calendar.expiredOn(rawDate)||rawDate.isAfter(localAfter.toLocalDate().plusYears(10)))return best;
            if(!best.equals(ScheduleSettings.NEVER)&&rawDate.minusDays(forward?0:31).isAfter(best.atZone(x.zone()).toLocalDate()))return best;
            wall=raw;
            var shifted=calendar.adjustedDate(rawDate,x.calendarRule());
            if(shifted.isEmpty())continue;
            var shiftedWall=shifted.get().atTime(local.toLocalTime());
            var offsets=x.zone().getRules().getValidOffsets(shiftedWall);
            if(offsets.isEmpty())continue;
            var instant=shiftedWall.toInstant(offsets.getFirst());
            if(instant.isAfter(after)&&instant.isBefore(best)&&x.settings().withinWindow(instant,x.zone()))best=instant;
        }
        return best;
    }
    /** Read-only next occurrence prediction used by calendar impact preview. */
    public Instant previewCalendar(String scheduleId,String calendarId,BusinessCalendar.Rule rule,Instant after){
        var x=get(scheduleId);
        var candidate=new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),x.nextFire(),x.version(),calendarId,rule,x.settings());
        if(x.settings().waitingFire()!=null)return ScheduleSettings.NEVER;
        return next(candidate,after);
    }
    public Instant previewCalendarReplacement(Schedule x,String oldId,String newId,Instant after){
        if(x.settings().waitingFire()!=null)return ScheduleSettings.NEVER;
        var composition=x.calendarComposition()==null?null:x.calendarComposition().replace(oldId,newId);
        var candidate=new Schedule(x.id(),x.cron(),x.zone(),x.policy(),x.catchUpLimit(),x.paused(),x.nextFire(),x.version(),
            composition==null?newId:null,x.calendarRule(),x.settings(),composition);
        return next(candidate,after);
    }
    public record ForecastOccurrence(String scheduleId,long scheduleVersion,Instant scheduledAt,String localTime,String zone){}
    public record ForecastNote(String scheduleId,long scheduleVersion,String status){}
    public record Forecast(Instant asOf,Instant from,Instant to,List<ForecastOccurrence> occurrences,List<ForecastNote> notes,
                           boolean truncated,Map<String,Integer> hourlyUtcCounts){}
    private record ForecastCursor(Schedule schedule,BusinessCalendar calendar,Instant time){}
    /** Future occurrences only, [from,to), actual persisted next fire as lower bound; no mutations. */
    public Forecast forecast(List<Schedule> schedules,Instant from,Instant to,int limit){
        var now=db.now();
        if(from==null)from=now;
        if(to==null||!to.isAfter(from)||!to.isAfter(now)||Duration.between(from,to).compareTo(Duration.ofDays(366))>0
            ||limit<1||limit>10000||schedules.size()>1000)throw new IllegalArgumentException("Forecast requires future end, range <=366 days, limit 1..10000, <=1000 jobs");
        if(from.isBefore(now))from=now;
        var notes=new ArrayList<ForecastNote>();var results=new ArrayList<ForecastOccurrence>();var hourly=new TreeMap<String,Integer>();
        var queue=new PriorityQueue<ForecastCursor>(Comparator.comparing(ForecastCursor::time).thenComparing(c->c.schedule().id()));
        for(var x:schedules){
            var type=x.settings().trigger();
            if(x.paused()){notes.add(new ForecastNote(x.id(),x.version(),"PAUSED"));continue;}
            if(type==ScheduleSettings.Trigger.EVENT){notes.add(new ForecastNote(x.id(),x.version(),"WAITING_FOR_EVENT"));continue;}
            if(x.settings().waitingFire()!=null){notes.add(new ForecastNote(x.id(),x.version(),"WAITING_FOR_COMPLETION"));continue;}
            if(x.nextFire().equals(ScheduleSettings.NEVER)){notes.add(new ForecastNote(x.id(),x.version(),"NO_PENDING_OCCURRENCE"));continue;}
            if(type==ScheduleSettings.Trigger.FIXED_DELAY)notes.add(new ForecastNote(x.id(),x.version(),"FIXED_DELAY_NEXT_ONLY"));
            try{
                var calendar=resolveCalendar(x);
                var first=x.nextFire();
                if(first.isBefore(from)){
                    if(type==ScheduleSettings.Trigger.ONCE||type==ScheduleSettings.Trigger.FIXED_DELAY)continue;
                    first=next(x,from.minusNanos(1),calendar);
                }
                if(first.isBefore(to))queue.add(new ForecastCursor(x,calendar,first));
            }catch(IllegalArgumentException ex){notes.add(new ForecastNote(x.id(),x.version(),"NO_ELIGIBLE_WITHIN_SEARCH_HORIZON"));}
        }
        while(!queue.isEmpty()&&results.size()<limit){
            var item=queue.remove();var x=item.schedule();var at=item.time();
            results.add(new ForecastOccurrence(x.id(),x.version(),at,at.atZone(x.zone()).toLocalDateTime().toString(),x.zone().getId()));
            hourly.merge(at.truncatedTo(java.time.temporal.ChronoUnit.HOURS).toString(),1,Integer::sum);
            if(x.settings().trigger()==ScheduleSettings.Trigger.ONCE||x.settings().trigger()==ScheduleSettings.Trigger.FIXED_DELAY)continue;
            try{
                var next=next(x,at,item.calendar());
                if(next.isBefore(to))queue.add(new ForecastCursor(x,item.calendar(),next));
            }catch(IllegalArgumentException ex){notes.add(new ForecastNote(x.id(),x.version(),"NO_ELIGIBLE_WITHIN_SEARCH_HORIZON"));}
        }
        LOG.debug("forecast_completed schedules={} occurrences={} notes={} truncated={}",schedules.size(),results.size(),notes.size(),!queue.isEmpty());return new Forecast(now,from,to,List.copyOf(results),List.copyOf(notes),!queue.isEmpty(),Collections.unmodifiableMap(hourly));
    }
    private MisfireAudit audit(Schedule x,Instant from,Instant through,Instant now,MisfireAudit.Action action,String fire){
        return new MisfireAudit(UUID.randomUUID().toString(),x.id(),from,through,now,action,fire);
    }
    private Fire fire(Schedule x,Instant scheduled,Instant now,Fire.Kind kind){
        return new Fire(UUID.randomUUID().toString(),x.id(),scheduled,now,kind);
    }
}
