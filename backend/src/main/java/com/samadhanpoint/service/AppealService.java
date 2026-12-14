package com.samadhanpoint.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Manages citizen grievance appeals and human-review reopen/reject decisions.
 */
@Service
public class AppealService {
    private final JdbcTemplate db;
    private final NotificationService notificationService;
    private final AuditService auditService;

    @FunctionalInterface
    public interface WorkerAutoAssigner {
        void assignIfMissing(String grievanceId, String department, String ward, Map<String, Object> actor);
    }

    public AppealService(JdbcTemplate db, NotificationService notificationService, AuditService auditService) {
        this.db = db;
        this.notificationService = notificationService;
        this.auditService = auditService;
    }

    @Transactional
    public Map<String, Object> createAppeal(String id, Map<String, Object> body, Map<String, Object> user, Map<String, Object> grievance) {
        if (grievance == null) return error("Complaint not found.");
        if (!isRole(user, "CITIZEN") || !Objects.equals(safe(grievance, "userId"), safe(user, "id"))) {
            return error("You can appeal only your own complaint.");
        }
        if (!Set.of("RESOLVED", "COMPLETED", "CLOSED").contains(safe(grievance, "status"))) {
            return error("Appeal becomes available after resolution.");
        }
        String reason = safe(body, "reason").trim();
        if (reason.isBlank()) return error("Appeal reason is required.");
        Integer activeAppeal = db.queryForObject(
                "SELECT COUNT(*) FROM sp_appeals WHERE grievance_id=? AND status='SUBMITTED'", Integer.class, id);
        if (activeAppeal != null && activeAppeal > 0) {
            return error("An appeal is already submitted for this complaint and is awaiting review.");
        }
        String aid = UUID.randomUUID().toString();
        db.update("INSERT INTO sp_appeals(id,grievance_id,citizen_id,reason,evidence,status) VALUES(?,?,?,?,?,'SUBMITTED')",
                aid, id, user.get("id"), reason, nullable(body, "evidence"));
        db.update("UPDATE sp_grievances SET appeal_status='SUBMITTED',appeal_reason=?,updated_at=CURRENT_TIMESTAMP WHERE id=?", reason, id);
        auditService.record(safe(user, "id"), id, "APPEAL_SUBMITTED", Map.of("appealId", aid));
        notificationService.notifyDepartmentHeads(safe(grievance, "assignedDepartment"), safe(grievance, "wardJurisdiction"),
                "New appeal requires review", safe(grievance, "trackingCode") + " has a citizen appeal waiting for human review.", "APPEAL");
        notificationService.notifyRole("ADMIN", "New citizen appeal", safe(grievance, "trackingCode") + " has a new appeal requiring review.", "APPEAL");
        notificationService.notifyRole("AUDITOR", "New appeal recorded", safe(grievance, "trackingCode") + " has a new appeal for review.", "AUDIT");
        return Map.of("success", true, "data", appeal(aid));
    }

    public List<Map<String, Object>> appeals(Map<String, Object> user) {
        if (user == null) return List.of();
        String role = safe(user, "role");
        if ("WORKER".equals(role)) return List.of();
        List<Map<String, Object>> rows;
        if ("CITIZEN".equals(role)) {
            rows = db.queryForList("SELECT * FROM sp_appeals WHERE citizen_id=? ORDER BY created_at DESC", user.get("id"));
        } else {
            rows = db.queryForList(
                "SELECT a.*, g.assigned_department, g.ward FROM sp_appeals a " +
                "LEFT JOIN sp_grievances g ON g.id=a.grievance_id ORDER BY a.created_at DESC");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if ("DEPARTMENT_HEAD".equals(role)) {
                if (!sameScope(safe(row, "assigned_department"), safe(user, "department"))
                        || !sameScope(safe(row, "ward"), safe(user, "wardJurisdiction"))) continue;
            }
            out.add(appealRow(row));
        }
        return out;
    }

    @Transactional
    public Map<String, Object> reviewAppeal(String id, Map<String, Object> body, Map<String, Object> user,
                                            java.util.function.Function<String, Map<String, Object>> grievanceLoader,
                                            WorkerAutoAssigner autoAssigner) {
        if (!isAnyRole(user, "ADMIN", "DEPARTMENT_HEAD")) return error("Only Admin or Department Head can review appeals.");
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM sp_appeals WHERE id=?", id);
        if (rows.isEmpty()) return error("Appeal not found.");
        String status = safe(body, "status", "REOPENED").toUpperCase(Locale.ROOT);
        if (!Set.of("APPROVED", "REJECTED", "REOPENED").contains(status)) return error("Invalid appeal status.");
        String grievanceId = String.valueOf(rows.get(0).get("grievance_id"));
        Map<String, Object> grievance = grievanceLoader.apply(grievanceId);
        if (isRole(user, "DEPARTMENT_HEAD") && (grievance == null
                || !sameScope(safe(grievance, "assignedDepartment"), safe(user, "department"))
                || !sameScope(safe(grievance, "wardJurisdiction"), safe(user, "wardJurisdiction")))) {
            return error("Appeal belongs to another department or ward.");
        }
        db.update("UPDATE sp_appeals SET status=?,reviewer_id=?,reviewer_note=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                status, user.get("id"), safe(body, "reviewerNote"), id);
        boolean reopen = "APPROVED".equals(status) || "REOPENED".equals(status);
        String nextComplaintStatus = reopen ? "REOPENED" : safe(grievance, "status", "RESOLVED");
        db.update("UPDATE sp_grievances SET appeal_status=?,status=?,resolved_at=CASE WHEN ? THEN NULL ELSE resolved_at END,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                status, nextComplaintStatus, reopen, grievanceId);
        if (reopen && (grievance == null || safe(grievance, "assignedWorkerId").isBlank())) {
            autoAssigner.assignIfMissing(grievanceId, safe(grievance, "assignedDepartment"), safe(grievance, "wardJurisdiction"), user);
        }
        db.update("INSERT INTO sp_complaint_updates(id,grievance_id,actor_id,status,note,evidence,created_at) VALUES(?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID().toString(), grievanceId, user.get("id"), nextComplaintStatus,
                "Appeal " + status.toLowerCase(Locale.ROOT) + " by human reviewer"
                        + (reopen ? "; complaint reopened for corrective action" : "; complaint remains in its existing state"), null);
        auditService.record(safe(user, "id"), grievanceId, "APPEAL_REVIEWED",
                Map.of("appealId", id, "status", status, "complaintStatus", nextComplaintStatus));
        notificationService.notifyUser(safe(grievance, "userId"), "Appeal reviewed",
                safe(grievance, "trackingCode") + " appeal was " + status.toLowerCase(Locale.ROOT) + ".", "APPEAL");
        notificationService.notifyRole("AUDITOR", "Appeal reviewed",
                safe(grievance, "trackingCode") + " appeal was " + status.toLowerCase(Locale.ROOT) + ".", "AUDIT");
        if (reopen && !safe(grievance, "assignedWorkerId").isBlank()) {
            notificationService.notifyUser(safe(grievance, "assignedWorkerId"), "Task reopened",
                    safe(grievance, "trackingCode") + " was reopened after appeal review.", "TASK");
        }
        if (reopen) {
            notificationService.notifyDepartmentHeads(safe(grievance, "assignedDepartment"), safe(grievance, "wardJurisdiction"),
                    "Appeal approved - action required", safe(grievance, "trackingCode") + " was reopened after an approved appeal.", "APPEAL");
        }
        return Map.of("success", true, "data", appeal(id), "complaintStatus", nextComplaintStatus);
    }

    private Map<String, Object> appeal(String id) {
        return appealRow(db.queryForMap("SELECT * FROM sp_appeals WHERE id=?", id));
    }

    private Map<String, Object> appealRow(Map<String, Object> row) {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("id", row.get("id")); a.put("grievanceId", row.get("grievance_id")); a.put("citizenId", row.get("citizen_id"));
        a.put("reason", row.get("reason")); a.put("evidence", safe(row, "evidence")); a.put("status", row.get("status"));
        a.put("reviewerNote", safe(row, "reviewer_note")); a.put("createdAt", row.get("created_at")); a.put("updatedAt", row.get("updated_at"));
        return a;
    }

    private Map<String, Object> error(String msg) { return Map.of("success", false, "error", msg); }
    private boolean isRole(Map<String, Object> user, String role) { return user != null && role != null && role.equals(safe(user, "role")); }
    private boolean isAnyRole(Map<String, Object> user, String... roles) {
        if (user == null || roles == null) return false;
        String r = safe(user, "role");
        for (String x : roles) if (x != null && x.equals(r)) return true;
        return false;
    }
    private boolean sameScope(String a, String b) { return normalizeScope(a).equalsIgnoreCase(normalizeScope(b)); }
    private String normalizeScope(String value) { return safe(value).trim().replaceAll("\\s*/\\s*", " / ").replaceAll("\\s+", " "); }
    private String safe(Map<?, ?> map, String key) { return safe(map, key, ""); }
    private String safe(Map<?, ?> map, String key, String fallback) { if (map == null) return fallback; Object v = map.get(key); return v == null ? fallback : String.valueOf(v); }
    private String safe(String value) { return value == null ? "" : value; }
    private String nullable(Map<String, Object> map, String key) { Object v = map == null ? null : map.get(key); return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v); }
}
