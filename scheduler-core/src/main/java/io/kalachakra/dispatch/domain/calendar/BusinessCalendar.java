package io.kalachakra.dispatch.domain.calendar;

import java.time.*;
import java.util.*;

/** Calendar rules are evaluated on the effective business-day set, not independently on each member. */
public interface BusinessCalendar {
    public enum Rule { BUSINESS_DAY, FIRST_BUSINESS_DAY, LAST_BUSINESS_DAY, LAST_FISCAL_QUARTER_DAY,
        PRECEDING_BUSINESS_DAY, FOLLOWING_BUSINESS_DAY }
    LocalDate validFrom();
    LocalDate validTo();
    int fiscalYearStartMonth();
    boolean validOn(LocalDate d);
    boolean isBusinessDay(LocalDate d);
    default boolean expiredOn(LocalDate d){return validTo()!=null&&d.isAfter(validTo());}
    default boolean allows(LocalDate d,BusinessCalendar.Rule rule){
        if(!validOn(d)||!isBusinessDay(d))return false;
        return switch(rule){
            case BUSINESS_DAY, PRECEDING_BUSINESS_DAY, FOLLOWING_BUSINESS_DAY -> true;
            case FIRST_BUSINESS_DAY -> noBusinessDays(d.withDayOfMonth(1),d.minusDays(1));
            case LAST_BUSINESS_DAY -> noBusinessDays(d.plusDays(1),YearMonth.from(d).atEndOfMonth());
            case LAST_FISCAL_QUARTER_DAY -> {
                int offset=Math.floorMod(d.getMonthValue()-fiscalYearStartMonth(),3);
                yield noBusinessDays(d.plusDays(1),YearMonth.from(d).plusMonths(2-offset).atEndOfMonth());
            }
        };
    }
    private boolean noBusinessDays(LocalDate start,LocalDate end){
        for(var day=start;!day.isAfter(end);day=day.plusDays(1))if(!validOn(day)||isBusinessDay(day))return false;
        return true;
    }
    default Optional<LocalDate> adjustedDate(LocalDate d,BusinessCalendar.Rule rule){
        if(!validOn(d))return Optional.empty();
        if(rule!=BusinessCalendar.Rule.PRECEDING_BUSINESS_DAY&&rule!=BusinessCalendar.Rule.FOLLOWING_BUSINESS_DAY)
            return allows(d,rule)?Optional.of(d):Optional.empty();
        int direction=rule==BusinessCalendar.Rule.PRECEDING_BUSINESS_DAY?-1:1;
        for(int i=0;i<=31;i++){
            var candidate=d.plusDays((long)i*direction);
            if(!validOn(candidate))return Optional.empty();
            if(isBusinessDay(candidate))return Optional.of(candidate);
        }
        return Optional.empty();
    }
}
