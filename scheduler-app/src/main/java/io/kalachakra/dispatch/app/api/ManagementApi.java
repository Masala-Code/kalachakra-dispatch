package io.kalachakra.dispatch.app.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.domain.Fire;
import io.kalachakra.dispatch.domain.DependencyPolicy;
import io.kalachakra.dispatch.persistence.DependencyStore;
import io.kalachakra.dispatch.domain.DeadlinePolicy;
import io.kalachakra.dispatch.persistence.DeadlineStore;
import io.kalachakra.dispatch.domain.DispatchType;
import io.kalachakra.dispatch.domain.HttpDispatch;
import io.kalachakra.dispatch.domain.MisfireAudit;
import io.kalachakra.dispatch.domain.Schedule;
import io.kalachakra.dispatch.domain.ScheduleSettings;
import io.kalachakra.dispatch.domain.calendar.BusinessCalendar;
import io.kalachakra.dispatch.domain.calendar.CalendarComposition;
import io.kalachakra.dispatch.domain.calendar.SingleBusinessCalendar;
import io.kalachakra.dispatch.engine.Scheduler;

import io.kalachakra.dispatch.persistence.PlatformStore;

import java.time.*;
import java.util.*;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.TransactionException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants")
public class ManagementApi {
    private static final Logger LOG=LoggerFactory.getLogger(ManagementApi.class);
    private final PlatformStore db;
    public ManagementApi(PlatformStore db){this.db=db;}
    record TenantRequest(String id){}
    record GroupRequest(String id){}
    record JobRequest(String id,String groupId,String handler,String payload,int maxAttempts,String cron,String zone,Schedule.MisfirePolicy policy,Integer catchUpLimit,Boolean startPaused,DispatchType dispatchType,HttpDispatchRequest http,ScheduleSettings.Trigger triggerType,String eventName,DeadlinePolicy deadline){}
    record HttpDispatchRequest(String url,String method,Integer timeoutSeconds,String authenticationRef,
                               Boolean idempotent,Integer callbackTimeoutSeconds){
        HttpDispatch domain(){
            return new HttpDispatch(url,method,timeoutSeconds==null?30:timeoutSeconds,authenticationRef,
                Boolean.TRUE.equals(idempotent),callbackTimeoutSeconds==null?0:callbackTimeoutSeconds);
        }
    }
    record ScheduleRequest(String cron,String zone,Schedule.MisfirePolicy policy,int catchUpLimit){}
    record CalendarRequest(String id,Set<DayOfWeek> workingDays,Set<LocalDate> holidays,Set<LocalDate> workingOverrides,int fiscalYearStartMonth){}
    record CalendarAssignment(String id,BusinessCalendar.Rule rule){}
    @PostMapping("/{tenant}/calendars") @ResponseStatus(HttpStatus.CREATED)
    public SingleBusinessCalendar calendar(@PathVariable("tenant") String tenant,@RequestBody CalendarRequest req){
        db.requireTenant(tenant);
        var c=new SingleBusinessCalendar(PlatformStore.scheduleId(tenant,req.id()),req.workingDays(),req.holidays()==null?Set.of():req.holidays(),req.workingOverrides()==null?Set.of():req.workingOverrides(),req.fiscalYearStartMonth()==0?1:req.fiscalYearStartMonth());
        db.schedules.createCalendar(c);return c;
    }
    @GetMapping("/{tenant}/calendars/{calendar}")
    public SingleBusinessCalendar calendar(@PathVariable("tenant") String tenant,@PathVariable("calendar") String calendar){
        return db.schedules.calendar(PlatformStore.scheduleId(tenant,calendar)).orElseThrow(NoSuchElementException::new);
    }
    @PutMapping("/{tenant}/jobs/{job}/calendar")
    public Schedule assign(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody CalendarAssignment req){
        return db.scheduler.assignCalendar(PlatformStore.scheduleId(tenant,job),req.id()==null?null:PlatformStore.scheduleId(tenant,req.id()),req.rule());
    }
    record CalendarSetRequest(CalendarComposition.Mode mode,List<String> include,List<String> exclude,BusinessCalendar.Rule rule){}
    @PutMapping("/{tenant}/jobs/{job}/calendars")
    public Schedule assignCalendars(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody CalendarSetRequest req){
        db.requireTenant(tenant);
        var id=PlatformStore.scheduleId(tenant,job);
        if(req.mode()==null&&(req.include()==null||req.include().isEmpty())&&(req.exclude()==null||req.exclude().isEmpty())&&req.rule()==null)
            return db.scheduler.assignCalendars(id,null,null);
        var inc=Objects.requireNonNull(req.include(),"Included calendars required").stream().map(c->PlatformStore.scheduleId(tenant,c)).toList();
        var exc=req.exclude()==null?List.<String>of():req.exclude().stream().map(c->PlatformStore.scheduleId(tenant,c)).toList();
        return db.scheduler.assignCalendars(id,new CalendarComposition(req.mode(),inc,exc),req.rule());
    }
    @GetMapping("/{tenant}/jobs/{job}/forecast")
    public Scheduler.Forecast forecastJob(@PathVariable("tenant") String tenant,@PathVariable("job") String job,
            @RequestParam(name="from",required=false) Instant from,@RequestParam("to") Instant to,
            @RequestParam(name="limit",defaultValue="1000") int limit){
        db.requireTenant(tenant);
        return db.scheduler.forecast(List.of(db.schedules.get(PlatformStore.scheduleId(tenant,job)).orElseThrow(NoSuchElementException::new)),from,to,limit);
    }
    @GetMapping("/{tenant}/forecast")
    public Scheduler.Forecast forecastTenant(@PathVariable("tenant") String tenant,@RequestParam(name="from",required=false) Instant from,
            @RequestParam("to") Instant to,@RequestParam(name="limit",defaultValue="1000") int limit){
        db.requireTenant(tenant);return db.scheduler.forecast(db.jobs(tenant,1001),from,to,limit);
    }
    record WindowRequest(LocalTime start,LocalTime end){}
    @PutMapping("/{tenant}/jobs/{job}/window")
    public Schedule window(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody WindowRequest req){
        return db.scheduler.setWindow(PlatformStore.scheduleId(tenant,job),req.start(),req.end());
    }
    record OverlapRequest(ScheduleSettings.Overlap policy,int concurrency){}
    @PutMapping("/{tenant}/jobs/{job}/overlap")
    public Schedule overlap(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody OverlapRequest req){
        return db.scheduler.setOverlap(PlatformStore.scheduleId(tenant,job),req.policy(),req.concurrency());
    }
    record TriggerRequest(ScheduleSettings.Trigger type,Instant start,Long intervalMs,String eventName){}
    @PutMapping("/{tenant}/jobs/{job}/trigger-type")
    public Schedule triggerType(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody TriggerRequest req){
        return db.scheduler.setTrigger(PlatformStore.scheduleId(tenant,job),req.type(),req.start(),req.intervalMs()==null?0:req.intervalMs(),req.eventName());
    }
    @GetMapping("/{tenant}/jobs/{job}/misfires")
    public List<MisfireAudit> misfires(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestParam(name="limit",defaultValue="100") int limit){
        return db.schedules.audit(PlatformStore.scheduleId(tenant,job),limit);
    }
    record RecoveryRequest(Schedule.MisfirePolicy policy,int catchUpLimit,long maxLatenessMs){}
    @PutMapping("/{tenant}/jobs/{job}/recovery")
    public Schedule recovery(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody RecoveryRequest req){
        return db.scheduler.setRecovery(PlatformStore.scheduleId(tenant,job),req.policy(),req.catchUpLimit(),req.maxLatenessMs());
    }
    @PostMapping("/{tenant}/jobs/{job}/executions/{execution}/release") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void release(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@PathVariable("execution") String execution){
        if(!db.resolveHeld(tenant,job,execution,true))throw new ConcurrentModificationException("Not held or already resolved");
    }
    @PostMapping("/{tenant}/jobs/{job}/executions/{execution}/drop") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void drop(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@PathVariable("execution") String execution){
        if(!db.resolveHeld(tenant,job,execution,false))throw new ConcurrentModificationException("Not held or already resolved");
    }
    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    public Map<String,String> tenant(@RequestBody TenantRequest req){
        db.createTenant(req.id());return Map.of("id",req.id());
    }
    @PostMapping("/{tenant}/groups") @ResponseStatus(HttpStatus.CREATED)
    public PlatformStore.Group group(@PathVariable("tenant") String tenant,@RequestBody GroupRequest req){return db.createGroup(tenant,req.id());}
    @GetMapping("/{tenant}/groups")
    public List<PlatformStore.Group> groups(@PathVariable("tenant") String tenant){return db.groups(tenant);}
    @PostMapping("/{tenant}/jobs") @ResponseStatus(HttpStatus.CREATED)
    public Schedule job(@PathVariable("tenant") String tenant,@RequestBody JobRequest req){
        boolean event=req.triggerType()==ScheduleSettings.Trigger.EVENT;
        if(event){
            PlatformStore.identifier(req.eventName());
            if(req.cron()!=null)throw new IllegalArgumentException("EVENT does not accept cron");
            if(req.policy()!=null&&req.policy()!=Schedule.MisfirePolicy.SKIP||req.catchUpLimit()!=null&&req.catchUpLimit()!=1)
                throw new IllegalArgumentException("EVENT does not support misfire recovery");
        }else if(req.eventName()!=null||req.triggerType()!=null&&req.triggerType()!=ScheduleSettings.Trigger.CRON)
            throw new IllegalArgumentException("Create CRON or EVENT; use trigger-type to replace time trigger");
        return db.createJob(new PlatformStore.Job(tenant,req.id(),req.groupId(),req.handler(),req.payload(),req.maxAttempts(),req.dispatchType(),req.http()==null?null:req.http().domain(),req.deadline()),
            req.cron(),ZoneId.of(req.zone()),event?Schedule.MisfirePolicy.SKIP:req.policy(),event?1:Objects.requireNonNull(req.catchUpLimit()),Boolean.TRUE.equals(req.startPaused()),req.eventName());
    }
    @GetMapping("/{tenant}/jobs")
    public List<Schedule> jobs(@PathVariable("tenant") String tenant){return db.jobs(tenant);}
    @GetMapping("/{tenant}/jobs/{job}")
    public Schedule get(@PathVariable("tenant") String tenant,@PathVariable("job") String job){
        return db.schedules.get(PlatformStore.scheduleId(tenant,job)).orElseThrow(NoSuchElementException::new);
    }
    @GetMapping("/{tenant}/jobs/{job}/dispatch")
    public PlatformStore.DispatchConfiguration dispatch(@PathVariable("tenant") String tenant,@PathVariable("job") String job){
        return db.dispatchConfiguration(tenant,job).orElseThrow(NoSuchElementException::new);
    }
    @GetMapping("/{tenant}/jobs/{job}/dependencies")
    public DependencyPolicy dependencies(@PathVariable("tenant") String tenant,@PathVariable("job") String job){
        return db.dependencies.configuration(tenant,job);
    }
    @PutMapping("/{tenant}/jobs/{job}/dependencies")
    public DependencyPolicy dependencies(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody DependencyPolicy req){
        return db.dependencies.configure(tenant,job,req);
    }
    @GetMapping("/{tenant}/jobs/{job}/executions/{execution}/dependencies")
    public DependencyStore.Evaluation executionDependencies(@PathVariable("tenant") String tenant,@PathVariable("job") String job,
            @PathVariable("execution") String execution){
        return db.dependencies.evaluation(tenant,job,execution);
    }
    @GetMapping("/{tenant}/jobs/{job}/deadline")
    public DeadlineStore.Configuration deadline(@PathVariable("tenant") String tenant,@PathVariable("job") String job){
        return db.deadlines.configuration(tenant,job);
    }
    @PutMapping("/{tenant}/jobs/{job}/deadline")
    public DeadlineStore.Configuration deadline(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody DeadlineStore.Configuration req){
        return db.deadlines.configure(tenant,job,req.deadline());
    }
    @GetMapping("/{tenant}/jobs/{job}/deadline-alerts")
    public List<DeadlineStore.Alert> deadlineAlerts(@PathVariable("tenant") String tenant,@PathVariable("job") String job,
        @RequestParam(name="limit",defaultValue="100") int limit){
        return db.deadlines.alerts(tenant,job,limit);
    }
    @PutMapping("/{tenant}/jobs/{job}")
    public Schedule update(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestBody ScheduleRequest req){
        return db.scheduler.update(PlatformStore.scheduleId(tenant,job),req.cron(),ZoneId.of(req.zone()),req.policy(),req.catchUpLimit());
    }
    @PostMapping("/{tenant}/jobs/{job}/pause") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void pause(@PathVariable("tenant") String tenant,@PathVariable("job") String job){db.scheduler.pause(PlatformStore.scheduleId(tenant,job));}
    @PostMapping("/{tenant}/jobs/{job}/resume") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resume(@PathVariable("tenant") String tenant,@PathVariable("job") String job){db.scheduler.resume(PlatformStore.scheduleId(tenant,job));}
    @PostMapping("/{tenant}/jobs/{job}/trigger") @ResponseStatus(HttpStatus.ACCEPTED)
    public Fire trigger(@PathVariable("tenant") String tenant,@PathVariable("job") String job){return db.scheduler.trigger(PlatformStore.scheduleId(tenant,job));}
    @GetMapping("/{tenant}/jobs/{job}/executions")
    public List<ExecutionView> executions(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@RequestParam(name="limit",defaultValue="100") int limit){
        return db.executions(tenant,job,limit).stream().map(ExecutionView::from).toList();
    }
    record ExecutionView(String id,String scheduleId,String queue,String handler,String payload,int maxAttempts,String status,int attempts,long leaseUntil,String result,DispatchType dispatchType,Long deadlineAt,String deadlineStatus,Long completedAt){
        static ExecutionView from(PlatformStore.Execution e){return new ExecutionView(e.id(),e.scheduleId(),e.queue(),e.handler(),e.payload(),e.maxAttempts(),e.status(),e.attempts(),e.leaseUntil(),e.result(),e.dispatchType(),e.deadlineAt(),e.deadlineStatus(),e.completedAt());}
    }
    @GetMapping("/{tenant}/jobs/{job}/executions/{id}/attempts")
    public List<PlatformStore.Attempt> attempts(@PathVariable("tenant") String tenant,@PathVariable("job") String job,@PathVariable("id") String id){
        var e=db.execution(id).orElseThrow(NoSuchElementException::new);
        if(!e.scheduleId().equals(PlatformStore.scheduleId(tenant,job)))throw new NoSuchElementException();
        return db.attempts(id);
    }
    @GetMapping("/{tenant}/executors")
    public List<PlatformStore.ExecutorInfo> executors(@PathVariable("tenant") String tenant){return db.executors(tenant);}
    @ExceptionHandler({IllegalArgumentException.class,java.time.DateTimeException.class,NullPointerException.class})
    public ResponseEntity<Map<String,String>> invalid(Exception e){LOG.debug("management_request_invalid errorType={}",e.getClass().getSimpleName());return response(400,"Invalid request");}
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String,String>> missing(){return response(404,"Not found");}
    @ExceptionHandler(ConcurrentModificationException.class)
    public ResponseEntity<Map<String,String>> conflict(){LOG.debug("management_concurrent_change");return response(409,"Concurrent change; reload and retry");}
    @ExceptionHandler({DataAccessException.class,TransactionException.class})
    public ResponseEntity<Map<String,String>> database(RuntimeException e){if(e instanceof DataIntegrityViolationException){LOG.debug("management_constraint_conflict errorType={}",e.getClass().getSimpleName());return response(409,"Duplicate resource or invalid reference");}LOG.error("management_database_failure errorType={}",e.getClass().getSimpleName());return response(503,"Database error");}
    private ResponseEntity<Map<String,String>> response(int status,String message){return ResponseEntity.status(status).body(Map.of("error",message));}
}
