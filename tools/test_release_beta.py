"""Exercise release tooling against a disposable repository."""
import json
import os
from pathlib import Path
import shutil
import subprocess  # nosec B404
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from build_bundle import ENTRIES
from release_beta import APP, BUNDLE_URL, ROOT, hpm_notes, set_constants, write_text_lf


class BetaReleaseTest(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.home = self.root / "repo"
        self.git = shutil.which("git")
        self.assertTrue(self.git, "Git is required for release fixture tests")
        for source in (
            "tools/build_bundle.py", "tools/release_beta.py",
            "tools/check_test_results.py", *(src for _, _, src in ENTRIES),
        ):
            target = self.home / source
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / source, target)
        self.app = self.home / APP.relative_to(ROOT)
        set_constants(self.app, ("STABLE_VERSION",), "0.235")
        set_constants(self.app, ("BETA_VERSION", "APP_VERSION"), "0.241")
        self.manifest = self.home / "packageManifest.json"
        self.manifest.write_text(json.dumps({
            "version": "0.235",
            "betaVersion": "0.241",
            "releaseNotes": "Stable notes",
            "betaReleaseNotes": "0.241 (beta): Earlier beta",
            "bundles": [{
                "version": "0.235",
                "betaVersion": "0.241",
                "location": BUNDLE_URL + "flair-vents.v0.235.zip",
                "betaLocation": BUNDLE_URL + "flair-vents.v0.241.zip",
            }],
        }), encoding="utf-8")
        self.changelog = self.home / "CHANGELOG.md"
        self.changelog.write_text("# Changelog\n", encoding="utf-8")
        self.notes = self.root / "notes.md"
        self.bundle = self.home / "bundles" / "flair-vents.v0.242.zip"
        self.published_bundle = self.bundle.with_name("flair-vents.v0.241.zip")
        self.run_cli(sys.executable, "-X", "utf8", "tools/build_bundle.py", "--version", "0.241")
        (self.home / "bundles" / "flair-vents.v0.240.zip").write_bytes(b"historical bundle")
        self.run_cli(self.git, "init", "-b", "main")
        self.run_cli(self.git, "add", ".")
        self.run_cli(
            self.git, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "commit", "-m", "Fixture baseline",
        )
        self.base = self.run_cli(self.git, "rev-parse", "HEAD").strip()

    def run_cli(self, *args, success=True):
        env = dict(os.environ, PYTHONDONTWRITEBYTECODE="1")
        env.pop("GITHUB_OUTPUT", None)
        result = subprocess.run(  # nosec B603
            args, cwd=self.home, env=env, capture_output=True, text=True, encoding="utf-8",
        )
        output = result.stdout + result.stderr
        self.assertEqual(result.returncode, 0 if success else 1, output)
        return output

    def prepare_candidate(self):
        section = "> Fix zone thermostat control.\n\n### Fixed\n\n- Per-zone airflow protection."
        set_constants(self.app, ("BETA_VERSION", "APP_VERSION"), "0.242")
        for _, kind, source in ENTRIES:
            if kind == "driver":
                set_constants(self.home / source, ("VERSION",), "0.242")
        manifest = json.loads(self.manifest.read_text(encoding="utf-8"))
        manifest.update(betaVersion="0.242", dateReleased="2026-11-29",
                        betaReleaseNotes=hpm_notes("0.242", section))
        manifest["bundles"][0].update(
            betaVersion="0.242", betaLocation=BUNDLE_URL + "flair-vents.v0.242.zip")
        write_text_lf(self.manifest, json.dumps(manifest, indent=2, ensure_ascii=False) + "\n")
        self.run_cli(sys.executable, "-X", "utf8", "tools/build_bundle.py", "--version", "0.242")
        self.run_cli(self.git, "add", "bundles/flair-vents.v0.242.zip")
        self.run_cli(
            self.git, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "commit", "-m", "Track beta archive",
        )

    def add_release_notes(self):
        self.changelog.write_text(
            "# Changelog\n\n## [0.242] - 2026-11-29 (Beta / Early Release channel)\n\n"
            "> Fix zone thermostat control.\n\n### Fixed\n\n- Per-zone airflow protection.\n",
            encoding="utf-8",
        )
        self.prepare_candidate()

    def prepare(self, *, success=True):
        return self.run_cli(
            sys.executable, "tools/release_beta.py", "prepare", "--base", self.base,
            "--notes-file", str(self.notes), success=success,
        )

    def test_prepared_candidate_keeps_stable_version_and_is_verified_without_mutation(self):
        self.add_release_notes()
        before = {p.relative_to(self.home): p.read_bytes() for p in self.home.rglob("*") if p.is_file()}
        self.assertIn("needs_commit=false", self.prepare())
        manifest = json.loads(self.manifest.read_text(encoding="utf-8"))
        self.assertEqual(manifest["betaVersion"], "0.242")
        self.assertEqual(manifest["version"], "0.235")
        self.assertEqual(manifest["releaseNotes"], "Stable notes")
        self.assertEqual(manifest["dateReleased"], "2026-11-29")
        self.assertIn("airflow protection", self.notes.read_text(encoding="utf-8"))
        original = self.bundle.read_bytes()
        self.assertIn("needs_commit=false", self.prepare())
        self.assertEqual(self.bundle.read_bytes(), original)
        self.assertFalse((self.bundle.parent / "flair-vents.v0.243.zip").exists())
        after = {p.relative_to(self.home): p.read_bytes() for p in self.home.rglob("*") if p.is_file()}
        self.assertEqual(after, before)

    def test_missing_changelog_fails_before_writing_release_files(self):
        self.prepare_candidate()
        before = {p.relative_to(self.home): p.read_bytes() for p in self.home.rglob("*") if p.is_file()}
        self.assertIn("Add exactly one", self.prepare(success=False))
        after = {p.relative_to(self.home): p.read_bytes() for p in self.home.rglob("*") if p.is_file()}
        self.assertEqual(after, before)

    def test_unprepared_beta_is_rejected_without_auto_bump(self):
        self.add_release_notes()
        manifest = json.loads(self.manifest.read_text(encoding="utf-8"))
        manifest["betaVersion"] = "0.241"
        self.manifest.write_text(json.dumps(manifest), encoding="utf-8")
        self.assertIn("PR must already carry exactly next beta 0.242", self.prepare(success=False))

    def test_stable_release_metadata_change_is_rejected(self):
        self.add_release_notes()
        manifest = json.loads(self.manifest.read_text(encoding="utf-8"))
        manifest["releaseNotes"] = "Changed stable release"
        self.manifest.write_text(json.dumps(manifest), encoding="utf-8")
        self.assertIn("Package identity/required field releaseNotes differs", self.prepare(success=False))

    def test_existing_bundle_replacement_is_rejected(self):
        self.add_release_notes()
        historical = self.home / "bundles" / "flair-vents.v0.240.zip"
        historical.write_bytes(b"tampered")
        self.assertIn("Base bundle must be preserved byte-for-byte", self.prepare(success=False))

    @unittest.skipUnless(os.name == "posix", "Git symlink mode regression requires POSIX")
    def test_candidate_bundle_symlink_is_rejected(self):
        self.add_release_notes()
        target = self.root / "candidate-target.zip"
        target.write_bytes(self.bundle.read_bytes())
        self.bundle.unlink()
        self.bundle.symlink_to(target)
        self.run_cli(self.git, "add", "bundles/flair-vents.v0.242.zip")
        self.run_cli(
            self.git, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "commit", "-m", "Track beta archive symlink",
        )
        self.assertIn("regular Git file (mode 100644)", self.prepare(success=False))

    @unittest.skipUnless(os.name == "posix", "Git symlink mode regression requires POSIX")
    def test_historical_bundle_symlink_replacement_is_rejected(self):
        self.add_release_notes()
        historical = self.home / "bundles" / "flair-vents.v0.240.zip"
        target = self.root / "historical-target.zip"
        target.write_bytes(historical.read_bytes())
        historical.unlink()
        historical.symlink_to(target)
        self.run_cli(self.git, "add", "bundles/flair-vents.v0.240.zip")
        self.run_cli(
            self.git, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "commit", "-m", "Replace historical archive with symlink",
        )
        self.assertIn("Base bundle must be preserved byte-for-byte", self.prepare(success=False))

    def test_unexpected_bundle_archive_is_rejected(self):
        self.add_release_notes()
        (self.home / "bundles" / "flair-vents.v0.999.zip").write_bytes(b"unexpected")
        self.assertIn("Only the new next-beta ZIP may be added", self.prepare(success=False))

    def test_release_outputs_use_lf_on_windows(self):
        path = self.root / "lf.txt"
        write_text_lf(path, "one\ntwo\n")
        self.assertEqual(path.read_bytes(), b"one\ntwo\n")

    def test_extra_archive_entry_is_rejected(self):
        self.add_release_notes()
        self.prepare()
        with ZipFile(self.bundle, "a") as archive:
            archive.writestr("unexpected.groovy", "unexpected")
        self.assertIn("Candidate bundle must match its Git tree blob", self.prepare(success=False))

    def test_archive_from_stale_sources_is_rejected(self):
        self.add_release_notes()
        self.prepare()
        with self.app.open("a", encoding="utf-8") as source:
            source.write("\n// Changed after packaging\n")
        self.assertIn("differs from the release sources", self.prepare(success=False))

    def test_current_hpm_beta_cannot_be_replaced_under_the_same_url(self):
        self.add_release_notes()
        candidate = self.bundle.read_bytes()
        self.published_bundle.write_bytes(b"replacement")
        self.assertIn("Refusing to change published beta bundle", self.prepare(success=False))
        self.assertEqual(self.bundle.read_bytes(), candidate)

    def test_prebuilt_manifest_date_must_match_changelog(self):
        self.add_release_notes()
        self.prepare()
        manifest = json.loads(self.manifest.read_text(encoding="utf-8"))
        manifest["dateReleased"] = "2026-11-28"
        self.manifest.write_text(json.dumps(manifest), encoding="utf-8")
        self.assertIn("HPM release date must match", self.prepare(success=False))

    def test_gradle_xml_controls_publishing_gate(self):
        command = [sys.executable, "tools/check_test_results.py"]
        self.assertIn("did not execute any tests", self.run_cli(*command, success=False))
        report = self.home / "build/test-results/test/TEST-Example.xml"
        report.parent.mkdir(parents=True)
        for failures, errors, skipped in ((0, 0, 0), (1, 0, 0), (0, 1, 0), (0, 0, 1)):
            with self.subTest(failures=failures, errors=errors, skipped=skipped):
                report.write_text(
                    f'<testsuite name="Example" tests="1" failures="{failures}" '
                    f'errors="{errors}" skipped="{skipped}"/>',
                    encoding="utf-8",
                )
                self.assertIn("1 tests", self.run_cli(*command, success=not (failures or errors or skipped)))


if __name__ == "__main__":
    unittest.main()
