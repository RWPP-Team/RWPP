#!/usr/bin/env python3
"""Produce a thin client and reusable library fragments from verified RWPP extensions."""

import argparse
import hashlib
import json
import re
import shutil
import tempfile
import zipfile
from pathlib import Path


NATIVE = re.compile(r"(?:lib)?skiko-(windows|linux|macos)-(x64|arm64)\.(?:dll|so|dylib)(?:\.sha256)?$")
DEX = re.compile(r"classes\d*\.dex$")


def sha(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def partition(name):
    native = NATIVE.fullmatch(name)
    if native:
        return "skiko", "-".join(native.groups())
    if name.startswith(("org/jetbrains/skia/", "org/jetbrains/skiko/")):
        return "skia", ""
    if name.startswith(("androidx/", "org/jetbrains/compose/")):
        return "compose", ""
    return "client", ""


def write_entries(target, zip_source, members, dex_directory=None):
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as output:
        def add(name, content):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            with output.open(info, "w") as entry:
                shutil.copyfileobj(content, entry)

        for name in sorted(members):
            with zip_source.open(name) as file:
                add(name, file)
        if dex_directory is not None:
            for dex in sorted(dex_directory.glob("classes*.dex"), key=lambda f: (len(f.name), f.name)):
                with dex.open("rb") as file:
                    add(dex.name, file)


def split_client(source, output, platform, compose, skiko, dex_root):
    groups = {}
    with zipfile.ZipFile(source) as archive:
        for entry in archive.infolist():
            if entry.is_dir() or (platform == "android" and DEX.fullmatch(entry.filename)):
                continue
            groups.setdefault(partition(entry.filename), []).append(entry.filename)
        if ("compose", "") not in groups or ("client", "") not in groups:
            raise ValueError(f"Cannot split {source}: no Compose and application classes")
        if platform == "jvm":
            native_targets = {target for kind, target in groups if kind == "skiko"}
            expected = {f"{os}-{arch}" for os in ("windows", "linux", "macos") for arch in ("x64", "arm64")}
            if ("skia", "") not in groups or native_targets != expected:
                raise ValueError(f"Unexpected Skia/Skiko targets: {native_targets}")

        parts = []
        for (kind, target), members in groups.items():
            dex = dex_root / kind if platform == "android" else None
            if dex is not None and any(m.endswith(".class") for m in members) and not tuple(dex.glob("classes*.dex")):
                raise ValueError(f"Missing Android {kind} DEX output")
            if kind == "client":
                write_entries(output / source.name, archive, members, dex)
                continue
            version = {"compose": compose, "skia": f"{compose}-{skiko}", "skiko": skiko}[kind]
            provisional = output / f"{platform}-{kind}-{target}.zip.tmp"
            write_entries(provisional, archive, members, dex)
            digest = sha(provisional)
            name = f"rwpp-{kind}-{version}-{target or platform}-{digest[:16]}.jar"
            provisional.rename(output / name)
            parts.append(dict(name=kind, version=version, target=target, file=name,
                              sha256=digest, size=(output / name).stat().st_size))
    return sorted(parts, key=lambda part: (part["name"], part["target"]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--compose", required=True)
    parser.add_argument("--skiko", required=True)
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if any(not re.fullmatch(r"[0-9A-Za-z.-]+", value) for value in (args.version, args.compose, args.skiko)):
        parser.error("Invalid artifact version")
    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as staging:
        stage = Path(staging)
        manifest = {}
        for platform in ("jvm", "android"):
            api = args.root / f"rwpp-api/build/extensions/rwpp-api-{args.version}-{platform}.jar"
            client = args.root / f"rwpp-client/build/extensions/rwpp-client-{args.version}-{platform}.jar"
            shutil.copy2(api, stage)
            manifest[platform] = split_client(client, stage, platform, args.compose, args.skiko,
                                              args.root / "rwpp-client/build/dex/android-release-parts")
        (stage / "rwpp-parts.json").write_text(json.dumps(
            {"compose": args.compose, "skiko": args.skiko, "parts": manifest}, indent=2) + "\n", encoding="utf-8")
        files = sorted(stage.iterdir())
        (stage / "SHA256SUMS.txt").write_text(
            "".join(f"{sha(path)}  {path.name}\n" for path in files), encoding="utf-8")
        names = {path.name for path in stage.iterdir()}
        for path in stage.iterdir():
            path.replace(args.output / path.name)
        for path in args.output.iterdir():
            if path.is_file() and path.name.startswith("rwpp-") and path.name not in names:
                path.unlink()


if __name__ == "__main__":
    main()
