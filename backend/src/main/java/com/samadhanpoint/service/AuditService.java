package com.samadhanpoint.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Records and queries immutable operational audit trail events.
 */
@Service
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    public AuditService(JdbcTemplate db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    public void record(String actorId, String entityId, String action, Map<?, ?> details) {
        try {
            String json = mapper.writeValueAsString(details == null ? Map.of() : details);
            db.update("INSERT INTO sp_audit_logs(actor_id,action,entity_type,entity_id,details) VALUES(?,?,?,?,?::jsonb)",
                    actorId, action, "GRIEVANCE", entityId, json);
        } catch (Exception e) {
            log.warn("Failed to write audit log {}: {}", action, e.getMessage());
        }
    }

    public List<Map<String, Object>> recentLogs() {
        return db.queryForList(
                "SELECT id,actor_id,action,entity_type,entity_id,details,created_at,ip_address " +
                "FROM sp_audit_logs ORDER BY created_at DESC LIMIT 500");
    }
}
