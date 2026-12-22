package com.staydesk.feature;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Arrays;

/** Enforces {@link RequiresFeature}: a request to a turned-off feature's endpoint gets a 404. */
@Component
public class FeatureGateInterceptor implements HandlerInterceptor {

    private final FeatureFlags featureFlags;

    public FeatureGateInterceptor(FeatureFlags featureFlags) {
        this.featureFlags = featureFlags;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }

        RequiresFeature required = method.getMethodAnnotation(RequiresFeature.class);
        if (required == null) {
            required = method.getBeanType().getAnnotation(RequiresFeature.class);
        }

        if (required == null || Arrays.stream(required.value()).anyMatch(featureFlags::isEnabled)) {
            return true;
        }

        response.sendError(HttpServletResponse.SC_NOT_FOUND);
        return false;
    }
}
