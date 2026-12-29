package io.kalachakra.dispatch.domain.calendar;

import java.time.*;
import java.util.*;

public final class CompositeBusinessCalendar implements BusinessCalendar {
    private final CalendarComposition.Mode mode;
    private final List<SingleBusinessCalendar> include,exclude;
    private final LocalDate from,to;
    public CompositeBusinessCalendar(CalendarComposition.Mode mode,List<SingleBusinessCalendar> include,List<SingleBusinessCalendar> exclude,BusinessCalendar.Rule rule){
        this.mode=mode;this.include=List.copyOf(include);this.exclude=List.copyOf(exclude);
        boolean all=mode==CalendarComposition.Mode.AND;
        LocalDate f=bound(include,true,all),t=bound(include,false,all);
        for(var c:exclude){f=max(f,c.validFrom());t=min(t,c.validTo());}
        from=f;to=t;
        if(rule==BusinessCalendar.Rule.LAST_FISCAL_QUARTER_DAY&&include.stream().anyMatch(c->c.fiscalYearStartMonth()!=fiscalYearStartMonth()))
            throw new IllegalArgumentException("Fiscal quarter rule requires matching fiscal start months");
    }
    private static LocalDate max(LocalDate a,LocalDate b){return a==null?b:b==null?a:a.isAfter(b)?a:b;}
    private static LocalDate min(LocalDate a,LocalDate b){return a==null?b:b==null?a:a.isBefore(b)?a:b;}
    private static LocalDate bound(List<SingleBusinessCalendar> calendars,boolean start,boolean all){
        LocalDate result=null;
        for(var c:calendars){
            var date=start?c.validFrom():c.validTo();
            if(!all&&date==null)return null;
            result=(start==all)?max(result,date):min(result,date);
        }
        return result;
    }
    public LocalDate validFrom(){return from;}
    public LocalDate validTo(){return to;}
    public int fiscalYearStartMonth(){return include.getFirst().fiscalYearStartMonth();}
    public boolean validOn(LocalDate d){
        return (mode==CalendarComposition.Mode.AND?include.stream().allMatch(c->c.validOn(d)):include.stream().anyMatch(c->c.validOn(d)))
            &&exclude.stream().allMatch(c->c.validOn(d));
    }
    public boolean isBusinessDay(LocalDate d){
        if(!validOn(d)||exclude.stream().anyMatch(c->c.holidays().contains(d)))return false;
        return mode==CalendarComposition.Mode.AND?include.stream().allMatch(c->c.isBusinessDay(d)):
            include.stream().anyMatch(c->c.validOn(d)&&c.isBusinessDay(d));
    }
}
