#!/usr/bin/env python3
"""Maintain a latest-only self-hosted GitHub Pages Maven repository (maven.rwpp-team.top).

Only the newest version of each RWPP API / UI API / BOM module is retained so the
GitHub Pages repository stays compact. Unrelated artifacts already hosted in the
same repository (for example RWML) are preserved untouched. Deployment uses a
single-commit orphan force-push so Git history never accumulates superseded JARs.
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import html
import shutil
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

GROUP = "io.github.rwpp-team"
GROUP_PATH = Path(*GROUP.split("."))
CHECKSUM_ALGORITHMS = ("md5", "sha1", "sha256", "sha512")
CHECKSUM_SUFFIXES = tuple(f".{alg}" for alg in CHECKSUM_ALGORITHMS)
LEGACY_MANAGED_PREFIXES = ("rwpp-api", "rwpp-client")
POM_NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def parse_module_versions(path: Path) -> dict[str, str]:
    versions: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        versions[key.strip()] = value.strip()
    return versions


def expected_artifacts(versions: dict[str, str], include_android: bool = True) -> dict[str, str]:
    """Return mapping of artifactId -> latest version for BOM and all modular APIs."""
    result: dict[str, str] = {}
    bom_ver = versions.get("rwpp-api-bom")
    if not bom_ver:
        raise ValueError("Missing rwpp-api-bom in module-versions.properties")
    result["rwpp-api-bom"] = bom_ver

    variants = ("", "-jvm", "-android") if include_android else ("", "-jvm")
    for mod, ver in sorted(versions.items()):
        if not mod.startswith("rwpp-api-") or mod == "rwpp-api-bom":
            continue
        for suffix in variants:
            result[f"{mod}{suffix}"] = ver
    return result


def is_rwpp_managed_artifact(artifact_id: str) -> bool:
    return (
        artifact_id == "rwpp-api-bom"
        or artifact_id == "rwpp-api"
        or artifact_id == "rwpp-client"
        or artifact_id.startswith("rwpp-api-")
        or artifact_id.startswith("rwpp-client-")
    )


def write_checksums(path: Path) -> None:
    data = path.read_bytes()
    for alg in CHECKSUM_ALGORITHMS:
        digest = hashlib.new(alg, data).hexdigest()
        path.with_name(path.name + f".{alg}").write_text(digest, encoding="ascii")


def write_maven_metadata(artifact_dir: Path, artifact_id: str, version: str, timestamp: str) -> None:
    metadata = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        "<metadata>\n"
        f"  <groupId>{GROUP}</groupId>\n"
        f"  <artifactId>{artifact_id}</artifactId>\n"
        "  <versioning>\n"
        f"    <latest>{version}</latest>\n"
        f"    <release>{version}</release>\n"
        "    <versions>\n"
        f"      <version>{version}</version>\n"
        "    </versions>\n"
        f"    <lastUpdated>{timestamp}</lastUpdated>\n"
        "  </versioning>\n"
        "</metadata>\n"
    )
    meta_path = artifact_dir / "maven-metadata.xml"
    meta_path.write_text(metadata, encoding="utf-8")
    write_checksums(meta_path)


def verify_and_copy_artifact(staging: Path, target_group_dir: Path, artifact_id: str, version: str, timestamp: str) -> int:
    src_version_dir = staging / GROUP_PATH / artifact_id / version
    if not src_version_dir.is_dir():
        raise FileNotFoundError(f"Missing staged artifact directory: {src_version_dir}")

    pom_file = src_version_dir / f"{artifact_id}-{version}.pom"
    if not pom_file.is_file():
        raise FileNotFoundError(f"Missing POM: {pom_file}")

    pom = ET.fromstring(pom_file.read_text(encoding="utf-8"))
    coords = tuple(pom.findtext(f"m:{tag}", namespaces=POM_NS) for tag in ("groupId", "artifactId", "version"))
    if coords != (GROUP, artifact_id, version):
        raise ValueError(f"POM coordinate mismatch in {pom_file}: {coords} != {(GROUP, artifact_id, version)}")

    dst_artifact_dir = target_group_dir / artifact_id
    if dst_artifact_dir.exists():
        shutil.rmtree(dst_artifact_dir)
    dst_version_dir = dst_artifact_dir / version
    dst_version_dir.mkdir(parents=True, exist_ok=True)

    total_bytes = 0
    for item in sorted(src_version_dir.iterdir()):
        if not item.is_file():
            continue
        if item.name.endswith(CHECKSUM_SUFFIXES) or ".asc." in item.name:
            continue
        dst_file = dst_version_dir / item.name
        shutil.copy2(item, dst_file)
        write_checksums(dst_file)
        total_bytes += dst_file.stat().st_size

    write_maven_metadata(dst_artifact_dir, artifact_id, version, timestamp)
    return total_bytes


def format_size(num_bytes: int) -> str:
    if num_bytes < 1024:
        return f"{num_bytes} B"
    if num_bytes < 1024 * 1024:
        return f"{num_bytes / 1024:.1f} KB"
    return f"{num_bytes / (1024 * 1024):.2f} MB"


def render_index_html(domain: str, versions: dict[str, str], sizes: dict[str, int], updated_iso: str) -> str:
    bom_version = versions["rwpp-api-bom"]
    rows = []
    for mod in sorted(k for k in versions if k == "rwpp-api-bom" or k.startswith("rwpp-api-")):
        ver = versions[mod]
        if mod == "rwpp-api-bom":
            kind = "BOM"
            mod_size = sizes.get(mod, 0)
            variants_html = "<code>pom</code>"
        else:
            kind = "UI API" if mod.startswith("rwpp-api-ui-") else "Core API"
            present_variants = [v for v in ("", "-jvm", "-android") if f"{mod}{v}" in sizes]
            mod_size = sum(sizes.get(f"{mod}{v}", 0) for v in present_variants)
            variants_html = ", ".join(
                f"<code>{html.escape(v.lstrip('-') or 'metadata')}</code>" for v in present_variants
            )
        href = f"{GROUP.replace('.', '/')}/{mod}/{ver}/"
        rows.append(
            f"<tr><td><a href=\"{html.escape(href)}\"><code>{html.escape(mod)}</code></a></td>"
            f"<td>{kind}</td><td><code>{html.escape(ver)}</code></td>"
            f"<td>{variants_html}</td><td>{format_size(mod_size)}</td></tr>"
        )
    total_size = sum(sizes.values())
    return f"""<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>RWPP Maven Repository</title>
  <style>
    :root {{ color-scheme: dark; }}
    body {{ font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; max-width: 980px; margin: 2rem auto; padding: 0 1.25rem; background: #0f1419; color: #e6edf3; line-height: 1.5; }}
    h1, h2 {{ color: #97bc62; }}
    pre {{ background: #161b22; border: 1px solid #30363d; border-radius: 6px; padding: 1rem; overflow-x: auto; }}
    code {{ font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }}
    table {{ width: 100%; border-collapse: collapse; margin-top: 1rem; font-size: 0.92rem; }}
    th, td {{ text-align: left; padding: 0.5rem 0.65rem; border-bottom: 1px solid #30363d; }}
    th {{ color: #97bc62; }}
    a {{ color: #79c0ff; text-decoration: none; }}
    a:hover {{ text-decoration: underline; }}
    .meta {{ color: #8b949e; font-size: 0.9rem; }}
  </style>
</head>
<body>
  <h1>RWPP Maven Repository</h1>
  <p class="meta">Host: <code>https://{html.escape(domain)}</code> &middot; Policy: latest release per module only &middot; Updated: {html.escape(updated_iso)} &middot; RWPP payload: {format_size(total_size)}</p>
  <h2>Gradle (Kotlin DSL)</h2>
  <pre><code>repositories {{
    maven("https://{html.escape(domain)}")
    mavenCentral()
}}

dependencies {{
    implementation(platform("io.github.rwpp-team:rwpp-api-bom:{html.escape(bom_version)}"))
    compileOnly("io.github.rwpp-team:rwpp-api-core")
    compileOnly("io.github.rwpp-team:rwpp-api-event")
    compileOnly("io.github.rwpp-team:rwpp-api-game")
}}</code></pre>
  <h2>Hosted RWPP Artifacts ({len(rows)} modules)</h2>
  <table>
    <thead><tr><th>Artifact</th><th>Layer</th><th>Latest Version</th><th>Variants</th><th>Size</th></tr></thead>
    <tbody>
      {"".join(rows)}
    </tbody>
  </table>
</body>
</html>
"""


def sync_repository(staging: Path, target: Path, versions_file: Path, domain: str, include_android: bool = True) -> dict[str, int]:
    versions = parse_module_versions(versions_file)
    artifacts = expected_artifacts(versions, include_android=include_android)

    target.mkdir(parents=True, exist_ok=True)
    target_group_dir = target / GROUP_PATH
    target_group_dir.mkdir(parents=True, exist_ok=True)

    # Remove any retired or old RWPP artifacts (preserving unrelated coordinates such as RWML).
    for existing in sorted(target_group_dir.iterdir()):
        if existing.is_dir() and is_rwpp_managed_artifact(existing.name) and existing.name not in artifacts:
            shutil.rmtree(existing)

    now = datetime.datetime.now(datetime.timezone.utc)
    timestamp = now.strftime("%Y%m%d%H%M%S")
    updated_iso = now.replace(microsecond=0).isoformat().replace("+00:00", "Z")

    sizes: dict[str, int] = {}
    for artifact_id, version in sorted(artifacts.items()):
        sizes[artifact_id] = verify_and_copy_artifact(staging, target_group_dir, artifact_id, version, timestamp)

    (target / "CNAME").write_text(f"{domain}\n", encoding="ascii")
    (target / ".nojekyll").write_text("", encoding="ascii")
    (target / ".gitattributes").write_text("* -text\n", encoding="ascii")
    (target / "index.html").write_text(render_index_html(domain, versions, sizes, updated_iso), encoding="utf-8")

    total = sum(sizes.values())
    print(f"MAVEN_PAGES_SYNC_OK domain={domain} artifacts={len(sizes)} totalBytes={total} ({format_size(total)})")
    return sizes


def verify_repository(target: Path, versions_file: Path, domain: str, include_android: bool = True) -> None:
    versions = parse_module_versions(versions_file)
    artifacts = expected_artifacts(versions, include_android=include_android)

    cname = (target / "CNAME").read_text(encoding="ascii").strip()
    if cname != domain:
        raise AssertionError(f"CNAME mismatch: {cname!r} != {domain!r}")
    if not (target / ".nojekyll").is_file():
        raise AssertionError("Missing .nojekyll")
    if not (target / "index.html").is_file():
        raise AssertionError("Missing index.html")

    target_group_dir = target / GROUP_PATH
    for existing in target_group_dir.iterdir():
        if existing.is_dir() and is_rwpp_managed_artifact(existing.name):
            if existing.name not in artifacts:
                raise AssertionError(f"Stale RWPP artifact not pruned: {existing.name}")
            version_dirs = [p.name for p in existing.iterdir() if p.is_dir()]
            if version_dirs != [artifacts[existing.name]]:
                raise AssertionError(
                    f"Expected only latest version {artifacts[existing.name]} for {existing.name}, found {version_dirs}"
                )

    for artifact_id, version in sorted(artifacts.items()):
        art_dir = target_group_dir / artifact_id
        ver_dir = art_dir / version
        meta_path = art_dir / "maven-metadata.xml"
        if not meta_path.is_file():
            raise AssertionError(f"Missing {meta_path}")
        meta = ET.fromstring(meta_path.read_text(encoding="utf-8"))
        listed = [el.text for el in meta.findall("./versioning/versions/version")]
        if listed != [version] or meta.findtext("./versioning/latest") != version or meta.findtext("./versioning/release") != version:
            raise AssertionError(f"Invalid maven-metadata.xml for {artifact_id}: versions={listed}")
        for alg in CHECKSUM_ALGORITHMS:
            expected_hash = hashlib.new(alg, meta_path.read_bytes()).hexdigest()
            actual_hash = meta_path.with_name(f"maven-metadata.xml.{alg}").read_text(encoding="ascii").strip()
            if actual_hash != expected_hash:
                raise AssertionError(f"Checksum mismatch on {meta_path}.{alg}")

        pom = ver_dir / f"{artifact_id}-{version}.pom"
        if not pom.is_file():
            raise AssertionError(f"Missing POM: {pom}")
        for f in ver_dir.iterdir():
            if not f.is_file() or f.name.endswith(CHECKSUM_SUFFIXES):
                continue
            for alg in CHECKSUM_ALGORITHMS:
                expected_hash = hashlib.new(alg, f.read_bytes()).hexdigest()
                actual_hash = f.with_name(f.name + f".{alg}").read_text(encoding="ascii").strip()
                if actual_hash != expected_hash:
                    raise AssertionError(f"Checksum mismatch on {f}.{alg}")

    print(f"MAVEN_PAGES_VERIFY_OK domain={domain} artifacts={len(artifacts)} latestOnly=true")


def deploy_orphan_branch(repo_dir: Path, branch: str, message: str, push: bool) -> None:
    def git(*args: str) -> None:
        subprocess.run(["git", *args], cwd=repo_dir, check=True)

    orphan = f"publish-{branch}-tmp"
    git("config", "user.name", "RWPP Release Bot")
    git("config", "user.email", "1225327866@qq.com")
    git("checkout", "--orphan", orphan)
    git("add", "-A")
    git("commit", "-m", message)
    git("branch", "-M", orphan, branch)
    if push:
        git("push", "--force", "origin", branch)
    print(f"MAVEN_PAGES_DEPLOY_OK branch={branch} pushed={push}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    for cmd in ("sync", "verify"):
        p = sub.add_parser(cmd)
        if cmd == "sync":
            p.add_argument("--staging", type=Path, required=True)
        p.add_argument("--target", type=Path, required=True)
        p.add_argument("--versions", type=Path, required=True)
        p.add_argument("--domain", default="maven.rwpp-team.top")
        p.add_argument("--jvm-only", action="store_true")

    d = sub.add_parser("deploy")
    d.add_argument("--repo", type=Path, required=True)
    d.add_argument("--branch", default="main")
    d.add_argument("--message", required=True)
    d.add_argument("--dry-run", action="store_true")

    args = parser.parse_args()
    if args.command == "sync":
        sync_repository(args.staging, args.target, args.versions, args.domain, include_android=not args.jvm_only)
        verify_repository(args.target, args.versions, args.domain, include_android=not args.jvm_only)
    elif args.command == "verify":
        verify_repository(args.target, args.versions, args.domain, include_android=not args.jvm_only)
    elif args.command == "deploy":
        deploy_orphan_branch(args.repo, args.branch, args.message, push=not args.dry_run)


if __name__ == "__main__":
    main()
