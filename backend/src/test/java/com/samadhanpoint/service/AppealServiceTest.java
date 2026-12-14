package com.samadhanpoint.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AppealServiceTest {
    @Test
    void citizenCannotAppealUnresolvedComplaint() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AppealService svc = new AppealService(db, mock(NotificationService.class), mock(AuditService.class));

        Map<String, Object> res = svc.createAppeal(
                "G1",
                Map.of("reason", "Still broken"),
                Map.of("id", "C1", "role", "CITIZEN"),
                Map.of("id", "G1", "userId", "C1", "status", "IN_PROGRESS"));
        assertEquals(false, res.get("success"));
        assertTrue(String.valueOf(res.get("error")).contains("after resolution"));
    }

    @Test
    void reviewAppealApproveReopensComplaint() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        NotificationService ns = mock(NotificationService.class);
        AuditService audit = mock(AuditService.class);
        AppealService svc = new AppealService(db, ns, audit);

        when(db.queryForList(contains("FROM sp_appeals WHERE id=?"), eq("AP-1")))
                .thenReturn(List.of(Map.of("id", "AP-1", "grievance_id", "G1")));
        when(db.queryForMap(contains("FROM sp_appeals WHERE id=?"), eq("AP-1")))
                .thenReturn(Map.of("id", "AP-1", "grievance_id", "G1", "citizen_id", "C1", "reason", "Incomplete", "status", "APPROVED"));

        Map<String, Object> grievance = Map.of(
                "id", "G1", "trackingCode", "MUM-2026-000001", "userId", "C1",
                "assignedDepartment", "Dept", "wardJurisdiction", "Ward A / Zone 1",
                "assignedWorkerId", "W1", "status", "RESOLVED");

        Map<String, Object> res = svc.reviewAppeal(
                "AP-1",
                Map.of("status", "APPROVED", "reviewerNote", "Valid"),
                Map.of("id", "A1", "role", "ADMIN"),
                id -> grievance,
                (gid, d, w, act) -> {});

        assertEquals(true, res.get("success"));
        assertEquals("REOPENED", res.get("complaintStatus"));
        verify(audit).record(eq("A1"), eq("G1"), eq("APPEAL_REVIEWED"), any());
    }
}
