package com.samadhanpoint.service;

import com.samadhanpoint.evaluation.EvaluationMetrics;
import com.samadhanpoint.triage.TriageEngine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Evaluates deterministic routing accuracy and macro-F1 against the BIT-16
 * synthetic multilingual ground-truth corpus combined with live SLA compliance.
 */
@Service
public class EvaluationService {
    private final JdbcTemplate db;

    public EvaluationService(JdbcTemplate db) {
        this.db = db;
    }

    public Map<String, Object> summary(Map<String, Object> actor, boolean openAiConfigured, String groqModel) {
        if (actor == null || !Set.of("ADMIN", "AUDITOR").contains(String.valueOf(actor.get("role")))) {
            return Map.of("success", false, "error", "Evaluation access denied.");
        }
        try {
            List<String> lines = new ArrayList<>();
            try (var in = getClass().getClassLoader().getResourceAsStream("evaluation/ground_truth.csv")) {
                if (in == null) return Map.of("success", false, "error", "Evaluation dataset not found.");
                try (var br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (!line.isBlank() && !line.startsWith("id,")) lines.add(line);
                    }
                }
            }
            List<String> expected = new ArrayList<>();
            List<String> predicted = new ArrayList<>();
            for (String line : lines) {
                String[] parts = line.split(",", 4);
                if (parts.length < 4) continue;
                expected.add(parts[2].trim());
                predicted.add(TriageEngine.detectCategory(parts[3].trim().toLowerCase(Locale.ROOT)));
            }
            int total = expected.size();
            double accuracyPct = Math.round(EvaluationMetrics.accuracy(expected, predicted) * 10000.0) / 100.0;
            double macroF1 = Math.round(EvaluationMetrics.macroF1(expected, predicted, TriageEngine.DEPARTMENT.keySet()) * 10000.0) / 10000.0;

            int liveTotal = count("SELECT COUNT(*) FROM sp_grievances");
            int liveResolved = count("SELECT COUNT(*) FROM sp_grievances WHERE status IN ('RESOLVED','COMPLETED','CLOSED')");
            int liveClosed = count("SELECT COUNT(*) FROM sp_grievances WHERE status='CLOSED'");
            int liveBreached = count("SELECT COUNT(*) FROM sp_grievances WHERE ((resolved_at IS NOT NULL AND resolved_at > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')) OR (resolved_at IS NULL AND CURRENT_TIMESTAMP > created_at + (COALESCE(sla_hours,72) * INTERVAL '1 hour')))");
            double slaCompliance = liveTotal == 0 ? 0 : Math.round((liveTotal - liveBreached) * 10000.0 / liveTotal) / 100.0;

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("dataset", "BIT-16 synthetic multilingual ground truth");
            data.put("samples", total);
            data.put("classificationAccuracy", accuracyPct);
            data.put("macroF1", macroF1);
            data.put("routingAccuracy", accuracyPct);
            data.put("liveComplaintCount", liveTotal);
            data.put("liveResolvedCount", liveResolved);
            data.put("liveClosedCount", liveClosed);
            data.put("liveSlaCompliancePercent", slaCompliance);
            data.put("liveSlaBreachedCount", liveBreached);
            data.put("openAiConfigured", openAiConfigured);
            data.put("groqModel", groqModel);
            data.put("aiArchitecture", "Groq Responses API + Java rule guard; Java remains authoritative for routing, SLA, RBAC and ward scope");
            return Map.of("success", true, "data", data);
        } catch (Exception e) {
            return Map.of("success", false, "error", "Evaluation failed: " + e.getMessage());
        }
    }

    private int count(String sql) {
        Integer n = db.queryForObject(sql, Integer.class);
        return n == null ? 0 : n;
    }
}
