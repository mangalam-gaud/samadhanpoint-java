package com.samadhanpoint.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared null-safe map, role-scope, JSON, and JDBC helper utilities used across services.
 */
public final class ServiceSupport {
    private ServiceSupport() {}

    public static Map<String, Object> error(String message) {
        return Map.of("success", false, "error", message == null ? "Request failed." : message);
    }

    public static boolean isRole(Map<String, Object> user, String role) {
        return user != null && role != null && role.equals(safe(user, "role"));
    }

    public static boolean isAnyRole(Map<String, Object> user, String... roles) {
        if (user == null || roles == null) return false;
        String r = safe(user, "role");
        for (String x : roles) if (x != null && x.equals(r)) return true;
        return false;
    }

    public static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    public static boolean sameScope(String a, String b) {
        return normalizeScope(a).equalsIgnoreCase(normalizeScope(b));
    }

    public static String normalizeScope(String value) {
        return safe(value).trim().replaceAll("\\s*/\\s*", " / ").replaceAll("\\s+", " ");
    }

    public static String safe(Map<?, ?> map, String key) {
        return safe(map, key, "");
    }

    public static String safe(Map<?, ?> map, String key, String fallback) {
        if (map == null) return fallback;
        Object v = map.get(key);
        return v == null ? fallback : String.valueOf(v);
    }

    public static String safe(String value) {
        return value == null ? "" : value;
    }

    public static String safe(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    public static String nullable(Map<String, Object> map, String key) {
        Object v = map == null ? null : map.get(key);
        return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v);
    }

    public static int integer(Map<String, Object> map, String key, int fallback) {
        try {
            return Integer.parseInt(safe(map, key, String.valueOf(fallback)));
        } catch (Exception e) {
            return fallback;
        }
    }

    public static double number(Map<String, Object> map, String key, double fallback) {
        Object v = map == null ? null : map.get(key);
        if (v instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(v));
        } catch (Exception e) {
            return fallback;
        }
    }

    public static Double numberObject(Object value) {
        if (value instanceof Number n) return n.doubleValue();
        try {
            return value == null ? null : Double.parseDouble(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }

    public static Map<String, Object> toStringMap(Map<?, ?> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (source != null) source.forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    public static String jsonSafe(ObjectMapper mapper, Object value) {
        try {
            return mapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            return "{}";
        }
    }

    public static int count(JdbcTemplate db, String sql, Object... params) {
        Integer n = db.queryForObject(sql, Integer.class, params);
        return n == null ? 0 : n;
    }
}
