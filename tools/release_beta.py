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


def write_text_lf(path, text):
    """Write UTF-8 text with stable LF newlines on every host platform."""
    with path.open("w", encoding="utf-8", newline="\n") as stream:
        stream.write(text)


def git_regular_blob(git, revision, relative_path):
    """Return a tracked regular file's blob bytes; reject symlinks and other modes."""
    entries = subprocess.check_output(  # nosec B603
        [git, "ls-tree", "-z", revision, "--", relative_path], cwd=ROOT,
    ).split(b"\0")
    matches = []
    for entry in entries:
        if not entry:
            continue
        metadata, path = entry.split(b"\t", 1)
        mode, object_type, object_id = metadata.decode("ascii").split()
        if path.decode("utf-8") == relative_path:
            matches.append((mode, object_type, object_id))
    if len(matches) != 1:
        raise ValueError(f"Bundle must be tracked in Git at {revision}: {relative_path}")
    mode, object_type, object_id = matches[0]
    if mode != "100644" or object_type != "blob":
        raise ValueError(f"Bundle must be a regular Git file (mode 100644): {relative_path}")
    return subprocess.check_output(  # nosec B603
        [git, "cat-file", "blob", object_id], cwd=ROOT,
    )


def check_base_integrity(git, base, base_manifest, manifest, next_beta):
    """Constrain beta metadata and bundle changes against the exact PR base."""
    base_bundle, = base_manifest["bundles"]
    bundle, = manifest["bundles"]
    mutable_top = {"betaVersion", "betaReleaseNotes", "dateReleased"}
    mutable_bundle = {"betaVersion", "betaLocation"}
    for field in (set(base_manifest) | set(manifest)) - {"bundles"}:
        if field not in mutable_top and manifest.get(field) != base_manifest.get(field):
            raise ValueError(f"Package identity/required field {field} differs from the base manifest")
    for field in set(base_bundle) | set(bundle):
        if field not in mutable_bundle and bundle.get(field) != base_bundle.get(field):
            raise ValueError(f"Bundle identity/required field {field} differs from the base manifest")
    if manifest.get("betaVersion") != next_beta or bundle.get("betaVersion") != next_beta:
        raise ValueError(f"PR must carry exactly the next beta version {next_beta}")
    expected_location = BUNDLE_URL + bundle_name(next_beta)
    if bundle.get("betaLocation") != expected_location:
        raise ValueError(f"HPM beta bundle URL must be {expected_location}")

    listing = subprocess.check_output(  # nosec B603
        [git, "ls-tree", "-r", "--name-only", base, "--", "bundles"], cwd=ROOT,
    ).decode("utf-8").splitlines()
    base_zips = [name for name in listing if name.lower().endswith(".zip")]
    allowed = f"bundles/{bundle_name(next_beta)}"
    if allowed in base_zips:
        raise ValueError(f"Next beta archive {allowed} already exists in the base tree")
    for name in base_zips:
        path = ROOT / name
        base_blob = git_regular_blob(git, base, name)
        if path.is_symlink() or not path.is_file() or path.read_bytes() != base_blob:
            raise ValueError(f"Base bundle must be preserved byte-for-byte: {name}")
    current_zips = [p.relative_to(ROOT).as_posix() for p in (ROOT / "bundles").glob("*.zip")]
    unexpected = sorted(set(current_zips) - set(base_zips) - {allowed})
    if unexpected:
        raise ValueError(f"Only the new next-beta ZIP may be added: {', '.join(unexpected)}")
    for name in current_zips:
        git_regular_blob(git, "HEAD", name)


def set_constants(path, names, version):
    old = path.read_text(encoding="utf-8")
    new = old
    for name in names:
        match = version_constant(new, name)
        new = new[:match.start(2)] + version + new[match.end(2):]
    write_text_lf(path, new)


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
    if current != version:
        raise ValueError(f"PR must already carry exactly next beta {version}; found {current}")
    published_on, section = read_changelog(version)
    check_manifest(base_manifest)
    previous_archive = Path("bundles") / bundle_name(previous)
    published_bundle = git_regular_blob(git, base, previous_archive.as_posix())
    if (ROOT / previous_archive).is_symlink() or (ROOT / previous_archive).read_bytes() != published_bundle:
        raise ValueError(f"Refusing to change published beta bundle {previous_archive.name}")

    archive = ROOT / "bundles" / bundle_name(version)
    check_manifest(manifest)
    check_base_integrity(git, base, base_manifest, manifest, version)
    if not archive.is_file():
        raise ValueError(f"PR must include the verified next-beta ZIP {archive.name}; automatic post-merge builds are disabled")
    candidate_blob = git_regular_blob(git, "HEAD", archive.relative_to(ROOT).as_posix())
    if archive.is_symlink() or archive.read_bytes() != candidate_blob:
        raise ValueError(f"Candidate bundle must match its Git tree blob: {archive.name}")
    if manifest.get("betaReleaseNotes") != hpm_notes(version, section):
        raise ValueError("HPM beta release notes must match the beta changelog summary")
    check_manifest(manifest)
    if manifest.get("dateReleased") != published_on:
        raise ValueError("HPM release date must match the beta changelog")
    check_constants(manifest)
    verify_bundle(version, archive)
    write_text_lf(notes_file, section + "\n")
    result = (
        f"version={version}\n"
        f"bundle={archive.relative_to(ROOT).as_posix()}\n"
        "needs_commit=false\n"
    )
    if output := os.environ.get("GITHUB_OUTPUT"):
        with open(output, "a", encoding="utf-8", newline="\n") as stream:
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
