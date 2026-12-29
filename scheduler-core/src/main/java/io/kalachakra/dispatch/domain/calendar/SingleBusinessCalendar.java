package io.kalachakra.dispatch.domain.calendar;

import java.time.*;
import java.util.*;

/** Immutable calendar revision. Effective dates are inclusive and evaluated in the job timezone. */
public record SingleBusinessCalendar(String id, Set<DayOfWeek> workingDays, Set<LocalDate> holidays,
                               Set<LocalDate> workingOverrides, int fiscalYearStartMonth,
                               String logicalId,int revision,String displayName,LocalDate validFrom,LocalDate validTo,
                               Map<LocalDate,String> descriptions) implements BusinessCalendar {

    public SingleBusinessCalendar(String id,Set<DayOfWeek> workingDays,Set<LocalDate> holidays,Set<LocalDate> workingOverrides,int fiscalYearStartMonth){
        this(id,workingDays,holidays,workingOverrides,fiscalYearStartMonth,id,1,id,null,null,Map.of());
    }
    public SingleBusinessCalendar {
        if(id==null||!id.matches("[A-Za-z0-9_.-]{1,128}")||logicalId==null||!logicalId.matches("[A-Za-z0-9_.-]{1,128}")||
           revision<1||revision>999999||displayName==null||displayName.isBlank()||displayName.length()>160)
            throw new IllegalArgumentException("Invalid calendar identifier, revision or name");
        if(validFrom!=null&&validTo!=null&&validFrom.isAfter(validTo))throw new IllegalArgumentException("Reversed calendar validity");
        workingDays=Set.copyOf(workingDays);holidays=Set.copyOf(holidays);workingOverrides=Set.copyOf(workingOverrides);
        descriptions=Map.copyOf(descriptions);
        if(workingDays.isEmpty()||!Collections.disjoint(holidays,workingOverrides)||fiscalYearStartMonth<1||fiscalYearStartMonth>12
           ||holidays.size()+workingOverrides.size()>10000)
            throw new IllegalArgumentException("Invalid calendar definition");
        for(var date:descriptions.keySet())
            if((!holidays.contains(date)&&!workingOverrides.contains(date))||descriptions.get(date).length()>500)
                throw new IllegalArgumentException("Invalid exception description");
        for(var date:java.util.stream.Stream.concat(holidays.stream(),workingOverrides.stream()).toList())
            if((validFrom!=null&&date.isBefore(validFrom))||(validTo!=null&&date.isAfter(validTo))||date.getYear()<1||date.getYear()>9999)
                throw new IllegalArgumentException("Exception outside calendar validity: "+date);
        if(validFrom!=null&&(validFrom.getYear()<1||validFrom.getYear()>9999)||validTo!=null&&(validTo.getYear()<1||validTo.getYear()>9999))
            throw new IllegalArgumentException("Validity year must be 1..9999");
    }
    public boolean validOn(LocalDate d){return (validFrom==null||!d.isBefore(validFrom))&&(validTo==null||!d.isAfter(validTo));}
    public boolean expiredOn(LocalDate d){return validTo!=null&&d.isAfter(validTo);}
    /** Weekday/exception classification independent of coverage. */
    public boolean isBusinessDay(LocalDate d){
        return workingOverrides.contains(d)||(!holidays.contains(d)&&workingDays.contains(d.getDayOfWeek()));
    }
}
