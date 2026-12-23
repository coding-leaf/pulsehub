package com.pulsehub.api.config;

import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.CurrentUserArgumentResolver;
import com.pulsehub.api.security.OpenApiAuthInterceptor;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC configuration for CORS, control-plane property binding, and stateless auth interception.
 */
@Configuration
@EnableConfigurationProperties(PulseHubProperties.class)
public class WebConfig implements WebMvcConfigurer {

    private final PulseHubProperties properties;
    private final ObjectProvider<AuthInterceptor> authInterceptorProvider;
    private final ObjectProvider<OpenApiAuthInterceptor> openApiAuthInterceptorProvider;

    public WebConfig(
            PulseHubProperties properties,
            ObjectProvider<AuthInterceptor> authInterceptorProvider,
            ObjectProvider<OpenApiAuthInterceptor> openApiAuthInterceptorProvider
    ) {
        this.properties = properties;
        this.authInterceptorProvider = authInterceptorProvider;
        this.openApiAuthInterceptorProvider = openApiAuthInterceptorProvider;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        AuthInterceptor authInterceptor = authInterceptorProvider.getIfAvailable();
        if (authInterceptor != null) {
            registry.addInterceptor(authInterceptor)
                    .addPathPatterns("/api/**")
                    .excludePathPatterns("/api/v1/open/**");
        }
        OpenApiAuthInterceptor openApiAuthInterceptor = openApiAuthInterceptorProvider.getIfAvailable();
        if (openApiAuthInterceptor != null) {
            registry.addInterceptor(openApiAuthInterceptor)
                    .addPathPatterns("/api/v1/open/**");
        }
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new CurrentUserArgumentResolver());
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        List<String> origins = properties.corsAllowedOrigins();
        if (origins == null || origins.isEmpty()) {
            return;
        }
        registry.addMapping("/api/**")
                .allowedOrigins(origins.stream().distinct().toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders(
                        "X-RateLimit-Limit",
                        "X-RateLimit-Remaining",
                        "X-RateLimit-Reset",
                        "X-Quota-Limit",
                        "X-Quota-Remaining",
                        "X-Quota-Reset",
                        "Retry-After"
                );
    }
}
