#!/usr/bin/env python3
"""Fail CI when Gradle has not reported a successful test run."""
from pathlib import Path
# The Gradle report reader rejects DTDs before parsing.
from xml.etree import ElementTree  # nosec B405


def main():
    totals = dict.fromkeys(("tests", "failures", "errors", "skipped"), 0)
    reports = Path("build/test-results/test").glob("TEST-*.xml")
    for report in sorted(reports):
        text = report.read_text(encoding="utf-8")
        if "<!DOCTYPE" in text:
            raise SystemExit(f"Unexpected DTD in Gradle test report {report}")
        suite = ElementTree.fromstring(text)  # nosec B314
        if suite.tag != "testsuite":
            raise SystemExit(f"Unexpected Gradle test report format in {report}")
        for name in totals:
            totals[name] += int(suite.attrib[name])
        if int(suite.attrib["failures"]) or int(suite.attrib["errors"]):
            print(f"Failed suite: {suite.attrib['name']}")
    print(", ".join(f"{count} {name}" for name, count in totals.items()))
    if totals["tests"] <= totals["skipped"]:
        raise SystemExit("Gradle did not execute any tests")
    if totals["failures"] or totals["errors"]:
        raise SystemExit("Gradle reported failed tests")


if __name__ == "__main__":
    main()
