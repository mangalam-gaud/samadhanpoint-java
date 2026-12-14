package com.samadhanpoint.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class NotificationServiceTest {
    @Test
    void notifyUserPersistsAndSubscribeCreatesEmitter() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForObject(anyString(), eq(Integer.class), eq("USR-1"))).thenReturn(2);

        NotificationService ns = new NotificationService(db);
        SseEmitter emitter = ns.subscribe("USR-1");
        assertNotNull(emitter);
        assertEquals(2, ns.unreadCount("USR-1"));

        ns.notifyUser("USR-1", "Test Title", "Test Body", "INFO");
        verify(db).update(contains("INSERT INTO sp_notifications"), anyString(), eq("USR-1"), eq("Test Title"), eq("Test Body"), eq("INFO"));
    }

    @Test
    void markReadRequiresAuthenticatedUser() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        NotificationService ns = new NotificationService(db);
        assertEquals(false, ns.markRead("N1", "").get("success"));
        assertEquals(true, ns.markRead("N1", "USR-1").get("success"));
        verify(db).update(contains("UPDATE sp_notifications"), eq("N1"), eq("USR-1"));
    }
}
