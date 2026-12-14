package com.samadhanpoint.controller;

import com.samadhanpoint.service.SamadhanService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class SamadhanControllerTest {
    @Mock
    private SamadhanService service;

    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new SamadhanController(service)).build();
    }

    @Test
    void auditLogsRequireAuthAndAdminOrAuditorRole() throws Exception {
        mvc.perform(get("/api/managed-users/audit-logs"))
                .andExpect(status().isUnauthorized());

        when(service.session("citizen-tok")).thenReturn(Map.of("id", "C1", "role", "CITIZEN"));
        mvc.perform(get("/api/managed-users/audit-logs").header("Authorization", "Bearer citizen-tok"))
                .andExpect(status().isForbidden());

        when(service.session("auditor-tok")).thenReturn(Map.of("id", "A1", "role", "AUDITOR"));
        when(service.auditLogs(any())).thenReturn(List.of(Map.of("action", "SUBMITTED")));
        mvc.perform(get("/api/managed-users/audit-logs").header("Authorization", "Bearer auditor-tok"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].action").value("SUBMITTED"));
    }

    @Test
    void createGrievanceMapsForbiddenErrorTo403() throws Exception {
        when(service.session("worker-tok")).thenReturn(Map.of("id", "W1", "role", "WORKER"));
        when(service.createGrievance(any(), any())).thenReturn(Map.of("success", false, "error", "Only citizens can submit complaints."));

        mvc.perform(post("/api/grievances")
                        .header("Authorization", "Bearer worker-tok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"originalText\":\"test\",\"pincode\":\"400063\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void trackMissingGrievanceReturns404() throws Exception {
        when(service.getGrievance(eq("MUM-9999-000000"))).thenReturn(null);
        mvc.perform(get("/api/grievances/track/MUM-9999-000000"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void notificationStreamRequiresValidToken() throws Exception {
        mvc.perform(get("/api/notifications/stream"))
                .andExpect(status().isUnauthorized());

        when(service.session("cit-tok")).thenReturn(Map.of("id", "C1", "role", "CITIZEN"));
        mvc.perform(get("/api/notifications/stream").param("token", "cit-tok"))
                .andExpect(status().isOk());
    }

    @Test
    void evaluationSummaryReturnsForbiddenForCitizenAndOkForAdmin() throws Exception {
        when(service.session("cit-tok")).thenReturn(Map.of("id", "C1", "role", "CITIZEN"));
        when(service.evaluationSummary(any())).thenReturn(Map.of("success", false, "error", "Evaluation access denied."));
        mvc.perform(get("/api/evaluation/summary").header("Authorization", "Bearer cit-tok"))
                .andExpect(status().isForbidden());

        when(service.session("adm-tok")).thenReturn(Map.of("id", "A1", "role", "ADMIN"));
        when(service.evaluationSummary(any())).thenReturn(Map.of("success", true, "data", Map.of("samples", 16)));
        mvc.perform(get("/api/evaluation/summary").header("Authorization", "Bearer adm-tok"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.samples").value(16));
    }

    @Test
    void registerReturns201OnSuccessAnd400OnValidationError() throws Exception {
        when(service.register(any())).thenReturn(Map.of("success", true, "token", "tok-1"));
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"A\",\"email\":\"a@b.com\",\"password\":\"123456\",\"pincode\":\"400063\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").value("tok-1"));

        when(service.register(any())).thenReturn(Map.of("success", false, "error", "Email already registered."));
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@b.com\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void exportPdfReturnsApplicationPdfBytes() throws Exception {
        when(service.session("adm-tok")).thenReturn(Map.of("id", "A1", "role", "ADMIN"));
        when(service.exportPdf(any(), any())).thenReturn("%PDF-1.4\n".getBytes());
        mvc.perform(get("/api/reports/complaints.pdf").header("Authorization", "Bearer adm-tok"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("application/pdf"));
    }
}
