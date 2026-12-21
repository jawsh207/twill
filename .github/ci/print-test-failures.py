"""Prints every failed test in JUnit XML reports, with its full error, to the job's log.

Reports uploaded as artifacts aren't always reachable, so failures must be readable in the log.
Usage: print-test-failures.py <folder with XML reports>...
"""

import glob
import sys
import xml.etree.ElementTree as ET

failed = 0
for folder in sys.argv[1:]:
    for path in sorted(glob.glob(f"{folder}/**/*.xml", recursive=True)):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for case in root.iter("testcase"):
            for problem in case.findall("failure") + case.findall("error"):
                failed += 1
                name = f"{case.get('classname')}.{case.get('name')}"
                print(f"::group::FAILED {name}")
                print((problem.text or problem.get("message") or "").strip()[:12000])
                print("::endgroup::")
print(f"{failed} failed test(s)")
