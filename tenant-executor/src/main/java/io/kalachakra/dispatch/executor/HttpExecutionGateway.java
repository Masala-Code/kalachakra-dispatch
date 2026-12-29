package io.kalachakra.dispatch.executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.kalachakra.dispatch.transport.ExecutionGateway;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

public final class HttpExecutionGateway implements ExecutionGateway {
    private static final Logger LOG=LoggerFactory.getLogger(HttpExecutionGateway.class);
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json=tools.jackson.databind.json.JsonMapper.builder().build();
    private final String base,tenant,token;
    public HttpExecutionGateway(String base,String tenant,String token){
        URI uri=URI.create(base);
        if(!Set.of("http","https").contains(uri.getScheme())||!tenant.matches("[A-Za-z0-9_-]{1,63}")||token.length()<32)
            throw new IllegalArgumentException("Invalid execution API configuration");
        if(!"https".equals(uri.getScheme())&&!Set.of("localhost","127.0.0.1","::1").contains(uri.getHost()))throw new IllegalArgumentException("Use HTTPS for non-local execution API");
        this.base=base.replaceAll("/+$","")+"/api/tenants/"+tenant+"/executions";this.tenant=tenant;this.token=token;
    }
    private HttpResponse<String> post(String path,Object body)throws Exception{
        var request=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(10))
            .header("Authorization","Bearer "+token).header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        // A retry of the identical HTTP request is safe for claim and complete. Never execute on unknown ownership.
        try{return http.send(request,HttpResponse.BodyHandlers.ofString());}
        catch(java.io.IOException e){LOG.debug("execution_api_request_retry tenant={} errorType={}",tenant,e.getClass().getSimpleName());return http.send(request,HttpResponse.BodyHandlers.ofString());}
    }
    private String group(String queue){
        String prefix="kalachakra."+tenant+".";
        if(!queue.startsWith(prefix)||!queue.substring(prefix.length()).matches("[A-Za-z0-9_-]{1,63}"))throw new IllegalArgumentException("Wrong tenant queue");
        return queue.substring(prefix.length());
    }
    private static String safeId(String id){if(!id.matches("[A-Za-z0-9_-]{1,64}"))throw new IllegalArgumentException("Invalid ID");return id;}
    public Claim claim(String id,String queue,String token,long leaseSeconds)throws Exception{
        if(!id.matches("[A-Za-z0-9_-]{1,64}"))return new Claim(Decision.REJECTED,id,null,null,null,0,0,null);
        var response=post("/"+id+"/claim",Map.of("groupId",group(queue),"token",token,"leaseSeconds",leaseSeconds));
        if(response.statusCode()==404)return new Claim(Decision.REJECTED,id,null,null,null,0,0,null);
        if(response.statusCode()!=200)throw new java.io.IOException("Claim HTTP "+response.statusCode());
        return json.readValue(response.body(),Claim.class);
    }
    public boolean renew(String id,String token,long leaseSeconds)throws Exception{
        return accepted(post("/"+safeId(id)+"/renew",Map.of("token",token,"leaseSeconds",leaseSeconds)));
    }
    public boolean complete(String id,String token,int attempt,Completion completion,String result)throws Exception{
        return accepted(post("/"+safeId(id)+"/complete",Map.of("token",token,"attempt",attempt,"outcome",completion.name(),"result",Objects.toString(result,"(no result)"))));
    }
    public void heartbeat(String id,String queue)throws Exception{
        if(!accepted(post("/heartbeat",Map.of("workerId",id,"groupId",group(queue)))))throw new java.io.IOException("Heartbeat rejected");
    }
    private boolean accepted(HttpResponse<String> response)throws Exception{
        if(response.statusCode()==204)return true;
        if(response.statusCode()==409)return false;
        throw new java.io.IOException("Execution API HTTP "+response.statusCode());
    }
}
