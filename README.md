# Playlist API

[![Application](https://github.com/VictorPimentaDev/playlist-api-spring/actions/workflows/application.yml/badge.svg)](https://github.com/VictorPimentaDev/playlist-api-spring/actions/workflows/application.yml)
![Java 21](https://img.shields.io/badge/Java-21-437291)
![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-4169E1)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue)](LICENSE)

A multi-user REST API for music tracks and playlists. Each user owns their own library, and
the API is built to stay correct when clients retry, race each other or send bad input.

- **Private by default.** Another user's data answers `404`, exactly like an id that does not exist.
- **Safe under concurrency.** Stale writes get `409`, and adding a track twice is harmless, even at the same time.
- **One error format.** Every failure is an RFC 9457 problem with a stable `code`, including those from the security layer.
- **No default credentials.** The app and the Compose stack refuse to start without their secrets.
- **Tested for real.** Integration tests call the running app over HTTP against a real PostgreSQL.

## Quick start

You need Docker with Compose v2.

```sh
cp .env.example .env
# Fill in POSTGRES_PASSWORD (openssl rand -hex 24) and APP_JWT_SECRET (openssl rand -base64 48)
docker compose up --build --wait
```

The API is now on <http://127.0.0.1:8080>, with interactive docs at
<http://127.0.0.1:8080/swagger-ui.html>.

## Try it

These commands need `curl` and `jq`.

```sh
API=http://127.0.0.1:8080
JSON='Content-Type: application/json'
CREDENTIALS='{"email":"ana@example.com","password":"correct-horse-battery"}'

# Create an account and log in
curl -s "$API/api/v1/auth/register" -H "$JSON" -d "$CREDENTIALS" | jq
TOKEN=$(curl -s "$API/api/v1/auth/login" -H "$JSON" -d "$CREDENTIALS" | jq -r .accessToken)
AUTH="Authorization: Bearer $TOKEN"

# Create a track and a playlist
TRACK=$(curl -s "$API/api/v1/tracks" -H "$AUTH" -H "$JSON" \
  -d '{"title":"Blue in Green","artist":"Miles Davis","album":"Kind of Blue","durationSeconds":337,"genre":"Jazz"}' | jq -r .id)
PLAYLIST=$(curl -s "$API/api/v1/playlists" -H "$AUTH" -H "$JSON" \
  -d '{"name":"Road Trip","description":"Long drives"}' | jq -r .id)

# Add the track, then read the playlist back
curl -s -X PUT "$API/api/v1/playlists/$PLAYLIST/tracks/$TRACK" -H "$AUTH"
curl -s "$API/api/v1/playlists/$PLAYLIST/tracks" -H "$AUTH" | jq

# A track in a playlist cannot be deleted
curl -s -X DELETE "$API/api/v1/tracks/$TRACK" -H "$AUTH" | jq
```

The last command answers:

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "Remove this track from its playlists first",
  "instance": "/api/v1/tracks/0a5e7c1e-52f3-4a8e-9d38-6f1f0a2b7c11",
  "code": "track_in_use"
}
```

Prefer one command? [`scripts/demo/run.sh`](scripts/demo/run.sh) generates throwaway secrets, starts
the stack, runs a guided tour and the acceptance suite, and cleans up. See the
[demo guide](docs/guides/demo.md).

## API

All paths start with `/api/v1`. Everything except register and login needs `Authorization: Bearer <token>`.

| Method | Path | What it does | Success |
|---|---|---|---|
| POST | `/auth/register` | Create an account | 201 |
| POST | `/auth/login` | Get an access token | 200 |
| GET | `/auth/me` | Read the current user | 200 |
| POST | `/tracks` | Create a track | 201 |
| GET | `/tracks` | List your tracks | 200 |
| GET | `/tracks/{id}` | Read a track | 200 |
| PUT | `/tracks/{id}` | Replace a track, sending the `version` you last read | 200 |
| DELETE | `/tracks/{id}` | Delete a track that is in no playlist | 204 |
| POST | `/playlists` | Create a playlist | 201 |
| GET | `/playlists` | List your playlists | 200 |
| GET | `/playlists/{id}` | Read a playlist | 200 |
| PUT | `/playlists/{id}` | Replace a playlist, sending the `version` you last read | 200 |
| DELETE | `/playlists/{id}` | Delete an empty playlist | 204 |
| GET | `/playlists/{id}/tracks` | List its tracks, in the order they were added | 200 |
| PUT | `/playlists/{id}/tracks/{trackId}` | Add a track (idempotent) | 204 |
| DELETE | `/playlists/{id}/tracks/{trackId}` | Remove a track (idempotent) | 204 |

Lists take `page` (from 0), `size` (default 20, capped at 100) and `sort=key,asc|desc`, and newest
comes first by default. A playlist's tracks have a fixed order, so that list takes no `sort`.

| List | Sort keys |
|---|---|
| Tracks | `title`, `artist`, `album`, `durationSeconds`, `genre`, `createdAt`, `updatedAt` |
| Playlists | `name`, `createdAt`, `updatedAt` |

The full schema is at `/v3/api-docs`.

### Errors

Assert on `code`, never on `detail`. Validation failures also list each `field` and `message` under `errors`.

| Status | `code` | When |
|---|---|---|
| 400 | `validation_failed` | The body fails validation |
| 400 | `bad_request` | Malformed JSON, a bad id, an unknown sort key, a page out of range |
| 401 | `unauthorized` | The token is missing, malformed, tampered with or expired |
| 401 | `invalid_credentials` | Login failed. Same answer for an unknown email and a wrong password |
| 404 | `not_found` | Unknown route, unknown id, or another user's resource |
| 405 | `method_not_allowed` | |
| 409 | `email_taken` | That email is already registered |
| 409 | `stale_version` | The resource changed since you read it. Read it again and retry |
| 409 | `track_in_use` | The track is still in a playlist |
| 409 | `playlist_not_empty` | The playlist still has tracks |
| 409 | `conflict` | Lost a race against a database constraint. Read again and retry |
| 415 | `unsupported_media_type` | |
| 500 | `internal_server_error` | Unexpected. The body reveals no internals |

## How it works

```mermaid
flowchart LR
    client([Client]) -->|Bearer JWT| security[Spring Security<br/>HS256, issuer, expiry]
    security --> controllers[Controllers<br/>validation, paging]
    controllers --> services[Services<br/>ownership, versions]
    services --> db[(PostgreSQL<br/>Flyway schema)]
    security -. problem+json .-> client
    controllers -. problem+json .-> client
```

```mermaid
erDiagram
    USERS ||--o{ TRACKS : owns
    USERS ||--o{ PLAYLISTS : owns
    PLAYLISTS ||--o{ PLAYLIST_TRACKS : contains
    TRACKS ||--o{ PLAYLIST_TRACKS : "appears in"
    USERS {
        uuid id PK
        varchar email UK "always lower case"
        text password_hash "bcrypt"
    }
    TRACKS {
        uuid id PK
        uuid owner_id FK
        varchar title
        varchar artist
        bigint version "optimistic lock"
    }
    PLAYLISTS {
        uuid id PK
        uuid owner_id FK
        varchar name
        bigint version "optimistic lock"
    }
    PLAYLIST_TRACKS {
        bigint id PK "also the playback order"
        uuid playlist_id FK
        uuid track_id FK
    }
```

### Design decisions

| Decision | Why |
|---|---|
| `404`, not `403`, for another user's resource | A `403` would confirm that the id exists. Ownership is part of every lookup, so there is no path that forgets the check. |
| `version` on every PUT, backed by `@Version` | A client cannot silently overwrite a change it never saw. The early check handles a stale read and the database handles a true race. |
| `PUT` membership with `ON CONFLICT DO NOTHING` | Retries and concurrent adds are safe by construction, because no check-then-insert can race. |
| Foreign keys without cascade | Business rules live in the service for good error messages, and the database still holds the line if a request races past them. |
| A bcrypt check even for an unknown email | Response time does not reveal which emails are registered. |
| Passwords capped at 72 bytes, checked at login too | BCrypt ignores anything longer, so a longer password must not match on its first 72 bytes alone. |
| Algorithm and issuer pinned on every token | `alg: none`, a different HMAC and tokens from other issuers are all refused. |
| A stable tie-break on every sort | Rows with equal sort values never repeat or go missing between pages. |

## Configuration

| Variable | Required | Default | Meaning |
|---|---|---|---|
| `APP_JWT_SECRET` | yes | | HS256 signing secret, at least 32 bytes. The app fails at startup otherwise. |
| `APP_JWT_TTL` | no | `PT1H` | Token lifetime, as an ISO-8601 duration |
| `SPRING_DATASOURCE_URL` | yes | | JDBC URL. Compose sets it. |
| `SPRING_DATASOURCE_USERNAME` | yes | | Compose sets it. |
| `SPRING_DATASOURCE_PASSWORD` | yes | | Compose sets it from `POSTGRES_PASSWORD`. |
| `SERVER_PORT` | no | `8080` | Port the app listens on inside the container |
| `SPRINGDOC_API_DOCS_ENABLED` | no | `true` | Set `false` to hide `/v3/api-docs` |
| `SPRINGDOC_SWAGGER_UI_ENABLED` | no | `true` | Set `false` to hide Swagger UI |
| `POSTGRES_PASSWORD` | Compose only | | Database password |
| `APP_PORT` | Compose only | `8080` | Host port, bound to `127.0.0.1` |

## Deploying

The image is self-contained, runs as a non-root user and sizes its heap from the container's memory limit.

| Endpoint | Use it for | Behaviour |
|---|---|---|
| `/actuator/health/liveness` | Restart when failing | Ignores the database, so an outage does not restart every instance |
| `/actuator/health/readiness` | Remove from the load balancer when failing | `503` while the database is unreachable, and recovers on its own |
| `/actuator/health` | Overview | Status and group names only, never components or details |

No other actuator endpoint is exposed.

Before going live:

- Generate your own `APP_JWT_SECRET` and keep it in a secret manager. Rotating it logs everyone out.
- Terminate TLS in front of the app. It serves plain HTTP, and bearer tokens must not cross a network unencrypted.
- Consider `SPRINGDOC_API_DOCS_ENABLED=false` and `SPRINGDOC_SWAGGER_UI_ENABLED=false`.
- Behind a trusted proxy, set `SERVER_FORWARD_HEADERS_STRATEGY=framework` so the OpenAPI document shows your public URL.

Flyway migrates the schema at startup, and Hibernate only validates it.

For the details, see the [deploy checklist](docs/guides/deploy-checklist.md), the
[runbook](docs/guides/runbook.md) and the [threat model](docs/guides/threat-model.md).

### Known limits

These are out of scope for now. Add the first two before exposing this to the open internet.

- **No login rate limiting.** Put a limit at your proxy or gateway.
- **Registration reveals whether an email exists,** through `409 email_taken`. There is no email verification.
- **No token revocation or refresh.** Tokens are valid until they expire, so keep `APP_JWT_TTL` short.
- **No CORS configuration.** A browser app on another origin needs it added.
- **`POST` is not idempotent.** A retried create makes a second resource.

## Development

You need JDK 21, and Docker for the integration tests. The Maven wrapper downloads the right Maven.

```sh
./mvnw test     # unit tests, no external services
./mvnw verify   # also the integration tests, in a disposable PostgreSQL container
```

To run the app on your machine against the Compose database, publish its port or point
`SPRING_DATASOURCE_URL` at your own PostgreSQL, then:

```sh
APP_JWT_SECRET="$(openssl rand -base64 48)" \
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/playlists \
SPRING_DATASOURCE_USERNAME=playlists \
SPRING_DATASOURCE_PASSWORD=your-password \
./mvnw spring-boot:run
```

Compiler warnings fail the build. To scan for secrets before every push, install
[gitleaks](https://github.com/gitleaks/gitleaks) and enable the hook:

```sh
git config core.hooksPath .githooks
```

CI runs the secret scan, the full test suite and a smoke test of the Compose stack, including a
database outage.

```text
src/main/java/.../playlists
├── auth/       registration, login, current user
├── track/      tracks
├── playlist/   playlists and their membership
├── security/   JWT configuration and security errors
├── error/      problem responses
└── web/        paging rules and OpenAPI
```

## License

[MIT](LICENSE) © Victor Pimenta
