package io.kalachakra.dispatch.app.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.app.calendar.CalendarFiles;
import io.kalachakra.dispatch.domain.ScheduleSettings;
import io.kalachakra.dispatch.domain.calendar.CalendarInput;
import io.kalachakra.dispatch.domain.calendar.SingleBusinessCalendar;

import io.kalachakra.dispatch.persistence.PlatformStore;

import java.io.*;
import java.time.*;
import java.util.*;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.TransactionException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/tenants/{tenant}/calendars")
public class CalendarApi {
    private static final Logger LOG=LoggerFactory.getLogger(CalendarApi.class);
    private final PlatformStore db;
    public CalendarApi(PlatformStore db){this.db=db;}
    record RevisionView(String key,SingleBusinessCalendar calendar){}
    record PreviewDay(LocalDate date,DayOfWeek day,boolean covered,boolean businessDay,String type,String description){}
    record Impact(String scheduleId,boolean paused,String trigger,Instant currentNext,Instant predictedNext,String status){}
    record Expiry(String key,LocalDate effectiveTo,long daysRemaining,int assignedJobs){}
    private SingleBusinessCalendar get(String tenant,String key){
        return db.schedules.calendar(PlatformStore.scheduleId(tenant,key)).orElseThrow(NoSuchElementException::new);
    }
    private RevisionView view(String tenant,SingleBusinessCalendar c){return new RevisionView(c.id().substring(tenant.length()+1),c);}
    private RevisionView create(String tenant,CalendarInput input){
        db.requireTenant(tenant);var calendar=input.toCalendar(tenant);db.schedules.createCalendar(calendar);return view(tenant,calendar);
    }
    @PostMapping("/versions") @ResponseStatus(HttpStatus.CREATED)
    public RevisionView createVersion(@PathVariable("tenant") String tenant,@RequestBody CalendarInput input){return create(tenant,input);}
    @GetMapping
    public List<RevisionView> list(@PathVariable("tenant") String tenant){
        db.requireTenant(tenant);return db.schedules.calendars(PlatformStore.identifier(tenant)+".").stream().map(c->view(tenant,c)).toList();
    }
    @GetMapping("/template.xlsx")
    public ResponseEntity<byte[]> template(@PathVariable("tenant") String tenant)throws Exception{
        db.requireTenant(tenant);
        var input=new CalendarInput("business-calendar",1,"Business calendar",null,null,EnumSet.range(DayOfWeek.MONDAY,DayOfWeek.FRIDAY),1,List.of());
        return download("calendar-template.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",CalendarFiles.xlsx(input,tenant));
    }
    @PostMapping(path="/import/xlsx",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @ResponseStatus(HttpStatus.CREATED)
    public RevisionView importXlsx(@PathVariable("tenant") String tenant,@RequestPart("file") MultipartFile file)throws Exception{
        try(var in=file.getInputStream()){var result=create(tenant,CalendarFiles.readXlsx(in,tenant));LOG.info("calendar_import_completed format=XLSX tenant={} calendarKey={} bytes={}",tenant,result.key(),file.getSize());return result;}
    }
    @PostMapping(path="/import/csv",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @ResponseStatus(HttpStatus.CREATED)
    public RevisionView importCsv(@PathVariable("tenant") String tenant,@RequestPart("definition") CalendarInput definition,@RequestPart("file") MultipartFile file)throws Exception{
        if(!definition.exceptions().isEmpty())throw new IllegalArgumentException("CSV supplies exceptions; definition exceptions must be empty");
        try(var in=file.getInputStream()){var result=create(tenant,CalendarFiles.readCsv(in,definition));LOG.info("calendar_import_completed format=CSV tenant={} calendarKey={} bytes={}",tenant,result.key(),file.getSize());return result;}
    }
    @GetMapping("/{calendar}/xlsx")
    public ResponseEntity<byte[]> exportXlsx(@PathVariable("tenant") String tenant,@PathVariable("calendar") String calendar)throws Exception{
        return download(calendar+".xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",CalendarFiles.xlsx(CalendarInput.from(tenant,get(tenant,calendar)),tenant));
    }
    @GetMapping("/{calendar}/csv")
    public ResponseEntity<byte[]> exportCsv(@PathVariable("tenant") String tenant,@PathVariable("calendar") String calendar)throws Exception{
        return download(calendar+".csv","text/csv;charset=UTF-8",CalendarFiles.csv(CalendarInput.from(tenant,get(tenant,calendar))));
    }
    @GetMapping("/{calendar}/preview")
    public List<PreviewDay> preview(@PathVariable("tenant") String tenant,@PathVariable("calendar") String calendar,@RequestParam("year") int year){
        if(year<1||year>9999)throw new IllegalArgumentException("Year must be 1..9999");
        var c=get(tenant,calendar);var result=new ArrayList<PreviewDay>();
        var start=LocalDate.of(year,1,1);
        for(int i=0;i<start.lengthOfYear();i++){
            var date=start.plusDays(i);boolean covered=c.validOn(date);
            String type=!covered?"OUTSIDE_VALIDITY":c.holidays().contains(date)?"HOLIDAY":c.workingOverrides().contains(date)?"WORKING_OVERRIDE":c.isBusinessDay(date)?"WORKING":"NON_WORKING";
            result.add(new PreviewDay(date,date.getDayOfWeek(),covered,covered&&c.isBusinessDay(date),type,c.descriptions().get(date)));
        }
        return result;
    }
    @GetMapping("/{calendar}/impact")
    public List<Impact> impact(@PathVariable("tenant") String tenant,@PathVariable("calendar") String calendar,@RequestParam(name="candidate",required=false) String candidate){
        var current=get(tenant,calendar);var target=candidate==null?current:get(tenant,candidate);
        if(!target.logicalId().equals(current.logicalId()))throw new IllegalArgumentException("Candidate must be a revision of same calendar");
        var now=db.schedules.now();var result=new ArrayList<Impact>();
        for(var schedule:db.schedules.calendarAssignments(current.id())){
            if(!schedule.id().startsWith(tenant+"."))continue;
            Instant predicted=null;String status;
            if(schedule.settings().waitingFire()!=null)status="WAITING_FOR_COMPLETION";
            else if(schedule.settings().trigger()==ScheduleSettings.Trigger.ONCE&&schedule.nextFire().equals(ScheduleSettings.NEVER))status="ONCE_CONSUMED";
            else try{
                predicted=db.scheduler.previewCalendarReplacement(schedule,current.id(),target.id(),now);
                status=predicted.equals(ScheduleSettings.NEVER)?"NO_ELIGIBLE_OCCURRENCE":predicted.equals(schedule.nextFire())?"UNCHANGED":"NEXT_FIRE_CHANGES";
            }catch(IllegalArgumentException ex){status="NO_ELIGIBLE_OCCURRENCE";}
            result.add(new Impact(schedule.id(),schedule.paused(),schedule.settings().trigger().name(),display(schedule.nextFire()),display(predicted),status));
        }
        return result;
    }
    @GetMapping("/expiry")
    public List<Expiry> expiry(@PathVariable("tenant") String tenant,@RequestParam(name="withinDays",defaultValue="30") int days){
        if(days<0||days>366)throw new IllegalArgumentException("withinDays must be 0..366");
        db.requireTenant(tenant);var asOf=db.schedules.now().atOffset(ZoneOffset.UTC).toLocalDate();
        var list=new ArrayList<Expiry>();
        for(var c:db.schedules.calendars(PlatformStore.identifier(tenant)+"."))if(c.validTo()!=null&&!c.validTo().isAfter(asOf.plusDays(days)))
            list.add(new Expiry(view(tenant,c).key(),c.validTo(),java.time.temporal.ChronoUnit.DAYS.between(asOf,c.validTo()),db.schedules.calendarAssignments(c.id()).size()));
        return list;
    }
    private static Instant display(Instant i){return ScheduleSettings.NEVER.equals(i)?null:i;}
    private ResponseEntity<byte[]> download(String name,String type,byte[] contents){
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(type)).header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(name).build().toString()).body(contents);
    }
    @ExceptionHandler({IllegalArgumentException.class,DateTimeException.class,NullPointerException.class,IOException.class})
    public ResponseEntity<Map<String,String>> invalid(Exception ex){
        LOG.debug("calendar_request_invalid errorType={}",ex.getClass().getSimpleName());
        var message=ex instanceof IllegalArgumentException||ex instanceof DateTimeException?Objects.toString(ex.getMessage(),"Invalid request"):"Invalid or unreadable calendar file";
        return ResponseEntity.badRequest().body(Map.of("error",message.substring(0,Math.min(500,message.length()))));
    }
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String,String>> missing(){return ResponseEntity.status(404).body(Map.of("error","Calendar or tenant not found"));}
    @ExceptionHandler({DataAccessException.class,TransactionException.class})
    public ResponseEntity<Map<String,String>> database(RuntimeException e){if(e instanceof DataIntegrityViolationException){LOG.debug("calendar_constraint_conflict");return ResponseEntity.status(409).body(Map.of("error","Calendar ID or revision already exists"));}LOG.error("calendar_database_failure errorType={}",e.getClass().getSimpleName());return ResponseEntity.status(503).body(Map.of("error","Database error"));}
}
