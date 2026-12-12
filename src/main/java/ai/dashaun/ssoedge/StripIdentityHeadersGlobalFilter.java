package ai.dashaun.ssoedge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

/**
 * Removes client-supplied identity headers before any request reaches Nexus.
 *
 * <p>Nexus "Rut Auth" trusts the {@code X-Forwarded-User} header unconditionally and
 * authorizes only against internal Nexus users. The header is therefore only trustworthy
 * when it was set by the SSO edge itself (oauth2-proxy). This filter guarantees that a
 * client talking to the plain-HTTP machine port cannot impersonate another user by
 * smuggling these headers.
 */
@Component
public class StripIdentityHeadersGlobalFilter implements GlobalFilter, Ordered {

    private static final Set<String> STRIPPED = Set.of(
            "x-forwarded-user",
            "x-forwarded-email",
            "x-forwarded-groups",
            "x-forwarded-preferred-username",
            "x-auth-request-user",
            "x-auth-request-email",
            "x-auth-request-groups",
            "x-auth-request-preferred-username",
            "x-auth-request-access-token");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        List<String> toRemove = new ArrayList<>();
        request.getHeaders().forEach((name, values) -> {
            if (STRIPPED.contains(name.toLowerCase(Locale.ROOT))) {
                toRemove.add(name);
            }
        });
        if (toRemove.isEmpty()) {
            return chain.filter(exchange);
        }
        ServerHttpRequest mutated = request.mutate()
                .headers(headers -> toRemove.forEach(headers::remove))
                .build();
        return chain.filter(exchange.mutate().request(mutated).build());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}