# Runbook

Commands assume the Docker Compose deployment, run from the repository root with `.env` in place. On another platform, use its equivalents for logs and restarts.

## Quick health check

```sh
curl --silent --write-out ' %{http_code}\n' http://127.0.0.1:8080/actuator/health/liveness
curl --silent --write-out ' %{http_code}\n' http://127.0.0.1:8080/actuator/health/readiness
docker compose ps
```

Health responses deliberately hide which component failed, so use the logs for that:

```sh
docker compose logs --tail 200 app
```

## Symptoms

| Symptom | Likely cause | Check | Fix |
|---|---|---|---|
| Compose refuses to start, naming a variable | `POSTGRES_PASSWORD` or `APP_JWT_SECRET` unset | `.env` exists and defines both | Fill in `.env` as in the [deploy checklist](deploy-checklist.md) |
| App exits at startup with a signing secret error | `APP_JWT_SECRET` under 32 bytes | `docker compose logs app` | Generate a new one |
| App exits at startup with a Flyway or schema validation error | Database and image disagree | `docker compose logs app`, then [inspect migrations](#inspect-migrations) | Deploy the matching image, or restore the backup |
| Readiness 503, liveness 200 | Database unreachable | `docker compose ps db`, `docker compose logs db` | Restore the database. Do not restart the app, it recovers by itself |
| Liveness fails or does not respond | JVM stuck or out of memory | `docker compose logs app`, `docker stats --no-stream` | Restart the app and keep the logs |
| Every authenticated call is 401 right after a deploy | Signing secret changed | Secret manager history | Expected after a rotation: clients log in again. Otherwise restore the secret |
| Tokens rejected early, or accepted late | Clock drift | `date -u` on the host | Fix time synchronization |
| 409 `stale_version` | Client sent an old `version` | Normal behaviour | Client re-reads, then retries |
| 409 `conflict` | A write lost a race on a database constraint | Normal if rare | Client re-reads, then retries |
| 500 `internal_server_error` | Unexpected failure. The body is generic on purpose | `docker compose logs app`, find the stack trace by time and path | Fix the cause |

## Start, stop, upgrade

```sh
docker compose up --build --detach
docker compose down
```

`docker compose down` keeps the database volume. **`down --volumes` deletes all data.**

To upgrade, [back up](#back-up-and-restore), update the checkout, then run `docker compose up --build --detach app`. Flyway applies new migrations at startup, and readiness stays down until the application is able to serve.

## Rotate the signing secret

There is no token revocation, so rotation is also the emergency response to a leaked secret or token. It logs everyone out.

1. Generate a new value with `openssl rand -base64 48` and store it.
2. Update `APP_JWT_SECRET` and run `docker compose up --detach app`.
3. Confirm that an old token now gets 401, and that a new login works.

The application accepts one secret at a time, so all tokens issued earlier stop working at once.

## Rotate the database password

1. Change the password in PostgreSQL. Run this with `psql` so that the value is not left in your shell history:
   ```sh
   docker compose exec db psql -U playlists -d playlists -c '\password playlists'
   ```
2. Update `POSTGRES_PASSWORD` in `.env` and run `docker compose up --detach app`.
3. Confirm readiness is `UP`.

## Back up and restore

```sh
docker compose exec -T db pg_dump -U playlists --format=custom playlists > "playlists-$(date -u +%Y%m%dT%H%M%SZ).dump"
```

Backups contain email addresses and password hashes. Store them encrypted, with restricted access.

Restoring overwrites current data:

```sh
docker compose stop app
docker compose exec -T db pg_restore -U playlists -d playlists --clean --if-exists < playlists-TIMESTAMP.dump
docker compose start app
```

Practise this on a scratch stack regularly. A backup that has never been restored is only a hope.

## Inspect migrations

```sh
docker compose exec db psql -U playlists -d playlists -c 'select version, description, success, installed_on from flyway_schema_history order by installed_rank'
```

Never edit a migration that has already been applied, and never edit this table by hand. Add a new migration instead.

## Suspected leaked token or account compromise

1. Rotate the signing secret, as above, if a token or the secret may have leaked.
2. Search proxy logs for the affected period.
3. There is no admin API. To reset a user's password you must write a new bcrypt hash through SQL, using a deliberate, reviewed procedure.
4. If the database itself was exposed, treat every password hash as compromised and rotate the database password too.

## Delete a user's data

The API has no account deletion. On a verified request, delete the user's rows with reviewed SQL inside a transaction. Check the current schema in `src/main/resources/db/migration` first.
