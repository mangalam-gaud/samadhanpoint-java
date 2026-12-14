package com.samadhanpoint.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SessionStoreTest {
    @Test
    void createGetAndRemoveLifecycle() {
        SessionStore store = new SessionStore();
        String token = store.create(Map.of("id", "USR-1", "role", "CITIZEN"));
        assertNotNull(token);
        assertTrue(token.length() >= 32);
        assertEquals("CITIZEN", store.get(token).get("role"));
        assertEquals(1, store.activeCount());

        store.remove(token);
        assertNull(store.get(token));
        assertEquals(0, store.activeCount());
    }

    @Test
    void expiredSessionIsEvicted() {
        AtomicLong now = new AtomicLong(1_000_000L);
        Clock mutableClock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now.get()); }
        };
        SessionStore store = new SessionStore(mutableClock, 1000L);
        String token = store.create(Map.of("id", "USR-2", "role", "ADMIN"));
        assertNotNull(store.get(token));

        now.addAndGet(2000L);
        assertNull(store.get(token));
    }

    @Test
    void persistsHashedTokenAndReloadsFromDbOnCacheMiss() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        ObjectMapper mapper = new ObjectMapper();
        SessionStore writer = new SessionStore(db, mapper);

        String token = writer.create(Map.of("id", "USR-9", "role", "ADMIN"));
        String expectedHash = SessionStore.tokenHash(token);
        verify(db).update(contains("INSERT INTO sp_sessions"), eq(expectedHash), eq("USR-9"), contains("ADMIN"), any(Timestamp.class));

        when(db.queryForList(contains("FROM sp_sessions"), eq(expectedHash)))
                .thenReturn(List.of(Map.of(
                        "session_json", "{\"id\":\"USR-9\",\"role\":\"ADMIN\"}",
                        "expires_at", new Timestamp(System.currentTimeMillis() + 60_000L)
                )));

        SessionStore restartedInstance = new SessionStore(db, mapper);
        Map<String, Object> loaded = restartedInstance.get(token);
        assertNotNull(loaded);
        assertEquals("ADMIN", loaded.get("role"));
        assertEquals("USR-9", loaded.get("id"));
    }
}
