package ai.dashaun.ssoedge;

import java.net.URI;

import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Short-circuits the request with a 302 redirect to the SSO-protected UI, so a browser
 * that lands on the plain-HTTP machine port is sent to the tailnet login instead of the
 * unauthenticated Nexus UI.
 */
@Component
public class RedirectToUiGatewayFilterFactory
        extends AbstractGatewayFilterFactory<RedirectToUiGatewayFilterFactory.Config> {

    public RedirectToUiGatewayFilterFactory() {
        super(Config.class);
    }

    @Override
    public String name() {
        return "RedirectToUi";
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            exchange.getResponse().setStatusCode(HttpStatus.FOUND);
            exchange.getResponse().getHeaders().setLocation(URI.create(config.getUrl()));
            return exchange.getResponse().setComplete();
        };
    }

    public static class Config {

        private String url;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }
    }
}