#!/usr/bin/env python3
"""Generate detailed Chinese GitHub Release notes from CHANGELOG.md + git history."""

from __future__ import annotations

import argparse
import os
import pathlib
import re
import subprocess
import sys


def extract_changelog_section(changelog_path: pathlib.Path, version_name: str) -> str:
    """Return the markdown body under `## [version_name]` or `## v<version_name>` if present."""
    if not changelog_path.is_file():
        return ""
    text = changelog_path.read_text(encoding="utf-8")
    ver_clean = version_name.strip().lstrip("vV")
    heading_re = re.compile(
        rf"^##\s+\[?v?{re.escape(ver_clean)}\]?(?:\s*[-—–]\s*.*)?\s*$",
        re.IGNORECASE,
    )
    next_heading_re = re.compile(r"^##\s+")

    lines = text.splitlines()
    start_idx = -1
    for i, line in enumerate(lines):
        if heading_re.match(line.strip()):
            start_idx = i + 1
            break
    if start_idx < 0:
        return ""

    collected: list[str] = []
    for line in lines[start_idx:]:
        if next_heading_re.match(line.strip()):
            break
        collected.append(line)

    # Strip leading/trailing blank lines and horizontal rule separators (`---`)
    while collected and (not collected[0].strip() or collected[0].strip() == "---"):
        collected.pop(0)
    while collected and (not collected[-1].strip() or collected[-1].strip() == "---"):
        collected.pop()
    return "\n".join(collected).strip()


def git_output(args: list[str]) -> str:
    return subprocess.check_output(["git", *args], text=True, encoding="utf-8", errors="replace").strip()


def find_previous_tag(current_tag: str) -> str:
    tags = [t.strip() for t in git_output(["tag", "--sort=-v:refname"]).splitlines() if t.strip()]
    for t in tags:
        if t != current_tag:
            return t
    return ""


def parse_commits(rev_range: str) -> list[dict[str, str]]:
    fmt = "%h%x1f%s%x1f%b%x1e"
    args = ["log", "--no-merges", f"--pretty=format:{fmt}"]
    if rev_range:
        args.append(rev_range)
    else:
        args.extend(["-n", "10"])
    raw = git_output(args)
    commits: list[dict[str, str]] = []
    for record in raw.split("\x1e"):
        rec = record.strip()
        if not rec:
            continue
        parts = rec.split("\x1f")
        if len(parts) < 2:
            continue
        sha = parts[0].strip()
        subject = parts[1].strip()
        body = parts[2].strip() if len(parts) > 2 else ""
        if sha and subject:
            commits.append({"sha": sha, "subject": subject, "body": body})
    return commits


def classify_module(path: str) -> str:
    p = path.replace("\\", "/")
    if p.startswith("lynkco-app/app/src/main/assets/github_template/"):
        return "GitHub 云端模板"
    if p.startswith("lynkco-app/app/src/test/"):
        return "Android 单元测试"
    if p.startswith("lynkco-app/"):
        return "Android 客户端"
    if p.startswith(".github/"):
        return "自动化构建 CI"
    if p.endswith(".py"):
        return "Python CLI 工具"
    if p.endswith(".md"):
        return "项目文档"
    return "其他配置"


def summarize_diff_stats(rev_range: str) -> str:
    if not rev_range or ".." not in rev_range:
        return ""
    try:
        raw = git_output(["diff", "--numstat", rev_range])
    except subprocess.CalledProcessError:
        return ""
    files = 0
    added = 0
    deleted = 0
    modules: dict[str, int] = {}
    for line in raw.splitlines():
        parts = line.split("\t")
        if len(parts) < 3:
            continue
        a_str, d_str, path = parts[0], parts[1], parts[2]
        files += 1
        if a_str.isdigit():
            added += int(a_str)
        if d_str.isdigit():
            deleted += int(d_str)
        mod = classify_module(path)
        modules[mod] = modules.get(mod, 0) + 1
    if files == 0:
        return ""
    mod_desc = "、".join(f"{name} ({cnt})" for name, cnt in sorted(modules.items(), key=lambda kv: -kv[1]))
    return f"共变更 **{files}** 个文件（`+{added}` / `-{deleted}` 行），涉及：{mod_desc}"


def format_categorized_commits(commits: list[dict[str, str]]) -> str:
    buckets: dict[str, list[dict[str, str]]] = {
        "✨ 新增功能": [],
        "🐛 问题修复": [],
        "⚡ 优化与重构": [],
        "📝 文档与工程": [],
    }
    for c in commits:
        subj = c["subject"].lower()
        if subj.startswith("feat"):
            buckets["✨ 新增功能"].append(c)
        elif subj.startswith("fix"):
            buckets["🐛 问题修复"].append(c)
        elif subj.startswith(("perf", "refactor", "style")):
            buckets["⚡ 优化与重构"].append(c)
        else:
            buckets["📝 文档与工程"].append(c)

    sections: list[str] = []
    for title, items in buckets.items():
        if not items:
            continue
        lines = [f"#### {title}"]
        for item in items:
            lines.append(f"- {item['subject']} (`{item['sha']}`)")
            if item["body"]:
                for bl in item["body"].splitlines():
                    cleaned = bl.strip()
                    if not cleaned:
                        continue
                    if cleaned.startswith(("-", "*")):
                        lines.append(f"  {cleaned}")
                    else:
                        lines.append(f"  - {cleaned}")
        sections.append("\n".join(lines))
    return "\n\n".join(sections).strip()


def format_commit_list(commits: list[dict[str, str]]) -> str:
    if not commits:
        return "- 版本更新发布"
    lines: list[str] = []
    for c in commits:
        lines.append(f"- {c['subject']} (`{c['sha']}`)")
    return "\n".join(lines)


def build_release_notes(
    version_name: str,
    version_code: str,
    tag: str,
    apk_name: str,
    sha256: str,
    repo: str,
    prev_tag: str = "",
    head_ref: str = "HEAD",
    changelog_path: pathlib.Path = pathlib.Path("CHANGELOG.md"),
) -> str:
    if not prev_tag:
        prev_tag = find_previous_tag(tag)
    rev_range = f"{prev_tag}..{head_ref}" if prev_tag else ""
    commits = parse_commits(rev_range)
    diff_summary = summarize_diff_stats(rev_range)
    changelog_section = extract_changelog_section(changelog_path, version_name)

    parts: list[str] = [
        f"## 领克签到助手 (LynkCo Assistant) {tag}",
        "",
        f"- **版本号**：`{version_name}`（`versionCode = {version_code}`）",
        "- **构建方式**：GitHub Actions CI 自动通过全部单元测试与离线自检后签名发布",
        "",
    ]

    if changelog_section:
        parts.append(changelog_section)
        parts.append("")
        parts.append("### 变更概览与提交记录")
        if diff_summary:
            parts.append(f"- {diff_summary}")
        parts.append(format_commit_list(commits))
    else:
        parts.append("### 更新内容")
        if diff_summary:
            parts.append(f"- {diff_summary}")
            parts.append("")
        categorized = format_categorized_commits(commits)
        parts.append(categorized if categorized else "- 版本更新发布")

    if prev_tag:
        parts.append("")
        parts.append(
            f"完整变更对比：[`{prev_tag}...{tag}`](https://github.com/{repo}/compare/{prev_tag}...{tag})"
        )

    parts.extend(
        [
            "",
            "### 安装与校验",
            f"下载下方 `{apk_name}`（支持 Android 8.0+ / API 26+）直接覆盖安装即可，不会清除现有登录态。",
            "",
            "```text",
            f"SHA256 ({apk_name}):",
            sha256,
            "```",
            "",
        ]
    )
    return "\n".join(parts)


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate detailed GitHub Release notes")
    parser.add_argument("--version-name", default=os.environ.get("VERSION_NAME", ""))
    parser.add_argument("--version-code", default=os.environ.get("VERSION_CODE", ""))
    parser.add_argument("--tag", default=os.environ.get("TAG", ""))
    parser.add_argument("--apk-name", default=os.environ.get("APK_NAME", ""))
    parser.add_argument("--sha256", default=os.environ.get("APK_SHA256", ""))
    parser.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "STlxx-lin/lynkco-assistant"))
    parser.add_argument("--prev-tag", default="")
    parser.add_argument("--head-ref", default="HEAD")
    parser.add_argument("--changelog", default="CHANGELOG.md")
    parser.add_argument("--output", default="dist/RELEASE_NOTES.md")
    args = parser.parse_args()

    if not args.version_name or not args.tag or not args.apk_name:
        print("ERROR: --version-name, --tag, and --apk-name are required", file=sys.stderr)
        return 2

    notes = build_release_notes(
        version_name=args.version_name,
        version_code=args.version_code,
        tag=args.tag,
        apk_name=args.apk_name,
        sha256=args.sha256,
        repo=args.repo,
        prev_tag=args.prev_tag,
        head_ref=args.head_ref,
        changelog_path=pathlib.Path(args.changelog),
    )
    out_path = pathlib.Path(args.output)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(notes, encoding="utf-8")
    print(f"Generated release notes -> {out_path} ({len(notes)} chars)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
