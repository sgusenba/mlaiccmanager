package com.competition.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.Properties;

/**
 * The build time stamped into build-info.properties by Maven resource
 * filtering. It is the app's only version: two installations run the same
 * release exactly when their build times are equal.
 */
public final class BuildInfo {
    private static final Logger logger = LoggerFactory.getLogger(BuildInfo.class);

    private static final String TIMESTAMP = load();

    private BuildInfo() {
    }

    /** The build time (UTC, ISO-8601), or null when the resource was not filtered (a run from the IDE). */
    public static String timestamp() {
        return TIMESTAMP;
    }

    private static String load() {
        try (InputStream in = BuildInfo.class.getResourceAsStream("/build-info.properties")) {
            if (in == null) {
                return null;
            }
            Properties props = new Properties();
            props.load(in);
            String value = props.getProperty("build.timestamp");
            // Unfiltered placeholder means the resource wasn't processed by Maven
            return value == null || value.isBlank() || value.startsWith("${") ? null : value;
        } catch (Exception e) {
            logger.warn("Could not read build-info.properties", e);
            return null;
        }
    }
}
