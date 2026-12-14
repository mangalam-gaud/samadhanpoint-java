package com.samadhanpoint.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UserAdminServiceTest {
    @Test
    void citizenPasswordResetIsBlockedForAdmin() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AuditService audit = mock(AuditService.class);
        UserAdminService svc = new UserAdminService(db, audit);

        Map<String, Object> res = svc.adminResetPassword(
                "CIT-1",
                Map.of("role", "CITIZEN", "newPassword", "NewPass@123"),
                Map.of("id", "A1", "role", "ADMIN"));
        assertEquals(false, res.get("success"));
        assertTrue(String.valueOf(res.get("error")).contains("Citizen passwords"));
    }

    @Test
    void departmentHeadRequiresSpecificWardNotAllWards() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AuditService audit = mock(AuditService.class);
        UserAdminService svc = new UserAdminService(db, audit);

        Map<String, Object> res = svc.managedCreate(
                Map.of("role", "DEPARTMENT_HEAD", "email", "head@test.com", "department", "Dept", "ward", "ALL_WARDS"),
                Map.of("id", "A1", "role", "ADMIN"));
        assertEquals(false, res.get("success"));
        assertTrue(String.valueOf(res.get("error")).contains("specific ward"));
    }

    @Test
    void departmentDeleteRejectsWhenComplaintsExist() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AuditService audit = mock(AuditService.class);
        when(db.queryForObject(contains("FROM sp_grievances"), eq(Integer.class), eq("D1"))).thenReturn(3);

        UserAdminService svc = new UserAdminService(db, audit);
        Map<String, Object> res = svc.departmentDelete("D1", Map.of("id", "A1", "role", "ADMIN"));
        assertEquals(false, res.get("success"));
        verify(db, never()).update(contains("DELETE FROM sp_departments"), anyString());
    }
}
