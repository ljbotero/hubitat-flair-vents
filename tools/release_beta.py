#!/usr/bin/env python3
"""Prepare and verify a Hubitat Package Manager beta release."""
import argparse
from datetime import date
import json
import os
from pathlib import Path
import re
import shutil
# Calls below run fixed commands with validated arguments and no shell.
import subprocess  # nosec B404
import sys
from zipfile import ZipFile

from build_bundle import ENTRIES, build_manifest_text

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "packageManifest.json"
APP = ROOT / next(src for _, kind, src in ENTRIES if kind == "app")
DRIVERS = tuple(ROOT / src for _, kind, src in ENTRIES if kind == "driver")
VERSION = re.compile(r"([0-9]+)\.([0-9]{3,})")
BUNDLE_URL = "https://raw.githubusercontent.com/ljbotero/hubitat-flair-vents/main/bundles/"


def next_version(version):
    match = VERSION.fullmatch(version)
    if not match:
        raise ValueError(f"Expected a beta version like 0.241, got {version!r}")
    major, patch = match.groups()
    return f"{major}.{int(patch) + 1:03d}"


def read_changelog(version):
    changelog = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    heading = re.compile(
        rf"^## \[{re.escape(version)}\] - (\d{{4}}-\d{{2}}-\d{{2}}) "
        r"\(Beta / Early Release channel\)[ \t]*$",
        re.MULTILINE,
    )
    matches = list(heading.finditer(changelog))
    if len(matches) != 1:
        raise ValueError(
            f"Add exactly one '## [{version}] - YYYY-MM-DD (Beta / Early Release channel)' "
            "entry to CHANGELOG.md before publishing this beta."
        )
    match = matches[0]
    section = re.split(r"^## ", changelog[match.end():], maxsplit=1, flags=re.MULTILINE)[0].strip()
    if not section:
        raise ValueError(f"CHANGELOG.md entry for {version} is empty")
    return date.fromisoformat(match[1]).isoformat(), section


def version_constant(text, name):
    pattern = rf"^(@Field static final String {name} = ')([0-9.]+)('$)"
    matches = list(re.finditer(pattern, text, re.MULTILINE))
    if len(matches) != 1:
        raise ValueError(f"Expected exactly one {name} version constant")
    return matches[0]


def check_constants(manifest):
    version = manifest["betaVersion"]
    app = APP.read_text(encoding="utf-8")
    for name, expected in (
        ("STABLE_VERSION", manifest["version"]),
        ("BETA_VERSION", version),
        ("APP_VERSION", version),
    ):
        if version_constant(app, name)[2] != expected:
            raise ValueError(f"App {name} must match {expected}")
    for driver in DRIVERS:
        if version_constant(driver.read_text(encoding="utf-8"), "VERSION")[2] != version:
            raise ValueError(f"{driver.name} VERSION must match {version}")


def bundle_name(version):
    return f"flair-vents.v{version}.zip"


def verify_bundle(version, archive):
    expected = {
        name: (ROOT / source).read_text(encoding="utf-8").encode("utf-8")
        for name, _, source in ENTRIES
    }
    for name in ("install.txt", "update.txt"):
        expected[name] = build_manifest_text(version).encode("utf-8")
    with ZipFile(archive) as bundle:
        if sorted(bundle.namelist()) != sorted(expected):
            raise ValueError(f"{archive.name} contains unexpected, missing, or duplicate entries")
        for name, content in expected.items():
            if bundle.read(name) != content:
                raise ValueError(f"{archive.name} entry {name} differs from the release sources")


def check_manifest(manifest):
    version = manifest["betaVersion"]
    if not VERSION.fullmatch(version):
        raise ValueError(f"Invalid beta version {version!r}")
    bundle, = manifest["bundles"]
    if bundle["betaVersion"] != version:
        raise ValueError("HPM package and bundle beta versions differ")
    expected = BUNDLE_URL + bundle_name(version)
    if bundle["betaLocation"] != expected:
        raise ValueError(f"HPM beta bundle URL must be {expected}")
    if not manifest["betaReleaseNotes"].startswith(f"{version} (beta): "):
        raise ValueError(f"HPM beta release notes must start with '{version} (beta): '")


def set_constants(path, names, version):
    old = path.read_text(encoding="utf-8")
    new = old
    for name in names:
        match = version_constant(new, name)
        new = new[:match.start(2)] + version + new[match.end(2):]
    path.write_text(new, encoding="utf-8")


def hpm_notes(version, section):
    first_paragraph = section.split("\n\n", maxsplit=1)[0]
    summary = " ".join(line.lstrip("> ").strip() for line in first_paragraph.splitlines())
    return f"{version} (beta): {summary}"


def prepare(base, notes_file):
    if not re.fullmatch(r"[0-9a-f]{40}", base):
        raise ValueError(f"Invalid base commit {base!r}")
    git = shutil.which("git")
    if not git:
        raise ValueError("Git is required to identify the previous beta version")
    # A validated full commit hash makes this a fixed git show request.
    base_data = subprocess.check_output(  # nosec B603
        [git, "show", f"{base}:packageManifest.json"], cwd=ROOT,
    )
    base_manifest = json.loads(base_data)
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    previous = base_manifest["betaVersion"]
    current = manifest["betaVersion"]
    version = next_version(previous)
    if current not in (previous, version):
        raise ValueError(f"Expected beta {previous} or {version} for this update, found {current}")
    published_on, section = read_changelog(version)
    check_manifest(base_manifest)
    previous_archive = Path("bundles") / bundle_name(previous)
    published_bundle = subprocess.check_output(  # nosec B603
        [git, "show", f"{base}:{previous_archive.as_posix()}"], cwd=ROOT,
    )
    if (ROOT / previous_archive).read_bytes() != published_bundle:
        raise ValueError(f"Refusing to change published beta bundle {previous_archive.name}")

    archive = ROOT / "bundles" / bundle_name(version)
    needs_commit = current == previous
    if needs_commit:
        check_manifest(manifest)
        if archive.exists():
            raise ValueError(f"Refusing to overwrite existing {archive.name}")
        set_constants(APP, ("BETA_VERSION", "APP_VERSION"), version)
        for path in DRIVERS:
            set_constants(path, ("VERSION",), version)
        manifest.update(
            betaVersion=version, dateReleased=published_on,
            betaReleaseNotes=hpm_notes(version, section),
        )
        bundle, = manifest["bundles"]
        bundle["betaVersion"] = version
        bundle["betaLocation"] = BUNDLE_URL + archive.name
        MANIFEST.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        # The local builder takes the numeric version validated above.
        subprocess.run(  # nosec B603
            [sys.executable, "-X", "utf8", "tools/build_bundle.py", "--version", version],
            cwd=ROOT,
            check=True,
        )
    check_manifest(manifest)
    if manifest.get("dateReleased") != published_on:
        raise ValueError("HPM release date must match the beta changelog")
    check_constants(manifest)
    verify_bundle(version, archive)
    notes_file.write_text(section + "\n", encoding="utf-8")
    result = (
        f"version={version}\n"
        f"bundle={archive.relative_to(ROOT).as_posix()}\n"
        f"needs_commit={str(needs_commit).lower()}\n"
    )
    if output := os.environ.get("GITHUB_OUTPUT"):
        with open(output, "a", encoding="utf-8") as stream:
            stream.write(result)
    print(result, end="")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    preparation = commands.add_parser("prepare", help="build or verify the next beta bundle")
    preparation.add_argument("--base", required=True)
    preparation.add_argument("--notes-file", type=Path, required=True)
    verify = commands.add_parser("verify-bundle", help="compare an archive against the release source")
    verify.add_argument("--version", required=True)
    verify.add_argument("archive", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "prepare":
            prepare(args.base, args.notes_file)
        else:
            verify_bundle(args.version, args.archive)
    except (KeyError, OSError, ValueError) as error:
        raise SystemExit(f"Beta release validation failed: {error}") from error


if __name__ == "__main__":
    main()
