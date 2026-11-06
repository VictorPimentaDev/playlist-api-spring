#!/usr/bin/env python3
"""Black-box smoke and security acceptance suite for the Playlist API.

Standard library only (Python 3.9+). Point it at a running instance:

    BASE_URL=http://127.0.0.1:8080 python3 scripts/demo/acceptance.py [-v] [-k pattern]

Set APP_JWT_SECRET to the instance's signing secret to also run the forged-token
checks; without it they are reported as skipped, not passed. Use only a throwaway
secret, as scripts/demo/run.sh does, and never a production one.

Every run creates uniquely named users, so it can repeat against the same database.
Tokens and passwords are generated at runtime and never printed.
"""
import base64
import hashlib
import hmac
import json
import os
import re
import secrets
import sys
import time
import unittest
import uuid
from calendar import timegm
from concurrent.futures import ThreadPoolExecutor
from functools import lru_cache
from http.client import HTTPConnection, HTTPSConnection
from urllib.parse import urljoin, urlsplit

BASE = urlsplit(os.environ.get("BASE_URL", "http://127.0.0.1:8080"))
JWT_SECRET = os.environ.get("APP_JWT_SECRET", "")
REGISTER, LOGIN, ME = "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/me"
TRACKS, PLAYLISTS = "/api/v1/tracks", "/api/v1/playlists"
USER_KEYS = {"id", "email", "createdAt"}
TRACK_KEYS = {"id", "title", "artist", "album", "durationSeconds", "genre", "version", "createdAt", "updatedAt"}
PLAYLIST_KEYS = {"id", "name", "description", "trackCount", "version", "createdAt", "updatedAt"}
UUID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
INSTANT_RE = re.compile(r"^(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)(\.\d+)?Z$")
JWT_RE = re.compile(r"eyJ[\w-]+\.[\w-]+\.[\w-]*")
LEAK_RE = re.compile(
    r"org\.springframework|org\.hibernate|java\.lang|jakarta\.|org\.postgresql|SQLState|\bStackTrace\b"
    r"|\bat [\w.$]+\([\w.]+:\d+\)"
    r"|\$2[aby]\$\d\d\$",  # a bcrypt hash
    re.I,
)
RACERS = 8


class Reply:
    def __init__(self, status, headers, text):
        self.status, self.headers, self.text = status, headers, text

    @property
    def json(self):
        return json.loads(self.text)

    def header(self, name):
        return self.headers.get(name, "")

    def __str__(self):
        # Assertion messages may hold this; a token never reaches the output.
        return f"HTTP {self.status}: {JWT_RE.sub('<jwt>', self.text)[:400]}"


def http(method, path, body=None, token=None, headers=None, raw=None):
    connection = (HTTPSConnection if BASE.scheme == "https" else HTTPConnection)(BASE.netloc, timeout=30)
    sent = {"Accept": "*/*"}
    payload = raw
    if body is not None:
        payload = json.dumps(body)
        sent["Content-Type"] = "application/json"
    if token:
        sent["Authorization"] = f"Bearer {token}"
    sent.update(headers or {})
    try:
        connection.request(method, BASE.path.rstrip("/") + path, body=payload, headers=sent)
        reply = connection.getresponse()
        return Reply(reply.status, reply.headers, reply.read().decode("utf-8", "replace"))
    finally:
        connection.close()


def follow(path):
    """GET following redirects, so a redirect target behind auth is caught."""
    for _ in range(5):
        reply = http("GET", path)
        if reply.status not in (301, 302, 303, 307, 308):
            return reply
        path = urlsplit(urljoin(path, reply.header("Location"))).path
    raise AssertionError(f"redirect loop from {path}")


def race(calls):
    with ThreadPoolExecutor(RACERS) as pool:
        return [future.result() for future in [pool.submit(call) for call in calls]]


class User:
    def __init__(self):
        self.email = f"acceptance-{secrets.token_hex(8)}@example.com"
        self.password = secrets.token_urlsafe(24)
        created = http("POST", REGISTER, {"email": self.email, "password": self.password})
        assert created.status == 201, f"register failed: {created}"
        self.id = created.json["id"]
        logged_in = http("POST", LOGIN, {"email": self.email, "password": self.password})
        assert logged_in.status == 200, f"login failed: {logged_in}"
        self.token = logged_in.json["accessToken"]


@lru_cache(maxsize=None)
def alice():
    return User()


@lru_cache(maxsize=None)
def bob():
    return User()


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def jwt_part(part):
    return json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))


def sign(claims, key, alg="HS256", digest=hashlib.sha256):
    head = b64url(json.dumps({"alg": alg, "typ": "JWT"}).encode())
    body = b64url(json.dumps(claims).encode())
    signature = hmac.new(key, f"{head}.{body}".encode(), digest).digest()
    return f"{head}.{body}.{b64url(signature)}"


def claims_for(user, **overrides):
    now = int(time.time())
    claims = {"iss": "playlist-api", "sub": user.id, "iat": now, "exp": now + 600}
    claims.update(overrides)
    return {key: value for key, value in claims.items() if value is not None}


def instant(text):
    match = INSTANT_RE.match(text)
    assert match, f"not an ISO-8601 UTC instant: {text}"
    return timegm(time.strptime(match.group(1), "%Y-%m-%dT%H:%M:%S")) + float(match.group(2) or 0)


def new_track(token, **fields):
    body = {"title": "Song", "artist": "Band"}
    body.update(fields)
    reply = http("POST", TRACKS, body, token)
    assert reply.status == 201, reply
    return reply.json


def new_playlist(token, **fields):
    body = {"name": "Mix"}
    body.update(fields)
    reply = http("POST", PLAYLISTS, body, token)
    assert reply.status == 201, reply
    return reply.json


def member_path(playlist, track_id):
    return f"{PLAYLISTS}/{playlist['id']}/tracks/{track_id}"


class ApiCase(unittest.TestCase):
    maxDiff = None

    def assertStatus(self, reply, status):
        self.assertEqual(reply.status, status, str(reply))

    def assertProblem(self, reply, status, code):
        self.assertStatus(reply, status)
        self.assertEqual(reply.header("Content-Type").split(";")[0], "application/problem+json", str(reply))
        problem = reply.json
        self.assertEqual(problem.get("code"), code, str(reply))
        self.assertEqual(problem.get("status"), status, str(reply))
        for key in ("type", "title", "detail", "instance"):
            self.assertIn(key, problem, str(reply))
        self.assertNotRegex(reply.text, LEAK_RE)
        for key in ("trace", "exception", "stackTrace"):
            self.assertNotIn(key, problem)
        self.assertEqual(reply.header("X-Content-Type-Options"), "nosniff", str(reply))
        return problem

    def assertInvalid(self, reply, field):
        problem = self.assertProblem(reply, 400, "validation_failed")
        self.assertIn(field, [error.get("field") for error in problem.get("errors", [])], str(reply))

    def assertNoServerError(self, reply):
        self.assertLess(reply.status, 500, str(reply))
        self.assertNotRegex(reply.text, LEAK_RE)


class Operations(ApiCase):
    def test_health_is_public_and_reveals_only_status(self):
        for path, body in (
            ("/actuator/health", {"status": "UP", "groups": ["liveness", "readiness"]}),
            ("/actuator/health/liveness", {"status": "UP"}),
            ("/actuator/health/readiness", {"status": "UP"}),
        ):
            with self.subTest(path=path):
                reply = http("GET", path)
                self.assertStatus(reply, 200)
                self.assertEqual(reply.json, body)

    def test_health_components_are_not_readable(self):
        for path in ("/actuator/health/db", "/actuator/health/diskSpace"):
            with self.subTest(path=path):
                reply = http("GET", path)
                self.assertIn(reply.status, (401, 404), str(reply))
                self.assertNotIn("details", reply.text)

    def test_other_actuator_endpoints_are_hidden(self):
        for name in ("", "/env", "/beans", "/heapdump", "/threaddump", "/metrics", "/loggers", "/mappings",
                     "/configprops", "/info", "/prometheus", "/shutdown"):
            path = "/actuator" + name
            with self.subTest(path=path):
                self.assertProblem(http("GET", path), 401, "unauthorized")
                self.assertProblem(http("GET", path, token=alice().token), 404, "not_found")

    def test_openapi_documents_the_contract(self):
        reply = http("GET", "/v3/api-docs")
        self.assertStatus(reply, 200)
        document = reply.json
        self.assertTrue(document["openapi"].startswith("3."), document["openapi"])
        documented = {
            (method.upper(), re.sub(r"{[^}]+}", "{}", path))
            for path, operations in document["paths"].items()
            for method in operations
        }
        expected = {
            ("POST", REGISTER), ("POST", LOGIN), ("GET", ME),
            ("POST", TRACKS), ("GET", TRACKS),
            ("GET", TRACKS + "/{}"), ("PUT", TRACKS + "/{}"), ("DELETE", TRACKS + "/{}"),
            ("POST", PLAYLISTS), ("GET", PLAYLISTS),
            ("GET", PLAYLISTS + "/{}"), ("PUT", PLAYLISTS + "/{}"), ("DELETE", PLAYLISTS + "/{}"),
            ("GET", PLAYLISTS + "/{}/tracks"),
            ("PUT", PLAYLISTS + "/{}/tracks/{}"), ("DELETE", PLAYLISTS + "/{}/tracks/{}"),
        }
        self.assertEqual(expected - documented, set(), "contract operations missing from OpenAPI")
        schemes = document.get("components", {}).get("securitySchemes", {}).values()
        self.assertTrue(any(s.get("scheme", "").lower() == "bearer" for s in schemes), "no bearer scheme documented")

    def test_swagger_ui_loads_without_a_token(self):
        page = follow("/swagger-ui.html")
        self.assertStatus(page, 200)
        self.assertIn("text/html", page.header("Content-Type"))
        # The page is useless if the assets it loads next sit behind auth.
        for path in ("/swagger-ui/swagger-initializer.js", "/v3/api-docs/swagger-config"):
            with self.subTest(path=path):
                self.assertStatus(http("GET", path), 200)


class Registration(ApiCase):
    def test_register_returns_only_public_fields(self):
        email = f"reg-{secrets.token_hex(6)}@example.com"
        reply = http("POST", REGISTER, {"email": email, "password": secrets.token_urlsafe(24)})
        self.assertStatus(reply, 201)
        self.assertEqual(set(reply.json), USER_KEYS)
        self.assertRegex(reply.json["id"], UUID_RE)
        self.assertEqual(reply.json["email"], email)
        instant(reply.json["createdAt"])

    def test_email_is_lower_cased_and_unique_ignoring_case(self):
        tag = secrets.token_hex(6)
        password = secrets.token_urlsafe(24)
        created = http("POST", REGISTER, {"email": f"Mixed.{tag}@Example.COM", "password": password})
        self.assertStatus(created, 201)
        self.assertEqual(created.json["email"], f"mixed.{tag}@example.com")
        duplicate = http("POST", REGISTER, {"email": f"MIXED.{tag}@example.com", "password": password})
        self.assertProblem(duplicate, 409, "email_taken")

    def test_invalid_registrations_are_rejected(self):
        good = secrets.token_urlsafe(24)
        for label, email, password, field in (
            ("no email", None, good, "email"),
            ("bad email", "not-an-email", good, "email"),
            ("no password", f"r-{secrets.token_hex(6)}@example.com", None, "password"),
            ("11 characters", f"r-{secrets.token_hex(6)}@example.com", "x" * 11, "password"),
            ("73 bytes", f"r-{secrets.token_hex(6)}@example.com", "x" * 73, "password"),
            ("74 bytes in 37 characters", f"r-{secrets.token_hex(6)}@example.com", "\u00e9" * 37, "password"),
        ):
            with self.subTest(label):
                reply = http("POST", REGISTER, {"email": email, "password": password})
                self.assertInvalid(reply, field)
                if password:
                    self.assertNotIn(password, reply.text, "rejected password echoed back")

    def test_password_limit_boundaries_are_accepted(self):
        for password in ("x" * 12, "x" * 72, "\u00e9" * 36):
            with self.subTest(length=len(password)):
                email = f"r-{secrets.token_hex(6)}@example.com"
                self.assertStatus(http("POST", REGISTER, {"email": email, "password": password}), 201)
                self.assertStatus(http("POST", LOGIN, {"email": email, "password": password}), 200)

    def test_register_race_creates_one_user(self):
        body = {"email": f"race-{secrets.token_hex(6)}@example.com", "password": secrets.token_urlsafe(24)}
        replies = race([lambda: http("POST", REGISTER, body)] * RACERS)
        self.assertEqual(sum(reply.status == 201 for reply in replies), 1, [str(reply) for reply in replies])
        for reply in replies:
            if reply.status != 201:
                self.assertProblem(reply, 409, "email_taken")


class Login(ApiCase):
    def test_login_returns_a_bearer_token_that_is_not_cached(self):
        reply = http("POST", LOGIN, {"email": alice().email, "password": alice().password})
        self.assertStatus(reply, 200)
        self.assertEqual(set(reply.json), {"accessToken", "tokenType", "expiresIn"})
        self.assertEqual(reply.json["tokenType"], "Bearer")
        self.assertGreater(reply.json["expiresIn"], 0)
        self.assertIn("no-store", reply.header("Cache-Control"))

    def test_login_accepts_any_email_case(self):
        reply = http("POST", LOGIN, {"email": alice().email.upper(), "password": alice().password})
        self.assertStatus(reply, 200)

    def test_unknown_email_and_wrong_password_are_indistinguishable(self):
        wrong = http("POST", LOGIN, {"email": alice().email, "password": secrets.token_urlsafe(24)})
        unknown_email = f"nobody-{secrets.token_hex(8)}@example.com"
        unknown = http("POST", LOGIN, {"email": unknown_email, "password": secrets.token_urlsafe(24)})
        self.assertProblem(wrong, 401, "invalid_credentials")
        self.assertProblem(unknown, 401, "invalid_credentials")
        self.assertEqual(wrong.json, unknown.json)

    def test_short_password_at_login_is_just_a_failed_login(self):
        self.assertProblem(http("POST", LOGIN, {"email": alice().email, "password": "short"}), 401, "invalid_credentials")

    def test_password_beyond_the_limit_does_not_log_in(self):
        email = f"long-{secrets.token_hex(6)}@example.com"
        password = secrets.token_hex(36)
        self.assertStatus(http("POST", REGISTER, {"email": email, "password": password}), 201)
        self.assertProblem(http("POST", LOGIN, {"email": email, "password": password + "x"}), 401, "invalid_credentials")

    def test_blank_login_fields_fail_validation(self):
        for body in ({}, {"email": "", "password": ""}, {"email": alice().email}):
            with self.subTest(keys=sorted(body)):
                self.assertProblem(http("POST", LOGIN, body), 400, "validation_failed")

    def test_public_paths_ignore_the_authorization_header(self):
        # A client holding an expired token must still be able to log back in.
        hour_ago = int(time.time()) - 3600
        expired = sign(claims_for(alice(), iat=hour_ago - 60, exp=hour_ago), JWT_SECRET.encode() or secrets.token_bytes(48))
        for label, token in (("expired", expired), ("garbage", "not-a-token")):
            with self.subTest(label):
                login = {"email": alice().email, "password": alice().password}
                self.assertStatus(http("POST", LOGIN, login, token), 200)
                self.assertStatus(http("GET", "/actuator/health", token=token), 200)
                self.assertStatus(http("GET", "/v3/api-docs", token=token), 200)

    def test_me_returns_the_caller(self):
        reply = http("GET", ME, token=alice().token)
        self.assertStatus(reply, 200)
        self.assertEqual(reply.json["id"], alice().id)
        self.assertEqual(reply.json["email"], alice().email)
        self.assertEqual(set(reply.json), USER_KEYS)


class TokenSecurity(ApiCase):
    PROTECTED = (ME, TRACKS, PLAYLISTS, f"{TRACKS}/{uuid.uuid4()}", f"{PLAYLISTS}/{uuid.uuid4()}/tracks",
                 "/api/v1/unknown", "/")

    def assertRejected(self, reply):
        self.assertProblem(reply, 401, "unauthorized")
        self.assertTrue(reply.header("WWW-Authenticate").startswith("Bearer"), str(reply))

    def test_token_is_required(self):
        for path in self.PROTECTED:
            with self.subTest(path=path):
                self.assertRejected(http("GET", path))

    def test_writes_without_a_token_are_rejected(self):
        self.assertRejected(http("POST", TRACKS, {"title": "t", "artist": "a"}))
        self.assertRejected(http("POST", PLAYLISTS, {"name": "n"}))

    def test_token_claims_match_the_contract(self):
        head, body, _ = alice().token.split(".")
        header, claims = jwt_part(head), jwt_part(body)
        self.assertEqual(header["alg"], "HS256")
        self.assertEqual(claims["iss"], "playlist-api")
        self.assertEqual(claims["sub"], alice().id)
        login = http("POST", LOGIN, {"email": alice().email, "password": alice().password}).json
        fresh = jwt_part(login["accessToken"].split(".")[1])
        self.assertEqual(fresh["exp"] - fresh["iat"], login["expiresIn"])
        self.assertFalse({"email", "password", "passwordHash"} & set(claims), "token carries personal data")

    def test_malformed_and_forged_tokens_are_rejected(self):
        head, body, signature = alice().token.split(".")
        as_bob = jwt_part(body)
        as_bob["sub"] = bob().id
        swapped = b64url(json.dumps(as_bob).encode())
        none_head = b64url(b'{"alg":"none","typ":"JWT"}')
        for label, token in (
            ("garbage", "not-a-token"),
            ("three junk parts", "a.b.c"),
            ("no signature part", f"{head}.{body}"),
            ("empty signature", f"{head}.{body}."),
            ("flipped signature", f"{head}.{body}.{signature[::-1]}"),
            ("payload swapped to another user", f"{head}.{swapped}.{signature}"),
            ("alg none", f"{none_head}.{swapped}."),
            ("signed with the wrong key", sign(claims_for(bob()), secrets.token_bytes(48))),
        ):
            with self.subTest(label):
                self.assertRejected(http("GET", ME, token=token))

    def test_other_authorization_schemes_are_rejected(self):
        basic = base64.b64encode(f"{alice().email}:{alice().password}".encode()).decode()
        self.assertRejected(http("GET", ME, headers={"Authorization": f"Basic {basic}"}))

    def test_token_in_the_query_string_is_ignored(self):
        self.assertRejected(http("GET", f"{ME}?access_token={alice().token}"))

    @unittest.skipUnless(JWT_SECRET, "APP_JWT_SECRET not set, forged-token checks did not run")
    def test_correctly_signed_tokens_are_validated(self):
        key = JWT_SECRET.encode()
        # Positive control: without it the rejections below could pass for a bad key alone.
        control = http("GET", ME, token=sign(claims_for(alice()), key))
        self.assertStatus(control, 200)
        self.assertEqual(control.json["id"], alice().id)
        hour_ago = int(time.time()) - 3600
        for label, token in (
            ("expired", sign(claims_for(alice(), iat=hour_ago - 60, exp=hour_ago), key)),
            ("wrong issuer", sign(claims_for(alice(), iss="someone-else"), key)),
            ("missing issuer", sign(claims_for(alice(), iss=None), key)),
            ("HS512 with the same key", sign(claims_for(alice()), key, "HS512", hashlib.sha512)),
        ):
            with self.subTest(label):
                self.assertRejected(http("GET", ME, token=token))


class Ownership(ApiCase):
    """Another user's resource answers 404, never 403, so ids cannot be probed."""

    def setUp(self):
        self.owner, self.other = alice(), bob()
        self.track = new_track(self.owner.token, title="Owned")
        self.playlist = new_playlist(self.owner.token, name="Owned")

    def assertNotFound(self, reply):
        self.assertProblem(reply, 404, "not_found")

    def test_foreign_track_reads_as_not_found(self):
        self.assertNotFound(http("GET", f"{TRACKS}/{self.track['id']}", token=self.other.token))

    def test_foreign_track_cannot_be_changed_or_deleted(self):
        path = f"{TRACKS}/{self.track['id']}"
        self.assertNotFound(http("PUT", path, {"title": "Stolen", "artist": "x", "version": 0}, self.other.token))
        self.assertNotFound(http("DELETE", path, token=self.other.token))
        after = http("GET", path, token=self.owner.token)
        self.assertStatus(after, 200)
        self.assertEqual(after.json["title"], "Owned")

    def test_foreign_playlist_reads_as_not_found(self):
        path = f"{PLAYLISTS}/{self.playlist['id']}"
        self.assertNotFound(http("GET", path, token=self.other.token))
        self.assertNotFound(http("GET", path + "/tracks", token=self.other.token))

    def test_foreign_playlist_cannot_be_changed_or_deleted(self):
        path = f"{PLAYLISTS}/{self.playlist['id']}"
        self.assertNotFound(http("PUT", path, {"name": "Stolen", "version": 0}, self.other.token))
        self.assertNotFound(http("DELETE", path, token=self.other.token))
        after = http("GET", path, token=self.owner.token)
        self.assertStatus(after, 200)
        self.assertEqual(after.json["name"], "Owned")

    def test_foreign_membership_changes_read_as_not_found(self):
        their_track = new_track(self.other.token)
        self.assertNotFound(http("PUT", member_path(self.playlist, their_track["id"]), token=self.other.token))
        self.assertNotFound(http("DELETE", member_path(self.playlist, their_track["id"]), token=self.other.token))

    def test_foreign_track_cannot_join_my_playlist(self):
        their_track = new_track(self.other.token)
        self.assertNotFound(http("PUT", member_path(self.playlist, their_track["id"]), token=self.owner.token))
        self.assertEqual(http("GET", f"{PLAYLISTS}/{self.playlist['id']}", token=self.owner.token).json["trackCount"], 0)

    def test_lists_only_show_my_resources(self):
        other_tracks = http("GET", f"{TRACKS}?size=100", token=self.other.token).json["content"]
        other_playlists = http("GET", f"{PLAYLISTS}?size=100", token=self.other.token).json["content"]
        self.assertNotIn(self.track["id"], [item["id"] for item in other_tracks])
        self.assertNotIn(self.playlist["id"], [item["id"] for item in other_playlists])

    def test_foreign_and_unknown_ids_are_indistinguishable(self):
        foreign = http("GET", f"{TRACKS}/{self.track['id']}", token=self.other.token).json
        unknown = http("GET", f"{TRACKS}/{uuid.uuid4()}", token=self.other.token).json
        foreign.pop("instance"), unknown.pop("instance")
        self.assertEqual(foreign, unknown)


class Tracks(ApiCase):
    def setUp(self):
        self.token = alice().token

    def test_create_read_update_delete(self):
        body = {"title": "Song", "artist": "Band", "album": "LP", "durationSeconds": 215, "genre": "Rock"}
        created = http("POST", TRACKS, body, self.token)
        self.assertStatus(created, 201)
        track = created.json
        self.assertEqual(set(track), TRACK_KEYS)
        self.assertRegex(track["id"], UUID_RE)
        self.assertEqual(track["version"], 0)
        for key, value in body.items():
            self.assertEqual(track[key], value)
        path = f"{TRACKS}/{track['id']}"
        self.assertEqual(created.header("Location"), path)
        self.assertEqual(http("GET", path, token=self.token).json, track)

        updated = http("PUT", path, {"title": "New", "artist": "Band", "version": 0}, self.token)
        self.assertStatus(updated, 200)
        self.assertEqual(updated.json["title"], "New")
        self.assertEqual(updated.json["album"], None, "PUT replaces, so an omitted field is cleared")
        self.assertEqual(updated.json["version"], 1)
        self.assertEqual(updated.json["createdAt"], track["createdAt"])
        self.assertGreaterEqual(instant(updated.json["updatedAt"]), instant(track["updatedAt"]))

        deleted = http("DELETE", path, token=self.token)
        self.assertStatus(deleted, 204)
        self.assertEqual(deleted.text, "")
        self.assertProblem(http("GET", path, token=self.token), 404, "not_found")

    def test_optional_fields_default_to_null(self):
        track = new_track(self.token)
        for key in ("album", "durationSeconds", "genre"):
            self.assertIsNone(track[key], key)

    def test_stale_version_is_refused(self):
        track = new_track(self.token)
        path = f"{TRACKS}/{track['id']}"
        self.assertStatus(http("PUT", path, {"title": "One", "artist": "a", "version": 0}, self.token), 200)
        stale = http("PUT", path, {"title": "Two", "artist": "a", "version": 0}, self.token)
        self.assertProblem(stale, 409, "stale_version")
        self.assertEqual(http("GET", path, token=self.token).json["title"], "One")

    def test_put_requires_a_version(self):
        track = new_track(self.token)
        reply = http("PUT", f"{TRACKS}/{track['id']}", {"title": "x", "artist": "y"}, self.token)
        self.assertInvalid(reply, "version")

    def test_validation_limits(self):
        for field, value in (
            ("title", ""), ("title", "   "), ("title", None), ("title", "x" * 201),
            ("artist", ""), ("artist", None), ("artist", "x" * 151),
            ("album", "x" * 151), ("genre", "x" * 51),
            ("durationSeconds", 0), ("durationSeconds", -1), ("durationSeconds", 86401),
        ):
            with self.subTest(field=field, value=str(value)[:8]):
                body = {"title": "t", "artist": "a"}
                body[field] = value
                self.assertInvalid(http("POST", TRACKS, body, self.token), field)

    def test_boundary_values_are_accepted(self):
        new_track(self.token, title="x" * 200, artist="x" * 150, album="x" * 150, genre="x" * 50, durationSeconds=86400)
        new_track(self.token, title="x", artist="x", album="", genre="", durationSeconds=1)

    def test_wrongly_typed_numbers_are_a_400(self):
        for value in ("abc", 99999999999999999999):
            with self.subTest(value=value):
                reply = http("POST", TRACKS, {"title": "t", "artist": "a", "durationSeconds": value}, self.token)
                self.assertStatus(reply, 400)
                self.assertIn(reply.json["code"], ("validation_failed", "bad_request"))

    def test_fractional_numbers_are_refused_not_truncated(self):
        fractional_duration = {"title": "t", "artist": "a", "durationSeconds": 1.5}
        self.assertProblem(http("POST", TRACKS, fractional_duration, self.token), 400, "bad_request")
        track_path = f"{TRACKS}/{new_track(self.token)['id']}"
        fractional_version = {"title": "t", "artist": "a", "version": 0.5}
        self.assertProblem(http("PUT", track_path, fractional_version, self.token), 400, "bad_request")
        playlist_path = f"{PLAYLISTS}/{new_playlist(self.token)['id']}"
        self.assertProblem(http("PUT", playlist_path, {"name": "n", "version": 0.5}, self.token), 400, "bad_request")

    def test_client_cannot_set_server_fields(self):
        chosen = str(uuid.uuid4())
        track = new_track(self.token, id=chosen, version=99, createdAt="2000-01-01T00:00:00Z",
                          ownerId=bob().id, owner={"id": bob().id})
        self.assertNotEqual(track["id"], chosen)
        self.assertEqual(track["version"], 0)
        self.assertNotEqual(track["createdAt"], "2000-01-01T00:00:00Z")
        self.assertStatus(http("GET", f"{TRACKS}/{track['id']}", token=self.token), 200)

    def test_post_is_not_idempotent(self):
        self.assertNotEqual(new_track(self.token)["id"], new_track(self.token)["id"])

    def test_hostile_strings_are_stored_as_plain_data(self):
        title = "'; DROP TABLE tracks;-- <script>alert(1)</script> {{7*7}} ${7*7}"
        track = new_track(self.token, title=title)
        self.assertEqual(http("GET", f"{TRACKS}/{track['id']}", token=self.token).json["title"], title)

    def test_undecodable_text_is_a_bad_request(self):
        for label, text in (("NUL", "a\x00b"), ("lone surrogate", "a\ud83db")):
            with self.subTest(label):
                credentials = {"email": f"{text}@example.com", "password": "x" * 12}
                bad_password = {"email": alice().email, "password": f"{text}xxxxxxxxxxxx"}
                for path, body, token in (
                    (TRACKS, {"title": text, "artist": "a"}, self.token),
                    (PLAYLISTS, {"name": text}, self.token),
                    (LOGIN, credentials, None),
                    (LOGIN, bad_password, None),
                    (REGISTER, credentials, None),
                ):
                    self.assertProblem(http("POST", path, body, token), 400, "bad_request")


class Playlists(ApiCase):
    def setUp(self):
        self.token = alice().token

    def test_create_read_update_delete(self):
        created = http("POST", PLAYLISTS, {"name": "Mix", "description": "Road trip"}, self.token)
        self.assertStatus(created, 201)
        playlist = created.json
        self.assertEqual(set(playlist), PLAYLIST_KEYS)
        self.assertEqual((playlist["trackCount"], playlist["version"]), (0, 0))
        path = f"{PLAYLISTS}/{playlist['id']}"
        self.assertEqual(created.header("Location"), path)
        updated = http("PUT", path, {"name": "New", "version": 0}, self.token)
        self.assertStatus(updated, 200)
        self.assertEqual((updated.json["name"], updated.json["description"], updated.json["version"]), ("New", None, 1))
        self.assertStatus(http("DELETE", path, token=self.token), 204)
        self.assertProblem(http("GET", path, token=self.token), 404, "not_found")

    def test_stale_version_is_refused(self):
        path = f"{PLAYLISTS}/{new_playlist(self.token)['id']}"
        self.assertStatus(http("PUT", path, {"name": "One", "version": 0}, self.token), 200)
        self.assertProblem(http("PUT", path, {"name": "Two", "version": 0}, self.token), 409, "stale_version")

    def test_put_requires_a_version(self):
        path = f"{PLAYLISTS}/{new_playlist(self.token)['id']}"
        self.assertInvalid(http("PUT", path, {"name": "x"}, self.token), "version")

    def test_validation_limits(self):
        for field, value in (("name", ""), ("name", "  "), ("name", None), ("name", "x" * 151), ("description", "x" * 501)):
            with self.subTest(field=field, value=str(value)[:8]):
                body = {"name": "n"}
                body[field] = value
                self.assertInvalid(http("POST", PLAYLISTS, body, self.token), field)
        new_playlist(self.token, name="x" * 150, description="x" * 500)

    def test_tracks_stay_in_the_order_added(self):
        playlist = new_playlist(self.token)
        first, second, third = (new_track(self.token)["id"] for _ in range(3))
        for track_id in (second, first, third, first):
            self.assertStatus(http("PUT", member_path(playlist, track_id), token=self.token), 204)
        listed = http("GET", f"{PLAYLISTS}/{playlist['id']}/tracks", token=self.token)
        self.assertEqual([item["id"] for item in listed.json["content"]], [second, first, third])
        self.assertEqual(listed.json["page"]["totalElements"], 3)
        page = http("GET", f"{PLAYLISTS}/{playlist['id']}/tracks?page=1&size=2", token=self.token).json
        self.assertEqual([item["id"] for item in page["content"]], [third])

    def test_membership_changes_count_but_not_version(self):
        playlist = new_playlist(self.token)
        track_id = new_track(self.token)["id"]
        path = f"{PLAYLISTS}/{playlist['id']}"
        for _ in range(2):
            added = http("PUT", member_path(playlist, track_id), token=self.token)
            self.assertStatus(added, 204)
            self.assertEqual(added.text, "")
        now = http("GET", path, token=self.token).json
        self.assertEqual(now["trackCount"], 1)
        self.assertEqual((now["version"], now["updatedAt"]), (playlist["version"], playlist["updatedAt"]))
        for _ in range(2):
            self.assertStatus(http("DELETE", member_path(playlist, track_id), token=self.token), 204)
        now = http("GET", path, token=self.token).json
        self.assertEqual(now["trackCount"], 0)
        self.assertEqual((now["version"], now["updatedAt"]), (playlist["version"], playlist["updatedAt"]))

    def test_membership_edge_cases(self):
        playlist = new_playlist(self.token)
        unknown = str(uuid.uuid4())
        self.assertStatus(http("DELETE", member_path(playlist, unknown), token=self.token), 204)
        self.assertProblem(http("PUT", member_path(playlist, unknown), token=self.token), 404, "not_found")
        missing = {"id": str(uuid.uuid4())}
        track_id = new_track(self.token)["id"]
        self.assertProblem(http("PUT", member_path(missing, track_id), token=self.token), 404, "not_found")
        self.assertProblem(http("DELETE", member_path(missing, track_id), token=self.token), 404, "not_found")

    def test_track_listing_refuses_a_sort(self):
        playlist = new_playlist(self.token)
        reply = http("GET", f"{PLAYLISTS}/{playlist['id']}/tracks?sort=title,asc", token=self.token)
        self.assertProblem(reply, 400, "bad_request")

    def test_track_in_a_playlist_cannot_be_deleted(self):
        playlist = new_playlist(self.token)
        track_id = new_track(self.token)["id"]
        self.assertStatus(http("PUT", member_path(playlist, track_id), token=self.token), 204)
        self.assertProblem(http("DELETE", f"{TRACKS}/{track_id}", token=self.token), 409, "track_in_use")
        self.assertStatus(http("DELETE", member_path(playlist, track_id), token=self.token), 204)
        self.assertStatus(http("DELETE", f"{TRACKS}/{track_id}", token=self.token), 204)

    def test_playlist_with_tracks_cannot_be_deleted(self):
        playlist = new_playlist(self.token)
        track_id = new_track(self.token)["id"]
        path = f"{PLAYLISTS}/{playlist['id']}"
        self.assertStatus(http("PUT", member_path(playlist, track_id), token=self.token), 204)
        self.assertProblem(http("DELETE", path, token=self.token), 409, "playlist_not_empty")
        self.assertStatus(http("DELETE", member_path(playlist, track_id), token=self.token), 204)
        self.assertStatus(http("DELETE", path, token=self.token), 204)


class Pagination(ApiCase):
    @classmethod
    def setUpClass(cls):
        cls.token = User().token
        for title in ("Bravo", "Alpha", "Charlie"):
            new_track(cls.token, title=title)

    def titles(self, query):
        reply = http("GET", f"{TRACKS}?{query}", token=self.token)
        self.assertStatus(reply, 200)
        return [item["title"] for item in reply.json["content"]]

    def test_page_shape_and_defaults(self):
        body = http("GET", TRACKS, token=self.token).json
        self.assertEqual(set(body), {"content", "page"})
        self.assertEqual(body["page"], {"size": 20, "number": 0, "totalElements": 3, "totalPages": 1})

    def test_default_sort_is_newest_first(self):
        self.assertEqual(self.titles(""), ["Charlie", "Alpha", "Bravo"])

    def test_sort_and_page_through(self):
        self.assertEqual(self.titles("sort=title,asc&size=2"), ["Alpha", "Bravo"])
        self.assertEqual(self.titles("sort=title,asc&size=2&page=1"), ["Charlie"])
        self.assertEqual(self.titles("sort=title,desc&size=1"), ["Charlie"])

    def test_every_documented_sort_key_works(self):
        for path, keys in (
            (TRACKS, ("title", "artist", "album", "durationSeconds", "genre", "createdAt", "updatedAt")),
            (PLAYLISTS, ("name", "createdAt", "updatedAt")),
        ):
            for key in keys:
                with self.subTest(path=path, key=key):
                    self.assertStatus(http("GET", f"{path}?sort={key},asc", token=self.token), 200)

    def test_oversized_page_is_capped(self):
        for path in (TRACKS, PLAYLISTS):
            with self.subTest(path=path):
                body = http("GET", f"{path}?size=100000", token=self.token).json
                self.assertEqual(body["page"]["size"], 100)

    def test_unknown_or_internal_sort_keys_are_refused(self):
        for key in ("nope", "owner", "owner.passwordHash", "passwordHash", "title;drop%20table%20tracks", "id"):
            with self.subTest(key=key):
                reply = http("GET", f"{TRACKS}?sort={key},asc", token=self.token)
                self.assertProblem(reply, 400, "bad_request")

    def test_out_of_range_paging_falls_back_to_defaults(self):
        for query, number, size in (("page=-1", 0, 20), ("size=0", 0, 20), ("size=abc", 0, 20)):
            with self.subTest(query=query):
                reply = http("GET", f"{TRACKS}?{query}", token=self.token)
                self.assertStatus(reply, 200)
                self.assertEqual((reply.json["page"]["number"], reply.json["page"]["size"]), (number, size))

    def test_page_offset_beyond_a_signed_int_is_refused(self):
        for query in ("page=107374183&size=20", "page=2147483647&size=100"):
            with self.subTest(query=query):
                self.assertProblem(http("GET", f"{TRACKS}?{query}", token=self.token), 400, "bad_request")
        last_valid = http("GET", f"{TRACKS}?page=107374182&size=20", token=self.token)
        self.assertStatus(last_valid, 200)
        self.assertEqual(last_valid.json["content"], [])

    def test_other_strange_paging_values_never_cause_a_server_error(self):
        for query in ("size=-5", "page=abc", "page=99999999999"):
            with self.subTest(query=query):
                self.assertNoServerError(http("GET", f"{TRACKS}?{query}", token=self.token))


class Errors(ApiCase):
    def setUp(self):
        self.token = alice().token

    def test_malformed_json(self):
        headers = {"Content-Type": "application/json"}
        self.assertProblem(http("POST", TRACKS, raw="{not json", token=self.token, headers=headers), 400, "bad_request")

    def test_missing_body(self):
        headers = {"Content-Type": "application/json"}
        self.assertProblem(http("POST", TRACKS, token=self.token, headers=headers), 400, "bad_request")

    def test_bad_uuid_in_the_path(self):
        for path in (f"{TRACKS}/not-a-uuid", f"{PLAYLISTS}/not-a-uuid", f"{TRACKS}/1%27%20OR%201%3D1"):
            with self.subTest(path=path):
                self.assertProblem(http("GET", path, token=self.token), 400, "bad_request")

    def test_unsupported_media_type(self):
        reply = http("POST", TRACKS, raw="title=x", token=self.token, headers={"Content-Type": "text/plain"})
        self.assertProblem(reply, 415, "unsupported_media_type")

    def test_method_not_allowed(self):
        self.assertProblem(http("PATCH", TRACKS, {"title": "x"}, self.token), 405, "method_not_allowed")

    def test_unknown_route(self):
        self.assertProblem(http("GET", "/api/v1/unknown", token=self.token), 404, "not_found")

    def test_problem_type_survives_accept_json(self):
        accept = {"Accept": "application/json"}
        self.assertProblem(http("GET", f"{TRACKS}/{uuid.uuid4()}", token=self.token, headers=accept), 404, "not_found")
        self.assertInvalid(http("POST", TRACKS, {"title": ""}, self.token, headers=accept), "title")
        self.assertProblem(http("GET", TRACKS, headers=accept), 401, "unauthorized")
        wrong = http("POST", LOGIN, {"email": alice().email, "password": "wrong"}, headers=accept)
        self.assertProblem(wrong, 401, "invalid_credentials")


class Concurrency(ApiCase):
    def setUp(self):
        self.token = alice().token

    def test_racing_updates_have_one_winner(self):
        track = new_track(self.token)
        path = f"{TRACKS}/{track['id']}"
        replies = race([
            (lambda n=n: http("PUT", path, {"title": f"Writer {n}", "artist": "a", "version": 0}, self.token))
            for n in range(RACERS)
        ])
        winners = [reply for reply in replies if reply.status == 200]
        self.assertEqual(len(winners), 1, [str(reply) for reply in replies])
        for reply in replies:
            if reply.status != 200:
                self.assertProblem(reply, 409, "stale_version")
        final = http("GET", path, token=self.token).json
        self.assertEqual(final["version"], 1)
        self.assertEqual(final["title"], winners[0].json["title"])

    def test_racing_membership_changes_are_safe(self):
        playlist = new_playlist(self.token)
        track_id = new_track(self.token)["id"]
        path = member_path(playlist, track_id)
        for method, count in (("PUT", 1), ("DELETE", 0)):
            with self.subTest(method=method):
                replies = race([lambda method=method: http(method, path, token=self.token)] * RACERS)
                self.assertEqual({reply.status for reply in replies}, {204}, [str(reply) for reply in replies])
                now = http("GET", f"{PLAYLISTS}/{playlist['id']}", token=self.token).json
                self.assertEqual(now["trackCount"], count)


if __name__ == "__main__":
    print(f"Target: {BASE.scheme}://{BASE.netloc}{BASE.path}", file=sys.stderr)
    unittest.main()
