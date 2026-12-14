package com.samadhanpoint.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.samadhanpoint.evaluation.SlaPolicy;
import com.samadhanpoint.report.PdfReportBuilder;
import com.samadhanpoint.security.PasswordHasher;
import com.samadhanpoint.triage.TriageEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.Year;
import java.util.*;

@Service
public class SamadhanService {
    private static final Logger log = LoggerFactory.getLogger(SamadhanService.class);
    private static final int MAX_ATTACHMENTS = 5;
    private static final Set<String> ALLOWED_MIME = Set.of("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf");

    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final AnalyticsService analyticsService;
    private final UserAdminService userAdminService;
    private final EvaluationService evaluationService;
    private final AppealService appealService;
    private final AuthService authService;
    private final long startedAt = System.currentTimeMillis();
    private long requestCount = 0;
    private long aiCallCount = 0;
    private long aiSuccessCount = 0;
    private long aiFailureCount = 0;
    private volatile long lastAiLatencyMs = 0;
    private volatile long aiCircuitOpenUntil = 0;
    private static final long AI_CIRCUIT_COOLDOWN_MS = 60_000L;
    private final String groqKey = firstNonBlank(System.getenv("GROQ_API_KEY"), System.getenv("OPENAI_API_KEY"));
    private final String groqModel = firstNonBlank(System.getenv("GROQ_MODEL"), System.getenv("OPENAI_MODEL"), "openai/gpt-oss-120b");
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private volatile boolean seedsReady = false;

    private static final Map<String, String> DEPARTMENT = TriageEngine.DEPARTMENT;
    private static final Map<String, Integer> CATEGORY_SLA = TriageEngine.CATEGORY_SLA;
    private static final Map<String, String> LANGUAGE_NAMES = TriageEngine.LANGUAGE_NAMES;



    @Autowired
    public SamadhanService(JdbcTemplate db, ObjectMapper mapper, NotificationService notificationService, AuditService auditService, AnalyticsService analyticsService, UserAdminService userAdminService, EvaluationService evaluationService, AppealService appealService, AuthService authService) {
        this.db = db;
        this.mapper = mapper;
        this.notificationService = notificationService;
        this.auditService = auditService;
        this.analyticsService = analyticsService;
        this.userAdminService = userAdminService;
        this.evaluationService = evaluationService;
        this.appealService = appealService;
        this.authService = authService;
    }

    public SamadhanService(JdbcTemplate db, ObjectMapper mapper) {
        this(db, mapper, new NotificationService(db), new AuditService(db, mapper),
                new AnalyticsService(db, mapper, new AuditService(db, mapper)),
                new UserAdminService(db, new AuditService(db, mapper)),
                new EvaluationService(db),
                new AppealService(db, new NotificationService(db), new AuditService(db, mapper)),
                new AuthService(db, mapper, new UserAdminService(db, new AuditService(db, mapper)), new AuditService(db, mapper)));
    }

    public Map<String, Object> health() {
        requestCount++;
        boolean database = true;
        try { db.queryForObject("SELECT 1", Integer.class); } catch (Exception e) { database = false; }
        return Map.of(
            "status", database ? "HEALTHY" : "DEGRADED",
            "database", database ? "ONLINE" : "OFFLINE",
            "version", "2.0.0",
            "uptimeSeconds", (System.currentTimeMillis() - startedAt) / 1000,
            "totalRequests", requestCount,
            "aiCallCount", aiCallCount,
            "aiSuccessCount", aiSuccessCount,
            "aiFailureCount", aiFailureCount,
            "lastAiLatencyMs", lastAiLatencyMs
        );
    }

    public Map<String, Object> register(Map<String, Object> b) {
        ensureSeeds();
        return authService.register(b, this::reverseGeocode, this::wardForPincode);
    }

    public Map<String, Object> login(String username, String password) {
        ensureSeeds();
        return authService.login(username, password);
    }

    public Map<String, Object> session(String token) {
        return authService.session(token);
    }

    public void logout(String token) {
        authService.logout(token);
    }

    public Map<String, Object> updateProfile(Map<String, Object> body, Map<String, Object> user) {
        return authService.updateProfile(body, user, this::wardForPincode);
    }


    private synchronized void ensureSeeds() {
        if (seedsReady) return;
        ensureWardMaster();
        seedUser("ADMIN-1", "admin", "admin@mumbai.gov.in", System.getenv().getOrDefault("BOOTSTRAP_ADMIN_PASSWORD", "ChangeMe@123"), "Municipal Central Commissioner", "9999990001", "ADMIN", "Central Municipal Administration", "ALL_WARDS", "en");
        removeLegacyDemoAccounts();
        seedWelcomeNotifications();
        repairRoutingAndAssignments();
        seedsReady = true;
    }

    private void ensureWardMaster() {
        try {
            if (count("SELECT COUNT(*) FROM sp_wards") >= 24) return;
            String[][] wards={
                {"W01","A","Ward A","Zone 1"},{"W02","B","Ward B","Zone 1"},{"W03","C","Ward C","Zone 2"},{"W04","D","Ward D","Zone 2"},{"W05","E","Ward E","Zone 1"},
                {"W06","F-N","Ward F North","Zone 1"},{"W07","F-S","Ward F South","Zone 1"},{"W08","G-N","Ward G North","Zone 1"},{"W09","G-S","Ward G South","Zone 1"},
                {"W10","H-E","Ward H East","Zone 2"},{"W11","H-W","Ward H West","Zone 2"},{"W12","K-E","Ward K East","Zone 2"},{"W13","K-W","Ward K West","Zone 2"},{"W14","L","Ward L","Zone 2"},
                {"W15","M-E","Ward M East","Zone 3"},{"W16","M-W","Ward M West","Zone 2"},{"W17","N","Ward N","Zone 3"},{"W18","P-N","Ward P North","Zone 3"},{"W19","P-S","Ward P South","Zone 3"},
                {"W20","R-C","Ward R Central","Zone 3"},{"W21","R-N","Ward R North","Zone 3"},{"W22","R-S","Ward R South","Zone 3"},{"W23","S","Ward S","Zone 3"},{"W24","T","Ward T","Zone 3"}
            };
            for(String[] w:wards) db.update("INSERT INTO sp_wards(id,code,name,zone,active) VALUES(?,?,?,?,true) ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name,zone=EXCLUDED.zone,active=true",w[0],w[1],w[2],w[3]);
        } catch(Exception ignored) {}
    }

    public List<Map<String,Object>> wards() {
        ensureSeeds();
        return db.queryForList("SELECT id,code,name,zone,active FROM sp_wards WHERE active=true ORDER BY id");
    }

    public String defaultWard() {
        ensureSeeds();
        Map<String,Object> w=db.queryForMap("SELECT name,zone FROM sp_wards WHERE active=true ORDER BY id LIMIT 1");
        return safe(w,"name")+" / "+safe(w,"zone");
    }

    /**
     * Repairs legacy/demo complaints created by older builds. Routing is recomputed
     * from the original complaint text on the server so stale client/old-build
     * classifications cannot keep a complaint in the wrong department.
     */
    private void repairRoutingAndAssignments() {
        try {
            List<Map<String,Object>> gs=db.queryForList(
                "SELECT id,description,category,pincode,ward,detected_language,assigned_department,assigned_worker_id,assigned_worker_name,status,user_id,urgency FROM sp_grievances ORDER BY created_at ASC");
            for(Map<String,Object> g:gs){
                String id=safe(g,"id");
                String text=safe(g,"description").trim();
                if(text.isBlank()) continue;

                String oldDep=safe(g,"assigned_department");
                String oldWard=safe(g,"ward");
                Map<String,Object> analysis=triageDataWithoutAi(text, oldWard);
                String category=safe(analysis,"suggestedCategory","OTHER");
                String dep=DEPARTMENT.getOrDefault(category,DEPARTMENT.get("OTHER"));

                String ward=oldWard;
                Map<String,Object> loc=wardForPincode(safe(g,"pincode"));
                if(loc!=null) ward=safe(loc,"ward")+" / "+safe(loc,"zone");

                String detectedLanguage=detectLanguage(text);
                double languageConfidence=detectLanguageConfidence(text,detectedLanguage);
                String oldLanguage=safe(g,"detected_language");
                boolean languageChanged=!Objects.equals(detectedLanguage,oldLanguage);
                boolean routingChanged=!Objects.equals(category,safe(g,"category"))
                    || !Objects.equals(dep,oldDep)
                    || !Objects.equals(ward,oldWard);

                if(routingChanged || languageChanged){
                    int repairedSla=resolveSlaHours(category,safe(g,"urgency","MEDIUM"));
                    db.update("UPDATE sp_grievances SET category=?,assigned_department=?,ward=?,detected_language=?,language_confidence=?,english_translation=?,sla_hours=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                        category,dep,ward,detectedLanguage,languageConfidence,
                        "en".equals(detectedLanguage) ? text : null,repairedSla,id);
                }

                // If a legacy complaint was routed to the wrong department, remove the
                // stale worker assignment and route it again using the corrected department.
                if(routingChanged && !Set.of("RESOLVED","COMPLETED","CLOSED").contains(safe(g,"status"))){
                    db.update("UPDATE sp_grievances SET assigned_worker_id=NULL,assigned_worker_name=NULL,status='SUBMITTED',updated_at=CURRENT_TIMESTAMP WHERE id=?",id);
                    autoAssignFirstWorker(id,dep,ward,Map.of("id","SYSTEM"));
                } else if(!Set.of("RESOLVED","COMPLETED","CLOSED").contains(safe(g,"status")) && !notBlank(safe(g,"assigned_worker_id"))){
                    autoAssignFirstWorker(id,dep,ward,Map.of("id","SYSTEM"));
                }
            }
        } catch(Exception ignored) {}
    }

    private int resolveSlaHours(String category,String urgency) {
        int base=CATEGORY_SLA.getOrDefault(category,72);
        try {
            String department=DEPARTMENT.getOrDefault(category,DEPARTMENT.get("OTHER"));
            Integer configured=db.queryForObject("SELECT sla_hours FROM sp_departments WHERE name=? AND active=true LIMIT 1",Integer.class,department);
            if(configured!=null && configured>0) base=configured;
        } catch(Exception ignored) {}
        if("CRITICAL".equals(urgency)) return Math.min(base,12);
        if("HIGH".equals(urgency)) return Math.min(base,24);
        return base;
    }

    private Map<String,Object> triageDataWithoutAi(String text,String ward){
        String original=safe(text).trim();
        String lower=original.toLowerCase(Locale.ROOT);
        String language=detectLanguage(original);
        String category=detectCategory(lower);
        String urgency=detectUrgency(lower);
        int sla=resolveSlaHours(category,urgency);
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("detectedLanguage",language);
        out.put("languageConfidence",detectLanguageConfidence(original, language));
        out.put("suggestedCategory",category);
        int matched=category.equals("OTHER")?0:categorySignalCount(lower,category);
        out.put("categoryConfidence",category.equals("OTHER")?0.61:Math.min(0.98,0.78+matched*0.06));
        out.put("urgency",urgency);
        out.put("slaHours",sla);
        return out;
    }

    private void repairUnassignedComplaints() {
        repairRoutingAndAssignments();
    }

    private void seedWelcomeNotifications() {
        try {
            for (Map<String,Object> row : db.queryForList("SELECT id,role FROM sp_users WHERE blocked=false")) {
                String id=safe(row,"id");
                if (count("SELECT COUNT(*) FROM sp_notifications WHERE user_id=?",id)==0) {
                    String title="SamadhanPoint workflow ready";
                    String message="Live notifications are enabled for complaints, routing, worker assignment, SLA, resolution and appeals.";
                    notifyUser(id,title,message,"SYSTEM");
                }
            }
        } catch(Exception ignored) {}
    }

    private void removeLegacyDemoAccounts() {
        try {
            db.update("UPDATE sp_users SET blocked=true WHERE id IN ('HEAD-WATER','HEAD-ROADS','HEAD-WASTE','HEAD-LIGHT','HEAD-HEALTH','HEAD-TRANSPORT','HEAD-SANITATION','HEAD-OTHER','WORK-WATER','WORK-ROAD','WORK-ELECTRIC','WORK-WASTE','WORK-HEALTH','WORK-TRANSPORT','WORK-SANITATION','WORK-OTHER','AUDIT-1','CIT-DEMO')");
        } catch (Exception ignored) { }
    }

    private void seedUser(String id, String username, String email, String password, String name, String phone, String role, String department, String ward, String language) {
        try {
            db.update("INSERT INTO sp_users(id,username,email,password_value,full_name,phone,role,department,ward_jurisdiction,preferred_language,blocked) VALUES(?,?,?,?,?,?,?,?,?,?,false) ON CONFLICT (username) DO NOTHING",
                id, username, email, hash(password), name, phone, role, department, ward, language);
        } catch (Exception ignored) { }
    }

    public Map<String,Object> reverseGeocode(double lat, double lon) {
        try {
            String url="https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat="+lat+"&lon="+lon+"&zoom=18&addressdetails=1";
            HttpRequest req=HttpRequest.newBuilder(URI.create(url)).header("User-Agent","SamadhanPoint/2.0 academic municipal grievance demo").timeout(Duration.ofSeconds(8)).GET().build();
            HttpResponse<String> r=httpClient.send(req,HttpResponse.BodyHandlers.ofString());
            if(r.statusCode()<200||r.statusCode()>=300)return Map.of();
            Map<String,Object> root=mapper.readValue(r.body(),new TypeReference<Map<String,Object>>(){});
            Object ao=root.get("address"); if(!(ao instanceof Map<?,?> raw))return Map.of();
            Map<String,Object> a=new LinkedHashMap<>(); raw.forEach((k,v)->a.put(String.valueOf(k),v));
            String postcode=String.valueOf(a.getOrDefault("postcode",""));
            String road=String.valueOf(a.getOrDefault("road",a.getOrDefault("suburb","")));
            Map<String,Object> out=new LinkedHashMap<>(); out.put("pincode",postcode); out.put("address",road);
            Map<String,Object> ward=wardForPincode(postcode); if(ward!=null){out.putAll(ward);out.put("resolved",true);} else out.put("resolved",false);
            return out;
        }catch(Exception e){return Map.of();}
    }

    public Map<String, Object> wardForPincode(String pincode) {
        if (pincode == null || pincode.isBlank()) return null;
        List<Map<String, Object>> rows = db.queryForList("SELECT pincode,ward,zone,locality FROM sp_pincode_wards WHERE pincode=?", pincode.trim());
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Map<String, Object> triage(String text, String ward) {
        return triage(text, ward, null);
    }

    public Map<String, Object> triage(String text, String ward, Map<String, Object> user) {
        requestCount++; aiCallCount++;
        long started = System.nanoTime();
        Map<String, Object> data = triageData(text, ward);
        if (user == null) {
            data.put("potentialDuplicates", List.of());
        }
        data.put("latencyMs", Math.max(1, (System.nanoTime() - started) / 1_000_000));
        return Map.of("success", true, "data", data);
    }

    public Map<String, Object> triageData(String text, String ward) {
        String original = safe(text).trim();
        String lower = original.toLowerCase(Locale.ROOT);
        String language = detectLanguage(original);
        String category = detectCategory(lower);
        String urgency = detectUrgency(lower);
        int sla = resolveSlaHours(category, urgency);
        List<Map<String, Object>> duplicates = duplicates(original, category);
        double breach = urgency.equals("CRITICAL") ? 0.68 : urgency.equals("HIGH") ? 0.32 : urgency.equals("LOW") ? 0.06 : 0.12;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("detectedLanguage", language);
        out.put("languageName", LANGUAGE_NAMES.getOrDefault(language, "English"));
        out.put("languageConfidence", language.equals("en") ? 0.96 : 0.92);
        out.put("suggestedCategory", category);
        int matchedSignals = category.equals("OTHER") ? 0 : categorySignalCount(lower, category);
        out.put("categoryConfidence", category.equals("OTHER") ? 0.61 : Math.min(0.98, 0.78 + matchedSignals * 0.06));
        out.put("urgency", urgency);
        out.put("assignedDepartment", DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")));
        out.put("slaHours", sla);
        out.put("predictedBreachProbability", breach);
        out.put("potentialDuplicates", duplicates);
        out.put("englishTranslation", "en".equals(language) ? original : null);
        out.put("routingWard", safe(ward, defaultWard()));
        out.put("humanReviewRequired", ((Number) out.get("categoryConfidence")).doubleValue() < 0.75 || duplicates.stream().anyMatch(d -> ((Number) d.get("similarityScore")).doubleValue() >= 0.78));
        out.put("modelVersion", "samadhanpoint-local-triage-v3-rule-guard");
        // Groq is an assistive intelligence layer. Java rules remain authoritative for
        // security, ward mapping, department routing and SLA policy. When configured,
        // Groq enriches language, translation, category, priority and human-review signals.
        Map<String,Object> ai = openAiAssist(original, language, category);
        if (ai != null) {
            String aiLanguage = safe(ai, "language").toLowerCase(Locale.ROOT);
            if (Set.of("en","hi","mr").contains(aiLanguage)) {
                double aiLangConf = number(ai, "languageConfidence", out.get("languageConfidence") instanceof Number n ? n.doubleValue() : 0.92);
                out.put("aiDetectedLanguage", aiLanguage);
                out.put("aiLanguageConfidence", aiLangConf);
                // Never let a low-quality AI guess override a strong server-side
                // English signal. This prevents clear English text from becoming
                // Hindi/Marathi merely because the model guessed incorrectly.
                boolean strongEnglish = "en".equals(language) && TriageEngine.isAsciiOnly(original);
                if (aiLangConf >= 0.70 && (!strongEnglish || "en".equals(aiLanguage))) {
                    language = aiLanguage;
                    out.put("detectedLanguage", language);
                    out.put("languageName", LANGUAGE_NAMES.getOrDefault(language, "English"));
                    out.put("languageConfidence", aiLangConf);
                }
            }
            String aiCategory = safe(ai, "category");
            Set<String> validCategories = Set.of("ROADS_POTHOLES","WATER_SUPPLY","WASTE_MANAGEMENT","ELECTRICITY_STREETLIGHTS","PUBLIC_HEALTH","PUBLIC_TRANSPORT","URBAN_SANITATION","OTHER");
            if (validCategories.contains(aiCategory)) {
                double aiCatConf = number(ai, "categoryConfidence", number(out, "categoryConfidence", 0.61));
                out.put("aiCategoryConfidence", aiCatConf);
                // Explicit server-side rule signals take precedence over AI guesses.
                // AI may resolve ambiguous OTHER cases, but never overrides a strong rule guard.
                if ("OTHER".equals(category) && aiCatConf >= 0.70) {
                    category = aiCategory;
                    out.put("suggestedCategory", category);
                    out.put("categoryConfidence", aiCatConf);
                    out.put("assignedDepartment", DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")));
                }
            }
            String aiPriority = safe(ai, "priority").toUpperCase(Locale.ROOT);
            if (Set.of("LOW","MEDIUM","HIGH","CRITICAL").contains(aiPriority)) {
                double aiPriorityConf = number(ai, "priorityConfidence", 0.70);
                out.put("aiPriority", aiPriority);
                out.put("aiPriorityConfidence", aiPriorityConf);
                // AI priority is applied only when reasonably confident, and a
                // stronger server-side urgency can never be downgraded.
                String localPriority = safe(out, "urgency", "MEDIUM").toUpperCase(Locale.ROOT);
                String finalPriority = priorityRank(aiPriority) >= priorityRank(localPriority) ? aiPriority : localPriority;
                if (aiPriorityConf >= 0.70 || priorityRank(aiPriority) > priorityRank(localPriority)) {
                    out.put("urgency", finalPriority);
                    out.put("slaHours", resolveSlaHours(safe(out, "suggestedCategory", category), finalPriority));
                    out.put("predictedBreachProbability", finalPriority.equals("CRITICAL") ? 0.68 : finalPriority.equals("HIGH") ? 0.32 : finalPriority.equals("LOW") ? 0.06 : 0.12);
                }
            }
            String translation = safe(ai, "englishTranslation");
            if (!translation.isBlank() && !"en".equals(language)) out.put("englishTranslation", translation);
            out.put("aiHumanReviewRequired", Boolean.parseBoolean(safe(ai, "humanReviewRequired", "false")));
            out.put("aiProvider", "Groq");
            out.put("aiModel", groqModel);
            out.put("aiIntegration", "Responses API");
        } else {
            if (!"en".equals(language)) out.put("englishTranslation", fallbackEnglishTranslation(original, language));
            out.put("aiProvider", "Local rule engine");
            out.put("aiIntegration", "Fallback");
        }
        out.put("humanReviewRequired", Boolean.TRUE.equals(out.get("humanReviewRequired")) || Boolean.TRUE.equals(out.get("aiHumanReviewRequired")));
        return out;
    }

    private String fallbackEnglishTranslation(String text, String language) { return TriageEngine.fallbackEnglishTranslation(text, language); }
    private double detectLanguageConfidence(String text, String language) { return TriageEngine.detectLanguageConfidence(text, language); }
    private String detectLanguage(String text) { return TriageEngine.detectLanguage(text); }
    private String detectCategory(String l) { return TriageEngine.detectCategory(l); }
    private int categorySignalCount(String text, String category) { return TriageEngine.categorySignalCount(text, category); }
    private String detectUrgency(String l) { return TriageEngine.detectUrgency(l); }
    private double similarity(String a, String b) { return TriageEngine.similarity(a, b); }

    @SuppressWarnings("unchecked")
    private Map<String,Object> openAiAssist(String text, String language, String localCategory) {
        if (groqKey.isBlank() || text == null || text.isBlank()) return null;
        if (System.currentTimeMillis() < aiCircuitOpenUntil) return null;
        long aiStarted=System.nanoTime();
        try {
            String prompt = "You are the SamadhanPoint municipal triage AI. Supported complaint languages are English, Hindi and Marathi. " +
                    "Return ONLY valid JSON with these keys: language, languageConfidence, category, categoryConfidence, " +
                    "priority, priorityConfidence, englishTranslation, humanReviewRequired. " +
                    "Allowed category values: ROADS_POTHOLES, WATER_SUPPLY, WASTE_MANAGEMENT, ELECTRICITY_STREETLIGHTS, PUBLIC_HEALTH, PUBLIC_TRANSPORT, URBAN_SANITATION, OTHER. " +
                    "Allowed priority values: LOW, MEDIUM, HIGH, CRITICAL. " +
                    "Detect language from the actual text. Translate Hindi/Marathi into natural English. " +
                    "Do not invent facts. Recommend humanReviewRequired=true when the complaint is ambiguous, conflicting, unsafe, or confidence is below 0.70. " +
                    "Important routing guard: street-light/lamp/electric-light complaints are ELECTRICITY_STREETLIGHTS; pothole/road damage is ROADS_POTHOLES; water service/leakage is WATER_SUPPLY; public toilet/cleanliness is PUBLIC_HEALTH. " +
                    "Local preliminary category is " + safe(localCategory, "OTHER") + ". Complaint: " + text;
            Map<String,Object> req = new LinkedHashMap<>();
            req.put("model", groqModel);
            req.put("input", prompt);
            Map<String,Object> schema = new LinkedHashMap<>();
            Map<String,Object> properties = new LinkedHashMap<>();
            properties.put("language", Map.of("type", "string"));
            properties.put("languageConfidence", Map.of("type", "number"));
            properties.put("category", Map.of("type", "string"));
            properties.put("categoryConfidence", Map.of("type", "number"));
            properties.put("priority", Map.of("type", "string"));
            properties.put("priorityConfidence", Map.of("type", "number"));
            properties.put("englishTranslation", Map.of("type", "string"));
            properties.put("humanReviewRequired", Map.of("type", "boolean"));
            schema.put("type", "object");
            schema.put("properties", properties);
            schema.put("required", List.of("language","languageConfidence","category","categoryConfidence","priority","priorityConfidence","englishTranslation","humanReviewRequired"));
            schema.put("additionalProperties", false);
            Map<String,Object> format = new LinkedHashMap<>();
            format.put("type", "json_schema");
            format.put("name", "samadhanpoint_triage");
            format.put("schema", schema);
            Map<String,Object> textFormat = new LinkedHashMap<>();
            textFormat.put("format", format);
            req.put("text", textFormat);
            String json = mapper.writeValueAsString(req);
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.groq.com/openai/v1/responses"))
                    .header("Authorization", "Bearer " + groqKey)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                aiFailureCount++;
                lastAiLatencyMs=Math.max(1,(System.nanoTime()-aiStarted)/1_000_000);
                if (response.statusCode() == 429 || response.statusCode() >= 500) {
                    aiCircuitOpenUntil = System.currentTimeMillis() + AI_CIRCUIT_COOLDOWN_MS;
                }
                return null;
            }
            Map<String,Object> root = mapper.readValue(response.body(), new TypeReference<Map<String,Object>>() {});
            String outText = findOutputText(root);
            if (outText == null || outText.isBlank()) { aiFailureCount++; lastAiLatencyMs=Math.max(1,(System.nanoTime()-aiStarted)/1_000_000); return null; }
            int a=outText.indexOf('{'), b=outText.lastIndexOf('}');
            if(a<0||b<=a) { aiFailureCount++; lastAiLatencyMs=Math.max(1,(System.nanoTime()-aiStarted)/1_000_000); return null; }
            Map<String,Object> parsed=mapper.readValue(outText.substring(a,b+1), new TypeReference<Map<String,Object>>() {});
            aiSuccessCount++; lastAiLatencyMs=Math.max(1,(System.nanoTime()-aiStarted)/1_000_000);
            return parsed;
        } catch (Exception e) {
            log.warn("Groq triage call failed (opening circuit for 60s): {}", e.getMessage());
            aiFailureCount++;
            aiCircuitOpenUntil = System.currentTimeMillis() + AI_CIRCUIT_COOLDOWN_MS;
            lastAiLatencyMs=Math.max(1,(System.nanoTime()-aiStarted)/1_000_000);
            return null;
        }
    }

    private int priorityRank(String priority) { return TriageEngine.priorityRank(priority); }

    private String findOutputText(Object node) {
        if (node instanceof Map<?,?> m) {
            Object type=m.get("type"); Object text=m.get("text");
            if ("output_text".equals(String.valueOf(type)) && text != null) return String.valueOf(text);
            for(Object v:m.values()){String r=findOutputText(v); if(r!=null)return r;}
        } else if(node instanceof Iterable<?> it) { for(Object v:it){String r=findOutputText(v); if(r!=null)return r;} }
        return null;
    }

    private boolean sameScope(String a,String b){
        return normalizeScope(a).equalsIgnoreCase(normalizeScope(b));
    }

    private String normalizeScope(String value){
        return safe(value).trim().replaceAll("\\s*/\\s*"," / ").replaceAll("\\s+"," ");
    }

    private List<Map<String, Object>> duplicates(String text, String category) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (text.isBlank()) return result;
        try {
            for (Map<String, Object> row : db.queryForList("SELECT id,tracking_code,description,category,status FROM sp_grievances ORDER BY created_at DESC LIMIT 150")) {
                double score = similarity(text, String.valueOf(row.get("description")));
                boolean sameCategory = Objects.equals(category, String.valueOf(row.get("category")));
                if (score >= 0.42 || (sameCategory && score >= 0.34)) {
                    result.add(Map.of("grievanceId", row.get("id"), "trackingCode", row.get("tracking_code"), "similarityScore", Math.round(score * 100.0) / 100.0, "summary", String.valueOf(row.get("description")), "status", row.get("status")));
                }
            }
        } catch (Exception e) { log.warn("Duplicate check failed: {}", e.getMessage()); }
        result.sort((a, b) -> Double.compare(((Number) b.get("similarityScore")).doubleValue(), ((Number) a.get("similarityScore")).doubleValue()));
        return result.size() > 3 ? new ArrayList<>(result.subList(0, 3)) : result;
    }

    @Transactional
    public Map<String, Object> createGrievance(Map<String, Object> body, Map<String, Object> user) {
        requestCount++;
        if (!isRole(user, "CITIZEN")) return error("Only citizens can submit complaints.");
        String text = safe(body, "originalText", safe(body, "description")).trim();
        Map<String,Object> gps = body.get("location") instanceof Map<?,?> m ? toStringMap(m) : Map.of();
        Double lat = numberObject(gps.get("latitude"));
        Double lon = numberObject(gps.get("longitude"));
        Double acc = numberObject(gps.get("accuracyMeters"));

        String pincode = safe(body, "pincode").trim();
        Map<String, Object> loc = null;
        // GPS is authoritative when supplied: reverse-geocode it and derive pincode/ward.
        if (lat != null && lon != null) {
            Map<String,Object> resolved = reverseGeocode(lat,lon);
            if (Boolean.TRUE.equals(resolved.get("resolved"))) {
                pincode = safe(resolved,"pincode",pincode);
                loc = wardForPincode(pincode);
            } else if (pincode.isBlank()) {
                return error("GPS was captured, but the location could not be mapped to a supported municipal ward. Please retry GPS.");
            }
        }
        if (loc == null) loc = wardForPincode(pincode);
        if (pincode.isBlank() || loc == null) return error("Enter a supported Mumbai pincode or capture GPS so the system can determine the correct ward automatically.");
        String ward = loc.get("ward") + " / " + loc.get("zone");
        // Never trust a client-supplied category/language for routing. Recompute the decision on the server.
        List<Map<String,Object>> enrichedAttachments = normalizeAttachments(body.get("attachments"));

        Map<String, Object> analysis = triageData(text, ward);
        String serverLanguage = safe(analysis, "detectedLanguage", "en");
        String category = safe(analysis, "suggestedCategory", "OTHER");
        // Strong civic issue keywords are authoritative for routing. This prevents an
        // AI guess or stale client analysis from routing a clear water/road/waste/etc.
        // complaint to the wrong department.
        String ruleCategory = detectCategory(text.toLowerCase(Locale.ROOT));
        if (!"OTHER".equals(ruleCategory)) {
            category = ruleCategory;
            analysis.put("suggestedCategory", category);
            analysis.put("assignedDepartment", DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")));
        }
        String urgency = safe(analysis, "urgency", "MEDIUM");
        int sla = resolveSlaHours(category, urgency);
        String id = UUID.randomUUID().toString();
        String tracking = "MUM-" + Year.now().getValue() + "-" + String.format("%06d", nextSequence());
        Map<String,Object> persistedData = new LinkedHashMap<>();
        persistedData.put("location", body.get("location") == null ? Map.of() : body.get("location"));
        persistedData.put("attachments", enrichedAttachments);
        persistedData.put("analysis", analysis);
        String data = jsonSafe(persistedData);
        db.update("INSERT INTO sp_grievances(id,tracking_code,user_id,citizen_name,contact_email,ward,city,pincode,street_address,locality,landmark,category,description,detected_language,language_confidence,english_translation,category_confidence,assigned_department,urgency,priority,status,sla_hours,predicted_breach_probability,is_emergency,latitude,longitude,location_accuracy,data) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb)",
            id, tracking, user.get("id"), safe(user, "name", "Citizen"), safe(user, "email"), ward, "Mumbai", pincode,
            safe(body, "streetAddress", safe(loc, "locality")), safe(body, "locality", safe(loc, "locality")), safe(body, "landmark"), category, text,
            safe(analysis, "detectedLanguage", "en"), number(analysis, "languageConfidence", 0.92), safe(analysis, "englishTranslation", text),
            number(analysis, "categoryConfidence", 0.93), DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")), urgency, urgency,
            "SUBMITTED", sla, number(analysis, "predictedBreachProbability", 0.12), Boolean.TRUE.equals(body.get("isEmergency")), lat, lon, acc, data);
        // Record the citizen submission as the first workflow event so the timeline
        // never jumps directly from creation to worker activity.
        db.update("INSERT INTO sp_complaint_updates(id,grievance_id,actor_id,status,note,evidence,created_at) VALUES(?,?,?,?,?,?,CURRENT_TIMESTAMP)",
            UUID.randomUUID().toString(), id, user.get("id"), "SUBMITTED", "Complaint submitted by citizen", null);
        autoAssignFirstWorker(id, DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")), ward, user);
        Object dupObj=analysis.get("potentialDuplicates");
        if(dupObj instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map<?,?> dm){
            Double ds=numberObject(dm.get("similarityScore"));
            if(ds!=null && ds>=0.78) db.update("UPDATE sp_grievances SET duplicate_of_id=?,similarity_score=? WHERE id=?", dm.get("grievanceId"), ds, id);
        }
        audit(user, id, "SUBMITTED", Map.of("trackingCode", tracking, "category", category, "language", safe(analysis, "detectedLanguage", "en"), "ward", ward));
        notifyDepartmentHeads(DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")), ward, "New grievance routed", tracking + " has been routed to your department and ward for review.", "ROUTING");
        notifyRole("ADMIN", "New citizen grievance", tracking + " was submitted and routed to " + DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")) + ".", "COMPLAINT");
        notifyRole("AUDITOR", "New grievance recorded", tracking + " was recorded with department " + DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")) + ".", "AUDIT");
        notifyUser(safe(user, "id"), "Complaint submitted", tracking + " has been registered and routed to " + DEPARTMENT.getOrDefault(category, DEPARTMENT.get("OTHER")) + ".", "COMPLAINT");
        return Map.of("success", true, "data", getGrievance(id));
    }

    private void autoAssignFirstWorker(String grievanceId, String department, String ward, Map<String,Object> actor) {
        try {
            List<Map<String,Object>> workers=db.queryForList("SELECT * FROM sp_users WHERE role='WORKER' AND blocked=false AND LOWER(TRIM(department))=LOWER(TRIM(?)) AND LOWER(TRIM(ward_jurisdiction))=LOWER(TRIM(?)) ORDER BY full_name LIMIT 1", department, ward);
            if(workers.isEmpty()) return;
            Map<String,Object> w=workers.get(0);
            db.update("UPDATE sp_grievances SET assigned_worker_id=?,assigned_worker_name=?,status='ASSIGNED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND assigned_worker_id IS NULL",w.get("id"),w.get("full_name"),grievanceId);
            db.update("INSERT INTO sp_complaint_updates(id,grievance_id,actor_id,status,note,evidence,created_at) VALUES(?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                UUID.randomUUID().toString(), grievanceId, actor.get("id"), "ASSIGNED", "Field worker assigned automatically", null);
            audit(actor,grievanceId,"AUTO_ASSIGNED",Map.of("workerId",w.get("id"),"workerName",w.get("full_name"),"department",department,"ward",ward));
            notifyUser(safe(w,"id"),"New field task assigned", "A new complaint in " + department + " / " + ward + " has been assigned to you.", "TASK");
        } catch(Exception ignored) {}
    }

    private long nextSequence() {
        try { return db.queryForObject("SELECT COALESCE(MAX(CAST(SUBSTRING(tracking_code,10) AS BIGINT)),0)+1 FROM sp_grievances WHERE tracking_code LIKE 'MUM-%'", Long.class); }
        catch (Exception e) { return 1; }
    }

    public List<Map<String, Object>> listGrievances(Map<String, Object> user) {
        ensureSeeds();
        if (user == null) return List.of();
        String role = safe(user, "role");
        StringBuilder sql = new StringBuilder("SELECT * FROM sp_grievances WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if ("CITIZEN".equals(role)) { sql.append(" AND user_id=?"); params.add(user.get("id")); }
        else if ("WORKER".equals(role)) { sql.append(" AND assigned_worker_id=?"); params.add(user.get("id")); }
        else if ("DEPARTMENT_HEAD".equals(role)) {
            sql.append(" AND LOWER(TRIM(assigned_department))=LOWER(TRIM(?)) AND LOWER(TRIM(ward))=LOWER(TRIM(?))");
            params.add(user.get("department"));
            params.add(user.get("wardJurisdiction"));
        }
        else if ("WARD_HEAD".equals(role)) { sql.append(" AND ward=?"); params.add(user.get("wardJurisdiction")); }
        sql.append(" ORDER BY created_at DESC");
        return grievanceRows(sql.toString(), params.toArray());
    }

    public List<Map<String, Object>> filtered(Map<String, Object> user, String department, String language, String ward, String status) {
        ensureSeeds();
        if (!isAnyRole(user, "ADMIN", "AUDITOR")) return listGrievances(user);
        StringBuilder sql = new StringBuilder("SELECT * FROM sp_grievances WHERE 1=1");
        List<Object> p = new ArrayList<>();
        if (notBlank(department)) { sql.append(" AND assigned_department=?"); p.add(department); }
        if (notBlank(language)) { sql.append(" AND detected_language=?"); p.add(language); }
        if (notBlank(ward)) { sql.append(" AND ward LIKE ?"); p.add(ward + "%"); }
        if (notBlank(status)) { sql.append(" AND status=?"); p.add(status); }
        sql.append(" ORDER BY created_at DESC");
        return grievanceRows(sql.toString(), p.toArray());
    }

    private List<Map<String, Object>> grievanceRows(String sql, Object... params) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : db.queryForList(sql, params)) out.add(rowToGrievance(row));
        return out;
    }

    public Map<String, Object> getGrievance(String idOrTracking) {
        ensureSeeds();
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM sp_grievances WHERE id=? OR tracking_code=?", idOrTracking, idOrTracking);
        return rows.isEmpty() ? null : rowToGrievance(rows.get(0));
    }

    public boolean canView(Map<String, Object> user, Map<String, Object> grievance) {
        if (user == null || grievance == null) return false;
        String role = safe(user, "role");
        if (isAnyRole(user, "ADMIN", "AUDITOR")) return true;
        if ("CITIZEN".equals(role)) return Objects.equals(safe(user, "id"), safe(grievance, "userId"));
        if ("WORKER".equals(role)) return Objects.equals(safe(user, "id"), safe(grievance, "assignedWorkerId"));
        if ("DEPARTMENT_HEAD".equals(role)) return sameScope(safe(user, "department"), safe(grievance, "assignedDepartment")) && sameScope(safe(user, "wardJurisdiction"), safe(grievance, "wardJurisdiction"));
        return false;
    }

    public List<Map<String, Object>> workersForGrievance(String id, Map<String, Object> user) {
        Map<String, Object> grievance = getGrievance(id);
        if (grievance == null || !canManage(user, grievance)) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : db.queryForList("SELECT * FROM sp_users WHERE role='WORKER' AND blocked=false AND LOWER(TRIM(department))=LOWER(TRIM(?)) AND LOWER(TRIM(ward_jurisdiction))=LOWER(TRIM(?)) ORDER BY full_name", grievance.get("assignedDepartment"), grievance.get("wardJurisdiction"))) {
            out.add(userRow(row));
        }
        return out;
    }

    @Transactional
    public Map<String, Object> assign(String id, String workerId, Map<String, Object> user) {
        Map<String, Object> grievance = getGrievance(id);
        if (grievance == null) return error("Grievance not found.");
        if (!canManage(user, grievance)) return error("You do not have permission to assign this complaint.");
        List<Map<String, Object>> workers = db.queryForList("SELECT * FROM sp_users WHERE id=? AND role='WORKER' AND blocked=false", workerId);
        if (workers.isEmpty()) return error("Worker not found or blocked.");
        Map<String, Object> worker = workers.get(0);
        if (!sameScope(safe(worker, "department"), safe(grievance, "assignedDepartment"))) return error("Worker belongs to a different department.");
        if (!sameScope(safe(worker, "ward_jurisdiction"), safe(grievance, "wardJurisdiction"))) return error("Worker belongs to a different ward.");
        db.update("UPDATE sp_grievances SET assigned_worker_id=?,assigned_worker_name=?,status='ASSIGNED',updated_at=CURRENT_TIMESTAMP WHERE id=?", workerId, worker.get("full_name"), id);
        audit(user, id, "ASSIGNED", Map.of("workerId", workerId, "workerName", worker.get("full_name"), "department", safe(grievance,"assignedDepartment"), "ward", safe(grievance,"wardJurisdiction"), "pincode", safe(grievance,"pincode")));
        notifyUser(workerId, "New field task assigned", safe(grievance, "trackingCode") + " has been assigned to you. Please start the field workflow.", "TASK");
        notifyUser(safe(grievance, "userId"), "Worker assigned", safe(grievance, "trackingCode") + " has been assigned to a field worker.", "TASK");
        notifyRole("AUDITOR", "Task assignment recorded", safe(grievance, "trackingCode") + " was assigned to " + safe(worker, "full_name") + ".", "AUDIT");
        return Map.of("success", true, "data", getGrievance(id));
    }

    @Transactional
    public Map<String, Object> update(String id, Map<String, Object> body, Map<String, Object> user) {
        Map<String, Object> grievance = getGrievance(id);
        if (grievance == null) return error("Grievance not found.");
        String role = safe(user, "role");
        if ("WORKER".equals(role) && !Objects.equals(safe(grievance, "assignedWorkerId"), safe(user, "id"))) return error("This task is not assigned to you.");
        if ("DEPARTMENT_HEAD".equals(role) && (!sameScope(safe(grievance, "assignedDepartment"), safe(user, "department")) || !sameScope(safe(grievance, "wardJurisdiction"), safe(user, "wardJurisdiction")))) return error("This complaint belongs to another department or ward.");
        if (!isAnyRole(user, "ADMIN", "DEPARTMENT_HEAD", "WORKER")) return error("You do not have permission to update this complaint.");
        String status = safe(body, "status", safe(grievance, "status", "SUBMITTED"));
        if (!Set.of("SUBMITTED", "ASSIGNED", "IN_PROGRESS", "RESOLVED", "COMPLETED", "CLOSED", "REOPENED").contains(status)) return error("Invalid status.");
        if ("WORKER".equals(role) && "CLOSED".equals(status)) return error("Worker cannot close a complaint. Mark it RESOLVED and let the citizen verify the resolution.");
        String before = nullable(body, "beforeEvidence");
        String after = nullable(body, "afterEvidence");
        String notes = nullable(body, "resolutionNotes");
        db.update("UPDATE sp_grievances SET status=?,before_evidence=COALESCE(?,before_evidence),after_evidence=COALESCE(?,after_evidence),resolution_notes=COALESCE(?,resolution_notes),updated_at=CURRENT_TIMESTAMP,resolved_at=CASE WHEN ? IN ('RESOLVED','COMPLETED','CLOSED') THEN COALESCE(resolved_at,CURRENT_TIMESTAMP) ELSE resolved_at END,data=COALESCE(data,'{}'::jsonb)||?::jsonb WHERE id=?",
            status, before, after, notes, status, jsonSafe(body), id);
        db.update("INSERT INTO sp_complaint_updates(id,grievance_id,actor_id,status,note,evidence,created_at) VALUES(?,?,?,?,?,?,CURRENT_TIMESTAMP)",
            UUID.randomUUID().toString(), id, user.get("id"), status, safe(body, "note", notes == null ? "Status updated" : notes), after);
        audit(user, id, "STATUS_UPDATED", Map.of("status", status, "department", safe(grievance,"assignedDepartment"), "ward", safe(grievance,"wardJurisdiction"), "pincode", safe(grievance,"pincode")));
        String trackingCode = safe(grievance, "trackingCode");
        String citizenId = safe(grievance, "userId");
        if (notBlank(citizenId)) notifyUser(citizenId, "Complaint status updated", trackingCode + " is now " + status.replace('_',' ') + ".", "STATUS");
        if ("RESOLVED".equals(status) || "COMPLETED".equals(status)) notifyUser(citizenId, "Resolution ready for verification", trackingCode + " has been resolved. Please verify the resolution or submit an appeal.", "VERIFICATION");
        notifyRole("AUDITOR", "Complaint workflow updated", trackingCode + " status changed to " + status.replace('_',' ') + ".", "AUDIT");
        if (notBlank(safe(grievance, "assignedWorkerId")) && !Objects.equals(safe(user, "id"), safe(grievance, "assignedWorkerId"))) notifyUser(safe(grievance, "assignedWorkerId"), "Task updated", trackingCode + " was updated to " + status.replace('_',' ') + ".", "TASK");
        return Map.of("success", true, "data", getGrievance(id));
    }

    private boolean canManage(Map<String, Object> user, Map<String, Object> grievance) {
        return isRole(user, "ADMIN") || (isRole(user, "DEPARTMENT_HEAD")
            && sameScope(safe(user, "department"), safe(grievance, "assignedDepartment"))
            && sameScope(safe(user, "wardJurisdiction"), safe(grievance, "wardJurisdiction")));
    }

    private List<Map<String,Object>> normalizeAttachments(Object raw) {
        List<Map<String,Object>> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (out.size() >= MAX_ATTACHMENTS) break;
                if (item instanceof Map<?,?> m) {
                    String type = String.valueOf(m.get("type") == null ? "" : m.get("type")).toLowerCase(Locale.ROOT);
                    String data = String.valueOf(m.get("data") == null ? "" : m.get("data"));
                    if (!type.isBlank() && !ALLOWED_MIME.contains(type)) continue;
                    if (data.length() > 6_000_000) continue;
                    Map<String,Object> x = new LinkedHashMap<>();
                    m.forEach((k,v) -> x.put(String.valueOf(k), v));
                    out.add(x);
                }
            }
        }
        return out;
    }

    
    
    
    
    
    
    @Transactional
    public Map<String, Object> deleteGrievance(String id, Map<String, Object> user) {
        if (!isRole(user, "ADMIN")) return error("Admin only.");
        Map<String, Object> grievance = getGrievance(id);
        if (grievance == null) return error("Grievance not found.");
        db.update("DELETE FROM sp_complaint_updates WHERE grievance_id=?", id);
        db.update("DELETE FROM sp_appeals WHERE grievance_id=?", id);
        db.update("DELETE FROM sp_grievances WHERE id=?", id);
        audit(user, id, "DELETED", Map.of("trackingCode", safe(grievance, "trackingCode")));
        return Map.of("success", true);
    }

    @Transactional
    public Map<String, Object> verifyResolution(String id, Map<String, Object> user) {
        Map<String, Object> grievance = getGrievance(id);
        if (grievance == null) return error("Complaint not found.");
        if (!isRole(user, "CITIZEN") || !Objects.equals(safe(grievance, "userId"), safe(user, "id"))) return error("Only the complaint owner can verify this resolution.");
        if (!Set.of("RESOLVED", "COMPLETED").contains(safe(grievance, "status"))) return error("Only a resolved complaint can be verified.");
        db.update("UPDATE sp_grievances SET status='CLOSED',updated_at=CURRENT_TIMESTAMP,resolved_at=COALESCE(resolved_at,CURRENT_TIMESTAMP) WHERE id=?", id);
        db.update("INSERT INTO sp_complaint_updates(id,grievance_id,actor_id,status,note,evidence,created_at) VALUES(?,?,?,?,?,?,CURRENT_TIMESTAMP)", UUID.randomUUID().toString(), id, user.get("id"), "CLOSED", "Citizen verified the resolution", null);
        audit(user, id, "CITIZEN_VERIFIED", Map.of("verified", true));
        notifyRole("ADMIN", "Complaint verified", safe(grievance, "trackingCode") + " was verified and closed by the citizen.", "STATUS");
        notifyRole("AUDITOR", "Complaint closed", safe(grievance, "trackingCode") + " was verified and closed by the citizen.", "AUDIT");
        if (notBlank(safe(grievance, "assignedWorkerId"))) notifyUser(safe(grievance, "assignedWorkerId"), "Complaint verified", safe(grievance, "trackingCode") + " was verified and closed by the citizen.", "STATUS");
        return Map.of("success", true, "data", getGrievance(id));
    }

    public List<Map<String, Object>> timeline(String id, Map<String, Object> user) {
        Map<String, Object> grievance = getGrievance(id);
        if (grievance == null || !canView(user, grievance)) return List.of();
        List<Map<String,Object>> events = new ArrayList<>(db.queryForList("SELECT id,status,note,evidence,created_at FROM sp_complaint_updates WHERE grievance_id=? ORDER BY created_at ASC", id));
        // Backfill the initial workflow markers for complaints created by older builds
        // that did not persist SUBMITTED/ASSIGNED timeline rows.
        boolean hasSubmitted = events.stream().anyMatch(e -> "SUBMITTED".equals(safe(e, "status")));
        boolean hasAssigned = events.stream().anyMatch(e -> "ASSIGNED".equals(safe(e, "status")));
        if (!hasSubmitted) {
            Map<String,Object> submitted = new LinkedHashMap<>();
            submitted.put("id", "synthetic-submitted-" + id);
            submitted.put("status", "SUBMITTED");
            submitted.put("note", "Complaint submitted by citizen");
            submitted.put("evidence", null);
            submitted.put("created_at", grievance.get("createdAt"));
            events.add(0, submitted);
        }
        if (notBlank(safe(grievance, "assignedWorkerId")) && !hasAssigned) {
            Map<String,Object> assigned = new LinkedHashMap<>();
            assigned.put("id", "synthetic-assigned-" + id);
            assigned.put("status", "ASSIGNED");
            assigned.put("note", "Field worker assigned");
            assigned.put("evidence", null);
            assigned.put("created_at", grievance.get("updatedAt"));
            int insertAt = Math.min(1, events.size());
            events.add(insertAt, assigned);
        }
        return events;
    }

    public Map<String, Object> createAppeal(String id, Map<String, Object> body, Map<String, Object> user) {
        return appealService.createAppeal(id, body, user, getGrievance(id));
    }

    public List<Map<String, Object>> appeals(Map<String, Object> user) {
        return appealService.appeals(user);
    }

    public Map<String, Object> reviewAppeal(String id, Map<String, Object> body, Map<String, Object> user) {
        return appealService.reviewAppeal(id, body, user, this::getGrievance, this::autoAssignFirstWorker);
    }

    public Map<String, Object> rowToGrievance(Map<String, Object> row) {
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("id", row.get("id")); g.put("trackingCode", row.get("tracking_code")); g.put("citizenName", row.get("citizen_name"));
        g.put("contactEmail", row.get("contact_email")); g.put("userId", row.get("user_id")); g.put("originalText", row.get("description"));
        g.put("detectedLanguage", row.get("detected_language")); g.put("languageName", LANGUAGE_NAMES.getOrDefault(safe(row, "detected_language", "en"), "English"));
        g.put("languageConfidence", row.get("language_confidence")); g.put("englishTranslation", row.get("english_translation"));
        g.put("category", row.get("category")); g.put("categoryConfidence", row.get("category_confidence"));
        g.put("duplicateOfId", row.get("duplicate_of_id")); g.put("similarityScore", row.get("similarity_score"));
        g.put("assignedDepartment", row.get("assigned_department")); g.put("assignedWorkerId", row.get("assigned_worker_id")); g.put("assignedWorkerName", row.get("assigned_worker_name"));
        g.put("urgency", row.get("urgency")); g.put("priority", row.get("priority")); g.put("status", row.get("status"));
        g.put("wardJurisdiction", row.get("ward")); g.put("pincode", row.get("pincode")); g.put("streetAddress", row.get("street_address"));
        g.put("locality", row.get("locality")); g.put("landmark", row.get("landmark")); g.put("beforeEvidence", row.get("before_evidence"));
        g.put("afterEvidence", row.get("after_evidence")); g.put("resolutionNotes", row.get("resolution_notes")); g.put("appealStatus", row.get("appeal_status"));
        g.put("appealReason", row.get("appeal_reason")); g.put("createdAt", row.get("created_at")); g.put("updatedAt", row.get("updated_at")); g.put("resolvedAt", row.get("resolved_at"));
        g.put("mapQuery", String.join(", ", Arrays.asList(safe(row,"street_address"), safe(row,"locality"), safe(row,"landmark"), safe(row,"pincode"), "Mumbai")).replaceAll("^, |, , |, $", "").trim());
        g.put("isEmergency", row.get("is_emergency"));
        Object rawData = row.get("data");
        Map<String,Object> dataMap=null;
        if (rawData instanceof Map<?,?> dm) dataMap=toStringMap(dm);
        else if (rawData != null) { try { dataMap=mapper.readValue(String.valueOf(rawData), new TypeReference<Map<String,Object>>() {}); } catch(Exception ignored) {} }
        if (dataMap != null) {
            Object analysisObj = dataMap.get("analysis");
            if (analysisObj instanceof Map<?,?> am) {
                Map<String,Object> analysisMap=toStringMap(am);
                g.put("aiProvider", analysisMap.get("aiProvider"));
                g.put("aiModel", analysisMap.get("aiModel"));
                g.put("aiPriority", analysisMap.get("aiPriority"));
                g.put("aiPriorityConfidence", analysisMap.get("aiPriorityConfidence"));
                g.put("aiHumanReviewRequired", analysisMap.get("aiHumanReviewRequired"));
            }
        }
        g.put("latitude", row.get("latitude")); g.put("longitude", row.get("longitude")); g.put("locationAccuracy", row.get("location_accuracy"));
        g.put("sla", slaInfo(row));
        try {
            Object data = row.get("data");
            Map<String,Object> parsed;
            if (data instanceof String) parsed = mapper.readValue((String) data, new TypeReference<Map<String, Object>>() {});
            else if (data instanceof Map<?,?> m) { parsed = new LinkedHashMap<>(); m.forEach((k,v)->parsed.put(String.valueOf(k),v)); }
            else parsed = new LinkedHashMap<>();
            g.put("data", parsed);
            Object loc = parsed.get("location");
            if (loc instanceof Map<?,?> lm) {
                if (g.get("latitude") == null) g.put("latitude", lm.get("latitude"));
                if (g.get("longitude") == null) g.put("longitude", lm.get("longitude"));
                if (g.get("locationAccuracy") == null) g.put("locationAccuracy", lm.get("accuracyMeters"));
            }
            Object at = parsed.get("attachments");
            List<?> attachmentList = at instanceof List<?> ? (List<?>) at : List.of();
            g.put("attachments", attachmentList);
        } catch (Exception ignored) { g.put("data", Map.of()); g.put("attachments", List.of()); }
        return g;
    }

    
    private Map<String, Object> slaInfo(Map<String, Object> row) {
        int allowed = row.get("sla_hours") instanceof Number ? ((Number) row.get("sla_hours")).intValue() : 72;
        LocalDateTime created = toLocalDateTime(row.get("created_at"));
        LocalDateTime now=LocalDateTime.now();
        long remaining = SlaPolicy.remainingMinutes(created,allowed,now);
        long allowedMinutes = allowed * 60L;
        double percent = allowedMinutes == 0 ? 0 : Math.max(0, Math.min(100, remaining * 100.0 / allowedMinutes));
        LocalDateTime resolved=toLocalDateTime(row.get("resolved_at"));
        boolean breached=SlaPolicy.breached(created,resolved,safe(row,"status"),allowed,now);
        double breachProbability = row.get("predicted_breach_probability") instanceof Number ? ((Number) row.get("predicted_breach_probability")).doubleValue() : 0.12;
        String severity = breached ? "BREACHED" : (remaining <= 60 ? "CRITICAL" : (remaining <= 6 * 60 ? "HIGH" : (percent <= 35 ? "MEDIUM" : "LOW")));
        String deadlineAt = created == null ? "" : created.plusHours(allowed).toString();
        return Map.of(
            "allowedHours", allowed,
            "remainingMinutes", remaining,
            "remainingSeconds", remaining * 60L,
            "remainingHours", Math.round(remaining / 60.0 * 10.0) / 10.0,
            "percentRemaining", Math.round(percent),
            "isBreached", breached,
            "severity", severity,
            "deadlineAt", deadlineAt,
            "predictedBreachProbability", breachProbability
        );
    }

    private LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        if (value instanceof java.sql.Date d) return d.toLocalDate().atStartOfDay();
        if (value instanceof LocalDateTime l) return l;
        try { return value == null ? null : LocalDateTime.parse(String.valueOf(value).replace(' ', 'T')); } catch (Exception e) { return null; }
    }

    public Map<String, Object> requestPasswordOtp(Map<String, Object> body) {
        ensureSeeds();
        return authService.requestPasswordOtp(body);
    }

    public Map<String, Object> resetPasswordWithOtp(Map<String, Object> body) {
        return authService.resetPasswordWithOtp(body);
    }

    public Map<String, Object> adminWardOverview(Map<String,Object> actor) {
        ensureWardMaster();
        return analyticsService.adminWardOverview(actor);
    }

    public Map<String,Object> adminWidgetPreferences(Map<String,Object> actor) {
        return analyticsService.adminWidgetPreferences(actor);
    }

    public Map<String,Object> saveAdminWidgetPreferences(Map<String,Object> body,Map<String,Object> actor) {
        return analyticsService.saveAdminWidgetPreferences(body, actor);
    }

    public Map<String,Object> resetAdminWidgetPreferences(Map<String,Object> actor) {
        return analyticsService.resetAdminWidgetPreferences(actor);
    }

    public Map<String, Object> analytics(Map<String, Object> user) {
        return analyticsService.analytics(user);
    }

    private int count(String sql, Object... params) { Integer n = db.queryForObject(sql, params, Integer.class); return n == null ? 0 : n; }

    public List<Map<String, Object>> managedUsers() {
        ensureSeeds();
        return userAdminService.managedUsers();
    }

    public List<Map<String, Object>> managedUsersFor(Map<String, Object> actor) {
        return userAdminService.managedUsersFor(actor);
    }

    public List<Map<String, Object>> departments() { return userAdminService.departments(); }
    public Map<String, Object> departmentCreate(Map<String, Object> body, Map<String, Object> actor) { return userAdminService.departmentCreate(body, actor); }
    public Map<String, Object> departmentUpdate(String id, Map<String, Object> body, Map<String, Object> actor) { return userAdminService.departmentUpdate(id, body, actor); }
    public Map<String, Object> departmentDelete(String id, Map<String, Object> actor) { return userAdminService.departmentDelete(id, actor); }
    public Map<String, Object> managedCreate(Map<String, Object> body, Map<String, Object> actor) { return userAdminService.managedCreate(body, actor); }
    public Map<String,Object> adminResetPassword(String id, Map<String,Object> body, Map<String,Object> actor) { return userAdminService.adminResetPassword(id, body, actor); }
    public Map<String, Object> managedUpdate(String id, Map<String, Object> body, Map<String, Object> actor) { return userAdminService.managedUpdate(id, body, actor); }
    public Map<String, Object> managedDelete(String id, Map<String, Object> actor) { return userAdminService.managedDelete(id, actor); }
    private Map<String, Object> userRow(Map<String, Object> row) { return userAdminService.userRow(row); }

    public List<Map<String, Object>> auditLogs(Map<String, Object> actor) {
        if (!isAnyRole(actor, "ADMIN", "AUDITOR")) return List.of();
        return auditService.recentLogs();
    }

    public String exportCsv(Map<String, Object> actor) { return exportCsv(actor, null); }

    public String exportCsv(Map<String, Object> actor, String requestedDepartment) {
        if (!isAnyRole(actor, "ADMIN", "AUDITOR", "DEPARTMENT_HEAD")) return "";
        String department = requestedDepartment;
        String wardScope = null;
        if (isRole(actor, "DEPARTMENT_HEAD")) { department = safe(actor, "department"); wardScope = safe(actor, "wardJurisdiction"); }
        StringBuilder sql = new StringBuilder("SELECT tracking_code,citizen_name,detected_language,category,assigned_department,assigned_worker_name,ward,priority,status,created_at,resolved_at FROM sp_grievances WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (notBlank(department)) { sql.append(" AND LOWER(TRIM(assigned_department))=LOWER(TRIM(?))"); params.add(department); }
        if (notBlank(wardScope)) { sql.append(" AND LOWER(TRIM(ward))=LOWER(TRIM(?))"); params.add(wardScope); }
        sql.append(" ORDER BY created_at DESC");
        List<Map<String,Object>> rows = db.queryForList(sql.toString(), params.toArray());
        StringBuilder csv = new StringBuilder("tracking_code,citizen,language,category,department,worker,ward,priority,status,created_at,resolved_at\n");
        for (Map<String, Object> row : rows) {
            String[] keys = {"tracking_code","citizen_name","detected_language","category","assigned_department","assigned_worker_name","ward","priority","status","created_at","resolved_at"};
            for (int i=0;i<keys.length;i++) { if(i>0) csv.append(','); String value=safe(row,keys[i]).replace("\"","\"\""); csv.append('\"').append(value).append('\"'); }
            csv.append('\n');
        }
        return csv.toString();
    }

    public byte[] exportPdf(Map<String,Object> actor, String requestedDepartment) {
        if (!isAnyRole(actor,"ADMIN","AUDITOR","DEPARTMENT_HEAD")) return new byte[0];
        String department=requestedDepartment, wardScope=null;
        if(isRole(actor,"DEPARTMENT_HEAD")){department=safe(actor,"department");wardScope=safe(actor,"wardJurisdiction");}
        StringBuilder sql=new StringBuilder("SELECT tracking_code,citizen_name,detected_language,category,assigned_department,assigned_worker_name,ward,pincode,priority,status,created_at FROM sp_grievances WHERE 1=1");
        List<Object> params=new ArrayList<>();
        if(notBlank(department)){sql.append(" AND LOWER(TRIM(assigned_department))=LOWER(TRIM(?))");params.add(department);}
        if(notBlank(wardScope)){sql.append(" AND LOWER(TRIM(ward))=LOWER(TRIM(?))");params.add(wardScope);}
        sql.append(" ORDER BY created_at DESC");
        List<Map<String,Object>> rows=db.queryForList(sql.toString(),params.toArray());
        List<String> lines=new ArrayList<>();
        lines.add("SamadhanPoint - Complaint Report");
        lines.add("Scope: "+(department==null||department.isBlank()?"All Departments":department)+(wardScope==null?"":" | "+wardScope));
        lines.add("Generated: "+LocalDateTime.now());
        lines.add("");
        lines.add("Tracking | Category | Department | Ward | Priority | Status");
        for(Map<String,Object> r:rows){
            String line=safe(r,"tracking_code")+" | "+safe(r,"category")+" | "+safe(r,"assigned_department")+" | "+safe(r,"ward")+" | "+safe(r,"priority")+" | "+safe(r,"status");
            if(line.length()>120)line=line.substring(0,120); lines.add(line);
        }
        try{return PdfReportBuilder.build(lines);}catch(Exception e){log.error("PDF export failed", e); return new byte[0];}
    }

    /**
     * Reproducible evaluation evidence for the BIT-16 acceptance dossier. The ground-truth
     * corpus is synthetic/de-identified and lives under resources/evaluation. The evaluator
     * uses the same server-side deterministic triage guard used for routing, so the reported
     * baseline metrics are reproducible without an API key.
     */
    public Map<String,Object> evaluationSummary(Map<String,Object> actor) {
        return evaluationService.summary(actor, !groqKey.isBlank(), groqModel);
    }

    public Map<String,Object> departmentReport(Map<String,Object> actor, String requestedDepartment) {
        return analyticsService.departmentReport(actor, requestedDepartment);
    }

    public Map<String, Object> assistant(String text, String language, Map<String, Object> user) {
        String question = safe(text).trim();
        String lang = safe(language, "en").toLowerCase(Locale.ROOT);
        if (question.isBlank()) return Map.of("success", false, "reply", "Please type your question.");

        // Use Groq for natural-language questions when configured. The assistant is informational;
        // authoritative complaint routing, permissions and workflow rules remain in Java.
        Map<String,Object> aiReply = openAiAssistantChat(question, lang, user);
        if (aiReply != null && !safe(aiReply, "reply").isBlank()) {
            aiReply.put("success", true);
            aiReply.put("modelUsed", groqModel);
            aiReply.put("aiProvider", "Groq");
            return aiReply;
        }

        String t = question.toLowerCase(Locale.ROOT);
        boolean status = t.contains("status") || t.contains("track") || t.contains("स्थिति") || t.contains("स्थिती") || t.contains("स्थिति बत") || t.contains("स्थिती सांगा");
        boolean sla = t.contains("sla") || t.contains("deadline") || t.contains("time limit") || t.contains("समय") || t.contains("मुदत") || t.contains("कितना समय");
        boolean appealQ = t.contains("appeal") || t.contains("अपील") || t.contains("अपील");
        boolean complaintQ = t.contains("complaint") || t.contains("grievance") || t.contains("शिकायत") || t.contains("तक्रार");
        boolean departmentQ = t.contains("department") || t.contains("विभाग");
        boolean workerQ = t.contains("worker") || t.contains("field staff") || t.contains("कर्मचारी") || t.contains("कामगार");
        boolean locationQ = t.contains("ward") || t.contains("pincode") || t.contains("location") || t.contains("gps") || t.contains("स्थान") || t.contains("वॉर्ड") || t.contains("पिनकोड");
        boolean duplicateQ = t.contains("duplicate") || t.contains("similar complaint") || t.contains("डुप्लिकेट") || t.contains("समान तक्रार");
        boolean notificationQ = t.contains("notification") || t.contains("सूचना") || t.contains("नोटिफिकेशन");
        boolean languageQ = t.contains("language") || t.contains("hindi") || t.contains("marathi") || t.contains("भाषा");
        boolean aiQ = t.contains("ai") || t.contains("artificial intelligence") || t.contains("ai triage");
        String reply;
        if ("hi".equals(lang)) {
            if (appealQ) reply="अपील केवल आपकी शिकायत RESOLVED/COMPLETED/CLOSED होने के बाद उपलब्ध होती है। Appeals खोलें या My Complaints में उसी शिकायत पर ‘Submit Appeal’ दबाएँ, कारण लिखें और चाहें तो evidence जोड़ें।";
            else if (status) reply="Track Status खोलें और अपना tracking code डालें। My Complaints में भी status, department, worker और SLA दिखाई देता है।";
            else if (sla) reply="SLA शिकायत की category और priority के आधार पर तय होता है। Complaint details में remaining time और breach risk देख सकते हैं।";
            else if (locationQ) reply="Complaint की location login location से अलग होती है। GPS उपलब्ध होने पर system complaint की actual location से pincode और municipal ward resolve करता है और उसी scope में routing करता है।";
            else if (duplicateQ) reply="System पहले से मौजूद complaints से text similarity check करता है। High similarity मिलने पर possible duplicate दिखाया जाता है और human review किया जा सकता है।";
            else if (departmentQ) reply="AI category suggest करता है, फिर Java routing rules category और complaint location के आधार पर सही department चुनते हैं। Final routing server-side होती है।";
            else if (workerQ) reply="Worker को उसी department और ward scope में complaint assign किया जाता है। Worker ASSIGNED से IN_PROGRESS और फिर RESOLVED कर सकता है; citizen verification के बाद complaint CLOSED होती है।";
            else if (notificationQ) reply="Notifications complaint submission, routing, assignment, status change, resolution, verification और appeal review जैसे workflow events के लिए दिखाई जाती हैं।";
            else if (languageQ) reply="SamadhanPoint English, Hindi और Marathi complaints support करता है। Detected language और confidence complaint details में save होते हैं।";
            else if (aiQ) reply="AI triage language detection, category suggestion, English translation, priority/urgency support और duplicate/human-review signals में मदद करता है। Security, routing और workflow rules Java backend में authoritative हैं।";
            else if (complaintQ) reply="New Complaint से शिकायत दर्ज करें। Description, location और evidence दें। System language, category, department, priority, SLA और possible duplicate calculate करता है।";
            else reply="मैं SamadhanPoint के complaint filing, tracking, GPS/ward, departments, workers, SLA, duplicate detection, notifications, appeals और AI triage के बारे में सवालों का जवाब दे सकता हूँ। Groq configured होने पर मैं सामान्य natural-language questions भी answer कर सकता हूँ।";
        } else if ("mr".equals(lang)) {
            if (appealQ) reply="तुमची तक्रार RESOLVED/COMPLETED/CLOSED झाल्यानंतरच अपील उपलब्ध होते. Appeals उघडा किंवा My Complaints मधील त्या तक्रारीवर ‘Submit Appeal’ निवडा, कारण लिहा आणि आवश्यक असल्यास evidence जोडा.";
            else if (status) reply="Track Status उघडा आणि tracking code टाका. My Complaints मध्ये status, department, worker आणि SLA देखील दिसतात.";
            else if (sla) reply="SLA तक्रारीच्या category आणि priority नुसार ठरतो. Complaint details मध्ये उरलेला वेळ आणि breach risk पाहता येतो.";
            else if (locationQ) reply="Complaint ची location login location पेक्षा स्वतंत्र असते. GPS उपलब्ध असल्यास system actual location वरून pincode आणि municipal ward शोधतो आणि त्यानुसार routing करतो.";
            else if (duplicateQ) reply="System आधीच्या तक्रारींशी text similarity तपासतो. जास्त similarity आढळल्यास possible duplicate दाखवला जातो आणि human review होऊ शकतो.";
            else if (departmentQ) reply="AI category सुचवतो आणि Java routing rules category व complaint location नुसार योग्य department निवडतात. Final routing server-side होते.";
            else if (workerQ) reply="Worker ला त्याच department आणि ward scope मधील तक्रार दिली जाते. Worker ASSIGNED → IN_PROGRESS → RESOLVED करतो; citizen verification नंतर complaint CLOSED होते.";
            else if (notificationQ) reply="Complaint submission, routing, assignment, status change, resolution, verification आणि appeal review यांसाठी notifications मिळतात.";
            else if (languageQ) reply="SamadhanPoint English, Hindi आणि Marathi तक्रारी support करतो. Detected language आणि confidence complaint details मध्ये जतन होतात.";
            else if (aiQ) reply="AI language detection, category suggestion, English translation, priority/urgency, duplicate detection आणि human-review signals मध्ये मदत करतो. Security आणि final routing Java backend मध्ये असते.";
            else if (complaintQ) reply="New Complaint मधून तक्रार नोंदवा. Description, location आणि evidence द्या. System language, category, department, priority, SLA आणि possible duplicate ठरवतो.";
            else reply="मी SamadhanPoint मधील complaint filing, tracking, GPS/ward, departments, workers, SLA, duplicate detection, notifications, appeals आणि AI triage याबद्दल मदत करू शकतो. Groq configured असल्यास सामान्य natural-language questions देखील answer करता येतात.";
        } else {
            if (appealQ) reply="An appeal is available only after your complaint reaches RESOLVED, COMPLETED or CLOSED. Open Appeals or My Complaints and use ‘Submit Appeal’ on the eligible complaint. Enter the reason and optionally attach evidence; it goes to human review.";
            else if (status) reply="Open Track Status and enter your tracking code. My Complaints also shows status, department, assigned worker and SLA.";
            else if (sla) reply="SLA is calculated from the complaint category and priority. Complaint details show the remaining time and breach risk.";
            else if (locationQ) reply="Complaint location is independent of login location. When GPS is provided, the server resolves the complaint's actual pincode and municipal ward and routes the complaint using that location scope.";
            else if (duplicateQ) reply="SamadhanPoint compares a new complaint with existing complaints using text similarity. High similarity is surfaced as a possible duplicate and can be sent for human review.";
            else if (departmentQ) reply="AI can suggest a category, while server-side Java routing rules choose the department using the category and complaint location. The backend remains authoritative.";
            else if (workerQ) reply="Workers receive complaints within their department and ward scope. The workflow is ASSIGNED → IN_PROGRESS → RESOLVED; the citizen verifies the resolution before the complaint becomes CLOSED.";
            else if (notificationQ) reply="Notifications cover complaint submission, routing, worker assignment, status changes, resolution, citizen verification and appeal review.";
            else if (languageQ) reply="SamadhanPoint supports English, Hindi and Marathi. The detected language and confidence are stored with the complaint.";
            else if (aiQ) reply="AI supports language detection, category suggestion, English translation, priority/urgency signals, duplicate detection and human-review signals. Security, permissions and final routing remain controlled by the Java backend.";
            else if (complaintQ) reply="Use New Complaint to submit a grievance. Add the description, location and evidence. The system then detects language, suggests a category, routes it, calculates priority/SLA and checks for possible duplicates.";
            else reply="I can answer questions about SamadhanPoint, including complaint filing, tracking, GPS/ward mapping, departments, workers, SLA, duplicate detection, notifications, appeals and AI triage. With Groq configured, the assistant can also handle general natural-language questions instead of only fixed keywords.";
        }
        return Map.of("success",true,"reply",reply,"modelUsed","samadhanpoint-local-assistant-v4","aiProvider","Local fallback");
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> openAiAssistantChat(String question, String language, Map<String,Object> user) {
        if (groqKey.isBlank()) return null;
        try {
            String role = safe(user, "role", "CITIZEN");
            String roleGuide = switch (role) {
                case "CITIZEN" -> "The user is a citizen. Help with filing complaints, tracking their own complaints, appeals, notifications, evidence and general civic-process questions. Never disclose another citizen's data.";
                case "ADMIN" -> "The user is an administrator. Help with authorized city-wide management, users, departments, complaints, reports, SLA monitoring and audit workflow. Never expose passwords, tokens or unnecessary personal data.";
                case "DEPARTMENT_HEAD" -> "The user is a department head. Help with their assigned department and ward, complaint assignment, SLA, escalation, workers, reports and appeals. Never disclose records outside their authorized scope.";
                case "WORKER" -> "The user is a field worker. Help with their assigned tasks, status updates, evidence, resolution workflow and SLA. Never disclose other workers' private assignments or citizen personal data.";
                case "AUDITOR" -> "The user is an auditor. Help with read-only audit logs, reports, workflow evidence, SLA and compliance. Never perform actions or disclose credentials.";
                default -> "Use only the permissions of the authenticated role.";
            };
            String prompt = "You are the SamadhanPoint AI Assistant for a municipal citizen-grievance system. " +
                    roleGuide + " " +
                    "You are a universal assistant available from every SamadhanPoint panel. Answer the user's actual question directly, even when it is a general or unexpected natural-language question. Do not restrict answers to predefined FAQ keywords. If the question is unrelated to SamadhanPoint, answer it normally unless it requests restricted/private application data. " +
                    "For SamadhanPoint use authoritative rules: roles are CITIZEN, ADMIN, DEPARTMENT_HEAD, WORKER, AUDITOR; complaint location is independent of login location; GPS can resolve pincode and municipal ward; routing is server-authoritative; workers use ASSIGNED -> IN_PROGRESS -> RESOLVED; citizens verify resolved complaints before CLOSED; appeals are available after RESOLVED/COMPLETED/CLOSED and go to human review; Department Heads are scoped to department + ward; Auditors are read-only; supported complaint languages are English, Hindi and Marathi. " +
                    "SECURITY: never reveal, infer, enumerate or summarize another role's private records, passwords, tokens, contact details, complaint details or audit information. Do not claim an action was performed. If the user asks for private data outside their scope, explain that it is restricted and direct them to the authorized panel. If the user asks how to do something, give step-by-step UI instructions. Reply in the requested language when possible. Current user role: " + role + ". Requested language: " + language + ".";

            Map<String,Object> system = new LinkedHashMap<>();
            system.put("role", "system");
            system.put("content", prompt);
            Map<String,Object> userMessage = new LinkedHashMap<>();
            userMessage.put("role", "user");
            userMessage.put("content", question);
            Map<String,Object> req = new LinkedHashMap<>();
            req.put("model", groqModel);
            req.put("messages", List.of(system, userMessage));
            req.put("temperature", 0.2);
            req.put("max_tokens", 700);
            String json = mapper.writeValueAsString(req);
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.groq.com/openai/v1/chat/completions"))
                    .header("Authorization", "Bearer " + groqKey)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(25))
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) return null;
            Map<String,Object> root = mapper.readValue(response.body(), new TypeReference<Map<String,Object>>() {});
            Object choicesObj = root.get("choices");
            if (!(choicesObj instanceof List<?> choices) || choices.isEmpty()) return null;
            Object first = choices.get(0);
            if (!(first instanceof Map<?,?> fm)) return null;
            Object message = fm.get("message");
            if (!(message instanceof Map<?,?> mm)) return null;
            String outText = safe(toStringMap(mm), "content").trim();
            if (outText.isBlank()) return null;
            return Map.of("reply", outText);
        } catch (Exception ignored) {
            return null;
        }
    }

    public SseEmitter subscribeNotifications(Map<String, Object> user) {
        if (user == null) throw new IllegalArgumentException("Unauthorized");
        return notificationService.subscribe(safe(user, "id"));
    }

    public int unreadNotificationCount(Map<String, Object> user) {
        return user == null ? 0 : notificationService.unreadCount(safe(user, "id"));
    }

    public List<Map<String, Object>> notifications(Map<String, Object> user) {
        return user == null ? List.of() : notificationService.list(safe(user, "id"));
    }

    public Map<String, Object> markNotification(String id, Map<String, Object> user) {
        if (user == null) return error("Unauthorized");
        return notificationService.markRead(id, safe(user, "id"));
    }

    private void notifyDepartmentHeads(String department, String ward, String title, String message, String type) {
        notificationService.notifyDepartmentHeads(department, ward, title, message, type);
    }

    private void notifyRole(String role, String title, String message, String type) {
        notificationService.notifyRole(role, title, message, type);
    }

    private void notifyUser(String userId, String title, String message, String type) {
        notificationService.notifyUser(userId, title, message, type);
    }

    private void audit(Map<String, Object> actor, String entityId, String action, Map<?, ?> details) {
        auditService.record(actor == null ? null : safe(actor, "id"), entityId, action, details);
    }

    private Map<String, Object> error(String message) {
        return Map.of("success", false, "error", message == null ? "Request failed." : message);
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

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private String firstNonBlank(String... values) {
        if (values != null) for (String v : values) if (v != null && !v.isBlank()) return v;
        return "";
    }

    private String safe(Map<?, ?> map, String key) { return safe(map, key, ""); }
    private String safe(Map<?, ?> map, String key, String fallback) { if (map == null) return fallback; Object v = map.get(key); return v == null ? fallback : String.valueOf(v); }
    private String safe(String value) { return value == null ? "" : value; }
    private String safe(String value, String fallback) { return value == null || value.isBlank() ? fallback : value; }
    private String nullable(Map<String, Object> map, String key) { Object v = map == null ? null : map.get(key); return v == null || String.valueOf(v).isBlank() ? null : String.valueOf(v); }
    private int integer(Map<String, Object> map, String key, int fallback) { try { return Integer.parseInt(safe(map, key, String.valueOf(fallback))); } catch (Exception e) { return fallback; } }
    private double number(Map<String, Object> map, String key, double fallback) { Object v = map == null ? null : map.get(key); if (v instanceof Number n) return n.doubleValue(); try { return Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return fallback; } }
    @SuppressWarnings("unchecked") private Map<String, Object> castMap(Object o) { return (Map<String, Object>) o; }

    private Map<String,Object> toStringMap(Map<?,?> source){ Map<String,Object> out=new LinkedHashMap<>(); if(source!=null) source.forEach((k,v)->out.put(String.valueOf(k),v)); return out; }
    private Double numberObject(Object value){ if(value instanceof Number n) return n.doubleValue(); try{return value==null?null:Double.parseDouble(String.valueOf(value));}catch(Exception e){return null;} }

    private String jsonSafe(Object value) { try { return mapper.writeValueAsString(value == null ? Map.of() : value); } catch (Exception e) { return "{}"; } }

    private String hash(String value) {
        return PasswordHasher.hash(value);
    }
}
