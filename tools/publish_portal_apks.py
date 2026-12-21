#!/usr/bin/env python3
"""校验完整构建后更新指定门户；目标路径必须显式提供，不默认操作其他项目。"""
from __future__ import annotations

import argparse
import hashlib
import html
import json
import os
import shutil
from pathlib import Path



def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--artifact-dir", required=True, type=Path)
    parser.add_argument("--build-tools", required=True, type=Path)
    parser.add_argument("--portal-dir", required=True, type=Path)
    parser.add_argument("--backup-dir", required=True, type=Path)
    parser.add_argument("--version-code", required=True, type=int)
    parser.add_argument("--version-name", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--summary", required=True)
    parser.add_argument("--dry-run", action="store_true", help="校验安装包与门户内容，不写入文件")
    args = parser.parse_args()
    os.environ["FULL_PORTAL"] = "true"
    from verify_release_apks import verify
    records = verify(args.artifact_dir, args.build_tools, args.version_code, args.version_name, args.commit)
    portal = args.portal_dir.resolve()
    apks = portal / "apks"
    index = portal / "index.html"
    original = index.read_text(encoding="utf-8")
    start = original.index("<!-- RikkaHub 专区 -->")
    end = original.index('<div class="section-header">历史版本归档')
    # 兼容之前的三包门户。只在约定的边界内生成当前版本区，避免继承旧包大小或架构。
    by_pair = {(row["flavor"], row["abi"]): row for row in records}
    current = original[start:original.index('<div class="tips-green">', start, end)]
    current += (
        f'<div class="tips-green"><b>RikkaHub v{args.version_name} / Build {args.version_code}</b><br>'
        f'{html.escape(args.summary)}<br>不清楚设备架构时请选择 ARM 通用包，覆盖安装请选择原有包名。'
        f'<br><a style="color: #58a6ff;" href="apks/SHA256SUMS-v{args.version_name}-build{args.version_code}.txt">'
        '查看安装包 SHA-256 校验清单</a></div>\n'
    )
    for flavor, label, color, preferred in (
        ("coexistNormal", "手机共存版 · 100% 正常比例", "#1f6feb", "arm64-v8a"),
        ("coexist", "手表共存版 · 50% 缩放", "#238636", "armeabi-v7a"),
        ("github", "原包名版 · 50% 缩放", "#8957e5", "armeabi-v7a"),
    ):
        package = by_pair[flavor, preferred]["package"]
        current += (
            f'<div class="card" style="border: 2px solid {color}">'
            f'<div class="card-title rikka-title">{label}</div>'
            f'<p class="meta-val">{package}</p>'
            '<div style="display: flex; gap: 8px; flex-wrap: wrap;">'
        )
        abis = {"armeabi-v7a": "ARM 32 位", "arm64-v8a": "ARM 64 位", "universal": "ARM 通用包"}
        for abi in sorted(abis, key=lambda key: key != preferred):
            row = by_pair[flavor, abi]
            current += (
                f'<a class="btn" style="background-color: {color}; flex: 1; min-width: 200px;" '
                f'href="apks/{row["versioned_filename"]}">⬇ {abis[abi]} · {row["size"] / 1048576:.2f} MB</a>\n'
            )
        current += '</div></div>\n'
    updated = original[:start] + current + original[end:]
    for row in records:
        if current.count(f'href="apks/{row["versioned_filename"]}"') != 1:
            raise ValueError("当前门户模板缺少对应下载入口，拒绝更新：" + row["versioned_filename"])
    if "x86" in current:
        raise ValueError("当前版本区域仍包含 x86 下载入口")
    # 历史包和 TClock 区域保持当前内容，仅更换 RikkaHub 当前版本区域。
    if updated[end + len(current) - len(original[start:end]):] != original[end:]:
        raise ValueError("门户归档区域发生非预期变化")
    manifest_name = f"rikkahub-v{args.version_name}-build{args.version_code}-manifest.json"
    checksum_name = f"SHA256SUMS-v{args.version_name}-build{args.version_code}.txt"
    for row in records:
        versioned = apks / row["versioned_filename"]
        if versioned.exists() and hashlib.sha256(versioned.read_bytes()).hexdigest() != row["sha256"]:
            raise ValueError("已有同名版本文件内容不同，拒绝覆盖：" + str(versioned))
    if args.dry_run:
        print(f"PORTAL_DRY_RUN_OK version={args.version_name} build={args.version_code} packages={len(records)}")
        return
    args.backup_dir.mkdir(parents=True, mode=0o700, exist_ok=False)
    (args.backup_dir / "apks").mkdir()
    shutil.copy2(index, args.backup_dir / "index.html")
    (args.backup_dir / "verified-manifest.json").write_text(json.dumps(records, indent=2), encoding="utf-8")
    by_pair = {(row["flavor"], row["abi"]): row for row in records}
    aliases = {
        "rikkahub-latest-arm32.apk": by_pair[("github", "armeabi-v7a")],
        "rikkahub-latest-watch50.apk": by_pair[("github", "armeabi-v7a")],
        "rikkahub-latest-universal.apk": by_pair[("github", "universal")],
        "app-coexist-release-universal.apk": by_pair[("coexist", "universal")],
    }
    added = []
    targets = [(row["versioned_filename"], row) for row in records] + [(row["filename"], row) for row in records] + list(aliases.items())
    for name, row in targets:
        target = apks / name
        if target.exists():
            if hashlib.sha256(target.read_bytes()).hexdigest() == row["sha256"]:
                continue
            shutil.copy2(target, args.backup_dir / "apks" / name)
        else:
            added.append("apks/" + name)
        temporary = apks / ("." + name + ".tmp")
        shutil.copyfile(args.artifact_dir / row["source"], temporary)
        temporary.chmod(0o644)
        os.replace(temporary, target)
    (apks / manifest_name).write_text(json.dumps(records, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (apks / checksum_name).write_text("".join(row["sha256"] + "  " + row["versioned_filename"] + "\n" for row in records), encoding="utf-8")
    added.extend(["apks/" + manifest_name, "apks/" + checksum_name])
    (args.backup_dir / "added-paths.json").write_text(json.dumps(added, indent=2), encoding="utf-8")
    temporary = portal / ".index.html.tmp"
    temporary.write_text(updated, encoding="utf-8")
    temporary.chmod(0o644)
    os.replace(temporary, index)
    print(f"PORTAL_UPDATED version={args.version_name} build={args.version_code} packages={len(records)}")
    print("BACKUP=" + str(args.backup_dir))


if __name__ == "__main__":
    main()
