#!/usr/bin/env python3
"""Unit tests for scripts/changelog.py."""
from __future__ import annotations

import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import changelog  # noqa: E402

SAMPLE_CHANGELOG = """# Changelog

## [Unreleased]

### Fixed

- Fixed pending news count on Retry.

## [1.0.0] - 2026-11-29

### Added

- Initial release.

[Unreleased]: https://github.com/adhupraba/bullskanr/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/adhupraba/bullskanr/releases/tag/v1.0.0
"""


class ChangelogTest(unittest.TestCase):
    def test_normalize_version(self) -> None:
        self.assertEqual("1.0.0", changelog.normalize_version("v1.0.0"))
        self.assertEqual("1.2.3-rc.1", changelog.normalize_version("1.2.3-rc.1"))
        with self.assertRaises(ValueError):
            changelog.normalize_version("1.0")
        with self.assertRaises(ValueError):
            changelog.normalize_version("invalid")

    def test_find_section_and_empty_rejection(self) -> None:
        date, body = changelog.find_section(SAMPLE_CHANGELOG, "1.0.0")
        self.assertEqual("2026-11-29", date)
        self.assertIn("Initial release.", body)

        with self.assertRaises(ValueError):
            changelog.find_section(SAMPLE_CHANGELOG, "2.0.0")

        empty_section = SAMPLE_CHANGELOG.replace("- Initial release.", "<!-- placeholder -->")
        with self.assertRaises(ValueError):
            changelog.find_section(empty_section, "1.0.0")

    def test_extract_formats_downloads_and_checksums(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            sums = pathlib.Path(tmp) / "SHA256SUMS.txt"
            sums.write_text("deadbeef  BullSkanr-v1.0.0-arm64-v8a.apk\n", encoding="utf-8")
            _, body = changelog.find_section(SAMPLE_CHANGELOG, "1.0.0")
            notes = changelog.format_release_notes("1.0.0", body, sums)
            self.assertIn("### Added", notes)
            self.assertIn("BullSkanr-v1.0.0-arm64-v8a.apk", notes)
            self.assertIn("BullSkanr-v1.0.0-x86_64.apk", notes)
            self.assertIn("BullSkanr-v1.0.0-universal.apk", notes)
            self.assertIn("deadbeef", notes)

    def test_prepare_promotes_unreleased_and_updates_props(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cl = pathlib.Path(tmp) / "CHANGELOG.md"
            cl.write_text(SAMPLE_CHANGELOG, encoding="utf-8")
            props = pathlib.Path(tmp) / "gradle.properties"
            props.write_text("APP_VERSION_CODE=1\nAPP_VERSION_NAME=1.0.0\n", encoding="utf-8")

            prev = changelog.prepare_changelog(cl, "1.0.1", "2026-12-01", "https://github.com/adhupraba/bullskanr")
            code, name = changelog.bump_gradle_properties(props, "1.0.1")

            self.assertEqual("1.0.0", prev)
            self.assertEqual(2, code)
            self.assertEqual("1.0.1", name)

            updated = cl.read_text(encoding="utf-8")
            self.assertIn("## [Unreleased]\n\n## [1.0.1] - 2026-12-01", updated)
            self.assertIn("[Unreleased]: https://github.com/adhupraba/bullskanr/compare/v1.0.1...HEAD", updated)
            self.assertIn("[1.0.1]: https://github.com/adhupraba/bullskanr/compare/v1.0.0...v1.0.1", updated)

            _, new_body = changelog.find_section(updated, "1.0.1")
            self.assertIn("Fixed pending news count on Retry.", new_body)
            with self.assertRaises(ValueError):
                changelog.prepare_changelog(cl, "1.0.2", "2026-12-02", "https://github.com/adhupraba/bullskanr")


if __name__ == "__main__":
    unittest.main()
