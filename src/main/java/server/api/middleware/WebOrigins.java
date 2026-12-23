package server.api.middleware;

import java.net.URI;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** Exact origins only; neither wildcard subdomains nor a reflected Origin are trusted. */
public final class WebOrigins {
    private final Set<String> allowed;
    public WebOrigins(String origins) {
        allowed = Arrays.stream(origins.split(",")).map(String::strip)
                .filter(value -> !value.isEmpty()).collect(Collectors.toUnmodifiableSet());
        if (allowed.isEmpty()) throw new IllegalArgumentException("WEB_ORIGINS_REQUIRED");
        for (String origin : allowed) {
            URI uri = URI.create(origin);
            if (uri.getScheme() == null || !Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !uri.getRawPath().isEmpty())
                throw new IllegalArgumentException("WEB_ORIGIN_INVALID");
        }
    }
    public boolean permits(String origin) { return origin != null && allowed.contains(origin); }
}
