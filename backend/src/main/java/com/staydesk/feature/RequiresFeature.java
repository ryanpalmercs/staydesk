package com.staydesk.feature;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Hides a controller, or one of its endpoints, while its feature is off: requests get a plain 404,
 * as if the endpoint didn't exist. With several features listed, any one being on is enough. An
 * annotation on a method replaces the one on its class.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresFeature {
    Feature[] value();
}
