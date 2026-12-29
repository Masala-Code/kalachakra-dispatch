package io.kalachakra.dispatch.domain;

/** Tenant-scoped identifiers shared by domain and persistence. */
public final class Identifiers {
    private Identifiers() {}
    public static String identifier(String value) {
        if(value==null||!value.matches("[a-zA-Z0-9_-]{1,63}"))throw new IllegalArgumentException("Identifiers: 1-63 letters, digits, underscore or hyphen");
        return value;
    }
    public static String scheduleId(String tenant,String job){return identifier(tenant)+"."+identifier(job);}
}
