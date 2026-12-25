#!/usr/bin/env python3
"""Checks what Build - Android needs on a self-hosted runner, which has no preinstalled Android SDK."""

import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]


def step(path, name):
    """Returns the text of the step called `name` in the workflow or action file `path`."""
    text = (ROOT / path).read_text(encoding="utf-8")
    match = re.search(rf"^( *)- name: {re.escape(name)}\n(?:\1 .*\n|\n)*", text, re.MULTILINE)
    assert match, f"{path} has no step called {name!r}"
    return match.group(0)


class SelfHostedAndroidSetupTest(unittest.TestCase):
    def test_android_sdk_is_set_up_on_self_hosted_runners_only(self):
        sdk_step = step(".github/actions/setup-gradle/action.yml", "Set up Android SDK")
        config = (ROOT / "build-plugin/plugin/src/main/kotlin/net/thunderbird/gradle/plugin/ProjectConfig.kt")
        compile_sdk = re.search(r"sdkCompile = (\d+)", config.read_text(encoding="utf-8")).group(1)

        self.assertIn("if: ${{ runner.environment == 'self-hosted' }}", sdk_step)
        self.assertRegex(sdk_step, r"uses: android-actions/setup-android@[0-9a-f]{40} ")
        self.assertIn(f"platforms;android-{compile_sdk}.0 ", sdk_step)

    def test_disk_cleanup_is_skipped_on_self_hosted_runners(self):
        cleanup_step = step(".github/workflows/build-android.yml", "Cleanup disk")

        self.assertIn("if: ${{ runner.environment != 'self-hosted' }}", cleanup_step)


if __name__ == "__main__":
    unittest.main()
