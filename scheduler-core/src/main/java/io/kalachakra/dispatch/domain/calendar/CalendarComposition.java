package io.kalachakra.dispatch.domain.calendar;

import java.util.*;

/** Immutable reference set: AND/OR of included calendar revisions, with explicit holiday exclusions. */
public record CalendarComposition(Mode mode,List<String> include,List<String> exclude) {
    public enum Mode { AND, OR }
    public CalendarComposition {
        Objects.requireNonNull(mode,"Calendar composition mode required");
        include=List.copyOf(Objects.requireNonNull(include,"Included calendars required"));
        exclude=exclude==null?List.of():List.copyOf(exclude);
        if(include.isEmpty()||include.size()+exclude.size()>32)throw new IllegalArgumentException("Include at least one and at most 32 total calendar revisions");
        var seen=new HashSet<String>();
        for(var id:java.util.stream.Stream.concat(include.stream(),exclude.stream()).toList())
            if(id==null||!id.matches("[A-Za-z0-9_.-]{1,128}")||!seen.add(id))throw new IllegalArgumentException("Invalid or repeated calendar revision");
        include=include.stream().sorted().toList();exclude=exclude.stream().sorted().toList();
    }
    public CalendarComposition replace(String oldId,String newId){
        return new CalendarComposition(mode,include.stream().map(id->id.equals(oldId)?newId:id).toList(),exclude.stream().map(id->id.equals(oldId)?newId:id).toList());
    }
}
