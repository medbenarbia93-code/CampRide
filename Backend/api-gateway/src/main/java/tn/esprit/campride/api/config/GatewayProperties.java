package tn.esprit.campride.api.config;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code campride.gateway.*}: the settings that differ between environments. */
@ConfigurationProperties("campride.gateway")
public class GatewayProperties {

    private final Cors cors = new Cors();
    private final Security security = new Security();

    public Cors getCors() {
        return cors;
    }

    public Security getSecurity() {
        return security;
    }

    public static class Cors {
        /** Exact origins allowed to call the Gateway from a browser. Never "*". */
        private List<String> allowedOrigins = new ArrayList<>(List.of("http://localhost:4200"));

        public List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins;
        }
    }

    public static class Security {
        /** Ant-style paths opened to anonymous GET requests, on top of the public trip search and consultation. */
        private List<String> extraPublicGetPaths = new ArrayList<>();

        public List<String> getExtraPublicGetPaths() {
            return extraPublicGetPaths;
        }

        public void setExtraPublicGetPaths(List<String> extraPublicGetPaths) {
            this.extraPublicGetPaths = extraPublicGetPaths;
        }
    }
}
