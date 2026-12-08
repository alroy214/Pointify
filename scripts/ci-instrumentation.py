"""Run the existing AndroidJUnitRunner suite on shared APKs, fail closed, save logs/XML."""
import pathlib
import re
import subprocess
import sys
import unittest
import xml.etree.ElementTree as ET

RUNNER = "com.alroy.pointify.test/androidx.test.runner.AndroidJUnitRunner"
TABLET_CLASS = "com.alroy.pointify.StudioNavigationTest"
COMMUNITY_CLASS = "com.alroy.pointify.NativeCommunityBridgeDeviceTest"
COMMUNITY_NAV_CLASS = "com.alroy.pointify.StudioRtlTest"
COMMUNITY_ACCOUNT_CLASS = "com.alroy.pointify.NativeCommunityAccountDeviceTest"
COMMUNITY_NAV_CASES = {"navigationOrderMirrorsInRtl", "navigationTabsExposeAccessibleRolesAndKeyboardActivation",
                       "physicalHorizontalSliderKeepsLeftToRightCoordinatesInRtl",
                       "railCapsuleContainsEveryLabelAndIconWithClearance"}
COMMUNITY_CASES = {"reviewedVectorDoesNotChangeStudio", "editedOrDeletedSourceRequiresNewReview",
                   "importedImageRoundTripsWithoutCreatingAnotherFile",
                   "malformedOrInvisibleImageNeverReachesPreview"}


def parse_report(output):
    """Return completed cases and errors, never infer success from adb exit code."""
    status = {}
    cases = {}
    started = set()
    totals = set()
    errors = []
    result_codes = []
    for line in output.splitlines():
        field = re.fullmatch(r"INSTRUMENTATION_STATUS: (\w+)=(.*)", line)
        if field:
            status[field[1]] = field[2]
            continue
        code = re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", line)
        if code:
            value = int(code[1])
            key = (status.get("class", ""), status.get("test", ""))
            if "numtests" in status:
                try:
                    totals.add(int(status["numtests"]))
                except ValueError:
                    errors.append("Invalid numtests")
            if value in (1, 0, -1, -2, -3, -4):
                if not all(key):
                    errors.append("Missing class or test in runner status")
                elif value == 1:
                    if key in started or key in cases:
                        errors.append("Duplicate start: " + repr(key))
                    started.add(key)
                else:
                    if key in cases:
                        errors.append("Duplicate result: " + repr(key))
                    if value in (0, -1, -2, -4) and key not in started:
                        errors.append("Result without start: " + repr(key))
                    cases[key] = value
                    if value in (-1, -2):
                        errors.append("Failed test: " + ".".join(key))
            else:
                errors.append("Unexpected runner status: " + str(value))
            status = {}
        code = re.fullmatch(r"INSTRUMENTATION_CODE: (-?\d+)", line)
        if code:
            result_codes.append(int(code[1]))
    if result_codes != [-1]:
        errors.append("Missing successful instrumentation completion: " + repr(result_codes))
    if not cases or not any(value == 0 for value in cases.values()):
        errors.append("No passing tests")
    if totals != {len(cases)} or not started.issubset(cases):
        errors.append("Incomplete test results: expected " + repr(totals) +
                      ", completed " + str(len(cases)))
    if not re.search(r"\bOK \(\d+ tests?\)", output):
        errors.append("Missing JUnit success summary")
    if re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|INSTRUMENTATION_RESULT: shortMsg=", output):
        errors.append("Runner reported failure or abort")
    return cases, errors


def community_cases_complete(cases):
    expected = {(COMMUNITY_CLASS, name): 0 for name in COMMUNITY_CASES}
    expected.update({(COMMUNITY_NAV_CLASS, name): 0 for name in COMMUNITY_NAV_CASES})
    expected[(COMMUNITY_ACCOUNT_CLASS, "verifiedAccountOpensOnceAndCanSignOut")] = 0
    expected[(COMMUNITY_ACCOUNT_CLASS, "signedInUnverifiedAccountOpensCatalogAndGetsVerificationActionsOnly")] = 0
    return cases == expected


def write_report(folder, output, cases, errors):
    root = ET.Element("testsuite", name=folder.name)
    for (cls, name), code in sorted(cases.items()):
        node = ET.SubElement(root, "testcase", classname=cls, name=name)
        if code in (-3, -4):
            ET.SubElement(node, "skipped")
        elif code != 0:
            ET.SubElement(node, "failure", message="Instrumentation status " + str(code))
    if errors:
        node = ET.SubElement(root, "testcase", classname="ci", name="runner_integrity")
        ET.SubElement(node, "failure", message="; ".join(errors))
    root.set("tests", str(len(root.findall("testcase"))))
    root.set("failures", str(len(root.findall(".//failure"))))
    root.set("skipped", str(len(root.findall(".//skipped"))))
    ET.SubElement(root, "system-out").text = output
    ET.ElementTree(root).write(folder / "instrumentation.xml", encoding="utf-8", xml_declaration=True)


def run(mode):
    folder = pathlib.Path("test-results") / mode
    folder.mkdir(parents=True, exist_ok=True)
    command = ["adb", "shell", "am", "instrument", "-w", "-r"]
    if mode == "tablet":
        command += ["-e", "class", TABLET_CLASS]
    if mode == "community":
        command += ["-e", "class", ",".join([COMMUNITY_CLASS, COMMUNITY_NAV_CLASS, COMMUNITY_ACCOUNT_CLASS])]
    command.append("com.alroy.pointify.preview.test/androidx.test.runner.AndroidJUnitRunner"
                   if mode == "community" else RUNNER)
    output = ""
    extra = []
    try:
        result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, timeout=480)
        output = result.stdout
        if result.returncode != 0:
            extra.append("adb exit code " + str(result.returncode))
    except subprocess.TimeoutExpired as error:
        output = error.stdout or ""
        if isinstance(output, bytes):
            output = output.decode("utf-8", errors="replace")
        extra.append("Instrumentation timed out")
    (folder / "instrumentation.log").write_text(output, encoding="utf-8")
    print(output, flush=True)
    cases, errors = parse_report(output)
    if mode == "tablet" and any(cls != TABLET_CLASS for cls, _ in cases):
        errors.append("Tablet suite ran unexpected classes")
    if mode == "community" and not community_cases_complete(cases):
        errors.append("Community device suite did not pass every expected case")
    errors += extra
    write_report(folder, output, cases, errors)
    if errors:
        logcat = subprocess.run(["adb", "logcat", "-d", "-s", "AndroidRuntime:E"],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, timeout=30)
        (folder / "runtime.log").write_text(logcat.stdout, encoding="utf-8")
        raise SystemExit("; ".join(errors))
    print(f"{mode}: {len(cases)} completed cases, {sum(v == 0 for v in cases.values())} passed")


def status(code, cls="TestClass", test="testOne", total=1):
    return (f"INSTRUMENTATION_STATUS: class={cls}\n"
            f"INSTRUMENTATION_STATUS: test={test}\n"
            f"INSTRUMENTATION_STATUS: numtests={total}\n"
            f"INSTRUMENTATION_STATUS_CODE: {code}\n")


class ParserTests(unittest.TestCase):
    success = status(1) + status(0) + "\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"

    def test_success(self):
        self.assertEqual(parse_report(self.success), ({("TestClass", "testOne"): 0}, []))

    def test_failed_test(self):
        self.assertTrue(parse_report(self.success.replace("STATUS_CODE: 0", "STATUS_CODE: -2"))[1])

    def test_missing_completion(self):
        self.assertTrue(parse_report(self.success.replace("INSTRUMENTATION_CODE: -1", ""))[1])

    def test_empty_suite(self):
        self.assertTrue(parse_report("OK (0 tests)\nINSTRUMENTATION_CODE: -1\n")[1])

    def test_partial_suite(self):
        self.assertTrue(parse_report(self.success.replace("numtests=1", "numtests=2"))[1])

    def test_duplicate_result(self):
        self.assertTrue(parse_report(self.success + status(0))[1])

    def test_community_exact_cases(self):
        complete = {(COMMUNITY_CLASS, name): 0 for name in COMMUNITY_CASES}
        complete.update({(COMMUNITY_NAV_CLASS, name): 0 for name in COMMUNITY_NAV_CASES})
        complete[(COMMUNITY_ACCOUNT_CLASS, "verifiedAccountOpensOnceAndCanSignOut")] = 0
        complete[(COMMUNITY_ACCOUNT_CLASS, "signedInUnverifiedAccountOpensCatalogAndGetsVerificationActionsOnly")] = 0
        self.assertTrue(community_cases_complete(complete))
        missing = dict(complete)
        missing.pop(next(iter(missing)))
        self.assertFalse(community_cases_complete(missing))
        skipped = dict(complete)
        skipped[next(iter(skipped))] = -3
        self.assertFalse(community_cases_complete(skipped))
        extra = dict(complete)
        extra[("UnexpectedClass", "unexpected")] = 0
        self.assertFalse(community_cases_complete(extra))

    def test_skipped_test(self):
        result = status(1, total=2) + status(0, total=2) + status(-3, test="ignored", total=2)
        result += "\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        self.assertFalse(parse_report(result)[1])


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        unittest.main(argv=[sys.argv[0]])
    elif sys.argv[1:] in (["phone"], ["tablet"], ["community"]):
        run(sys.argv[1])
    else:
        raise SystemExit("Usage: ci-instrumentation.py phone|tablet|community|--self-test")
