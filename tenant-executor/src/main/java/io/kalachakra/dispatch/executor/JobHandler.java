package io.kalachakra.dispatch.executor;

/** Register trusted local application code. Execution ID is the external idempotency key. */
@FunctionalInterface public interface JobHandler {
    String execute(Context context)throws Exception;
    record Context(String executionId,String scheduleId,String payload,int attempt){}
}
