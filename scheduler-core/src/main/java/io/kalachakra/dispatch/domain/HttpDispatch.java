package io.kalachakra.dispatch.domain;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** Immutable invocation settings copied to each execution. Never holds credentials. */
public record HttpDispatch(String url, String method, int timeoutSeconds, String authenticationRef,
                           boolean idempotent, int callbackTimeoutSeconds) {
    public HttpDispatch {
        if (url == null || url.length() > 2000) throw new IllegalArgumentException("Invalid HTTP URL");
        validateUri(url);
        method = method == null ? "POST" : method.toUpperCase(Locale.ROOT);
        if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD").contains(method))
            throw new IllegalArgumentException("Unsupported HTTP method");
        if (timeoutSeconds < 1 || timeoutSeconds > 60 || callbackTimeoutSeconds < 0 || callbackTimeoutSeconds > 3600)
            throw new IllegalArgumentException("HTTP timeout 1..60s; callback timeout 0..3600s");
        if (authenticationRef != null) Identifiers.identifier(authenticationRef);
    }
    public static URI validateUri(String url) {
        URI uri = URI.create(url);
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
            || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
            || uri.getPort() == 0 || uri.getPort() > 65535)
            throw new IllegalArgumentException("Absolute HTTP(S) URL without credentials or fragment required");
        return uri;
    }
}
