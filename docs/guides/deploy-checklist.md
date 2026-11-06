# Deploy checklist

The application is a single stateless container plus PostgreSQL 17. Work through this before exposing an instance. See also the [runbook](runbook.md) and the [threat model](threat-model.md).

## 1. Secrets

- [ ] Generate a signing secret for each environment and store it in your secret manager, never in a file in this repository:
  ```sh
  openssl rand -base64 48
  ```
  The application uses the UTF-8 bytes of the string, without Base64-decoding it, and refuses to start if it is shorter than 32 bytes.
- [ ] Generate a separate database password the same way.
- [ ] Do not share the signing secret with any other service. With HS256, anyone who can verify a token can also create one.
- [ ] Run `gitleaks git --redact --no-banner .` and `gitleaks dir --redact --no-banner .` on the release commit. Both must report no leaks.

## 2. Configuration

| Variable | Required | Production value |
|---|---|---|
| `APP_JWT_SECRET` | yes | From step 1 |
| `APP_JWT_TTL` | no | ISO-8601 duration. Default `PT1H`. Tokens cannot be revoked, so keep this short |
| `SPRING_DATASOURCE_URL` | yes | For example `jdbc:postgresql://db.internal:5432/playlists?sslmode=verify-full` |
| `SPRING_DATASOURCE_USERNAME` | yes | A role dedicated to this application |
| `SPRING_DATASOURCE_PASSWORD` | yes | From step 1 |
| `SERVER_PORT` | no | Default `8080` |
| `SPRINGDOC_API_DOCS_ENABLED` | no | `false` unless the API docs are meant to be public |
| `SPRINGDOC_SWAGGER_UI_ENABLED` | no | `false` unless the API docs are meant to be public |

## 3. Network

- [ ] Terminate TLS in front of the application. It speaks plain HTTP, and bearer tokens and passwords must not cross a network unencrypted.
- [ ] Do not expose the container port directly.
- [ ] Rate limit `POST /api/v1/auth/login` and `POST /api/v1/auth/register` at the proxy. The application does not, and each attempt costs a bcrypt computation.
- [ ] Cap request body size at the proxy.
- [ ] Set the proxy not to log the `Authorization` header or the bodies of the auth routes.

## 4. Database

- [ ] Use a dedicated database and role. Flyway migrates at startup, so this role needs DDL rights on the application's schema.
- [ ] Turn on automated backups and confirm that a restore works (see the [runbook](runbook.md#back-up-and-restore)).
- [ ] Take a backup immediately before deploying a release that adds a migration. Migrations only go forward.

## 5. Probes

| Probe | Path | Meaning | On failure |
|---|---|---|---|
| Liveness | `/actuator/health/liveness` | The process is working | Restart |
| Readiness | `/actuator/health/readiness` | It can serve, database included. 503 when not | Stop routing traffic, do not restart |

Pointing liveness at the readiness path would restart healthy containers during a database outage. During an outage, readiness can take about 5 seconds to answer, which is the database connection timeout, so give the probe a longer timeout than that.

## Resources

The JVM uses up to 75% of the container's memory limit (`-XX:MaxRAMPercentage=75`), so always set one. Compose sets 768 MiB for the application and 256 MiB for the database.

## 6. Pre-production acceptance

Run the full suite against a staging instance, or locally with `scripts/demo/run.sh all`. It needs a staging signing secret for the forged-token checks:

```sh
BASE_URL=https://staging.example.com APP_JWT_SECRET="$STAGING_JWT_SECRET" python3 scripts/demo/acceptance.py
```

Require `OK` with nothing skipped. Do not run this against production: it creates users that cannot be deleted through the API.

## 7. After the production deploy

These checks are read-only and create nothing. Set `BASE_URL` to the public address.

```sh
curl --silent --fail "$BASE_URL/actuator/health/readiness"
```
Expected: `{"status":"UP"}`.

```sh
curl --silent --output /dev/null --write-out '%{http_code}\n' "$BASE_URL/api/v1/tracks"
```
Expected: `401`.

```sh
curl --silent --output /dev/null --write-out '%{http_code}\n' "$BASE_URL/actuator/env"
```
Expected: `401`.

```sh
curl --silent --output /dev/null --write-out '%{http_code}\n' "$BASE_URL/v3/api-docs"
```
Expected: `404` when the API docs are disabled, `200` when they are meant to be public.

```sh
curl --silent --head "$BASE_URL/actuator/health" | grep -i '^strict-transport-security'
```
Expected: a header set by your proxy.

## 8. Rollback

Redeploy the previous image with the same configuration. If the release included a migration, Hibernate validates the schema when the old image starts. If the old code no longer matches, restore the backup from step 4. Any data written since that backup is lost, so weigh that against fixing forward.
