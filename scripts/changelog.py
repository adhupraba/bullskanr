#!/usr/bin/env python3
"""Validate, extract, and prepare release entries in CHANGELOG.md and gradle.properties.

Commands:
  scripts/changelog.py check <version>
      Fail cleanly if <version> is invalid or has no non-empty section in CHANGELOG.md.

  scripts/changelog.py extract <version> [--checksums FILE] [--out FILE]
      Write GitHub Release markdown notes for <version> from CHANGELOG.md,
      optionally appending an APK download guide and SHA-256 checksums.

  scripts/changelog.py prepare <version> [--date YYYY-MM-DD] [--bump-code]
      Promote '## [Unreleased]' entries into '## [<version>] - <date>',
      update comparison footer links, and optionally increment APP_VERSION_CODE /
      set APP_VERSION_NAME in gradle.properties.
"""
from __future__ import annotations

import argparse
import datetime as dt
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
DEFAULT_CHANGELOG = ROOT / "CHANGELOG.md"
DEFAULT_GRADLE_PROPS = ROOT / "gradle.properties"
DEFAULT_REPO_URL = "https://github.com/adhupraba/bullskanr"

SEMVER_RE = re.compile(
    r"^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)"
    r"(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?"
    r"(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$"
)
SECTION_RE = re.compile(r"^##\s+\[([^\]]+)\](?:\s+-\s+([^\n]+))?\s*$", re.MULTILINE)
LINK_DEF_RE = re.compile(r"^\[([^\]]+)\]:\s*(\S+)\s*$", re.MULTILINE)
HTML_COMMENT_RE = re.compile(r"<!--.*?-->", re.DOTALL)


def normalize_version(raw: str) -> str:
    """Strip a leading 'v' and verify Semantic Versioning format."""
    version = raw.strip().removeprefix("v")
    if not SEMVER_RE.match(version):
        raise ValueError(f"Invalid semantic version {raw!r}; expected e.g. 1.0.0 or v1.0.0-rc.1")
    return version


def has_meaningful_notes(body: str) -> bool:
    """Return True if a changelog section contains actual list items or prose beyond blank headers."""
    cleaned = HTML_COMMENT_RE.sub("", body)
    lines = []
    for line in cleaned.splitlines():
        s = line.strip()
        if not s or LINK_DEF_RE.match(s) or re.match(r"^###\s+\S", s):
            continue
        lines.append(s)
    return bool(lines)


def split_sections(text: str) -> tuple[str, list[tuple[str, str | None, str]], str]:
    """Split CHANGELOG.md into (preamble, [(label, date, body), ...], footer_links)."""
    matches = list(SECTION_RE.finditer(text))
    if not matches:
        raise ValueError("No changelog headings found (expected '## [Unreleased]' or '## [X.Y.Z] - YYYY-MM-DD')")
    preamble = text[: matches[0].start()]
    sections: list[tuple[str, str | None, str]] = []
    footer = ""
    for idx, match in enumerate(matches):
        start = match.end()
        end = matches[idx + 1].start() if idx + 1 < len(matches) else len(text)
        raw_body = text[start:end]
        if idx + 1 == len(matches):
            # Pull trailing reference link definitions out of the last section's body.
            body_lines = raw_body.splitlines(keepends=True)
            link_start = len(body_lines)
            while link_start > 0 and (
                not body_lines[link_start - 1].strip() or LINK_DEF_RE.match(body_lines[link_start - 1].strip())
            ):
                link_start -= 1
            raw_body = "".join(body_lines[:link_start])
            footer = "".join(body_lines[link_start:]).strip()
        sections.append((match.group(1), match.group(2), raw_body.strip()))
    return preamble, sections, footer


def find_section(text: str, version: str) -> tuple[str | None, str]:
    """Return (date, body) for [version], or raise ValueError if missing/empty."""
    _, sections, _ = split_sections(text)
    for label, date, body in sections:
        if label.removeprefix("v") == version:
            if not has_meaningful_notes(body):
                raise ValueError(f"CHANGELOG.md section [{label}] exists but contains no release notes")
            return date, body
    raise ValueError(f"CHANGELOG.md has no section for version [{version}]")


def format_release_notes(version: str, body: str, checksums_path: pathlib.Path | None) -> str:
    """Build GitHub Release markdown from extracted changelog notes and optional checksums."""
    tag = f"v{version}"
    parts = [
        body.strip(),
        "",
        "### Downloads",
        "",
        f"- **Modern phones & tablets (ARM64):** `BullSkanr-{tag}-arm64-v8a.apk`",
        f"- **PCs, ChromeOS & x86_64 emulators:** `BullSkanr-{tag}-x86_64.apk`",
        f"- **Universal (both ABIs):** `BullSkanr-{tag}-universal.apk`",
    ]
    if checksums_path and checksums_path.is_file():
        sums = checksums_path.read_text(encoding="utf-8").strip()
        if sums:
            parts.extend(["", "### SHA-256 Checksums", "", "```text", sums, "```"])
    return "\n".join(parts).strip() + "\n"


def prepare_changelog(
    changelog_path: pathlib.Path,
    version: str,
    release_date: str,
    repo_url: str,
) -> str | None:
    """Move [Unreleased] items into [version] - release_date and return the previous released version."""
    text = changelog_path.read_text(encoding="utf-8")
    preamble, sections, footer = split_sections(text)

    if any(label.removeprefix("v") == version for label, _, _ in sections):
        raise ValueError(f"CHANGELOG.md already contains version [{version}]")

    unreleased_idx = next((i for i, (label, _, _) in enumerate(sections) if label.lower() == "unreleased"), None)
    if unreleased_idx is None:
        raise ValueError("CHANGELOG.md is missing an '## [Unreleased]' section")

    _, _, unreleased_body = sections[unreleased_idx]
    if not has_meaningful_notes(unreleased_body):
        raise ValueError("CHANGELOG.md '## [Unreleased]' has no entries to release")

    prev_version = next(
        (label.removeprefix("v") for i, (label, _, _) in enumerate(sections) if i > unreleased_idx and label.lower() != "unreleased"),
        None,
    )

    new_sections = list(sections)
    new_sections[unreleased_idx] = ("Unreleased", None, "")
    new_sections.insert(unreleased_idx + 1, (version, release_date, unreleased_body))

    existing_links: dict[str, str] = {}
    for line in footer.splitlines():
        m = LINK_DEF_RE.match(line.strip())
        if m:
            existing_links[m.group(1)] = m.group(2)

    existing_links["Unreleased"] = f"{repo_url}/compare/v{version}...HEAD"
    if prev_version:
        existing_links[version] = f"{repo_url}/compare/v{prev_version}...v{version}"
    else:
        existing_links[version] = f"{repo_url}/releases/tag/v{version}"

    rendered_sections: list[str] = [preamble.rstrip(), ""]
    for label, date, body in new_sections:
        header = f"## [{label}]" + (f" - {date}" if date else "")
        rendered_sections.append(header)
        if body:
            rendered_sections.extend(["", body])
        rendered_sections.append("")

    ordered_labels = [label for label, _, _ in new_sections] + [
        k for k in existing_links if k not in {label for label, _, _ in new_sections}
    ]
    link_lines = [f"[{k}]: {existing_links[k]}" for k in ordered_labels if k in existing_links]
    rendered = "\n".join(rendered_sections).rstrip() + "\n\n" + "\n".join(link_lines).rstrip() + "\n"
    changelog_path.write_text(rendered, encoding="utf-8")
    return prev_version


def bump_gradle_properties(props_path: pathlib.Path, version: str) -> tuple[int, str]:
    """Update APP_VERSION_NAME to version and increment APP_VERSION_CODE in gradle.properties."""
    text = props_path.read_text(encoding="utf-8")
    code_match = re.search(r"^APP_VERSION_CODE=(\d+)\s*$", text, re.MULTILINE)
    name_match = re.search(r"^APP_VERSION_NAME=(.+)\s*$", text, re.MULTILINE)
    if not code_match or not name_match:
        raise ValueError(f"Missing APP_VERSION_CODE or APP_VERSION_NAME in {props_path}")

    new_code = int(code_match.group(1)) + 1
    updated = re.sub(r"^APP_VERSION_CODE=\d+\s*$", f"APP_VERSION_CODE={new_code}", text, count=1, flags=re.MULTILINE)
    updated = re.sub(r"^APP_VERSION_NAME=.+\s*$", f"APP_VERSION_NAME={version}", updated, count=1, flags=re.MULTILINE)
    props_path.write_text(updated.rstrip() + "\n", encoding="utf-8")
    return new_code, version


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_check = sub.add_parser("check", help="Verify CHANGELOG.md has notes for <version>")
    p_check.add_argument("version")
    p_check.add_argument("--changelog", type=pathlib.Path, default=DEFAULT_CHANGELOG)

    p_extract = sub.add_parser("extract", help="Render GitHub Release notes for <version>")
    p_extract.add_argument("version")
    p_extract.add_argument("--changelog", type=pathlib.Path, default=DEFAULT_CHANGELOG)
    p_extract.add_argument("--checksums", type=pathlib.Path, default=None)
    p_extract.add_argument("--out", type=pathlib.Path, default=None)

    p_prepare = sub.add_parser("prepare", help="Promote [Unreleased] to [<version>] in CHANGELOG.md")
    p_prepare.add_argument("version")
    p_prepare.add_argument("--date", default=dt.date.today().isoformat())
    p_prepare.add_argument("--repo-url", default=DEFAULT_REPO_URL)
    p_prepare.add_argument("--changelog", type=pathlib.Path, default=DEFAULT_CHANGELOG)
    p_prepare.add_argument("--bump-code", action="store_true")
    p_prepare.add_argument("--gradle-props", type=pathlib.Path, default=DEFAULT_GRADLE_PROPS)

    args = parser.parse_args()
    version = normalize_version(args.version)

    if args.cmd == "check":
        date, body = find_section(args.changelog.read_text(encoding="utf-8"), version)
        print(f"OK: CHANGELOG.md [{version}] ({date or 'undated'}) has {len(body.splitlines())} lines")
        return 0

    if args.cmd == "extract":
        _, body = find_section(args.changelog.read_text(encoding="utf-8"), version)
        notes = format_release_notes(version, body, args.checksums)
        if args.out:
            args.out.parent.mkdir(parents=True, exist_ok=True)
            args.out.write_text(notes, encoding="utf-8")
        else:
            sys.stdout.write(notes)
        return 0

    if args.cmd == "prepare":
        prev = prepare_changelog(args.changelog, version, args.date, args.repo_url)
        if args.bump_code:
            code, name = bump_gradle_properties(args.gradle_props, version)
            print(f"Updated gradle.properties: APP_VERSION_NAME={name}, APP_VERSION_CODE={code}")
        print(f"Prepared CHANGELOG.md [{version}] - {args.date} (previous: {prev or 'none'})")
        return 0

    return 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except ValueError as err:
        print(f"ERROR: {err}", file=sys.stderr)
        raise SystemExit(1)
