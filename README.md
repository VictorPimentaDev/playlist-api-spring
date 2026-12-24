# Playlist API

[![Application](https://github.com/VictorPimentaDev/playlist-api-spring/actions/workflows/application.yml/badge.svg)](https://github.com/VictorPimentaDev/playlist-api-spring/actions/workflows/application.yml)
![Java 21](https://img.shields.io/badge/Java-21-437291?logo=openjdk&logoColor=white)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-4169E1?logo=postgresql&logoColor=white)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

A production-minded, multi-user REST API for music tracks and playlists built with **Java 21**, **Spring Boot 3.5**, **JWT authentication**, **Flyway**, and **PostgreSQL 17**. Designed to stay correct under retries, concurrent writes, and malformed input.

- **Private by default:** another user's resource returns `404`, indistinguishable from a non-existent ID.
- **Safe under concurrency:** optimistic locking rejects stale updates with `409`, and adding a track twice is idempotent even under race conditions.
- **One error format:** every failure — including security errors — returns an **RFC 9457** `application/problem+json` payload with a stable `code`.
- **No default credentials:** both the Spring Boot app and Docker Compose refuse to boot without explicit secrets.
- **Real integration tests:** HTTP integration suites run against real PostgreSQL via Testcontainers, plus an automated contract acceptance & mutant self-test suite.

---

## Architecture & Request Flow

```mermaid
flowchart LR
    C[Client / Swagger UI /<br/>Acceptance Suite] -->|HTTP + Bearer JWT| SEC[Spring Security<br/>JWT Filter & RFC 9457 Handler]
    SEC --> CTRL[REST Controllers<br/>Auth · Track · Playlist]
    CTRL --> SVC[Services<br/>Owner Scoping · Idempotency<br/>Optimistic Locking]
    SVC --> REPO[Spring Data JPA]
    REPO --> PG[(PostgreSQL 17<br/>Flyway V1 Schema)]
```

---

## REST API Endpoints

| Domain | Method | Endpoint | Purpose |
| :--- | :--- | :--- | :--- |
| **Auth** | `POST` | `/api/v1/auth/register` | Create a new user account |
| **Auth** | `POST` | `/api/v1/auth/login` | Authenticate and issue JWT `accessToken` |
| **Auth** | `GET` | `/api/v1/auth/me` | Inspect current authenticated user |
| **Tracks** | `POST` | `/api/v1/tracks` | Create an owner-scoped track |
| **Tracks** | `GET` | `/api/v1/tracks` | List tracks with pagination |
| **Tracks** | `GET` | `/api/v1/tracks/{id}` | Fetch a single track |
| **Tracks** | `PUT` | `/api/v1/tracks/{id}` | Update track (with optimistic locking) |
| **Tracks** | `DELETE` | `/api/v1/tracks/{id}` | Delete track (rejected if referenced in a playlist) |
| **Playlists** | `POST` | `/api/v1/playlists` | Create a playlist |
| **Playlists** | `GET` | `/api/v1/playlists` | List playlists with pagination |
| **Playlists** | `GET` | `/api/v1/playlists/{id}` | Fetch playlist metadata |
| **Playlists** | `PUT` | `/api/v1/playlists/{id}` | Update playlist (with optimistic locking) |
| **Playlists** | `DELETE` | `/api/v1/playlists/{id}` | Delete playlist |
| **Membership** | `GET` | `/api/v1/playlists/{id}/tracks` | List ordered tracks inside a playlist |
| **Membership** | `PUT` | `/api/v1/playlists/{id}/tracks/{trackId}` | Idempotently add track to playlist |
| **Membership** | `DELETE` | `/api/v1/playlists/{id}/tracks/{trackId}` | Remove track from playlist |

Interactive OpenAPI documentation is available at `http://127.0.0.1:8080/swagger-ui.html`.

---

## Live Demo Flow (`curl`)

```sh
API=http://127.0.0.1:8080
JSON='Content-Type: application/json'
CREDENTIALS='{"email":"ana@example.com","password":"correct-horse-battery"}'

# 1. Register & login
curl -s "$API/api/v1/auth/register" -H "$JSON" -d "$CREDENTIALS" | jq
TOKEN=$(curl -s "$API/api/v1/auth/login" -H "$JSON" -d "$CREDENTIALS" | jq -r .accessToken)
AUTH="Authorization: Bearer $TOKEN"

# 2. Create a track and a playlist
TRACK=$(curl -s "$API/api/v1/tracks" -H "$AUTH" -H "$JSON" \
  -d '{"title":"Blue in Green","artist":"Miles Davis","album":"Kind of Blue","durationSeconds":337,"genre":"Jazz"}' | jq -r .id)
PLAYLIST=$(curl -s "$API/api/v1/playlists" -H "$AUTH" -H "$JSON" \
  -d '{"name":"Road Trip","description":"Long drives"}' | jq -r .id)

# 3. Idempotent track membership
curl -s -X PUT "$API/api/v1/playlists/$PLAYLIST/tracks/$TRACK" -H "$AUTH"
curl -s "$API/api/v1/playlists/$PLAYLIST/tracks" -H "$AUTH" | jq

# 4. Referential integrity (cannot delete a track still inside a playlist)
curl -s -X DELETE "$API/api/v1/tracks/$TRACK" -H "$AUTH" | jq
```

Example RFC 9457 conflict response from step 4:

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "Track is still referenced by one or more playlists",
  "code": "TRACK_IN_PLAYLIST"
}
```

---

## What Was Learned

- **Stateless JWT security** in Spring Security 6 with owner-scoped authorization that avoids ID-enumeration leaks (`404` instead of `403` across tenants).
- **Concurrency & idempotency engineering** using JPA optimistic locking (`409 Conflict`), deterministic playlist ordering, and safe `PUT` membership operations.
- **Standardized error contracts (RFC 9457)** covering both controller exceptions and filter-chain security failures.
- **Schema evolution & real-DB testing** with Flyway migrations, PostgreSQL 17, Testcontainers, and automated contract/mutant acceptance testing.
- **Operational readiness**: fail-fast secret validation, PII-safe logging, Docker Compose health checks, runbook, deploy checklist, and threat model.

---

## Project Structure & Operational Guides

```text
playlist-api-spring/
├── compose.yaml                # PostgreSQL 17 + API stack with health checks
├── Dockerfile                  # Multi-stage Java 21 container build
├── pom.xml / mvnw              # Maven build & integration test suites
├── docs/guides/
│   ├── demo.md                 # Repeatable walkthrough guide
│   ├── deploy-checklist.md     # Pre-production deployment checklist
│   ├── runbook.md              # Incident response & DB password rotation
│   └── threat-model.md         # Security boundaries and mitigations
├── scripts/demo/               # One-command stack runner & acceptance suite
└── src/
    ├── main/java/.../playlists/  # auth, track, playlist, security, error, web
    ├── main/resources/db/migration/V1__create_schema.sql
    └── test/java/.../playlists/  # AuthIT, TrackIT, PlaylistIT, SecurityIT, OpenApiIT, OperationsIT
```

---

## Quick Start & Testing

Requires **Docker with Compose v2** (or Java 21 + Docker for `./mvnw verify`):

```sh
cp .env.example .env
# Set POSTGRES_PASSWORD (openssl rand -hex 24) and APP_JWT_SECRET (openssl rand -base64 48)
docker compose up --build --wait
```

Run the full Maven integration test suite:

```sh
./mvnw verify
```
