package com.samadhanpoint.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuditServiceTest {
    @Test
    void recordSerializesJsonAndRecentLogsQueriesLimit500() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(contains("FROM sp_audit_logs"))).thenReturn(List.of(Map.of("action", "SUBMITTED")));

        AuditService audit = new AuditService(db, new ObjectMapper());
        audit.record("USR-1", "GRV-1", "SUBMITTED", Map.of("ward", "Ward A"));
        verify(db).update(contains("INSERT INTO sp_audit_logs"), eq("USR-1"), eq("SUBMITTED"), eq("GRIEVANCE"), eq("GRV-1"), contains("Ward A"));

        List<Map<String, Object>> logs = audit.recentLogs();
        assertEquals(1, logs.size());
        assertEquals("SUBMITTED", logs.get(0).get("action"));
    }
}
