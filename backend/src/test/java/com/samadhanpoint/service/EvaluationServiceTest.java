package com.samadhanpoint.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EvaluationServiceTest {
    @Test
    void deniesCitizenAndComputesGroundTruthMetricsForAdmin() {
        JdbcTemplate db = mock(JdbcTemplate.class);
        EvaluationService svc = new EvaluationService(db);

        assertEquals(false, svc.summary(Map.of("role", "CITIZEN"), false, "m").get("success"));

        when(db.queryForObject(anyString(), eq(Integer.class))).thenReturn(10, 8, 5, 1);
        Map<String, Object> res = svc.summary(Map.of("role", "ADMIN"), true, "openai/gpt-oss-120b");
        assertEquals(true, res.get("success"));

        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) res.get("data");
        assertTrue(((Number) data.get("samples")).intValue() > 0);
        assertEquals(90.0, ((Number) data.get("liveSlaCompliancePercent")).doubleValue());
        assertEquals(true, data.get("openAiConfigured"));
    }
}
