package com.samadhanpoint.service;

import com.samadhanpoint.security.PasswordHasher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Manages user CRUD, role/ward scoping, admin password resets, and department master records.
 */
@Service
public class UserAdminService {
    private final JdbcTemplate db;
    private final AuditService auditService;

    public UserAdminService(JdbcTemplate db, AuditService auditService) {
        this.db = db;
        this.auditService = auditService;
    }

    public List<Map<String, Object>> managedUsers() {
        Map<String, Map<String, Object>> workerStats = new HashMap<>();
        for (Map<String, Object> r : db.queryForList(
                "SELECT assigned_worker_id,COUNT(*) AS total," +
                "SUM(CASE WHEN status IN ('RESOLVED','COMPLETED','CLOSED') THEN 1 ELSE 0 END) AS completed " +
                "FROM sp_grievances WHERE assigned_worker_id IS NOT NULL GROUP BY assigned_worker_id")) {
            workerStats.put(safe(r, "assigned_worker_id"), r);
        }
        Map<String, Map<String, Object>> citizenStats = new HashMap<>();
        for (Map<String, Object> r : db.queryForList(
                "SELECT user_id,COUNT(*) AS total," +
                "SUM(CASE WHEN status IN ('RESOLVED','COMPLETED','CLOSED') THEN 1 ELSE 0 END) AS resolved " +
                "FROM sp_grievances WHERE user_id IS NOT NULL GROUP BY user_id")) {
            citizenStats.put(safe(r, "user_id"), r);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : db.queryForList("SELECT * FROM sp_users ORDER BY role,full_name")) {
            out.add(userRow(row, workerStats, citizenStats));
        }
        return out;
    }

    public List<Map<String, Object>> managedUsersFor(Map<String, Object> actor) {
        if (actor == null) return List.of();
        String role = safe(actor, "role");
        if ("ADMIN".equals(role)) return managedUsers();
        if ("DEPARTMENT_HEAD".equals(role)) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> row : db.queryForList(
                    "SELECT * FROM sp_users WHERE role='WORKER' AND department=? AND ward_jurisdiction=? AND blocked=false ORDER BY full_name",
                    actor.get("department"), actor.get("wardJurisdiction"))) {
                out.add(userRow(row));
            }
            return out;
        }
        return List.of();
    }

    public List<Map<String, Object>> departments() {
        return db.queryForList("SELECT id,code,name,sla_hours FROM sp_departments ORDER BY name");
    }

    public Map<String, Object> departmentCreate(Map<String, Object> body, Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return error("Admin only.");
        String code = safe(body, "code", "CUSTOM").toUpperCase(Locale.ROOT);
        db.update("INSERT INTO sp_departments(id,code,name,sla_hours) VALUES(?,?,?,?)",
                "D-" + UUID.randomUUID(), code, safe(body, "name", "New Department"), integer(body, "slaHours", 48));
        auditService.record(safe(actor, "id"), null, "DEPARTMENT_CREATED", body);
        return Map.of("success", true);
    }

    public Map<String, Object> departmentUpdate(String id, Map<String, Object> body, Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return error("Admin only.");
        db.update("UPDATE sp_departments SET name=COALESCE(?,name),sla_hours=COALESCE(?,sla_hours) WHERE id=?",
                nullable(body, "name"), body.get("slaHours"), id);
        auditService.record(safe(actor, "id"), id, "DEPARTMENT_UPDATED", body);
        return Map.of("success", true);
    }

    public Map<String, Object> departmentDelete(String id, Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return error("Admin only.");
        Integer n = db.queryForObject(
                "SELECT COUNT(*) FROM sp_grievances g JOIN sp_departments d ON d.name=g.assigned_department WHERE d.id=?",
                Integer.class, id);
        if (n != null && n > 0) return error("Department has linked complaints; keep it active for historical records.");
        db.update("DELETE FROM sp_departments WHERE id=?", id);
        auditService.record(safe(actor, "id"), id, "DEPARTMENT_DELETED", Map.of());
        return Map.of("success", true);
    }

    @Transactional
    public Map<String, Object> managedCreate(Map<String, Object> body, Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return error("Admin only.");
        String role = safe(body, "role", "CITIZEN").toUpperCase(Locale.ROOT);
        if (!Set.of("CITIZEN", "ADMIN", "DEPARTMENT_HEAD", "WORKER", "AUDITOR").contains(role)) return error("Invalid role.");
        String email = safe(body, "email").trim().toLowerCase(Locale.ROOT);
        if (email.isBlank()) return error("Email is required.");
        String username = safe(body, "username", email).trim().toLowerCase(Locale.ROOT);
        if (username.isBlank()) return error("Username is required.");
        String department = safe(body, "department").trim();
        String ward = safe(body, "ward", "ALL_WARDS").trim();
        String preferredLanguage = safe(body, "preferredLanguage", "en");
        if (!Set.of("en", "hi", "mr").contains(preferredLanguage)) return error("Only English, Hindi and Marathi are supported.");
        if ("DEPARTMENT_HEAD".equals(role)) {
            if (department.isBlank()) return error("Department is required for a Department Head.");
            if (ward.isBlank() || "ALL_WARDS".equalsIgnoreCase(ward)) return error("Department Head must be assigned to one specific ward, not ALL_WARDS.");
            Integer headExists = db.queryForObject(
                    "SELECT COUNT(*) FROM sp_users WHERE role='DEPARTMENT_HEAD' AND department=? AND ward_jurisdiction=? AND blocked=false",
                    Integer.class, department, ward);
            if (headExists != null && headExists > 0) return error("A Department Head already exists for this department and ward.");
        }
        Integer usernameExists = db.queryForObject("SELECT COUNT(*) FROM sp_users WHERE LOWER(username)=LOWER(?)", Integer.class, username);
        if (usernameExists != null && usernameExists > 0) return error("Username already exists: " + username);
        Integer emailExists = db.queryForObject("SELECT COUNT(*) FROM sp_users WHERE LOWER(email)=LOWER(?)", Integer.class, email);
        if (emailExists != null && emailExists > 0) return error("Email already exists: " + email);
        String id = "USR-" + UUID.randomUUID();
        try {
            db.update("INSERT INTO sp_users(id,username,email,password_value,full_name,phone,role,department,ward_jurisdiction,preferred_language,blocked) VALUES(?,?,?,?,?,?,?,?,?,?,false)",
                    id, username, email, PasswordHasher.hash(safe(body, "password", "Welcome@123")),
                    safe(body, "fullName", "New User"), safe(body, "phone"), role, department, ward, preferredLanguage);
            auditService.record(safe(actor, "id"), id, "USER_CREATED", Map.of("role", role, "department", department, "ward", ward));
            return Map.of("success", true, "data", userRow(db.queryForMap("SELECT * FROM sp_users WHERE id=?", id)));
        } catch (Exception e) {
            String msg = e.getMessage();
            if (msg == null || msg.isBlank()) msg = e.getClass().getSimpleName();
            return error("Unable to create user: " + msg);
        }
    }

    public Map<String, Object> adminResetPassword(String id, Map<String, Object> body, Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return error("Admin only.");
        String role = safe(body, "role").toUpperCase(Locale.ROOT);
        if ("CITIZEN".equals(role)) return error("Citizen passwords are not visible or admin-resettable from this panel.");
        String newPassword = safe(body, "newPassword");
        if (newPassword.length() < 6) return error("New password must contain at least 6 characters.");
        int exists = count("SELECT COUNT(*) FROM sp_users WHERE id=? AND role<>?", id, "CITIZEN");
        if (exists == 0) return error("User not found or password reset is restricted.");
        db.update("UPDATE sp_users SET password_value=? WHERE id=?", PasswordHasher.hash(newPassword), id);
        auditService.record(safe(actor, "id"), id, "ADMIN_PASSWORD_RESET", Map.of("role", role));
        return Map.of("success", true, "message", "Password reset successfully. Plaintext passwords are never stored or exposed.");
    }

    public Map<String, Object> managedUpdate(String id, Map<String, Object> body, Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return error("Admin only.");
        String role = safe(body, "role").toUpperCase(Locale.ROOT);
        String department = safe(body, "department").trim();
        String ward = safe(body, "ward", "ALL_WARDS").trim();
        String preferredLanguage = safe(body, "preferredLanguage", "en");
        if (!Set.of("en", "hi", "mr").contains(preferredLanguage)) return error("Only English, Hindi and Marathi are supported.");
        if ("DEPARTMENT_HEAD".equals(role)) {
            if (department.isBlank()) return error("Department is required for a Department Head.");
            if (ward.isBlank() || "ALL_WARDS".equalsIgnoreCase(ward)) return error("Department Head must be assigned to one specific ward, not ALL_WARDS.");
            Integer headExists = db.queryForObject(
                    "SELECT COUNT(*) FROM sp_users WHERE role='DEPARTMENT_HEAD' AND department=? AND ward_jurisdiction=? AND blocked=false AND id<>?",
                    Integer.class, department, ward, id);
            if (headExists != null && headExists > 0) return error("A Department Head already exists for this department and ward.");
        }
        db.update("UPDATE sp_users SET full_name=COALESCE(?,full_name),phone=COALESCE(?,phone),role=COALESCE(?,role),department=COALESCE(?,department),ward_jurisdiction=COALESCE(?,ward_jurisdiction),preferred_language=COALESCE(?,preferred_language),blocked=COALESCE(?,blocked) WHERE id=?",
                nullable(body, "fullName"), nullable(body, "phone"), nullable(body, "role"), nullable(body, "department"), nullable(body, "ward"), preferredLanguage, body.get("blocked"), id);
        auditService.record(safe(actor, "id"), id, "USER_UPDATED", body);
        return Map.of("success", true, "data", userRow(db.queryForMap("SELECT * FROM sp_users WHERE id=?", id)));
    }

    public Map<String, Object> managedDelete(String id, Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return error("Admin only.");
        db.update("UPDATE sp_users SET blocked=true WHERE id=?", id);
        auditService.record(safe(actor, "id"), id, "USER_DEACTIVATED", Map.of());
        return Map.of("success", true);
    }

    public Map<String, Object> userRow(Map<String, Object> row) {
        return userRow(row, null, null);
    }

    public Map<String, Object> userRow(Map<String, Object> row,
                                       Map<String, Map<String, Object>> workerStats,
                                       Map<String, Map<String, Object>> citizenStats) {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("id", row.get("id")); u.put("username", row.get("username")); u.put("email", row.get("email"));
        u.put("name", row.get("full_name")); u.put("fullName", row.get("full_name")); u.put("phone", row.get("phone"));
        u.put("role", row.get("role")); u.put("department", row.get("department")); u.put("wardJurisdiction", row.get("ward_jurisdiction"));
        u.put("preferredLanguage", row.get("preferred_language")); u.put("address", row.get("address")); u.put("pincode", row.get("pincode"));
        u.put("zone", row.get("zone")); u.put("blocked", row.get("blocked")); u.put("createdAt", row.get("created_at")); u.put("lastLoginAt", row.get("last_login_at"));
        String id = safe(row, "id");
        if ("WORKER".equals(safe(row, "role"))) {
            if (workerStats != null) {
                Map<String, Object> st = workerStats.getOrDefault(id, Map.of());
                int assigned = integer(st, "total", 0);
                int completed = integer(st, "completed", 0);
                u.put("assignedCount", assigned);
                u.put("completedCount", completed);
                u.put("pendingCount", Math.max(0, assigned - completed));
            } else {
                u.put("assignedCount", count("SELECT COUNT(*) FROM sp_grievances WHERE assigned_worker_id=?", id));
                u.put("completedCount", count("SELECT COUNT(*) FROM sp_grievances WHERE assigned_worker_id=? AND status IN ('RESOLVED','COMPLETED','CLOSED')", id));
                u.put("pendingCount", count("SELECT COUNT(*) FROM sp_grievances WHERE assigned_worker_id=? AND status NOT IN ('RESOLVED','COMPLETED','CLOSED')", id));
            }
        }
        if ("CITIZEN".equals(safe(row, "role"))) {
            if (citizenStats != null) {
                Map<String, Object> st = citizenStats.getOrDefault(id, Map.of());
                u.put("complaintCount", integer(st, "total", 0));
                u.put("resolvedCount", integer(st, "resolved", 0));
            } else {
                u.put("complaintCount", count("SELECT COUNT(*) FROM sp_grievances WHERE user_id=?", id));
                u.put("resolvedCount", count("SELECT COUNT(*) FROM sp_grievances WHERE user_id=? AND status IN ('RESOLVED','COMPLETED','CLOSED')", id));
            }
        }
        return u;
    }

    private int count(String sql, Object... params) {
        Integer n = db.queryForObject(sql, params, Integer.class);
        return n == null ? 0 : n;
    }

    private Map<String, Object> error(String msg) { return Map.of("success", false, "error", msg); }
    private boolean isRole(Map<String, Object> user, String role) { return user != null && role != null && role.equals(safe(user, "role")); }
    private String safe(Map<?, ?> map, String key) { return safe(map, key, ""); }
    private String safe(Map<?, ?> map, String key, String fallback) { if (map == null) return fallback; Object v = map.get(key); return v == null ? fallback : String.valueOf(v); }
    private String nullable(Map<String, Object> map, String key) { Object v = map == null ? null : map.get(key); return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v); }
    private int integer(Map<String, Object> map, String key, int fallback) { try { return Integer.parseInt(safe(map, key, String.valueOf(fallback))); } catch (Exception e) { return fallback; } }
}
