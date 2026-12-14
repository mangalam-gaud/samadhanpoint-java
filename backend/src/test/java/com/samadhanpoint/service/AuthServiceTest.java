package com.samadhanpoint.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.samadhanpoint.security.PasswordHasher;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthServiceTest {
    @Test
    void loginRejectsBlockedUserAndUpgradesLegacySha256Hash() throws Exception {
        JdbcTemplate db = mock(JdbcTemplate.class);
        UserAdminService uas = new UserAdminService(db, mock(AuditService.class));
        AuthService auth = new AuthService(db, new ObjectMapper(), uas, mock(AuditService.class));

        when(db.queryForList(contains("FROM sp_users WHERE lower(username)"), eq("blocked@test.com"), eq("blocked@test.com")))
                .thenReturn(List.of(Map.of("id", "U0", "blocked", true, "password_value", "x")));
        assertEquals(false, auth.login("blocked@test.com", "pass").get("success"));

        byte[] sha = MessageDigest.getInstance("SHA-256").digest("Legacy@123".getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : sha) sb.append(String.format("%02x", b));
        String legacyHash = sb.toString();

        when(db.queryForList(contains("FROM sp_users WHERE lower(username)"), eq("u@test.com"), eq("u@test.com")))
                .thenReturn(List.of(Map.of("id", "U1", "blocked", false, "password_value", legacyHash)));
        when(db.queryForMap(contains("FROM sp_users WHERE id=?"), eq("U1")))
                .thenReturn(Map.of("id", "U1", "username", "u@test.com", "email", "u@test.com", "full_name", "User", "role", "CITIZEN"));

        Map<String, Object> res = auth.login("u@test.com", "Legacy@123");
        assertEquals(true, res.get("success"));
        assertNotNull(res.get("token"));
        verify(db).update(contains("UPDATE sp_users SET password_value=?"), startsWith("pbkdf2$"), eq("U1"));
    }
}
