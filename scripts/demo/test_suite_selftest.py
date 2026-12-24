#!/usr/bin/env python3
"""Tests the acceptance suite and demo against contract_stub.py, never the application.

    python3 scripts/demo/test_suite_selftest.py

The faithful stub must pass, and each mutant must fail the test named for it. So every
security expectation is shown to be able to fail. Standard library only.
"""
import os
import re
import secrets
import subprocess
import sys
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
STUB = HERE / "contract_stub.py"
SUITE = HERE / "acceptance.py"
DEMO = HERE / "demo.sh"

# mutant in contract_stub.py -> the acceptance test that has to catch it
MUTANTS = {
    "accept_json_downgrades_errors": "test_problem_type_survives_accept_json",
    "actuator_discovery_on": "test_other_actuator_endpoints_are_hidden",
    "actuator_env_public": "test_other_actuator_endpoints_are_hidden",
    "alg_none_accepted": "test_malformed_and_forged_tokens_are_rejected",
    "basic_auth_accepted": "test_other_authorization_schemes_are_rejected",
    "client_sets_version": "test_client_cannot_set_server_fields",
    "email_case_sensitive": "test_email_is_lower_cased_and_unique_ignoring_case",
    "errors_not_problem_json": "test_token_is_required",
    "expired_accepted": "test_correctly_signed_tokens_are_validated",
    "foreign_answers_403": "test_foreign_track_reads_as_not_found",
    "foreign_detail_differs": "test_foreign_and_unknown_ids_are_indistinguishable",
    "foreign_read_allowed": "test_foreign_playlist_reads_as_not_found",
    "foreign_track_joins": "test_foreign_track_cannot_join_my_playlist",
    "foreign_write_allowed": "test_foreign_track_cannot_be_changed_or_deleted",
    "hash_in_conflict": "test_email_is_lower_cased_and_unique_ignoring_case",
    "hash_leaked": "test_register_returns_only_public_fields",
    "fractional_numbers_truncated": "test_fractional_numbers_are_refused_not_truncated",
    "health_component_public": "test_health_components_are_not_readable",
    "health_details": "test_health_is_public_and_reveals_only_status",
    "hs512_accepted": "test_correctly_signed_tokens_are_validated",
    "issuer_ignored": "test_correctly_signed_tokens_are_validated",
    "lists_not_scoped": "test_lists_only_show_my_resources",
    "login_cacheable": "test_login_returns_a_bearer_token_that_is_not_cached",
    "login_case_sensitive": "test_login_accepts_any_email_case",
    "login_enumerates_users": "test_unknown_email_and_wrong_password_are_indistinguishable",
    "login_truncates_password": "test_password_beyond_the_limit_does_not_log_in",
    "membership_bumps_version": "test_membership_changes_count_but_not_version",
    "membership_delete_not_idempotent": "test_membership_edge_cases",
    "membership_duplicates": "test_tracks_stay_in_the_order_added",
    "membership_race_conflict": "test_racing_membership_changes_are_safe",
    "nosniff_missing": "test_token_is_required",
    "nul_causes_500": "test_undecodable_text_is_a_bad_request",
    "page_offset_unbounded": "test_page_offset_beyond_a_signed_int_is_refused",
    "page_size_uncapped": "test_oversized_page_is_capped",
    "password_echoed": "test_invalid_registrations_are_rejected",
    "password_limit_in_chars": "test_invalid_registrations_are_rejected",
    "playlist_delete_unguarded": "test_playlist_with_tracks_cannot_be_deleted",
    "playlist_tracks_sort_accepted": "test_track_listing_refuses_a_sort",
    "public_paths_check_token": "test_public_paths_ignore_the_authorization_header",
    "query_token_accepted": "test_token_in_the_query_string_is_ignored",
    "register_race_duplicates": "test_register_race_creates_one_user",
    "signature_not_checked": "test_malformed_and_forged_tokens_are_rejected",
    "stack_trace_leaked": "test_malformed_json",
    "stale_version_ignored": "test_stale_version_is_refused",
    "swagger_config_protected": "test_swagger_ui_loads_without_a_token",
    "token_carries_email": "test_token_claims_match_the_contract",
    "track_delete_unguarded": "test_track_in_a_playlist_cannot_be_deleted",
    "unknown_sort_accepted": "test_unknown_or_internal_sort_keys_are_refused",
    "update_race_lost": "test_racing_updates_have_one_winner",
    "www_authenticate_missing": "test_token_is_required",
}


class Stub:
    """Runs contract_stub.py on a free port for the length of a `with` block."""

    def __init__(self, mutant=""):
        self.env = dict(os.environ, APP_JWT_SECRET=secrets.token_urlsafe(48), STUB_MUTANT=mutant)

    def __enter__(self):
        self.process = subprocess.Popen([sys.executable, str(STUB)], env=self.env, stdout=subprocess.PIPE, text=True)
        self.env["BASE_URL"] = "http://127.0.0.1:" + self.process.stdout.readline().strip().split("=")[1]
        return self

    def __exit__(self, *_exc):
        self.process.kill()
        self.process.wait()
        self.process.stdout.close()

    def run(self, *command):
        return subprocess.run(command, env=self.env, capture_output=True, text=True, timeout=180)

    def suite(self, *arguments):
        return self.run(sys.executable, str(SUITE), *arguments)


def mutant_outcome(item):
    mutant, test_name = item
    with Stub(mutant) as stub:
        return mutant, test_name, stub.suite("-k", test_name)


class SuiteAgainstStub(unittest.TestCase):
    maxDiff = None

    def test_faithful_stub_passes_with_nothing_skipped(self):
        with Stub() as stub:
            result = stub.suite()
        self.assertEqual(result.returncode, 0, result.stderr[-3000:])
        self.assertNotIn("skipped", result.stderr)

    def test_forged_token_checks_skip_visibly_without_a_secret(self):
        with Stub() as stub:
            stub.env.pop("APP_JWT_SECRET")
            result = stub.suite("-k", "test_correctly_signed_tokens_are_validated")
        self.assertEqual(result.returncode, 0, result.stderr[-1000:])
        self.assertIn("skipped=1", result.stderr)

    def test_every_mutant_is_caught_by_its_named_test(self):
        with ThreadPoolExecutor(6) as pool:
            outcomes = list(pool.map(mutant_outcome, MUTANTS.items()))
        for mutant, test_name, result in outcomes:
            with self.subTest(mutant=mutant):
                self.assertIn("Ran ", result.stderr, f"{test_name} did not run: {result.stderr[-500:]}")
                self.assertNotIn("Ran 0 tests", result.stderr, f"{test_name} does not exist")
                self.assertNotEqual(result.returncode, 0, f"{test_name} missed {mutant}")

    def test_mutant_table_matches_the_stub(self):
        in_stub = set(re.findall(r'MUTANT [!=]= "(\w+)"', STUB.read_text()))
        self.assertEqual(in_stub, set(MUTANTS))

    def test_output_never_contains_a_jwt(self):
        with Stub("foreign_answers_403") as stub:
            result = stub.suite()
        self.assertNotEqual(result.returncode, 0)
        self.assertNotRegex(result.stderr + result.stdout, r"eyJ[\w-]+\.[\w-]+\.")


@unittest.skipUnless(DEMO.exists(), "demo.sh not written yet")
class DemoAgainstStub(unittest.TestCase):
    def test_demo_succeeds_and_prints_no_credentials(self):
        with Stub() as stub:
            result = stub.run("bash", str(DEMO))
        self.assertEqual(result.returncode, 0, result.stdout[-2000:] + result.stderr[-1000:])
        output = result.stdout + result.stderr
        self.assertIn("Demo finished", output)
        self.assertNotRegex(output, r"eyJ[\w-]+\.[\w-]+\.")
        self.assertNotIn('"password"', output)
        self.assertNotIn(stub.env["APP_JWT_SECRET"], output)

    def test_demo_is_repeatable_on_the_same_database(self):
        with Stub() as stub:
            for _ in range(2):
                result = stub.run("bash", str(DEMO))
                self.assertEqual(result.returncode, 0, result.stdout[-2000:])

    def test_demo_stops_when_the_api_misbehaves(self):
        for mutant in ("stale_version_ignored", "foreign_read_allowed"):
            with self.subTest(mutant=mutant), Stub(mutant) as stub:
                result = stub.run("bash", str(DEMO))
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn("Demo finished", result.stdout)


class Guides(unittest.TestCase):
    guides = sorted((ROOT / "docs" / "guides").glob("*.md"))

    def test_there_are_guides(self):
        self.assertTrue(self.guides)

    def test_relative_links_and_anchors_resolve(self):
        for guide in self.guides:
            for target, anchor in re.findall(r"\]\((?!https?://|mailto:)([^)#\s]*)#?([^)\s]*)\)", guide.read_text()):
                with self.subTest(guide=guide.name, target=target, anchor=anchor):
                    linked = guide.parent / target if target else guide
                    self.assertTrue(linked.exists(), f"{guide.name} links to missing {target}")
                    if anchor:
                        headings = re.findall(r"^#+ (.+)$", linked.read_text(), re.M)
                        slugs = {re.sub(r"[^\w\- ]", "", h.lower()).replace(" ", "-") for h in headings}
                        self.assertIn(anchor, slugs)

    def test_named_acceptance_tests_exist(self):
        defined = set(re.findall(r"def (test_\w+)", SUITE.read_text()))
        for guide in self.guides:
            for name in re.findall(r"`(test_\w+)`", guide.read_text()):
                with self.subTest(guide=guide.name, name=name):
                    self.assertIn(name, defined)


if __name__ == "__main__":
    print("Testing the acceptance suite against contract_stub.py, NOT the application.", file=sys.stderr)
    unittest.main()
