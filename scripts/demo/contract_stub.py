#!/usr/bin/env python3
"""In-memory stand-in for the Playlist API contract. It exists to test the test suite.

A green run against this stub proves nothing about the real application. It only shows
that the acceptance suite and the demo agree with the contract as written. STUB_MUTANT
breaks one behaviour on purpose, so test_suite_selftest.py can prove the suite notices.

    APP_JWT_SECRET=<throwaway> python3 scripts/demo/contract_stub.py --port 0

Prints "port=<n>" once listening. Binds to 127.0.0.1. Not a reference implementation:
passwords are hashed with plain SHA-256 because nothing here is ever deployed.
"""
import argparse
import base64
import hashlib
import hmac
import json
import os
import re
import threading
import time
import uuid
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

MUTANT = os.environ.get("STUB_MUTANT", "")
SECRET = os.environ["APP_JWT_SECRET"].encode()
TTL_SECONDS = 3600
ISSUER = "playlist-api"
TRACK_SORTS = {"title", "artist", "album", "durationSeconds", "genre", "createdAt", "updatedAt"}
PLAYLIST_SORTS = {"name", "createdAt", "updatedAt"}
EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+$")
UUID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
TITLES = {400: "Bad Request", 401: "Unauthorized", 404: "Not Found", 405: "Method Not Allowed",
          409: "Conflict", 415: "Unsupported Media Type"}
LOCK = threading.RLock()
MEMBERSHIP_GATE = threading.Lock()
USERS, TRACKS, PLAYLISTS = {}, {}, {}
OPENAPI_PATHS = {
    "/api/v1/auth/register": ["post"], "/api/v1/auth/login": ["post"], "/api/v1/auth/me": ["get"],
    "/api/v1/tracks": ["post", "get"], "/api/v1/tracks/{id}": ["get", "put", "delete"],
    "/api/v1/playlists": ["post", "get"], "/api/v1/playlists/{id}": ["get", "put", "delete"],
    "/api/v1/playlists/{id}/tracks": ["get"], "/api/v1/playlists/{id}/tracks/{trackId}": ["put", "delete"],
}


class Problem(Exception):
    def __init__(self, status, code, detail, errors=None):
        super().__init__(detail)
        self.status, self.code, self.detail, self.errors = status, code, detail, errors


def now():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def unb64url(text):
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def issue_token(user_id):
    head = b64url(json.dumps({"alg": "HS256"}).encode())
    issued = int(time.time())
    claims = {"iss": ISSUER, "sub": user_id, "iat": issued, "exp": issued + TTL_SECONDS}
    if MUTANT == "token_carries_email":
        claims["email"] = USERS[user_id]["email"]
    body = b64url(json.dumps(claims).encode())
    signature = hmac.new(SECRET, f"{head}.{body}".encode(), hashlib.sha256).digest()
    return f"{head}.{body}.{b64url(signature)}"


def verify_token(token):
    """Return the user id, or None for anything the contract says is unauthorized."""
    try:
        head, body, signature = token.split(".")
        header, claims = json.loads(unb64url(head)), json.loads(unb64url(body))
        expected = None
        if header.get("alg") == "HS256":
            expected = hmac.new(SECRET, f"{head}.{body}".encode(), hashlib.sha256).digest()
        elif header.get("alg") == "HS512" and MUTANT == "hs512_accepted":
            expected = hmac.new(SECRET, f"{head}.{body}".encode(), hashlib.sha512).digest()
        elif not (header.get("alg") == "none" and MUTANT == "alg_none_accepted"):
            return None
        if expected is not None and MUTANT != "signature_not_checked":
            if not hmac.compare_digest(expected, unb64url(signature)):
                return None
        if claims.get("exp", 0) < time.time() and MUTANT != "expired_accepted":
            return None
        if claims.get("iss") != ISSUER and MUTANT != "issuer_ignored":
            return None
        return claims["sub"] if claims.get("sub") in USERS else None
    except (ValueError, KeyError, TypeError, AttributeError):
        return None


def password_hash(password):
    return hashlib.sha256(password.encode("utf-8", "surrogatepass")).hexdigest()


def user_view(user):
    view = {"id": user["id"], "email": user["email"], "createdAt": user["createdAt"]}
    if MUTANT == "hash_leaked":
        view["passwordHash"] = user["hash"]
    return view


def track_view(track):
    return {key: value for key, value in track.items() if key != "owner"}


def playlist_view(playlist):
    view = {key: value for key, value in playlist.items() if key not in ("owner", "members")}
    view["trackCount"] = len(playlist["members"])
    return view


def fail_validation(errors):
    raise Problem(400, "validation_failed", "Request validation failed",
                  [{"field": field, "message": message} for field, message in errors])


def undecodable(value):
    return isinstance(value, str) and ("\x00" in value or any(0xD800 <= ord(char) <= 0xDFFF for char in value))


def check_text(errors, body, field, limit, required=False):
    value = body.get(field)
    if value is None:
        if required:
            errors.append((field, "must not be blank"))
    elif not isinstance(value, str) or len(value) > limit or (required and not value.strip()):
        errors.append((field, "invalid"))


def require_version(errors, body):
    if not isinstance(body.get("version"), int) or isinstance(body.get("version"), bool):
        errors.append(("version", "must not be null"))


def track_fields(body, with_version):
    errors = []
    check_text(errors, body, "title", 200, required=True)
    check_text(errors, body, "artist", 150, required=True)
    check_text(errors, body, "album", 150)
    check_text(errors, body, "genre", 50)
    duration = body.get("durationSeconds")
    if isinstance(duration, str):
        raise Problem(400, "bad_request", "Malformed request body")
    if duration is not None and not 1 <= duration <= 86400:
        errors.append(("durationSeconds", "out of range"))
    if with_version:
        require_version(errors, body)
    if errors:
        fail_validation(errors)
    return {key: body.get(key) for key in ("title", "artist", "album", "durationSeconds", "genre")}


def playlist_fields(body, with_version):
    errors = []
    check_text(errors, body, "name", 150, required=True)
    check_text(errors, body, "description", 500)
    if with_version:
        require_version(errors, body)
    if errors:
        fail_validation(errors)
    return {"name": body.get("name"), "description": body.get("description")}


def owned(store, item_id, user, write=False):
    if not UUID_RE.match(item_id):
        raise Problem(400, "bad_request", "Malformed id")
    item = store.get(item_id)
    if item is None:
        raise Problem(404, "not_found", "Resource not found")
    if item["owner"] != user:
        if MUTANT == "foreign_answers_403":
            raise Problem(403, "forbidden", "Forbidden")
        if MUTANT == "foreign_detail_differs":
            raise Problem(404, "not_found", "Resource belongs to another user")
        if not ((MUTANT == "foreign_read_allowed" and not write) or (MUTANT == "foreign_write_allowed" and write)):
            raise Problem(404, "not_found", "Resource not found")
    return item


def paged(items, query, allowed_sorts, default_key="createdAt"):
    if "sort" in query and allowed_sorts is None:
        if MUTANT != "playlist_tracks_sort_accepted":
            raise Problem(400, "bad_request", "This list has a fixed order")
    if allowed_sorts is not None:
        key, _, direction = (query.get("sort", [f"{default_key},desc"])[0]).partition(",")
        if key not in allowed_sorts and MUTANT != "unknown_sort_accepted":
            raise Problem(400, "bad_request", "Unknown sort key")
        items = sorted(items, key=lambda item: (item.get(key) is None, item.get(key) or ""),
                       reverse=direction == "desc")
    def number(name, default):
        try:
            return int(query[name][0])
        except (KeyError, ValueError):
            return default
    size = number("size", 20)
    size = 20 if size < 1 else size
    size = size if MUTANT == "page_size_uncapped" else min(size, 100)
    page = max(number("page", 0), 0)
    start = page * size
    if start > 2**31 - 1 and MUTANT != "page_offset_unbounded":
        raise Problem(400, "bad_request", "Page is out of range")
    return {
        "content": items[start:start + size],
        "page": {"size": size, "number": page, "totalElements": len(items),
                 "totalPages": (len(items) + size - 1) // size},
    }


def register(req):
    body = req.json()
    errors = []
    email, password = body.get("email"), body.get("password")
    if not isinstance(email, str) or not EMAIL_RE.match(email):
        errors.append(("email", "invalid"))
    if not isinstance(password, str) or len(password) < 12:
        errors.append(("password", f"invalid: {password}" if MUTANT == "password_echoed" else "invalid"))
    else:
        over = len(password) > 72 if MUTANT == "password_limit_in_chars" else len(password.encode()) > 72
        if over:
            errors.append(("password", f"too long: {password}" if MUTANT == "password_echoed" else "too long"))
    if errors:
        fail_validation(errors)
    stored_email = email if MUTANT == "email_case_sensitive" else email.lower()
    if MUTANT == "register_race_duplicates":
        taken = any(user["email"] == stored_email for user in USERS.values())
        time.sleep(0.05)
        if not taken:
            user = {"id": str(uuid.uuid4()), "email": stored_email, "hash": password_hash(password), "createdAt": now()}
            USERS[user["id"]] = user
            return 201, user_view(user), {}
    with LOCK:
        if any(user["email"] == stored_email for user in USERS.values()):
            if MUTANT == "hash_in_conflict":
                raise Problem(409, "email_taken", "Existing hash: $2a$10$" + password_hash(password)[:53])
            raise Problem(409, "email_taken", "Email already registered")
        user = {"id": str(uuid.uuid4()), "email": stored_email, "hash": password_hash(password), "createdAt": now()}
        USERS[user["id"]] = user
    return 201, user_view(user), {}


def login(req):
    body = req.json()
    email, password = body.get("email"), body.get("password")
    if not isinstance(email, str) or not isinstance(password, str) or not email or not password:
        raise Problem(400, "validation_failed", "Request validation failed", [{"field": "email", "message": "blank"}])
    lookup = email if MUTANT == "login_case_sensitive" else email.lower()
    user = next((item for item in USERS.values() if item["email"] == lookup), None)
    if user is None and MUTANT == "login_enumerates_users":
        raise Problem(401, "invalid_credentials", "No such user")
    # A real bcrypt check truncates at 72 bytes unless the application guards against it.
    candidate = password.encode()[:72].decode(errors="ignore") if MUTANT == "login_truncates_password" else password
    if user is None or user["hash"] != password_hash(candidate):
        raise Problem(401, "invalid_credentials", "Invalid email or password")
    headers = {} if MUTANT == "login_cacheable" else {"Cache-Control": "no-store"}
    return 200, {"accessToken": issue_token(user["id"]), "tokenType": "Bearer", "expiresIn": TTL_SECONDS}, headers


def me(req):
    return 200, user_view(USERS[req.user]), {}


def create_track(req):
    fields = track_fields(req.json(), with_version=False)
    stamp = now()
    version = req.json().get("version", 0) if MUTANT == "client_sets_version" else 0
    track = dict(id=str(uuid.uuid4()), version=version, createdAt=stamp, updatedAt=stamp, owner=req.user, **fields)
    with LOCK:
        TRACKS[track["id"]] = track
    return 201, track_view(track), {"Location": f"/api/v1/tracks/{track['id']}"}


def list_tracks(req):
    with LOCK:
        mine = [track_view(t) for t in TRACKS.values() if t["owner"] == req.user or MUTANT == "lists_not_scoped"]
    return 200, paged(mine, req.query, TRACK_SORTS), {}


def get_track(req, track_id):
    return 200, track_view(owned(TRACKS, track_id, req.user)), {}


def apply_update(item, version, fields):
    """Optimistic check and write, atomically under the lock unless a mutant breaks it."""
    if MUTANT == "update_race_lost":
        if version != item["version"]:
            raise Problem(409, "stale_version", "Resource was modified")
        time.sleep(0.05)
        item.update(fields, version=item["version"] + 1, updatedAt=now())
        return
    with LOCK:
        if version != item["version"] and MUTANT != "stale_version_ignored":
            raise Problem(409, "stale_version", "Resource was modified")
        item.update(fields, version=item["version"] + 1, updatedAt=now())


def update_track(req, track_id):
    track = owned(TRACKS, track_id, req.user, write=True)
    apply_update(track, req.json().get("version"), track_fields(req.json(), with_version=True))
    return 200, track_view(track), {}


def delete_track(req, track_id):
    owned(TRACKS, track_id, req.user, write=True)
    with LOCK:
        if MUTANT != "track_delete_unguarded" and any(track_id in p["members"] for p in PLAYLISTS.values()):
            raise Problem(409, "track_in_use", "Track is still in a playlist")
        del TRACKS[track_id]
    return 204, None, {}


def create_playlist(req):
    fields = playlist_fields(req.json(), with_version=False)
    stamp = now()
    playlist = dict(id=str(uuid.uuid4()), version=0, createdAt=stamp, updatedAt=stamp, owner=req.user,
                    members=[], **fields)
    with LOCK:
        PLAYLISTS[playlist["id"]] = playlist
    return 201, playlist_view(playlist), {"Location": f"/api/v1/playlists/{playlist['id']}"}


def list_playlists(req):
    with LOCK:
        mine = [playlist_view(p) for p in PLAYLISTS.values() if p["owner"] == req.user or MUTANT == "lists_not_scoped"]
    return 200, paged(mine, req.query, PLAYLIST_SORTS), {}


def get_playlist(req, playlist_id):
    return 200, playlist_view(owned(PLAYLISTS, playlist_id, req.user)), {}


def update_playlist(req, playlist_id):
    playlist = owned(PLAYLISTS, playlist_id, req.user, write=True)
    apply_update(playlist, req.json().get("version"), playlist_fields(req.json(), with_version=True))
    return 200, playlist_view(playlist), {}


def delete_playlist(req, playlist_id):
    playlist = owned(PLAYLISTS, playlist_id, req.user, write=True)
    with LOCK:
        if playlist["members"] and MUTANT != "playlist_delete_unguarded":
            raise Problem(409, "playlist_not_empty", "Playlist still has tracks")
        del PLAYLISTS[playlist_id]
    return 204, None, {}


def playlist_tracks(req, playlist_id):
    playlist = owned(PLAYLISTS, playlist_id, req.user)
    return 200, paged([track_view(TRACKS[t]) for t in playlist["members"]], req.query, None), {}


def add_member(req, playlist_id, track_id):
    playlist = owned(PLAYLISTS, playlist_id, req.user, write=True)
    if MUTANT == "foreign_track_joins" and track_id in TRACKS:
        pass
    else:
        owned(TRACKS, track_id, req.user, write=True)
    if MUTANT == "membership_race_conflict":
        if not MEMBERSHIP_GATE.acquire(blocking=False):
            raise Problem(409, "conflict", "Lost a race")
        time.sleep(0.05)
        MEMBERSHIP_GATE.release()
    with LOCK:
        if track_id not in playlist["members"] or MUTANT == "membership_duplicates":
            playlist["members"].append(track_id)
            if MUTANT == "membership_bumps_version":
                playlist["version"] += 1
    return 204, None, {}


def remove_member(req, playlist_id, track_id):
    playlist = owned(PLAYLISTS, playlist_id, req.user, write=True)
    if not UUID_RE.match(track_id):
        raise Problem(400, "bad_request", "Malformed id")
    with LOCK:
        if track_id in playlist["members"]:
            playlist["members"].remove(track_id)
        elif MUTANT == "membership_delete_not_idempotent":
            raise Problem(404, "not_found", "Resource not found")
    return 204, None, {}


def health_root(req):
    status, body, headers = health(req)
    body["groups"] = ["liveness", "readiness"]
    return status, body, headers


def health(_req):
    body = {"status": "UP"}
    if MUTANT == "health_details":
        body["components"] = {"db": {"status": "UP", "details": {"database": "PostgreSQL"}}}
    return 200, body, {}


def api_docs(_req):
    paths = {path: {method: {} for method in methods} for path, methods in OPENAPI_PATHS.items()}
    return 200, {"openapi": "3.1.0", "paths": paths,
                 "components": {"securitySchemes": {"bearer": {"type": "http", "scheme": "bearer"}}}}, {}


def swagger_redirect(_req):
    return 302, None, {"Location": "/swagger-ui/index.html"}


def swagger_page(_req):
    return 200, "<!doctype html><title>Swagger UI</title>", {"Content-Type": "text/html"}


def swagger_script(_req):
    return 200, "// stub", {"Content-Type": "text/javascript"}


def swagger_config(_req):
    return 200, {"url": "/v3/api-docs"}, {}


T, P = "/api/v1/tracks", "/api/v1/playlists"
ROUTES = [
    ("POST", "/api/v1/auth/register", register, True),
    ("POST", "/api/v1/auth/login", login, True),
    ("GET", "/api/v1/auth/me", me, False),
    ("GET", "/actuator/health", health_root, True),
    ("GET", "/actuator/health/liveness", health, True),
    ("GET", "/actuator/health/readiness", health, True),
    ("GET", "/v3/api-docs", api_docs, True),
    ("GET", "/v3/api-docs/swagger-config", swagger_config, MUTANT != "swagger_config_protected"),
    ("GET", "/swagger-ui.html", swagger_redirect, True),
    ("GET", "/swagger-ui/index.html", swagger_page, True),
    ("GET", "/swagger-ui/swagger-initializer.js", swagger_script, True),
    ("POST", T, create_track, False),
    ("GET", T, list_tracks, False),
    ("GET", T + "/{}", get_track, False),
    ("PUT", T + "/{}", update_track, False),
    ("DELETE", T + "/{}", delete_track, False),
    ("POST", P, create_playlist, False),
    ("GET", P, list_playlists, False),
    ("GET", P + "/{}", get_playlist, False),
    ("PUT", P + "/{}", update_playlist, False),
    ("DELETE", P + "/{}", delete_playlist, False),
    ("GET", P + "/{}/tracks", playlist_tracks, False),
    ("PUT", P + "/{}/tracks/{}", add_member, False),
    ("DELETE", P + "/{}/tracks/{}", remove_member, False),
]
if MUTANT == "health_component_public":
    ROUTES.append(("GET", "/actuator/health/db", lambda _req: (200, {"status": "UP", "details": {}}, {}), True))
if MUTANT == "actuator_env_public":
    ROUTES.append(("GET", "/actuator/env", lambda _req: (200, {"propertySources": []}, {}), True))
if MUTANT == "actuator_discovery_on":
    ROUTES.append(("GET", "/actuator", lambda _req: (200, {"_links": {}}, {}), False))
COMPILED = [(method, re.compile("^" + path.replace("{}", "([^/]+)") + "$"), handler, public)
            for method, path, handler, public in ROUTES]


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_args):
        pass

    def json(self):
        if self.headers.get("Content-Type", "").split(";")[0] != "application/json":
            raise Problem(415, "unsupported_media_type", "Unsupported content type")
        try:
            body = json.loads(self.raw_body)
        except ValueError:
            problem = Problem(400, "bad_request", "Malformed request body")
            if MUTANT == "stack_trace_leaked":
                problem.detail = "at com.example.Parser.read(Parser.java:42) org.springframework failure"
            raise problem
        if not isinstance(body, dict):
            raise Problem(400, "bad_request", "Malformed request body")
        if any(undecodable(value) for value in body.values()):
            if MUTANT == "nul_causes_500":
                raise Problem(500, "internal_server_error", "Unexpected error")
            raise Problem(400, "bad_request", "Malformed request body")
        if any(isinstance(value, float) for value in body.values()):
            if MUTANT != "fractional_numbers_truncated":
                raise Problem(400, "bad_request", "Malformed request body")
            body = {key: int(value) if isinstance(value, float) else value for key, value in body.items()}
        return body

    def authenticate(self, query):
        header = self.headers.get("Authorization", "")
        if MUTANT == "basic_auth_accepted" and header.lower().startswith("basic "):
            email = base64.b64decode(header[6:]).decode().split(":")[0]
            return next((user["id"] for user in USERS.values() if user["email"] == email), None)
        token = header[7:] if header.lower().startswith("bearer ") else None
        if token is None and MUTANT == "query_token_accepted":
            token = query.get("access_token", [None])[0]
        return verify_token(token) if token else None

    def dispatch(self):
        length = int(self.headers.get("Content-Length") or 0)
        self.raw_body = self.rfile.read(length)
        url = urlsplit(self.path)
        self.query = parse_qs(url.query, keep_blank_values=True)
        try:
            matches = [(handler, public, found.groups()) for method, pattern, handler, public in COMPILED
                       for found in [pattern.match(url.path)] if found and (method == self.command)]
            known_path = any(pattern.match(url.path) for _m, pattern, _h, _p in COMPILED)
            if matches and matches[0][1]:
                handler, _public, args = matches[0]
                if MUTANT == "public_paths_check_token" and self.headers.get("Authorization"):
                    if self.authenticate(self.query) is None:
                        raise Problem(401, "unauthorized", "Authentication required")
                self.user = None
                self.respond(url.path, *handler(self, *args))
                return
            self.user = self.authenticate(self.query)
            if self.user is None:
                raise Problem(401, "unauthorized", "Authentication required")
            if matches:
                handler, _public, args = matches[0]
                self.respond(url.path, *handler(self, *args))
            elif known_path:
                raise Problem(405, "method_not_allowed", "Method not allowed")
            else:
                raise Problem(404, "not_found", "Resource not found")
        except Problem as problem:
            self.send_problem(url.path, problem)

    def send_problem(self, path, problem):
        body = {"type": "about:blank", "title": TITLES.get(problem.status, "Error"), "status": problem.status,
                "detail": problem.detail, "instance": path, "code": problem.code}
        if problem.errors:
            body["errors"] = problem.errors
        content_type = "application/problem+json"
        if MUTANT == "errors_not_problem_json":
            content_type = "application/json"
        if MUTANT == "accept_json_downgrades_errors" and self.headers.get("Accept") == "application/json":
            content_type = "application/json"
        headers = {"Content-Type": content_type}
        if problem.status == 401 and problem.code == "unauthorized" and MUTANT != "www_authenticate_missing":
            headers["WWW-Authenticate"] = "Bearer"
        self.respond(path, problem.status, body, headers)

    def respond(self, _path, status, body, headers):
        if isinstance(body, str):
            payload = body.encode()
        else:
            payload = b"" if body is None else json.dumps(body).encode()
        self.send_response(status)
        if body is not None and not isinstance(body, str) and "Content-Type" not in headers:
            self.send_header("Content-Type", "application/json")
        if MUTANT != "nosniff_missing":
            self.send_header("X-Content-Type-Options", "nosniff")
        for name, value in headers.items():
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    do_GET = do_POST = do_PUT = do_DELETE = do_PATCH = dispatch


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=0)
    server = ThreadingHTTPServer(("127.0.0.1", parser.parse_args().port), Handler)
    server.daemon_threads = True
    print(f"port={server.server_address[1]}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
