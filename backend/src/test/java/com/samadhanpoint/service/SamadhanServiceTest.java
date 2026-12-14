package com.samadhanpoint.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.samadhanpoint.security.PasswordHasher;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SamadhanServiceTest {
    @Test
    void otpLocksOutAfterFiveFailedAttempts() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        SamadhanService svc = new SamadhanService(db, new ObjectMapper());

        when(db.queryForList(contains("FROM sp_users WHERE LOWER(username)"), eq("u@test.com"), eq("u@test.com")))
                .thenReturn(List.of(Map.of("id", "U1", "email", "u@test.com")));
        when(db.queryForList(contains("FROM sp_password_otps"), eq("U1")))
                .thenReturn(List.of(Map.of("id", "OTP-1", "otp_hash", PasswordHasher.hash("123456"), "attempts", 5)));

        Map<String, Object> res = svc.resetPasswordWithOtp(Map.of(
                "identifier", "u@test.com",
                "otp", "123456",
                "newPassword", "NewPass@123"
        ));
        assertEquals(false, res.get("success"));
        assertTrue(String.valueOf(res.get("error")).contains("Too many"));
        verify(db).update(contains("UPDATE sp_password_otps SET used=true"), eq("OTP-1"));
    }

    @Test
    void workerCannotCloseComplaintDirectly() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        SamadhanService svc = new SamadhanService(db, new ObjectMapper());

        when(db.queryForObject(eq("SELECT COUNT(*) FROM sp_wards"), eq(Integer.class))).thenReturn(24);
        when(db.queryForList(contains("FROM sp_grievances ORDER BY created_at ASC"))).thenReturn(List.of());
        when(db.queryForList(contains("FROM sp_users WHERE blocked=false"))).thenReturn(List.of());
        when(db.queryForList(contains("FROM sp_grievances WHERE id=? OR tracking_code=?"), eq("G1"), eq("G1")))
                .thenReturn(List.of(Map.of(
                        "id", "G1",
                        "tracking_code", "MUM-2026-000001",
                        "assigned_worker_id", "W1",
                        "status", "IN_PROGRESS",
                        "ward", "Ward A / Zone 1",
                        "sla_hours", 48
                )));

        Map<String, Object> res = svc.update("G1", Map.of("status", "CLOSED"), Map.of("id", "W1", "role", "WORKER"));
        assertEquals(false, res.get("success"));
        assertTrue(String.valueOf(res.get("error")).contains("Worker cannot close"));
    }
}
