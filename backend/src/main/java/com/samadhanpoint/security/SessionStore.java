package com.samadhanpoint.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe session store with cryptographic tokens, automatic TTL eviction,
 * and optional PostgreSQL persistence (storing SHA-256 token hashes).
 */
public final class SessionStore {
    private static final Logger log = LoggerFactory.getLogger(SessionStore.class);
    public static final long DEFAULT_TTL_MS = 24L * 60 * 60 * 1000;

    private final Map<String, Map<String, Object>> sessions = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final long ttlMs;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    public SessionStore() {
        this(Clock.systemUTC(), DEFAULT_TTL_MS, null, null);
    }

    public SessionStore(Clock clock, long ttlMs) {
        this(clock, ttlMs, null, null);
    }

    public SessionStore(JdbcTemplate db, ObjectMapper mapper) {
        this(Clock.systemUTC(), DEFAULT_TTL_MS, db, mapper);
    }

    public SessionStore(Clock clock, long ttlMs, JdbcTemplate db, ObjectMapper mapper) {
        this.clock = clock;
        this.ttlMs = ttlMs;
        this.db = db;
        this.mapper = mapper;
    }

    public String create(Map<String, Object> user) {
        evictExpired();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiresAt = clock.millis() + ttlMs;
        Map<String, Object> stored = new LinkedHashMap<>(user);
        stored.put("_expiresAt", expiresAt);
        sessions.put(token, stored);
        persistSession(token, user, expiresAt);
        return token;
    }

    public Map<String, Object> get(String token) {
        if (token == null || token.isBlank()) return null;
        Map<String, Object> entry = sessions.get(token);
        if (entry != null) {
            Object exp = entry.get("_expiresAt");
            if (exp instanceof Number n && n.longValue() < clock.millis()) {
                remove(token);
                return null;
            }
            return entry;
        }
        return loadFromDb(token);
    }

    public void remove(String token) {
        if (token == null) return;
        sessions.remove(token);
        if (db != null) {
            try {
                db.update("DELETE FROM sp_sessions WHERE token_hash=?", tokenHash(token));
            } catch (Exception e) {
                log.warn("Failed to delete session from DB: {}", e.getMessage());
            }
        }
    }

    public void removeByUserId(String userId) {
        if (userId == null) return;
        sessions.values().removeIf(v -> Objects.equals(String.valueOf(v.get("id")), userId));
        if (db != null) {
            try {
                db.update("DELETE FROM sp_sessions WHERE user_id=?", userId);
            } catch (Exception e) {
                log.warn("Failed to delete user sessions from DB: {}", e.getMessage());
            }
        }
    }

    public int activeCount() {
        evictExpired();
        return sessions.size();
    }

    private void persistSession(String token, Map<String, Object> user, long expiresAt) {
        if (db == null || mapper == null) return;
        try {
            String userId = user.get("id") == null ? "" : String.valueOf(user.get("id"));
            String json = mapper.writeValueAsString(user);
            db.update("INSERT INTO sp_sessions(token_hash,user_id,session_json,expires_at) VALUES(?,?,?::jsonb,?) " +
                      "ON CONFLICT (token_hash) DO UPDATE SET session_json=EXCLUDED.session_json,expires_at=EXCLUDED.expires_at",
                    tokenHash(token), userId, json, new Timestamp(expiresAt));
        } catch (Exception e) {
            log.warn("Failed to persist session to DB: {}", e.getMessage());
        }
    }

    private Map<String, Object> loadFromDb(String token) {
        if (db == null || mapper == null) return null;
        try {
            List<Map<String, Object>> rows = db.queryForList(
                    "SELECT session_json,expires_at FROM sp_sessions WHERE token_hash=? AND expires_at>CURRENT_TIMESTAMP LIMIT 1",
                    tokenHash(token));
            if (rows.isEmpty()) return null;
            Object rawJson = rows.get(0).get("session_json");
            Map<String, Object> parsed;
            if (rawJson instanceof Map<?, ?> m) {
                parsed = new LinkedHashMap<>();
                m.forEach((k, v) -> parsed.put(String.valueOf(k), v));
            } else {
                parsed = mapper.readValue(String.valueOf(rawJson), new TypeReference<Map<String, Object>>() {});
            }
            Object expObj = rows.get(0).get("expires_at");
            long expMs = expObj instanceof Timestamp t ? t.getTime() : clock.millis() + ttlMs;
            parsed.put("_expiresAt", expMs);
            sessions.put(token, parsed);
            return parsed;
        } catch (Exception e) {
            log.warn("Failed to load session from DB: {}", e.getMessage());
            return null;
        }
    }

    private void evictExpired() {
        long now = clock.millis();
        sessions.entrySet().removeIf(e -> {
            Object exp = e.getValue().get("_expiresAt");
            return exp instanceof Number n && n.longValue() < now;
        });
        if (db != null) {
            try {
                db.update("DELETE FROM sp_sessions WHERE expires_at<=CURRENT_TIMESTAMP");
            } catch (Exception ignored) { }
        }
    }

    public static String tokenHash(String token) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) out.append(String.format("%02x", b));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
