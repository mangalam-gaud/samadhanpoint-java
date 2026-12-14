<div align="center">
  <img src="backend/src/main/resources/static/assets/samadhanpoint-logo.png" alt="SamadhanPoint Logo" width="96" />
  <h1>SamadhanPoint 2.0</h1>
  <p><strong>Turning Concerns into Solutions.</strong></p>
  <p>Multilingual Civic Grievance Triage • Automatic Ward Routing • Live SLA Monitoring • Real-Time SSE • Human Escalation</p>

  <p>
    <img src="https://img.shields.io/badge/Java-21-orange?style=for-the-badge&logo=openjdk" alt="Java 21" />
    <img src="https://img.shields.io/badge/Spring%20Boot-3.5.5-brightgreen?style=for-the-badge&logo=springboot" alt="Spring Boot 3.5.5" />
    <img src="https://img.shields.io/badge/PostgreSQL-16%2B-336791?style=for-the-badge&logo=postgresql" alt="PostgreSQL 16+" />
    <img src="https://img.shields.io/badge/Docker-Ready-2496ED?style=for-the-badge&logo=docker" alt="Docker Ready" />
    <img src="https://img.shields.io/badge/License-MIT-blue?style=for-the-badge" alt="MIT License" />
  </p>
</div>

---

## Overview

**SamadhanPoint 2.0** is a full-stack, role-based municipal grievance management platform with a responsive web GUI, multilingual intake (**English, Hindi, Marathi**), GPS/pincode ward routing, SLA countdowns, real-time Server-Sent Events (SSE) notifications, appeals, and PDF/CSV reporting.

---

## Visual Architecture & Workflow

```mermaid
flowchart LR
    UI["Responsive Web GUI<br/>(EN / HI / MR • Dark/Light • SSE)"] -->|HTTPS / Bearer Token| API["Spring Boot REST API<br/>RateLimit + SecurityHeaders"]
    API --> AUTH["Auth & SessionStore<br/>(PBKDF2 + PostgreSQL sp_sessions)"]
    API --> TRIAGE["TriageEngine + Groq AI<br/>(60s Circuit Breaker + Stopword Similarity)"]
    API --> WORKFLOW["Grievance & Appeal Workflow<br/>(Ward + Dept Routing • SLA Clocks)"]
    API --> ANALYTICS["Analytics & PDF/CSV Reports<br/>(24-Ward Board • Multi-Page PDF)"]
    API --> SSE["NotificationService<br/>(Real-time SSE Push)"]
    AUTH & WORKFLOW & ANALYTICS & SSE --> DB[("PostgreSQL 16+")]
```

---

## Key GUI & Platform Features

| Area | Capabilities |
| :--- | :--- |
| **Multilingual UI** | Full **English, Hindi (हिन्दी), and Marathi (मराठी)** interface + dark/light theme toggle |
| **Smart Citizen Intake** | Browser **GPS capture** + OpenStreetMap preview, **camera/photo/PDF evidence**, and automatic **Pincode → Ward/Zone** lookup |
| **AI + Rule-Guard Triage** | Language detection, category suggestion, urgency/SLA calculation, English translation, and stopword-filtered duplicate detection (Groq API optional; deterministic Java fallback included) |
| **Live SLA Monitoring** | Per-second SLA countdown badges, breach alerts, 7-day trend charts, and ward heat maps |
| **Real-Time Notifications** | Instant **SSE push** (`GET /api/notifications/stream`) with automatic fallback polling |
| **24-Ward Admin Command Center** | Drag-and-drop customizable widgets persisted per admin + 24-ward operations board |
| **Security & Accountability** | Salted **PBKDF2-HMAC-SHA256** passwords, DB-persisted hashed sessions (`sp_sessions`), OTP brute-force lockout, per-IP rate limiting, and immutable audit logs |
| **Reports & Evaluation** | Multi-page PDF & CSV exports + built-in **BIT-16 Evaluation Dossier** |

---

## Role-Based Portals

| Role | Scope | Core GUI Actions |
| :--- | :--- | :--- |
| **Citizen** | Own complaints | File complaint (GPS + camera), run AI Triage Lab, track status, verify resolution (`CLOSED`), submit appeals |
| **Department Head** | Assigned Department + Ward | View department queue, assign/reassign ward workers, review appeals, view department reports |
| **Worker** | Assigned tasks | Update status (`ASSIGNED` → `IN_PROGRESS` → `RESOLVED`), upload before/after evidence & resolution notes |
| **Admin** | City-wide (All 24 Wards) | Customize Command Center widgets, monitor 24 wards, manage users/departments, review appeals, export reports |
| **Auditor** | City-wide (Read-Only) | Inspect complaints, analytics, appeals, evaluation dossier, audit trail, and PDF/CSV reports |

---

## Clone & Run Locally

### Prerequisites
- **Option 1 (Docker):** [Docker Desktop](https://www.docker.com/products/docker-desktop/)
- **Option 2 (Local Java):** **Java 21+**, **Maven 3.9+**, and **PostgreSQL 16+**

---

### 1. Clone the Repository
```bash
git clone https://github.com/mangalam-gaud/samadhanpoint-java.git
cd samadhanpoint-java
```

### 2. Configure Environment Variables
Copy the example environment file and update the passwords:
```bash
cp .env.example .env
```
Edit `.env` and set:
- `POSTGRES_PASSWORD` & `DB_PASSWORD` (your PostgreSQL password)
- `BOOTSTRAP_ADMIN_PASSWORD` (initial `admin` account password)
- `SP_DEMO_OTP_PREVIEW=true` (for local offline OTP popup testing; keep `false` in production)
- `GROQ_API_KEY` *(optional — leave blank to use the built-in deterministic rule engine)*

---

### 3. Run with Docker Compose (Fastest)
```bash
docker compose up --build
```
Open the GUI in your browser: **http://localhost:8080**

To stop and remove containers/volumes:
```bash
docker compose down -v
```

---

### 4. Run Locally Without Docker (Maven + PostgreSQL)

1. **Create the PostgreSQL database once:**
   ```bash
   psql -U postgres -h localhost -p 5432 -c "CREATE DATABASE samadhanpoint;"
   ```
2. **Set environment variables and run:**
   - **Windows (PowerShell):**
     ```powershell
     $env:DB_PASSWORD="YOUR_POSTGRES_PASSWORD"
     $env:BOOTSTRAP_ADMIN_PASSWORD="YourAdminPassword@123"
     $env:SP_DEMO_OTP_PREVIEW="true"
     cd backend
     mvn clean package
     java -jar target\samadhanpoint.jar
     ```
   - **Linux / macOS:**
     ```bash
     export DB_PASSWORD="YOUR_POSTGRES_PASSWORD"
     export BOOTSTRAP_ADMIN_PASSWORD="YourAdminPassword@123"
     export SP_DEMO_OTP_PREVIEW="true"
     cd backend
     mvn clean package
     java -jar target/samadhanpoint.jar
     ```
3. Open **http://localhost:8080**

---

## Running Tests

```bash
cd backend
mvn test
```
Frontend syntax check:
```bash
node --check backend/src/main/resources/static/js/app.js
```

---

## Project Structure

```text
SamadhanPoint_java/
├── backend/
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/samadhanpoint/
│       │   ├── config/         # RateLimitFilter, SecurityHeadersFilter, GlobalExceptionHandler
│       │   ├── controller/     # SamadhanController (REST + SSE endpoints)
│       │   ├── evaluation/     # SlaPolicy, EvaluationMetrics
│       │   ├── report/         # PdfReportBuilder
│       │   ├── security/       # PasswordHasher (PBKDF2), SessionStore (DB-backed)
│       │   ├── service/        # SamadhanService, AuthService, AppealService, AnalyticsService, ...
│       │   └── triage/         # TriageEngine (multilingual rules + stopword similarity)
│       ├── main/resources/
│       │   ├── static/         # Responsive GUI (index.html, css/app.css, js/app.js)
│       │   ├── schema.sql      # PostgreSQL schema & 24-ward/pincode seed data
│       │   └── evaluation/     # BIT-16 ground_truth.csv
│       └── test/java/          # 42 automated JUnit 5 & MockMvc tests
├── docs/                       # Architecture, API contracts, demo scripts & capstone docs
├── evaluation/                 # Python evaluation script & baseline comparison
├── Dockerfile
├── docker-compose.yml
├── .env.example
├── .gitignore
└── LICENSE
```

---

## License

This project is licensed under the **MIT License** — see the [LICENSE](LICENSE) file for details.
