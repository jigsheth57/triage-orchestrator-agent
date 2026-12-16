# triage-orchestrator-agent

The **Clinical Triage Orchestrator**. A physician submits a patient ID, diagnosis and proposed prescription; this agent delegates medication-safety clearance to the Pharmacist Agent over A2A and returns a structured summary: patient and diagnosis, Approved/Rejected clearance, contraindication warning, and a suggested safe alternative.

## API

| Endpoint | Purpose |
|---|---|
| `POST /api/triage/jobs` | Submit an evaluation; returns `202 {jobId}` |
| `GET /api/triage/jobs/{id}` | Poll: `RUNNING` / `COMPLETED` (with `result`) / `FAILED` (with `error`) |
| `POST /api/triage/evaluate` | Synchronous variant (subject to the platform router's 60 s limit) |

Evaluations can exceed the router's 60 s HTTP limit, so the UI uses the async job + polling pattern. Jobs are held in memory (30 min TTL), so run a single instance or add shared storage before scaling out.

## Stack

Spring Boot 4.1.x, Spring AI 2.0.x (OpenAI starter, `ChatClient` with tool calling), A2A client over `RestClient`, Java 17. LLM comes from the `clinical-llm` (`ai-models`) binding through the `tanzu` profile.

## Architecture

This service is one component of the **Multi-Agent Clinical Triage System**. The full application and platform-stack diagrams live in the Clinical Triage UI repo:

- [`architecture.html`](https://github.com/jigsheth57/clinical-triage-ui/blob/main/public/architecture.html) — app/service diagram, Tanzu Platform on VCF stack, request flow (also served by the UI at `/architecture.html`)
- [`deployment-guide.html`](https://github.com/jigsheth57/clinical-triage-ui/blob/main/public/deployment-guide.html) — ordered, step-by-step deployment of all components (also served at `/deployment-guide.html`)

```
Browser ─SSO─> clinical-triage-sso-gateway ─> clinical-triage-ui ─> triage-orchestrator-agent
                (p-identity)                    (React + nginx)       │ A2A (JSON-RPC)
                                                                      v
                                                               pharmacist-agent ─MCP─> mcp-gateway ─> ehr-mcp-server ─> Postgres
                                                                      │
                                                               clinical-llm (ai-models, OpenAI-compatible)
```

The pharmacist reaches EHR tools only via the MCP Gateway (no direct network policy to ehr-mcp). All service-to-service traffic uses internal `*.apps.internal` routes (container-to-container), each hop allowed by an explicit `cf add-network-policy`. Only the SSO gateway has a public route.

**Role here:** orchestrator, called by `clinical-triage-ui` (nginx proxies `/api/`) and calling `pharmacist-agent` via `A2A_PHARMACIST_AGENT_URL`. Internal route only: `triage-orchestrator-agent.apps.internal`.

## Deploy to Tanzu Platform (Cloud Foundry)

```bash
mvn clean package -DskipTests
cf push                                   # manifest.yaml; binds clinical-llm
cf add-network-policy triage-orchestrator-agent pharmacist-agent --protocol tcp --port 61443
cf add-network-policy clinical-triage-ui triage-orchestrator-agent --protocol tcp --port 61443
```
