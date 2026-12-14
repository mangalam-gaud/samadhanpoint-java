package com.samadhanpoint.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.samadhanpoint.security.PasswordHasher;
import com.samadhanpoint.security.SessionStore;
import com.samadhanpoint.triage.TriageEngine;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Handles citizen registration, login with transparent PBKDF2 hash upgrade,
 * persistent sessions, profile updates, and OTP password reset with brute-force lockout.
 */
@Service
public class AuthService {
    private static final int MAX_OTP_ATTEMPTS = 5;

    private final JdbcTemplate db;
    private final SessionStore sessionStore;
    private final UserAdminService userAdminService;
    private final AuditService auditService;
    private final SecureRandom secureRandom = new SecureRandom();
    private final boolean demoOtpPreview = !"false".equalsIgnoreCase(System.getenv().getOrDefault("SP_DEMO_OTP_PREVIEW", "true"));

    @Autowired
    public AuthService(JdbcTemplate db, ObjectMapper mapper, UserAdminService userAdminService, AuditService auditService) {
        this.db = db;
        this.sessionStore = new SessionStore(db, mapper);
        this.userAdminService = userAdminService;
        this.auditService = auditService;
    }

    public Map<String, Object> register(Map<String, Object> b,
                                        BiFunction<Double, Double, Map<String, Object>> reverseGeocoder,
                                        Function<String, Map<String, Object>> wardLookup) {
        String name = safe(b, "name").trim();
        String email = safe(b, "email").trim().toLowerCase(Locale.ROOT);
        String phone = safe(b, "phone").trim();
        String password = safe(b, "password");
        String address = safe(b, "address").trim();
        String pincode = safe(b, "pincode").trim();
        Map<String, Object> regGps = b.get("location") instanceof Map<?, ?> m ? toStringMap(m) : Map.of();
        Double regLat = numberObject(regGps.get("latitude"));
        Double regLon = numberObject(regGps.get("longitude"));
        if (regLat != null && regLon != null) {
            Map<String, Object> resolved = reverseGeocoder.apply(regLat, regLon);
            if (!resolved.isEmpty() && Boolean.TRUE.equals(resolved.get("resolved"))) {
                pincode = safe(resolved, "pincode", pincode);
                if (address.isBlank()) address = safe(resolved, "address");
            }
        }
        String language = safe(b, "preferredLanguage", "en");
        if (!Set.of("en", "hi", "mr").contains(language)) language = "en";
        if (name.isBlank() || email.isBlank() || password.length() < 6 || pincode.isBlank()) {
            return error("Name, email, password (6+ characters) and pincode are required.");
        }
        if (!email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) return error("Enter a valid email address.");
        Map<String, Object> location = wardLookup.apply(pincode);
        if (location == null) return error("Pincode is not mapped. Try 400063, 400064, 400067 or another supported Mumbai demo pincode.");
        String id = "USR-" + UUID.randomUUID();
        try {
            db.update("INSERT INTO sp_users(id,username,email,password_value,full_name,phone,role,department,ward_jurisdiction,preferred_language,address,pincode,zone,blocked) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,false)",
                    id, email, email, PasswordHasher.hash(password), name, phone, "CITIZEN", TriageEngine.DEPARTMENT.get("OTHER"),
                    location.get("ward") + " / " + location.get("zone"), language, address, pincode, location.get("zone"));
            Map<String, Object> user = userAdminService.userRow(db.queryForMap("SELECT * FROM sp_users WHERE id=?", id));
            return sessionResponse(user);
        } catch (Exception e) {
            String msg = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            return error(msg.contains("duplicate") || msg.contains("unique") ? "Email already registered." : "Registration failed. Please try again.");
        }
    }

    public Map<String, Object> login(String username, String password) {
        String q = safe(username).trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM sp_users WHERE lower(username)=? OR lower(email)=? LIMIT 1", q, q);
        if (rows.isEmpty()) return error("Invalid username/email or password.");
        Map<String, Object> row = rows.get(0);
        if (Boolean.TRUE.equals(row.get("blocked"))) return error("This account is blocked.");
        String storedHash = String.valueOf(row.get("password_value"));
        if (!PasswordHasher.matches(password, storedHash)) return error("Invalid username/email or password.");
        if (PasswordHasher.needsUpgrade(storedHash)) {
            db.update("UPDATE sp_users SET password_value=? WHERE id=?", PasswordHasher.hash(password), row.get("id"));
        }
        db.update("UPDATE sp_users SET last_login_at=CURRENT_TIMESTAMP WHERE id=?", row.get("id"));
        return sessionResponse(userAdminService.userRow(db.queryForMap("SELECT * FROM sp_users WHERE id=?", row.get("id"))));
    }

    public Map<String, Object> session(String token) {
        return sessionStore.get(token);
    }

    public void logout(String token) {
        sessionStore.remove(token);
    }

    @Transactional
    public Map<String, Object> updateProfile(Map<String, Object> body, Map<String, Object> user,
                                             Function<String, Map<String, Object>> wardLookup) {
        if (user == null) return error("Unauthorized");
        String id = safe(user, "id");
        String language = safe(body, "preferredLanguage", safe(user, "preferredLanguage", "en"));
        if (!Set.of("en", "hi", "mr").contains(language)) language = "en";
        String pincode = safe(body, "pincode", safe(user, "pincode"));
        Map<String, Object> loc = pincode.isBlank() ? null : wardLookup.apply(pincode);
        if (!pincode.isBlank() && loc == null) return error("Pincode is not mapped in the demo ward directory.");
        String ward = loc == null ? safe(user, "wardJurisdiction", "ALL_WARDS") : safe(loc, "ward") + " / " + safe(loc, "zone");
        db.update("UPDATE sp_users SET full_name=COALESCE(?,full_name),phone=COALESCE(?,phone),address=COALESCE(?,address),pincode=COALESCE(?,pincode),zone=COALESCE(?,zone),ward_jurisdiction=COALESCE(?,ward_jurisdiction),preferred_language=COALESCE(?,preferred_language) WHERE id=?",
                nullable(body, "name"), nullable(body, "phone"), nullable(body, "address"), nullable(body, "pincode"),
                loc == null ? null : safe(loc, "zone"), ward, language, id);
        Map<String, Object> fresh = userAdminService.userRow(db.queryForMap("SELECT * FROM sp_users WHERE id=?", id));
        sessionStore.removeByUserId(id);
        String token = sessionStore.create(fresh);
        fresh.put("token", token);
        auditService.record(id, id, "PROFILE_UPDATED", Map.of("language", language, "ward", ward));
        return Map.of("success", true, "token", token, "userSession", fresh);
    }

    public Map<String, Object> requestPasswordOtp(Map<String, Object> body) {
        String identifier = safe(body, "identifier").trim().toLowerCase(Locale.ROOT);
        if (identifier.isBlank()) return error("Enter your username or email.");
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id,username,email,role,full_name FROM sp_users WHERE LOWER(username)=? OR LOWER(email)=? LIMIT 1",
                identifier, identifier);
        if (rows.isEmpty()) return error("No account was found for that username/email.");
        Map<String, Object> row = rows.get(0);
        String otp = String.format("%06d", secureRandom.nextInt(1_000_000));
        db.update("DELETE FROM sp_password_otps WHERE user_id=?", row.get("id"));
        db.update("INSERT INTO sp_password_otps(id,user_id,otp_hash,expires_at,used,attempts) VALUES(?,?,?,CURRENT_TIMESTAMP + INTERVAL '10 minutes',false,0)",
                "OTP-" + UUID.randomUUID(), row.get("id"), PasswordHasher.hash(otp));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Verification code generated. It expires in 10 minutes.");
        out.put("destination", maskEmail(safe(row, "email")));
        out.put("expiresInSeconds", 600);
        if (demoOtpPreview) out.put("otpPreview", otp);
        return out;
    }

    public Map<String, Object> resetPasswordWithOtp(Map<String, Object> body) {
        String identifier = safe(body, "identifier").trim().toLowerCase(Locale.ROOT);
        String otp = safe(body, "otp").trim();
        String newPassword = safe(body, "newPassword");
        if (identifier.isBlank() || otp.isBlank() || newPassword.length() < 6) {
            return error("Username/email, OTP and a 6+ character new password are required.");
        }
        List<Map<String, Object>> users = db.queryForList(
                "SELECT id,email FROM sp_users WHERE LOWER(username)=? OR LOWER(email)=? LIMIT 1", identifier, identifier);
        if (users.isEmpty()) return error("Invalid verification request.");
        String userId = safe(users.get(0), "id");
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id,otp_hash,attempts FROM sp_password_otps WHERE user_id=? AND used=false AND expires_at>CURRENT_TIMESTAMP ORDER BY expires_at DESC LIMIT 1",
                userId);
        if (rows.isEmpty()) return error("OTP is invalid or expired. Request a new OTP.");
        Map<String, Object> row = rows.get(0);
        int attempts = row.get("attempts") instanceof Number n ? n.intValue() : 0;
        if (attempts >= MAX_OTP_ATTEMPTS) {
            db.update("UPDATE sp_password_otps SET used=true WHERE id=?", row.get("id"));
            return error("Too many incorrect OTP attempts. Request a new OTP.");
        }
        if (!PasswordHasher.matches(otp, safe(row, "otp_hash"))) {
            db.update("UPDATE sp_password_otps SET attempts=attempts+1 WHERE id=?", row.get("id"));
            return error("Incorrect OTP.");
        }
        db.update("UPDATE sp_users SET password_value=? WHERE id=?", PasswordHasher.hash(newPassword), userId);
        db.update("UPDATE sp_password_otps SET used=true WHERE id=?", row.get("id"));
        auditService.record(null, userId, "PASSWORD_RESET", Map.of("channel", "in-app-otp"));
        return Map.of("success", true, "message", "Password reset successfully. You can sign in now.");
    }

    private Map<String, Object> sessionResponse(Map<String, Object> user) {
        String token = sessionStore.create(user);
        user.put("token", token);
        return Map.of("success", true, "token", token, "userSession", user);
    }

    private String maskEmail(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) return "your registered contact";
        String[] p = email.split("@", 2);
        String local = p[0];
        String masked = local.length() <= 2 ? local.charAt(0) + "***" : local.substring(0, 1) + "***" + local.substring(local.length() - 1);
        return masked + "@" + p[1];
    }

    private Map<String, Object> error(String message) { return Map.of("success", false, "error", message); }
    private String safe(Map<?, ?> map, String key) { return safe(map, key, ""); }
    private String safe(Map<?, ?> map, String key, String fallback) { if (map == null) return fallback; Object v = map.get(key); return v == null ? fallback : String.valueOf(v); }
    private String safe(String value) { return value == null ? "" : value; }
    private String nullable(Map<String, Object> map, String key) { Object v = map == null ? null : map.get(key); return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v); }
    private Map<String, Object> toStringMap(Map<?, ?> source) { Map<String, Object> out = new LinkedHashMap<>(); if (source != null) source.forEach((k, v) -> out.put(String.valueOf(k), v)); return out; }
    private Double numberObject(Object value) { if (value instanceof Number n) return n.doubleValue(); try { return value == null ? null : Double.parseDouble(String.valueOf(value)); } catch (Exception e) { return null; } }
}
