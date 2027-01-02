#!/usr/bin/env python3
"""Produce thin unified client archives and per-module content-addressed fragments."""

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
BASE_METADATA_PREFIXES = ("META-INF/services/", "META-INF/rwml/")
BASE_METADATA_EXACT = {
    "META-INF/extension.properties",
    "META-INF/LICENSE",
    "META-INF/LICENSE.md",
    "META-INF/LICENSE-RWPP-SHIELD.md",
}
REQUIRED_RUNTIME_CLASSES = (
    "io/github/rwpp/RwppExtension.class",
    "io/github/rwpp/api/event/hooks/UnitOverlayClassPatch.class",
)


def sha(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def is_base_metadata(name: str) -> bool:
    return name in BASE_METADATA_EXACT or name.startswith(BASE_METADATA_PREFIXES)


def classify_entry(name: str, entry_owner: dict[str, tuple[str, str]], compose: str, skiko: str, client_ver: str) -> tuple[str, str, str]:
    """Return (part_name, part_version, target)."""
    if is_base_metadata(name):
        return "base", client_ver, ""
    native = NATIVE.fullmatch(name)
    if native:
        return "skiko", skiko, "-".join(native.groups())
    if name in entry_owner:
        part_name, part_ver = entry_owner[name]
        return part_name, part_ver, ""
    if name.startswith(("org/jetbrains/skia/", "org/jetbrains/skiko/")):
        return "skia", f"{compose}-{skiko}", ""
    if name.startswith(("androidx/", "org/jetbrains/compose/")):
        return "compose", compose, ""
    if name.startswith(("io/github/rwpp/", "composeResources/io.github.rwpp.generated/", "i18n/", "native/")):
        return "client-runtime", client_ver, ""
    return "deps", "1.0.0", ""


def write_entries(target: Path, zip_source: zipfile.ZipFile, members: list[str], dex_directory: Path | None = None):
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as output:
        def add(name: str, content):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            with output.open(info, "w") as entry:
                shutil.copyfileobj(content, entry)

        for name in sorted(members):
            with zip_source.open(name) as file:
                add(name, file)
        if dex_directory is not None and dex_directory.is_dir():
            for dex in sorted(dex_directory.glob("classes*.dex"), key=lambda f: (len(f.name), f.name)):
                with dex.open("rb") as file:
                    add(dex.name, file)


def split_client(
    source: Path,
    manifest_file: Path,
    output: Path,
    platform: str,
    version: str,
    compose: str,
    skiko: str,
    dex_root: Path,
) -> list[dict]:
    ownership = json.loads(manifest_file.read_text(encoding="utf-8"))
    entry_owner: dict[str, tuple[str, str]] = {}
    for mod_name, info in ownership.get("modules", {}).items():
        mod_ver = info["version"]
        for entry_name in info.get("entries", []):
            entry_owner[entry_name] = (mod_name, mod_ver)

    groups: dict[tuple[str, str, str], list[str]] = {}
    seen_entries: set[str] = set()
    with zipfile.ZipFile(source) as archive:
        for entry in archive.infolist():
            if entry.is_dir() or (platform == "android" and DEX.fullmatch(entry.filename)):
                continue
            if entry.filename in seen_entries:
                raise ValueError(f"Duplicate entry in source archive {source}: {entry.filename}")
            seen_entries.add(entry.filename)
            key = classify_entry(entry.filename, entry_owner, compose, skiko, version)
            groups.setdefault(key, []).append(entry.filename)

        if (
            ("compose", compose, "") not in groups
            or ("base", version, "") not in groups
            or ("client-runtime", version, "") not in groups
        ):
            raise ValueError(f"Cannot split {source}: missing base metadata, client-runtime, or Compose classes")
        base_members = groups[("base", version, "")]
        if any(m.endswith(".class") or DEX.fullmatch(m) for m in base_members):
            raise ValueError(f"Thin base archive for {source} must be fail-closed metadata only: {base_members}")
        runtime_members = set(groups[("client-runtime", version, "")])
        missing_runtime = [cls for cls in REQUIRED_RUNTIME_CLASSES if cls not in runtime_members]
        if missing_runtime:
            raise ValueError(f"Missing required runtime classes in client-runtime part for {source}: {missing_runtime}")
        if platform == "jvm":
            native_targets = {target for kind, _, target in groups if kind == "skiko"}
            expected = {f"{os_name}-{arch}" for os_name in ("windows", "linux", "macos") for arch in ("x64", "arm64")}
            if ("skia", f"{compose}-{skiko}", "") not in groups or native_targets != expected:
                raise ValueError(f"Unexpected Skia/Skiko targets: {native_targets}")

        parts = []
        for (kind, part_version, target), members in groups.items():
            if kind == "base":
                write_entries(output / source.name, archive, members, None)
                continue
            dex = dex_root / kind if platform == "android" else None
            if dex is not None and any(m.endswith(".class") for m in members):
                if not dex.is_dir() or not tuple(dex.glob("classes*.dex")):
                    raise ValueError(f"Missing Android DEX output for part '{kind}' in {dex}")
            provisional = output / f"{platform}-{kind}-{target}.zip.tmp"
            write_entries(provisional, archive, members, dex)
            digest = sha(provisional)
            part_name = f"rwpp-part-{kind}-{part_version}-{target or platform}-{digest[:16]}.jar"
            provisional.rename(output / part_name)
            parts.append(
                dict(
                    name=kind,
                    version=part_version,
                    target=target,
                    file=part_name,
                    sha256=digest,
                    size=(output / part_name).stat().st_size,
                )
            )
    return sorted(parts, key=lambda part: (part["name"], part["target"]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--compose", required=True)
    parser.add_argument("--skiko", required=True)
    parser.add_argument("--platforms", nargs="+", default=["jvm", "android"], choices=("jvm", "android"))
    parser.add_argument("--optional-jar", action="append", default=[], type=Path)
    parser.add_argument("--root", type=Path, default=Path.cwd())
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if any(not re.fullmatch(r"[0-9A-Za-z.+-]+", value) for value in (args.version, args.compose, args.skiko)):
        parser.error("Invalid artifact version")
    args.output.mkdir(parents=True, exist_ok=True)

    ext_root = args.root / "extensions/rwpp-extension-client/build"
    with tempfile.TemporaryDirectory(dir=args.output.parent) as staging:
        stage = Path(staging)
        manifest = {}
        for platform in args.platforms:
            client = ext_root / f"extensions/rwpp-extension-client-{args.version}-{platform}.jar"
            parts_manifest = ext_root / f"intermediates/extension-parts-manifest-{platform}.json"
            tombstone = ext_root / f"extensions/rwpp-api-legacy-tombstone-{args.version}-{platform}.jar"
            if tombstone.is_file():
                shutil.copy2(tombstone, stage)
            manifest[platform] = split_client(
                client,
                parts_manifest,
                stage,
                platform,
                args.version,
                args.compose,
                args.skiko,
                ext_root / "dex/android-release-parts",
            )
        for optional_jar in args.optional_jar:
            if not optional_jar.is_file():
                raise FileNotFoundError(f"Missing official optional extension archive: {optional_jar}")
            shutil.copy2(optional_jar, stage / optional_jar.name)
        (stage / "rwpp-parts.json").write_text(
            json.dumps({"compose": args.compose, "skiko": args.skiko, "parts": manifest}, indent=2) + "\n",
            encoding="utf-8",
        )
        files = sorted(stage.iterdir())
        (stage / "SHA256SUMS.txt").write_text(
            "".join(f"{sha(path)}  {path.name}\n" for path in files),
            encoding="utf-8",
        )
        names = {path.name for path in stage.iterdir()}
        for path in stage.iterdir():
            path.replace(args.output / path.name)
        for path in args.output.iterdir():
            if path.is_file() and path.name.startswith("rwpp-") and path.name not in names:
                path.unlink()


if __name__ == "__main__":
    main()
