package tn.esprit.campride.testsupport;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.stream.Collectors;

/**
 * Test-only: reports, in response headers, the caller as the handler reached through the real filter chain sees it.
 * Lets the security tests inspect authentication on production endpoints without those exposing it.
 */
public class ObservationAppelant implements WebMvcConfigurer {

    public static final String APPELANT = "X-Test-Appelant";
    public static final String AUTORITES = "X-Test-Autorites";

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                Authentication appelant = SecurityContextHolder.getContext().getAuthentication();
                if (appelant != null) {
                    response.setHeader(APPELANT, String.valueOf(appelant.getName()));
                    response.setHeader(AUTORITES, appelant.getAuthorities().stream()
                            .map(GrantedAuthority::getAuthority).collect(Collectors.joining(",")));
                }
                return true;
            }
        });
    }
}
