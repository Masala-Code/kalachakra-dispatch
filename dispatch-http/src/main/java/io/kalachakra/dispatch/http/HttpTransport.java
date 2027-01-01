package io.kalachakra.dispatch.http;

import io.kalachakra.dispatch.domain.HttpDispatch;
import io.kalachakra.dispatch.domain.Identifiers;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.function.BiFunction;

/** A bounded, non-redirecting HTTP invocation. Only explicitly configured tenant origins are allowed. */
public final class HttpTransport {
    private final HttpClient client;
    private final Map<String,Set<String>> origins;
    private final BiFunction<String,String,String> credentials;

    public HttpTransport(String allowedOrigins, BiFunction<String,String,String> credentials) {
        this.credentials=Objects.requireNonNull(credentials);
        var allowed=new HashMap<String,Set<String>>();
        if(allowedOrigins!=null&&!allowedOrigins.isBlank())for(String entry:allowedOrigins.split(",")){
            var parts=entry.strip().split("=",2);
            if(parts.length!=2)throw new IllegalArgumentException("Expected tenant=http(s)://origin");
            String tenant=Identifiers.identifier(parts[0]);
            URI uri=HttpDispatch.validateUri(parts[1]);
            if(uri.getRawQuery()!=null||!(uri.getRawPath().isEmpty()||uri.getRawPath().equals("/")))
                throw new IllegalArgumentException("Configure origins, not endpoint paths");
            allowed.computeIfAbsent(tenant,k->new HashSet<>()).add(origin(uri));
        }
        this.origins=allowed;
        this.client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }
    private static String origin(URI u) {
        String scheme=u.getScheme().toLowerCase(Locale.ROOT);
        int port=u.getPort()<0?("https".equals(scheme)?443:80):u.getPort();
        return scheme+"://"+u.getHost().toLowerCase(Locale.ROOT)+":"+port;
    }
    public int invoke(String tenant, HttpDispatch spec, String payload, String id, String token, int attempt)
            throws IOException,InterruptedException {
        return invoke(tenant,spec,payload,id,token,attempt,false);
    }
    /** A notification is not a job execution: never send its execution claim token. */
    public int notify(String tenant,HttpDispatch spec,String payload,String alertId,int attempt)throws IOException,InterruptedException{
        return invoke(tenant,spec,payload,alertId,null,attempt,true);
    }
    private int invoke(String tenant,HttpDispatch spec,String payload,String id,String token,int attempt,boolean notification)
            throws IOException,InterruptedException {
        URI uri=HttpDispatch.validateUri(spec.url());
        if(!origins.getOrDefault(tenant,Set.of()).contains(origin(uri)))
            throw new IllegalArgumentException("HTTP origin not allowed for tenant");
        var builder=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(spec.timeoutSeconds()))
            .header("Idempotency-Key",notification?"deadline-"+id:id).header(notification?"X-Kalachakra-Alert-Id":"X-Kalachakra-Execution-Id",id)
            .header("X-Kalachakra-Attempt",Integer.toString(attempt));
        if(!notification&&spec.callbackTimeoutSeconds()>0)builder.header("X-Kalachakra-Claim-Token",token);
        if(spec.authenticationRef()!=null){
            String credential=credentials.apply(tenant,spec.authenticationRef());
            if(credential==null||credential.isBlank())throw new IllegalArgumentException("HTTP credential unavailable");
            builder.header("Authorization","Bearer "+credential);
        }
        boolean noBody=Set.of("GET","HEAD").contains(spec.method());
        if(!noBody)builder.header("Content-Type","application/json");
        var request=builder.method(spec.method(),noBody?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(payload)).build();
        // Do not read or store arbitrary remote response bodies (including secrets or large streams).
        var response=client.send(request,HttpResponse.BodyHandlers.ofInputStream());
        try(var ignored=response.body()){return response.statusCode();}
    }
}
