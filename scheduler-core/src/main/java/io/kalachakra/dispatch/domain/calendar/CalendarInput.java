package io.kalachakra.dispatch.domain.calendar;

import io.kalachakra.dispatch.domain.Identifiers;
import io.kalachakra.dispatch.domain.calendar.SingleBusinessCalendar;
import java.time.*;
import java.util.*;

/** Common JSON/import contract, independent of workbook representation. */
public record CalendarInput(String id,int version,String name,LocalDate effectiveFrom,LocalDate effectiveTo,
                            Set<DayOfWeek> workingDays,int fiscalYearStartMonth,List<ExceptionDate> exceptions) {
    public enum DayType { NON_WORKING, WORKING }
    public record ExceptionDate(LocalDate date,DayType type,String description){}
    public CalendarInput {
        workingDays=workingDays==null?Set.of():Set.copyOf(workingDays);
        exceptions=exceptions==null?List.of():List.copyOf(exceptions);
    }
    public String key(){
        Identifiers.identifier(id);
        if(version<1||version>999999)throw new IllegalArgumentException("Version must be 1..999999");
        return Identifiers.identifier(id+"-v"+version);
    }
    public SingleBusinessCalendar toCalendar(String tenant){
        var holiday=new HashSet<LocalDate>();var work=new HashSet<LocalDate>();var notes=new HashMap<LocalDate,String>();var seen=new HashSet<LocalDate>();
        for(var item:exceptions){
            if(item==null||item.date()==null||item.type()==null)throw new IllegalArgumentException("Exception date and day type required");
            if(!seen.add(item.date()))throw new IllegalArgumentException("Duplicate or conflicting exception date: "+item.date());
            (item.type()==DayType.WORKING?work:holiday).add(item.date());
            if(item.description()!=null&&!item.description().isBlank())notes.put(item.date(),item.description().strip());
        }
        return new SingleBusinessCalendar(Identifiers.scheduleId(tenant,key()),workingDays,holiday,work,fiscalYearStartMonth,
            Identifiers.scheduleId(tenant,id),version,name,effectiveFrom,effectiveTo,notes);
    }
    public static CalendarInput from(String tenant,SingleBusinessCalendar calendar){
        String prefix=tenant+".";
        if(!calendar.id().startsWith(prefix)||!calendar.logicalId().startsWith(prefix))throw new IllegalArgumentException("Calendar is outside tenant");
        var items=new ArrayList<ExceptionDate>();
        calendar.holidays().forEach(d->items.add(new ExceptionDate(d,DayType.NON_WORKING,calendar.descriptions().get(d))));
        calendar.workingOverrides().forEach(d->items.add(new ExceptionDate(d,DayType.WORKING,calendar.descriptions().get(d))));
        items.sort(Comparator.comparing(ExceptionDate::date));
        return new CalendarInput(calendar.logicalId().substring(prefix.length()),calendar.revision(),calendar.displayName(),calendar.validFrom(),calendar.validTo(),calendar.workingDays(),calendar.fiscalYearStartMonth(),items);
    }
}
