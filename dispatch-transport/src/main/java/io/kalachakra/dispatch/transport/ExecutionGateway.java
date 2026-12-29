package io.kalachakra.dispatch.transport;

/** Tenant-facing protocol; no database types or credentials. */
public interface ExecutionGateway {
    enum Decision { CLAIMED, BUSY, TERMINAL, REJECTED }
    enum Completion { SUCCEEDED, RETRY, FAILED }
    record Claim(Decision decision,String id,String scheduleId,String handler,String payload,int maxAttempts,int attempt,String token,String terminalStatus){
        public Claim(Decision decision,String id,String scheduleId,String handler,String payload,int maxAttempts,int attempt,String token){
            this(decision,id,scheduleId,handler,payload,maxAttempts,attempt,token,null);
        }
    }
    Claim claim(String executionId,String queue,String token,long leaseSeconds)throws Exception;
    boolean renew(String executionId,String token,long leaseSeconds)throws Exception;
    boolean complete(String executionId,String token,int attempt,Completion completion,String result)throws Exception;
    void heartbeat(String workerId,String queue)throws Exception;
}
