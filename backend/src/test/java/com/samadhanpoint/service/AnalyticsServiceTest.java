package com.samadhanpoint.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AnalyticsServiceTest {
    @Test
    void adminWardOverviewRequiresAdminAndAggregatesBatchResults() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AuditService audit = mock(AuditService.class);
        AnalyticsService svc = new AnalyticsService(db, new ObjectMapper(), audit);

        assertEquals(false, svc.adminWardOverview(Map.of("id", "C1", "role", "CITIZEN")).get("success"));

        when(db.queryForList(contains("FROM sp_grievances GROUP BY ward"))).thenReturn(List.of(
                Map.of("ward", "Ward A / Zone 1", "total", 10, "open", 4, "resolved", 6, "breached", 1, "critical", 2, "high", 3)
        ));
        when(db.queryForList(contains("FROM sp_users WHERE blocked=false"))).thenReturn(List.of(
                Map.of("ward_jurisdiction", "Ward A / Zone 1", "role", "WORKER", "cnt", 2)
        ));
        when(db.queryForList(contains("GROUP BY ward,assigned_department"))).thenReturn(List.of());
        when(db.queryForList(contains("GROUP BY ward,category"))).thenReturn(List.of());
        when(db.queryForList(contains("FROM sp_wards WHERE active=true"))).thenReturn(List.of(
                Map.of("id", "W01", "code", "A", "name", "Ward A", "zone", "Zone 1")
        ));

        Map<String, Object> res = svc.adminWardOverview(Map.of("id", "A1", "role", "ADMIN"));
        assertEquals(true, res.get("success"));
        assertEquals(1, res.get("wardCount"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> wards = (List<Map<String, Object>>) res.get("wards");
        assertEquals(60.0, wards.get(0).get("resolutionRate"));
        assertEquals(2, wards.get(0).get("workers"));
    }

    @Test
    void widgetPreferencesValidatesTenWidgets() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AuditService audit = mock(AuditService.class);
        AnalyticsService svc = new AnalyticsService(db, new ObjectMapper(), audit);

        Map<String, Object> bad = svc.saveAdminWidgetPreferences(Map.of("order", List.of(0, 1), "pinned", List.of(0)), Map.of("id", "A1", "role", "ADMIN"));
        assertEquals(false, bad.get("success"));

        Map<String, Object> ok = svc.saveAdminWidgetPreferences(
                Map.of("order", List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), "pinned", List.of(0, 1)),
                Map.of("id", "A1", "role", "ADMIN"));
        assertEquals(true, ok.get("success"));
        verify(audit).record(eq("A1"), eq("A1"), eq("ADMIN_WIDGETS_UPDATED"), any());
    }
}
