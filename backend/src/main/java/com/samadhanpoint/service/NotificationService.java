package com.samadhanpoint.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages persisted user notifications and real-time Server-Sent Events (SSE) delivery.
 */
@Service
public class NotificationService {
    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private final JdbcTemplate db;
    private final Map<String, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public NotificationService(JdbcTemplate db) {
        this.db = db;
    }

    public SseEmitter subscribe(String userId) {
        SseEmitter emitter = new SseEmitter(30 * 60 * 1000L);
        emitters.computeIfAbsent(userId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> {
            List<SseEmitter> list = emitters.get(userId);
            if (list != null) list.remove(emitter);
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());
        try {
            emitter.send(SseEmitter.event().name("connected").data(Map.of("unreadCount", unreadCount(userId))));
        } catch (Exception e) {
            cleanup.run();
        }
        return emitter;
    }

    public int unreadCount(String userId) {
        if (userId == null || userId.isBlank()) return 0;
        Integer n = db.queryForObject("SELECT COUNT(*) FROM sp_notifications WHERE user_id=? AND read_at IS NULL", Integer.class, userId);
        return n == null ? 0 : n;
    }

    public List<Map<String, Object>> list(String userId) {
        if (userId == null || userId.isBlank()) return List.of();
        return db.queryForList("SELECT id,title,message,type,read_at,created_at FROM sp_notifications WHERE user_id=? ORDER BY created_at DESC LIMIT 50", userId);
    }

    public Map<String, Object> markRead(String id, String userId) {
        if (userId == null || userId.isBlank()) return Map.of("success", false, "error", "Unauthorized");
        db.update("UPDATE sp_notifications SET read_at=CURRENT_TIMESTAMP WHERE id=? AND user_id=?", id, userId);
        return Map.of("success", true);
    }

    public void notifyDepartmentHeads(String department, String ward, String title, String message, String type) {
        if (department == null || ward == null) return;
        try {
            for (Map<String, Object> row : db.queryForList(
                    "SELECT id FROM sp_users WHERE role='DEPARTMENT_HEAD' AND LOWER(TRIM(department))=LOWER(TRIM(?)) AND LOWER(TRIM(ward_jurisdiction))=LOWER(TRIM(?)) AND blocked=false",
                    department, ward)) {
                notifyUser(String.valueOf(row.get("id")), title, message, type);
            }
        } catch (Exception e) {
            log.warn("Failed to notify department heads: {}", e.getMessage());
        }
    }

    public void notifyRole(String role, String title, String message, String type) {
        try {
            for (Map<String, Object> row : db.queryForList("SELECT id FROM sp_users WHERE role=? AND blocked=false", role)) {
                notifyUser(String.valueOf(row.get("id")), title, message, type);
            }
        } catch (Exception e) {
            log.warn("Failed to notify role {}: {}", role, e.getMessage());
        }
    }

    public void notifyUser(String userId, String title, String message, String type) {
        if (userId == null || userId.isBlank()) return;
        try {
            String id = UUID.randomUUID().toString();
            db.update("INSERT INTO sp_notifications(id,user_id,title,message,type) VALUES(?,?,?,?,?)",
                    id, userId, title, message, type);
            pushSse(userId, Map.of("id", id, "title", title, "message", message, "type", type));
        } catch (Exception e) {
            log.warn("Failed to notify user {}: {}", userId, e.getMessage());
        }
    }

    private void pushSse(String userId, Map<String, Object> payload) {
        List<SseEmitter> list = emitters.get(userId);
        if (list == null || list.isEmpty()) return;
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name("notification").data(payload));
            } catch (Exception e) {
                list.remove(emitter);
            }
        }
    }
}
