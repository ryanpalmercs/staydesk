package com.staydesk.feature;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class FeatureGateConfig implements WebMvcConfigurer {

    private final FeatureGateInterceptor featureGateInterceptor;

    public FeatureGateConfig(FeatureGateInterceptor featureGateInterceptor) {
        this.featureGateInterceptor = featureGateInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(featureGateInterceptor);
    }
}
