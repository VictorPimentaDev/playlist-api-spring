# Demo and acceptance suite

Everything here runs with no credentials to prepare. Secrets and accounts are generated per run.

## One command

Needs Docker with Compose v2, `curl`, `jq`, `openssl` and `python3`.

```sh
scripts/demo/run.sh demo         # guided tour of the API
scripts/demo/run.sh acceptance   # smoke and security checks
scripts/demo/run.sh all          # both (default)
```

`run.sh` builds and starts the compose stack on `http://127.0.0.1:18080`, runs the scenario, then removes the containers and the database volume. If anything fails it prints the last container logs first.

| Variable | Default | Meaning |
|---|---|---|
| `APP_PORT` | `18080` | Host port |
| `KEEP_STACK` | unset | `1` leaves the stack running after a successful run, for example to explore `/swagger-ui.html` |

## Against an instance that is already running

```sh
BASE_URL=http://127.0.0.1:8080 bash scripts/demo/demo.sh
BASE_URL=http://127.0.0.1:8080 python3 scripts/demo/acceptance.py
```

Useful flags: `-v` lists each test, and `-k Ownership` runs a subset.

Both create new users on every run, and the API has no way to delete users. Do not point them at production. See the [deploy checklist](deploy-checklist.md) for read-only production checks.

### Forged-token checks

Some checks need a correctly signed token, such as one that has expired. They run only when `APP_JWT_SECRET` holds the instance's signing secret, which `run.sh` arranges with its throwaway secret. Without it, they appear as `skipped=1` in the summary: they did not run, and that does not count as a pass. Never give the suite a production secret.

## Reading the result

- `demo.sh` stops at the first response that differs from the API contract and exits non-zero. Reaching `Demo finished` means every step behaved as shown.
- `acceptance.py` ends with `OK` or `FAILED (...)`, and its exit code matches. Each failure shows the HTTP status and body, with tokens masked.
- Neither prints passwords or tokens.

## Testing the tests

`contract_stub.py` is an in-memory imitation of the API contract, and it exists only to test the suite:

```sh
python3 scripts/demo/test_suite_selftest.py
```

The faithful stub must pass, and each named mutant, a stub with one behaviour deliberately broken, must fail the test assigned to it. **This result says nothing about the application.** Only a run against the real API does.

To add a check: add the test to `acceptance.py`, add a mutant to `contract_stub.py` that breaks that behaviour, and list the pair in `MUTANTS` in `test_suite_selftest.py`.
