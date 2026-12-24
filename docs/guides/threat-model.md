# Threat model notes

A compact model of what this API protects, how, and what it leaves to the deployment. The "Checked by" column names tests in `scripts/demo/acceptance.py`, and a self-test fails if a named test stops existing.

## What is protected

| Asset | Why it matters |
|---|---|
| Password hashes | People reuse passwords |
| `APP_JWT_SECRET` | Whoever holds it can act as any user |
| Each user's tracks and playlists | Private to that user |
| Email addresses | Personal data |

## Trust boundaries

```mermaid
flowchart LR
    C[Client: untrusted] -->|TLS, deployment's job| P[Reverse proxy]
    P -->|HTTP, bearer JWT| A[Playlist API]
    A -->|JDBC| D[(PostgreSQL)]
    S[Secret manager] -.->|environment| A
```

Everything a client sends is untrusted, including the contents of a token until its signature and claims are checked.

## Threats and mitigations

| Threat | Mitigation | Checked by |
|---|---|---|
| Forged or altered token | Signature verified, HS256 only, `none` refused | `test_malformed_and_forged_tokens_are_rejected` |
| Expired, wrong-issuer or wrong-algorithm token | Claims and algorithm validated, tested with a positive control | `test_correctly_signed_tokens_are_validated` |
| Token leaking through URLs and access logs | Only the `Authorization` header is read | `test_token_in_the_query_string_is_ignored` |
| Personal data readable in a token | Claims hold only the user id, issuer and times | `test_token_claims_match_the_contract` |
| Reading another user's data by guessing ids | Ownership enforced, answers 404 rather than 403 | `test_foreign_track_reads_as_not_found`, `test_foreign_playlist_reads_as_not_found` |
| Changing another user's data | Same rule on every write | `test_foreign_track_cannot_be_changed_or_deleted`, `test_foreign_playlist_cannot_be_changed_or_deleted`, `test_foreign_membership_changes_read_as_not_found` |
| Linking another user's track into my playlist | Track ownership checked too | `test_foreign_track_cannot_join_my_playlist` |
| Telling "exists but not mine" from "does not exist" | Identical response | `test_foreign_and_unknown_ids_are_indistinguishable` |
| Discovering accounts through login | Same 401 for unknown email and wrong password | `test_unknown_email_and_wrong_password_are_indistinguishable` |
| Discovering accounts through login timing | Unknown emails are hashed against a dummy value too | No automated test, because timing tests are flaky. One local measurement, median of 15 logins each: 75 ms for both known and unknown emails |
| bcrypt silently ignoring bytes past 72 | Length limit on register, guard on login | `test_invalid_registrations_are_rejected`, `test_password_beyond_the_limit_does_not_log_in` |
| Password or hash in a response | Fixed response fields, rejected values not echoed | `test_register_returns_only_public_fields`, `test_invalid_registrations_are_rejected` |
| Injection through sort, path or text | Sort allow-list, typed ids, bound parameters | `test_unknown_or_internal_sort_keys_are_refused`, `test_bad_uuid_in_the_path`, `test_hostile_strings_are_stored_as_plain_data` |
| Setting server-owned fields from the client | Request bodies carry only editable fields | `test_client_cannot_set_server_fields` |
| Input silently altered instead of refused | Fractional numbers are rejected rather than truncated | `test_fractional_numbers_are_refused_not_truncated` |
| Internals exposed by errors | Generic RFC 9457 problems; every problem checked for traces and hashes | `test_malformed_json`, `test_undecodable_text_is_a_bad_request` |
| Operational data exposed through Actuator | Only health is exposed, showing only the status, plus the probe group names on the root path | `test_other_actuator_endpoints_are_hidden`, `test_health_is_public_and_reveals_only_status`, `test_health_components_are_not_readable` |
| Lost updates from concurrent writers | Optimistic locking | `test_racing_updates_have_one_winner`, `test_stale_version_is_refused` |
| Corrupted membership from retries and races | Idempotent writes | `test_racing_membership_changes_are_safe`, `test_membership_changes_count_but_not_version` |
| Expensive listing requests | Page size capped, offset bounded | `test_oversized_page_is_capped`, `test_page_offset_beyond_a_signed_int_is_refused` |
| Secrets committed to the repository | No default credentials; gitleaks scans history and files in CI and before push | `.github/workflows/docs.yml` |

Password hashing itself is not visible from outside the API, so the application's own integration tests cover it, not this suite. The container image runs as a non-root user (uid 10001), which limits what a compromised process can do.

## Known limits

These are accepted for this version. Each has a stated consequence and a place to compensate.

| Limit | Consequence | Compensate by |
|---|---|---|
| No rate limiting on login or registration | Password guessing, and CPU exhaustion through bcrypt | Rate limit at the proxy |
| Registration answers 409 `email_taken` | Anyone can test whether an email has an account | Rate limit at the proxy. A real fix needs email verification |
| No email verification | An address can be registered by someone who does not own it, which blocks its owner | Out of scope for this version |
| No refresh tokens, logout or revocation | A stolen token works until it expires | Short `APP_JWT_TTL`. In an emergency, rotate the secret, which logs everyone out |
| One shared HS256 secret | Any holder of the secret can mint tokens for any user | Keep it in this service only |
| No TLS in the application | Tokens and passwords are exposed on an unencrypted network | Terminate TLS at the proxy |
| No CORS configuration | Browser clients on other origins cannot call the API | Add it when a web client exists |
| No request size limit in the application | Oversized bodies consume memory | Cap body size at the proxy |
| No audit log | Limited forensics after an incident | Keep proxy logs, without tokens |
| Email addresses in database logs | Every duplicate registration reaches the unique constraint, and PostgreSQL logs the address in the error detail. The application log omits it, and neither log contains password hashes | Treat database logs as personal data: restrict access and set a retention period |
| API docs public by default | The API surface is easy to read | Disable in production if undesired |
| No self-service account deletion | Personal data removal is a manual procedure | See the [runbook](runbook.md#delete-a-users-data) |

## If something goes wrong

See [suspected leaked token or account compromise](runbook.md#suspected-leaked-token-or-account-compromise).
