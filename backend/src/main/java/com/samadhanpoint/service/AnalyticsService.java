package com.samadhanpoint.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Provides role-scoped operational analytics, 24-ward overview aggregations,
 * department reports, and per-admin dashboard widget preferences.
 */
@Service
public class AnalyticsService {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final AuditService auditService;

    public AnalyticsService(JdbcTemplate db, ObjectMapper mapper, AuditService auditService) {
        this.db = db;
        this.mapper = mapper;
        this.auditService = auditService;
    }

    public Map<String, Object> adminWardOverview(Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return Map.of("success", false, "error", "Admin only.");

        Map<String, Map<String, Object>> wardStats = new HashMap<>();
        for (Map<String, Object> r : db.queryForList(
                "SELECT ward," +
                "COUNT(*) AS total," +
                "SUM(CASE WHEN status NOT IN ('RESOLVED','COMPLETED','CLOSED') THEN 1 ELSE 0 END) AS open," +
                "SUM(CASE WHEN status IN ('RESOLVED','COMPLETED','CLOSED') THEN 1 ELSE 0 END) AS resolved," +
                "SUM(CASE WHEN ((resolved_at IS NOT NULL AND resolved_at > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')) OR (resolved_at IS NULL AND CURRENT_TIMESTAMP > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour'))) THEN 1 ELSE 0 END) AS breached," +
                "SUM(CASE WHEN UPPER(COALESCE(priority,''))='CRITICAL' THEN 1 ELSE 0 END) AS critical," +
                "SUM(CASE WHEN UPPER(COALESCE(priority,''))='HIGH' THEN 1 ELSE 0 END) AS high " +
                "FROM sp_grievances GROUP BY ward")) {
            wardStats.put(safe(r, "ward"), r);
        }

        Map<String, Map<String, Integer>> userCounts = new HashMap<>();
        for (Map<String, Object> r : db.queryForList(
                "SELECT ward_jurisdiction,role,COUNT(*) AS cnt FROM sp_users WHERE blocked=false AND role IN ('WORKER','DEPARTMENT_HEAD') GROUP BY ward_jurisdiction,role")) {
            userCounts.computeIfAbsent(safe(r, "ward_jurisdiction"), k -> new HashMap<>())
                    .put(safe(r, "role"), r.get("cnt") instanceof Number n ? n.intValue() : 0);
        }

        Map<String, List<Map<String, Object>>> deptByWard = new HashMap<>();
        for (Map<String, Object> r : db.queryForList(
                "SELECT ward,COALESCE(NULLIF(assigned_department,''),'Routing pending') AS label,COUNT(*) AS count " +
                "FROM sp_grievances GROUP BY ward,assigned_department ORDER BY count DESC")) {
            List<Map<String, Object>> list = deptByWard.computeIfAbsent(safe(r, "ward"), k -> new ArrayList<>());
            if (list.size() < 4) list.add(Map.of("label", safe(r, "label"), "count", r.get("count")));
        }

        Map<String, List<Map<String, Object>>> catByWard = new HashMap<>();
        for (Map<String, Object> r : db.queryForList(
                "SELECT ward,COALESCE(category,'OTHER') AS label,COUNT(*) AS count " +
                "FROM sp_grievances GROUP BY ward,category ORDER BY count DESC")) {
            List<Map<String, Object>> list = catByWard.computeIfAbsent(safe(r, "ward"), k -> new ArrayList<>());
            if (list.size() < 4) list.add(Map.of("label", safe(r, "label"), "count", r.get("count")));
        }

        List<Map<String, Object>> wards = new ArrayList<>();
        for (Map<String, Object> master : db.queryForList("SELECT id,code,name,zone FROM sp_wards WHERE active=true ORDER BY id")) {
            String fullWard = safe(master, "name") + " / " + safe(master, "zone");
            Map<String, Object> st = wardStats.getOrDefault(fullWard, Map.of());
            Map<String, Integer> uc = userCounts.getOrDefault(fullWard, Map.of());
            int total = integer(st, "total", 0);
            int resolved = integer(st, "resolved", 0);
            Map<String, Object> x = new LinkedHashMap<>(master);
            x.put("ward", fullWard);
            x.put("zone", safe(master, "zone"));
            x.put("total", total);
            x.put("open", integer(st, "open", 0));
            x.put("resolved", resolved);
            x.put("breached", integer(st, "breached", 0));
            x.put("critical", integer(st, "critical", 0));
            x.put("high", integer(st, "high", 0));
            x.put("workers", uc.getOrDefault("WORKER", 0));
            x.put("departmentHeads", uc.getOrDefault("DEPARTMENT_HEAD", 0));
            x.put("departments", deptByWard.getOrDefault(fullWard, List.of()));
            x.put("categories", catByWard.getOrDefault(fullWard, List.of()));
            x.put("resolutionRate", total == 0 ? 0 : Math.round(resolved * 10000.0 / total) / 100.0);
            wards.add(x);
        }
        return Map.of("success", true, "wards", wards, "wardCount", wards.size());
    }

    public Map<String, Object> adminWidgetPreferences(Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return Map.of("success", false, "error", "Admin only.");
        List<Map<String, Object>> rows = db.queryForList("SELECT widget_order,pinned_widgets FROM sp_admin_preferences WHERE user_id=?", safe(actor, "id"));
        if (rows.isEmpty()) return Map.of("success", true, "order", List.of(0,1,2,3,4,5,6,7,8,9), "pinned", List.of(0,1,2,3,4,7,8,9));
        return Map.of("success", true, "order", jsonList(rows.get(0).get("widget_order")), "pinned", jsonList(rows.get(0).get("pinned_widgets")));
    }

    public Map<String, Object> saveAdminWidgetPreferences(Map<String, Object> body, Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return Map.of("success", false, "error", "Admin only.");
        List<Integer> order = intList(body.get("order")), pinned = intList(body.get("pinned"));
        if (order.size() != 10) return Map.of("success", false, "error", "Widget order must contain all 10 widgets.");
        String orderJson = jsonSafe(order), pinnedJson = jsonSafe(pinned);
        db.update("INSERT INTO sp_admin_preferences(user_id,widget_order,pinned_widgets,updated_at) VALUES(?,?::jsonb,?::jsonb,CURRENT_TIMESTAMP) ON CONFLICT(user_id) DO UPDATE SET widget_order=EXCLUDED.widget_order,pinned_widgets=EXCLUDED.pinned_widgets,updated_at=CURRENT_TIMESTAMP",
                safe(actor, "id"), orderJson, pinnedJson);
        auditService.record(safe(actor, "id"), safe(actor, "id"), "ADMIN_WIDGETS_UPDATED", Map.of("order", order, "pinned", pinned));
        return Map.of("success", true, "order", order, "pinned", pinned);
    }

    public Map<String, Object> resetAdminWidgetPreferences(Map<String, Object> actor) {
        if (!isRole(actor, "ADMIN")) return Map.of("success", false, "error", "Admin only.");
        db.update("DELETE FROM sp_admin_preferences WHERE user_id=?", safe(actor, "id"));
        auditService.record(safe(actor, "id"), safe(actor, "id"), "ADMIN_WIDGETS_RESET", Map.of());
        return adminWidgetPreferences(actor);
    }

    public Map<String, Object> analytics(Map<String, Object> user) {
        if (user == null) return Map.of("success", false, "error", "Unauthorized");
        String role = safe(user, "role");
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if ("CITIZEN".equals(role)) { where.append(" AND user_id=?"); params.add(user.get("id")); }
        else if ("WORKER".equals(role)) { where.append(" AND assigned_worker_id=?"); params.add(user.get("id")); }
        else if ("DEPARTMENT_HEAD".equals(role)) { where.append(" AND LOWER(TRIM(assigned_department))=LOWER(TRIM(?)) AND LOWER(TRIM(ward))=LOWER(TRIM(?))"); params.add(user.get("department")); params.add(user.get("wardJurisdiction")); }
        else if (!"AUDITOR".equals(role) && !"ADMIN".equals(role)) {
            return Map.of("success", false, "error", "Role has no analytics access.");
        }

        Object[] p = params.toArray();
        String base = " FROM sp_grievances" + where;
        int total = count("SELECT COUNT(*)" + base, p);
        int resolved = count("SELECT COUNT(*)" + base + " AND status IN ('RESOLVED','COMPLETED','CLOSED')", p);
        int open = total - resolved;
        int assigned = count("SELECT COUNT(*)" + base + " AND status='ASSIGNED'", p);
        int inProgress = count("SELECT COUNT(*)" + base + " AND status='IN_PROGRESS'", p);
        int breached = count("SELECT COUNT(*)" + base + " AND ((resolved_at IS NOT NULL AND resolved_at > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')) OR (resolved_at IS NULL AND CURRENT_TIMESTAMP > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')))", p);
        int critical = count("SELECT COUNT(*)" + base + " AND UPPER(COALESCE(priority,''))='CRITICAL'", p);
        int high = count("SELECT COUNT(*)" + base + " AND UPPER(COALESCE(priority,''))='HIGH'", p);
        int medium = count("SELECT COUNT(*)" + base + " AND UPPER(COALESCE(priority,''))='MEDIUM'", p);
        int low = count("SELECT COUNT(*)" + base + " AND UPPER(COALESCE(priority,''))='LOW'", p);

        List<Map<String, Object>> departments = db.queryForList("SELECT COALESCE(NULLIF(assigned_department,''),'Routing pending') AS label,COUNT(*) AS count FROM sp_grievances" + where + " GROUP BY assigned_department ORDER BY count DESC", p);
        List<Map<String, Object>> languages = db.queryForList("SELECT COALESCE(NULLIF(detected_language,''),'unknown') AS label,COUNT(*) AS count FROM sp_grievances" + where + " GROUP BY detected_language ORDER BY count DESC", p);
        List<Map<String, Object>> wards = db.queryForList("SELECT ward AS label,COUNT(*) AS count,SUM(CASE WHEN ((resolved_at IS NOT NULL AND resolved_at > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')) OR (resolved_at IS NULL AND CURRENT_TIMESTAMP > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour'))) THEN 1 ELSE 0 END) AS breached FROM sp_grievances" + where + " GROUP BY ward ORDER BY count DESC", p);
        List<Map<String, Object>> statuses = db.queryForList("SELECT status AS label,COUNT(*) AS count FROM sp_grievances" + where + " GROUP BY status ORDER BY count DESC", p);
        List<Map<String, Object>> categories = db.queryForList("SELECT category AS label,COUNT(*) AS count FROM sp_grievances" + where + " GROUP BY category ORDER BY count DESC", p);
        List<Map<String, Object>> priority = db.queryForList("SELECT COALESCE(NULLIF(UPPER(priority),''),'MEDIUM') AS label,COUNT(*) AS count FROM sp_grievances" + where + " GROUP BY COALESCE(NULLIF(UPPER(priority),''),'MEDIUM') ORDER BY count DESC", p);

        List<Map<String, Object>> slaBuckets = new ArrayList<>();
        slaBuckets.add(Map.of("label", "BREACHED", "count", breached));
        slaBuckets.add(Map.of("label", "< 1 hour", "count", count("SELECT COUNT(*)" + base + " AND status NOT IN ('RESOLVED','COMPLETED','CLOSED') AND created_at >= CURRENT_TIMESTAMP - (COALESCE(sla_hours,72) * INTERVAL '1 hour') AND created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour') <= CURRENT_TIMESTAMP + INTERVAL '1 hour'", p)));
        slaBuckets.add(Map.of("label", "1–6 hours", "count", count("SELECT COUNT(*)" + base + " AND status NOT IN ('RESOLVED','COMPLETED','CLOSED') AND created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour') > CURRENT_TIMESTAMP + INTERVAL '1 hour' AND created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour') <= CURRENT_TIMESTAMP + INTERVAL '6 hours'", p)));
        slaBuckets.add(Map.of("label", "> 6 hours", "count", count("SELECT COUNT(*)" + base + " AND status NOT IN ('RESOLVED','COMPLETED','CLOSED') AND created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour') > CURRENT_TIMESTAMP + INTERVAL '6 hours'", p)));

        List<Map<String, Object>> trend = db.queryForList(
            "SELECT TO_CHAR(day,'DD Mon') AS label,COUNT(g.id) AS count " +
            "FROM generate_series(CURRENT_DATE - INTERVAL '6 days',CURRENT_DATE,INTERVAL '1 day') day " +
            "LEFT JOIN sp_grievances g ON DATE(g.created_at)=DATE(day)" +
            (where.toString().equals(" WHERE 1=1") ? "" : where.substring(" WHERE 1=1".length())) +
            " GROUP BY day ORDER BY day", p
        );

        List<Map<String, Object>> wardGeo = db.queryForList(
            "SELECT ward AS label,COUNT(*) AS count," +
            "ROUND(AVG(latitude)::numeric,6) AS latitude,ROUND(AVG(longitude)::numeric,6) AS longitude," +
            "SUM(CASE WHEN ((resolved_at IS NOT NULL AND resolved_at > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')) OR (resolved_at IS NULL AND CURRENT_TIMESTAMP > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour'))) THEN 1 ELSE 0 END) AS breached " +
            "FROM sp_grievances" + where + " GROUP BY ward ORDER BY count DESC", p
        );

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", total); summary.put("resolved", resolved); summary.put("open", open);
        summary.put("assigned", assigned); summary.put("inProgress", inProgress); summary.put("breached", breached);
        summary.put("critical", critical); summary.put("high", high); summary.put("medium", medium); summary.put("low", low);
        summary.put("resolutionRate", total == 0 ? 0 : Math.round(resolved * 10000.0 / total) / 100.0);
        summary.put("breachRate", total == 0 ? 0 : Math.round(breached * 10000.0 / total) / 100.0);
        Double routingConfidence = db.queryForObject("SELECT AVG(category_confidence) FROM sp_grievances" + where, p, Double.class);
        summary.put("routingConfidence", routingConfidence == null ? "—" : Math.round(routingConfidence * 10000.0) / 100.0 + "%");
        summary.put("resolvedLast12h", count("SELECT COUNT(*) FROM sp_grievances" + where + " AND resolved_at >= CURRENT_TIMESTAMP - INTERVAL '12 hours'", p));
        summary.put("newLast12h", count("SELECT COUNT(*) FROM sp_grievances" + where + " AND created_at >= CURRENT_TIMESTAMP - INTERVAL '12 hours'", p));

        return Map.of("success", true, "data", Map.of(
            "summary", summary, "departments", departments, "languages", languages,
            "wards", wards, "statuses", statuses, "categories", categories,
            "priority", priority, "slaBuckets", slaBuckets, "trend", trend, "wardGeo", wardGeo
        ));
    }

    public Map<String, Object> departmentReport(Map<String, Object> actor, String requestedDepartment) {
        if (!isAnyRole(actor, "ADMIN", "AUDITOR", "DEPARTMENT_HEAD")) return Map.of("success", false, "error", "Report access denied.");
        String department = requestedDepartment;
        String wardScope = null;
        if (isRole(actor, "DEPARTMENT_HEAD")) { department = safe(actor, "department"); wardScope = safe(actor, "wardJurisdiction"); }
        String where = " WHERE 1=1";
        List<Object> p = new ArrayList<>();
        if (department != null && !department.isBlank()) { where += " AND LOWER(TRIM(assigned_department))=LOWER(TRIM(?))"; p.add(department); }
        if (wardScope != null && !wardScope.isBlank()) { where += " AND LOWER(TRIM(ward))=LOWER(TRIM(?))"; p.add(wardScope); }
        int total = count("SELECT COUNT(*) FROM sp_grievances" + where, p.toArray());
        int resolved = count("SELECT COUNT(*) FROM sp_grievances" + where + " AND status IN ('RESOLVED','COMPLETED','CLOSED')", p.toArray());
        int inProgress = count("SELECT COUNT(*) FROM sp_grievances" + where + " AND status='IN_PROGRESS'", p.toArray());
        int assigned = count("SELECT COUNT(*) FROM sp_grievances" + where + " AND status='ASSIGNED'", p.toArray());
        int open = count("SELECT COUNT(*) FROM sp_grievances" + where + " AND status NOT IN ('RESOLVED','COMPLETED','CLOSED')", p.toArray());
        int breached = count("SELECT COUNT(*) FROM sp_grievances" + where + " AND ((resolved_at IS NOT NULL AND resolved_at > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')) OR (resolved_at IS NULL AND CURRENT_TIMESTAMP > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')))", p.toArray());
        return Map.of("success", true, "data", Map.of(
                "department", department == null ? "ALL DEPARTMENTS" : department,
                "total", total, "resolved", resolved, "inProgress", inProgress, "assigned", assigned,
                "open", open, "breached", breached,
                "resolutionRate", total == 0 ? 0 : Math.round(resolved * 10000.0 / total) / 100.0));
    }

    private int count(String sql, Object... params) {
        Integer n = db.queryForObject(sql, params, Integer.class);
        return n == null ? 0 : n;
    }

    private boolean isRole(Map<String, Object> user, String role) {
        return user != null && role != null && role.equals(safe(user, "role"));
    }

    private boolean isAnyRole(Map<String, Object> user, String... roles) {
        if (user == null || roles == null) return false;
        String r = safe(user, "role");
        for (String x : roles) if (x != null && x.equals(r)) return true;
        return false;
    }

    private String safe(Map<?, ?> map, String key) { return safe(map, key, ""); }
    private String safe(Map<?, ?> map, String key, String fallback) { if (map == null) return fallback; Object v = map.get(key); return v == null ? fallback : String.valueOf(v); }
    private int integer(Map<String, Object> map, String key, int fallback) { try { return Integer.parseInt(safe(map, key, String.valueOf(fallback))); } catch (Exception e) { return fallback; } }
    private List<Integer> intList(Object value) {
        List<Integer> out = new ArrayList<>();
        if (value instanceof List<?> list) for (Object v : list) try { out.add(Integer.parseInt(String.valueOf(v))); } catch (Exception ignored) {}
        return out;
    }
    private List<Integer> jsonList(Object value) {
        if (value instanceof List<?> l) return intList(l);
        if (value == null) return List.of();
        try { return intList(mapper.readValue(String.valueOf(value), new TypeReference<List<Object>>() {})); } catch (Exception e) { return List.of(); }
    }
    private String jsonSafe(Object value) { try { return mapper.writeValueAsString(value == null ? Map.of() : value); } catch (Exception e) { return "{}"; } }
}
