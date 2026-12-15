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
from html.parser import HTMLParser
import os
import shutil
import subprocess
from urllib.parse import quote, unquote
import xml.etree.ElementTree as ET
from pathlib import Path

GROUP = "io.github.rwpp-team"
GROUP_PATH = Path(*GROUP.split("."))
CHECKSUM_ALGORITHMS = ("md5", "sha1", "sha256", "sha512")
CHECKSUM_SUFFIXES = tuple(f".{alg}" for alg in CHECKSUM_ALGORITHMS)
INDEX_FILENAME = "index.html"
KDOC_DIRNAME = "kdoc"
RESERVED_STATIC_DIRS = frozenset({KDOC_DIRNAME})
LEGACY_MANAGED_PREFIXES = ("rwpp-api", "rwpp-client")
POM_NS = {"m": "http://maven.apache.org/POM/4.0.0"}
PAGE_STYLE = """    :root { color-scheme: dark; }
    body { font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; max-width: 1080px; margin: 2rem auto; padding: 0 1.25rem; background: #0f1419; color: #e6edf3; line-height: 1.5; }
    h1, h2 { color: #97bc62; }
    pre { background: #161b22; border: 1px solid #30363d; border-radius: 6px; padding: 1rem; overflow-x: auto; }
    code { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
    table { width: 100%; border-collapse: collapse; margin-top: 1rem; font-size: 0.92rem; }
    th, td { text-align: left; padding: 0.5rem 0.65rem; border-bottom: 1px solid #30363d; }
    th { color: #97bc62; }
    a { color: #79c0ff; text-decoration: none; }
    a:hover { text-decoration: underline; }
    .meta { color: #8b949e; font-size: 0.9rem; }
    .breadcrumbs { color: #8b949e; font-size: 0.92rem; margin: 0.5rem 0 1rem; }
    .variants { margin: 0.75rem 0 1rem; font-size: 0.92rem; }
    .badge { display: inline-block; padding: 0.1rem 0.45rem; border: 1px solid #30363d; border-radius: 4px; background: #161b22; color: #c9d1d9; font-size: 0.82rem; }
    .badge.current { border-color: #97bc62; color: #97bc62; font-weight: 600; }
    .muted { color: #8b949e; }"""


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
    meta_path.write_text(metadata, encoding="utf-8", newline="\n")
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


class HrefCollector(HTMLParser):
    def __init__(self) -> None:
        super().__init__()
        self.hrefs: list[str] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        if tag.lower() != "a":
            return
        for key, value in attrs:
            if key.lower() == "href":
                self.hrefs.append(value or "")


def format_size(num_bytes: int) -> str:
    if num_bytes < 1024:
        return f"{num_bytes} B"
    if num_bytes < 1024 * 1024:
        return f"{num_bytes / 1024:.1f} KB"
    return f"{num_bytes / (1024 * 1024):.2f} MB"


def describe_file_type(name: str) -> str:
    if name.endswith(CHECKSUM_SUFFIXES):
        return "Checksum"
    if name.endswith(".asc"):
        return "Signature"
    if name.endswith("-sources.jar"):
        return "Sources JAR"
    if name.endswith("-javadoc.jar"):
        return "Javadoc JAR"
    if name.endswith(".jar"):
        return "JAR"
    if name.endswith(".aar"):
        return "AAR"
    if name.endswith(".pom"):
        return "POM"
    if name.endswith(".module"):
        return "Gradle Module"
    if name == "maven-metadata.xml":
        return "Maven Metadata"
    if name.endswith(".json"):
        return "JSON"
    return "File"


def primary_artifact_file(ver_dir: Path, artifact_id: str, version: str) -> str | None:
    for ext in (".jar", ".aar", ".pom"):
        candidate = f"{artifact_id}-{version}{ext}"
        if (ver_dir / candidate).is_file():
            return candidate
    return None


def iter_visible_subdirs(target: Path) -> list[Path]:
    """Return all non-hidden Maven subdirectories under target in deterministic sorted order.

    Static sub-sites such as ``kdoc/`` (generated by Kotlin Dokka) are excluded so
    their own ``index.html`` files are never overwritten by Maven directory listings.
    """
    subdirs: list[Path] = []
    for root, dirnames, _ in os.walk(target):
        root_path = Path(root)
        if root_path == target:
            dirnames[:] = sorted(
                d for d in dirnames if not d.startswith(".") and d not in RESERVED_STATIC_DIRS
            )
        else:
            dirnames[:] = sorted(d for d in dirnames if not d.startswith("."))
            subdirs.append(root_path)
    return sorted(subdirs, key=lambda p: p.relative_to(target).as_posix())


def sync_kdoc_site(kdoc_src: Path, target: Path) -> tuple[int, int]:
    """Replace ``<target>/kdoc`` with a freshly generated Dokka HTML directory."""
    if not kdoc_src.is_dir() or not (kdoc_src / INDEX_FILENAME).is_file():
        raise FileNotFoundError(f"Missing Dokka HTML index in {kdoc_src}")
    dst = target / KDOC_DIRNAME
    if dst.exists():
        shutil.rmtree(dst)
    shutil.copytree(kdoc_src, dst)
    file_count = 0
    total_bytes = 0
    for item in dst.rglob("*"):
        if item.is_file():
            file_count += 1
            total_bytes += item.stat().st_size
    return file_count, total_bytes


def verify_kdoc_site(target: Path, versions: dict[str, str], required: bool = False) -> tuple[bool, int]:
    """Verify hosted Dokka HTML under ``<target>/kdoc`` when present or required."""
    kdoc_dir = target / KDOC_DIRNAME
    if not kdoc_dir.is_dir():
        if required:
            raise AssertionError(f"Missing hosted KDoc directory: {kdoc_dir}")
        return False, 0

    root_index = kdoc_dir / INDEX_FILENAME
    if not root_index.is_file():
        raise AssertionError(f"Missing KDoc index page: {root_index}")
    root_text = root_index.read_text(encoding="utf-8", errors="ignore")
    if "Index of <code>/kdoc/</code>" in root_text or "dokka" not in root_text.lower():
        raise AssertionError(f"KDoc index does not appear to be Dokka HTML: {root_index}")

    expected_modules = sorted(k for k in versions if k.startswith("rwpp-api-") and k != "rwpp-api-bom")
    for mod in expected_modules:
        mod_index = kdoc_dir / mod / INDEX_FILENAME
        if not mod_index.is_file():
            raise AssertionError(f"Missing KDoc module index for {mod}: {mod_index}")
        mod_text = mod_index.read_text(encoding="utf-8", errors="ignore")
        if f"Index of <code>/{KDOC_DIRNAME}/" in mod_text:
            raise AssertionError(f"KDoc module index was overwritten by directory listing: {mod_index}")

    file_count = sum(1 for item in kdoc_dir.rglob("*") if item.is_file())
    return True, file_count


def render_index_html(
    target: Path,
    domain: str,
    versions: dict[str, str],
    sizes: dict[str, int],
    updated_iso: str,
) -> str:
    bom_version = versions["rwpp-api-bom"]
    group_posix = GROUP.replace(".", "/")
    target_group_dir = target / GROUP_PATH
    has_kdoc = (target / KDOC_DIRNAME / INDEX_FILENAME).is_file()
    rows = []
    for mod in sorted(k for k in versions if k == "rwpp-api-bom" or k.startswith("rwpp-api-")):
        ver = versions[mod]
        href = f"{group_posix}/{quote(mod)}/{quote(ver)}/"
        if mod == "rwpp-api-bom":
            kind = "BOM"
            mod_size = sizes.get(mod, 0)
            variants_html = f'<a href="{html.escape(href)}"><code>pom</code></a>'
            pom_name = primary_artifact_file(target_group_dir / mod / ver, mod, ver)
            direct_html = (
                f'<a href="{html.escape(href + quote(pom_name))}"><code>.pom</code></a>'
                if pom_name
                else '<span class="muted">—</span>'
            )
            kdoc_cell = '<td class="muted">—</td>' if has_kdoc else ""
        else:
            kind = "UI API" if mod.startswith("rwpp-api-ui-") else "Core API"
            present_variants = [v for v in ("", "-jvm", "-android") if f"{mod}{v}" in sizes]
            mod_size = sum(sizes.get(f"{mod}{v}", 0) for v in present_variants)
            variant_links = []
            direct_links = []
            for v in present_variants:
                variant_artifact = f"{mod}{v}"
                variant_label = v.lstrip("-") or "metadata"
                variant_href = f"{group_posix}/{quote(variant_artifact)}/{quote(ver)}/"
                variant_links.append(
                    f'<a href="{html.escape(variant_href)}"><code>{html.escape(variant_label)}</code></a>'
                )
                primary = primary_artifact_file(target_group_dir / variant_artifact / ver, variant_artifact, ver)
                if primary and v in ("-jvm", "-android"):
                    ext = Path(primary).suffix
                    direct_links.append(
                        f'<a href="{html.escape(variant_href + quote(primary))}"><code>{html.escape(variant_label + ext)}</code></a>'
                    )
            if not direct_links:
                primary = primary_artifact_file(target_group_dir / mod / ver, mod, ver)
                if primary:
                    direct_links.append(
                        f'<a href="{html.escape(href + quote(primary))}"><code>{html.escape(Path(primary).suffix)}</code></a>'
                    )
            variants_html = ", ".join(variant_links)
            direct_html = ", ".join(direct_links) if direct_links else '<span class="muted">—</span>'
            if has_kdoc:
                if (target / KDOC_DIRNAME / mod / INDEX_FILENAME).is_file():
                    kdoc_href = f"{KDOC_DIRNAME}/{quote(mod)}/"
                    kdoc_cell = f'<td><a href="{html.escape(kdoc_href)}"><code>KDoc</code></a></td>'
                else:
                    kdoc_cell = '<td class="muted">—</td>'
            else:
                kdoc_cell = ""
        rows.append(
            f'<tr><td><a href="{html.escape(href)}"><code>{html.escape(mod)}</code></a></td>'
            f"<td>{kind}</td><td><code>{html.escape(ver)}</code></td>"
            f"<td>{variants_html}</td><td>{direct_html}</td>{kdoc_cell}<td>{format_size(mod_size)}</td></tr>"
        )
    total_size = sum(sizes.values())
    kdoc_meta = f' &middot; <a href="{KDOC_DIRNAME}/">API KDoc</a>' if has_kdoc else ""
    kdoc_header = "<th>KDoc</th>" if has_kdoc else ""
    return f"""<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>RWPP Maven Repository</title>
  <style>
{PAGE_STYLE}
  </style>
</head>
<body>
  <h1>RWPP Maven Repository</h1>
  <p class="meta">Host: <code>https://{html.escape(domain)}</code> &middot; Policy: latest release per module only &middot; Updated: {html.escape(updated_iso)} &middot; RWPP payload: {format_size(total_size)} &middot; <a href="io/">Browse repository</a>{kdoc_meta}</p>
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
    <thead><tr><th>Artifact</th><th>Layer</th><th>Latest Version</th><th>Variants</th><th>Direct</th>{kdoc_header}<th>Size</th></tr></thead>
    <tbody>
      {"".join(rows)}
    </tbody>
  </table>
</body>
</html>
"""


def render_variant_switcher(target: Path, directory: Path) -> str:
    """If directory is <group>/<artifact>/<version>/, render links to sibling KMP variants."""
    try:
        rel_group = directory.relative_to(target / GROUP_PATH)
    except ValueError:
        return ""
    if len(rel_group.parts) != 2:
        return ""
    artifact_id, version = rel_group.parts
    if artifact_id.endswith("-jvm"):
        base_mod = artifact_id[: -len("-jvm")]
    elif artifact_id.endswith("-android"):
        base_mod = artifact_id[: -len("-android")]
    else:
        base_mod = artifact_id

    group_dir = target / GROUP_PATH
    candidates = [
        ("metadata", base_mod),
        ("jvm", f"{base_mod}-jvm"),
        ("android", f"{base_mod}-android"),
    ]
    present = [(label, aid) for label, aid in candidates if (group_dir / aid / version).is_dir()]
    if len(present) <= 1:
        return ""

    parts = []
    for label, aid in present:
        if aid == artifact_id:
            parts.append(f'<span class="badge current">{html.escape(label)}</span>')
        else:
            href = f"../../{quote(aid)}/{quote(version)}/"
            parts.append(f'<a class="badge" href="{html.escape(href)}">{html.escape(label)}</a>')
    return f'  <p class="variants">Variants: {" ".join(parts)}</p>\n'


def render_directory_index_html(target: Path, directory: Path, domain: str, updated_iso: str) -> str:
    rel_parts = directory.relative_to(target).parts
    rel_posix = "/".join(rel_parts)

    root_href = "../" * len(rel_parts)
    crumb_items = [f'<a href="{html.escape(root_href)}">{html.escape(domain)}</a>']
    for idx, part in enumerate(rel_parts):
        if idx == len(rel_parts) - 1:
            crumb_items.append(f"<code>{html.escape(part)}</code>")
        else:
            up_href = "../" * (len(rel_parts) - 1 - idx)
            crumb_items.append(f'<a href="{html.escape(up_href)}"><code>{html.escape(part)}</code></a>')
    breadcrumbs_html = " / ".join(crumb_items)

    subdirs = sorted(p for p in directory.iterdir() if p.is_dir() and not p.name.startswith("."))
    files = [
        p
        for p in directory.iterdir()
        if p.is_file() and p.name != INDEX_FILENAME and not p.name.startswith(".")
    ]
    primary_files = sorted(
        (p for p in files if not p.name.endswith(CHECKSUM_SUFFIXES)),
        key=lambda p: p.name,
    )
    checksum_files = sorted(
        (p for p in files if p.name.endswith(CHECKSUM_SUFFIXES)),
        key=lambda p: p.name,
    )

    rows = ['<tr><td><a href="../"><code>../</code></a></td><td class="muted">Parent</td><td class="muted">—</td></tr>']
    for sub in subdirs:
        sub_href = f"{quote(sub.name)}/"
        rows.append(
            f'<tr><td><a href="{html.escape(sub_href)}"><code>{html.escape(sub.name)}/</code></a></td>'
            f'<td>Directory</td><td class="muted">—</td></tr>'
        )
    for item in [*primary_files, *checksum_files]:
        item_href = quote(item.name)
        file_type = describe_file_type(item.name)
        type_cell = f'<td class="muted">{html.escape(file_type)}</td>' if file_type == "Checksum" else f"<td>{html.escape(file_type)}</td>"
        rows.append(
            f'<tr><td><a href="{html.escape(item_href)}"><code>{html.escape(item.name)}</code></a></td>'
            f"{type_cell}<td>{format_size(item.stat().st_size)}</td></tr>"
        )

    variant_switcher = render_variant_switcher(target, directory)
    return f"""<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Index of /{html.escape(rel_posix)}/ - RWPP Maven Repository</title>
  <style>
{PAGE_STYLE}
  </style>
</head>
<body>
  <h1>Index of <code>/{html.escape(rel_posix)}/</code></h1>
  <p class="breadcrumbs">{breadcrumbs_html}</p>
  <p class="meta">Host: <code>https://{html.escape(domain)}</code> &middot; Updated: {html.escape(updated_iso)} &middot; <a href="{html.escape(root_href)}">Repository home</a></p>
{variant_switcher}  <table>
    <thead><tr><th>Name</th><th>Type</th><th>Size</th></tr></thead>
    <tbody>
      {"".join(rows)}
    </tbody>
  </table>
</body>
</html>
"""


def generate_directory_indexes(target: Path, domain: str, updated_iso: str) -> int:
    subdirs = iter_visible_subdirs(target)
    for subdir in subdirs:
        (subdir / INDEX_FILENAME).write_text(
            render_directory_index_html(target, subdir, domain, updated_iso),
            encoding="utf-8",
            newline="\n",
        )
    return len(subdirs)


def measure_hosted_sizes(target: Path, artifacts: dict[str, str]) -> dict[str, int]:
    target_group_dir = target / GROUP_PATH
    sizes: dict[str, int] = {}
    for artifact_id, version in sorted(artifacts.items()):
        ver_dir = target_group_dir / artifact_id / version
        if not ver_dir.is_dir():
            raise FileNotFoundError(f"Missing hosted artifact version directory: {ver_dir}")
        sizes[artifact_id] = sum(
            item.stat().st_size
            for item in ver_dir.iterdir()
            if item.is_file() and item.name != INDEX_FILENAME and not item.name.endswith(CHECKSUM_SUFFIXES)
        )
    return sizes


def sync_repository(
    staging: Path,
    target: Path,
    versions_file: Path,
    domain: str,
    include_android: bool = True,
    kdoc: Path | None = None,
) -> dict[str, int]:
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

    kdoc_info = ""
    if kdoc is not None:
        kdoc_files, kdoc_bytes = sync_kdoc_site(kdoc, target)
        kdoc_info = f" kdocFiles={kdoc_files} kdocBytes={kdoc_bytes} ({format_size(kdoc_bytes)})"

    (target / "CNAME").write_text(f"{domain}\n", encoding="ascii", newline="\n")
    (target / ".nojekyll").write_text("", encoding="ascii", newline="\n")
    (target / ".gitattributes").write_text("* -text\n", encoding="ascii", newline="\n")
    (target / INDEX_FILENAME).write_text(
        render_index_html(target, domain, versions, sizes, updated_iso),
        encoding="utf-8",
        newline="\n",
    )
    dir_indexes = generate_directory_indexes(target, domain, updated_iso)

    total = sum(sizes.values())
    print(
        f"MAVEN_PAGES_SYNC_OK domain={domain} artifacts={len(sizes)} dirIndexes={dir_indexes} "
        f"totalBytes={total} ({format_size(total)}){kdoc_info}"
    )
    return sizes


def sync_kdoc_repository(
    kdoc: Path,
    target: Path,
    versions_file: Path,
    domain: str,
    include_android: bool = True,
) -> tuple[int, int]:
    """Update only ``<target>/kdoc`` and repository index pages, leaving Maven artifacts untouched."""
    versions = parse_module_versions(versions_file)
    artifacts = expected_artifacts(versions, include_android=include_android)
    sizes = measure_hosted_sizes(target, artifacts)
    now = datetime.datetime.now(datetime.timezone.utc)
    updated_iso = now.replace(microsecond=0).isoformat().replace("+00:00", "Z")

    kdoc_files, kdoc_bytes = sync_kdoc_site(kdoc, target)

    (target / "CNAME").write_text(f"{domain}\n", encoding="ascii", newline="\n")
    (target / ".nojekyll").write_text("", encoding="ascii", newline="\n")
    (target / ".gitattributes").write_text("* -text\n", encoding="ascii", newline="\n")
    (target / INDEX_FILENAME).write_text(
        render_index_html(target, domain, versions, sizes, updated_iso),
        encoding="utf-8",
        newline="\n",
    )
    dir_indexes = generate_directory_indexes(target, domain, updated_iso)
    print(
        f"MAVEN_PAGES_SYNC_KDOC_OK domain={domain} artifacts={len(sizes)} dirIndexes={dir_indexes} "
        f"kdocFiles={kdoc_files} kdocBytes={kdoc_bytes} ({format_size(kdoc_bytes)})"
    )
    return kdoc_files, kdoc_bytes


def reindex_repository(target: Path, versions_file: Path, domain: str, include_android: bool = True) -> int:
    versions = parse_module_versions(versions_file)
    artifacts = expected_artifacts(versions, include_android=include_android)
    sizes = measure_hosted_sizes(target, artifacts)
    now = datetime.datetime.now(datetime.timezone.utc)
    updated_iso = now.replace(microsecond=0).isoformat().replace("+00:00", "Z")

    (target / "CNAME").write_text(f"{domain}\n", encoding="ascii", newline="\n")
    (target / ".nojekyll").write_text("", encoding="ascii", newline="\n")
    (target / ".gitattributes").write_text("* -text\n", encoding="ascii", newline="\n")
    (target / INDEX_FILENAME).write_text(
        render_index_html(target, domain, versions, sizes, updated_iso),
        encoding="utf-8",
        newline="\n",
    )
    dir_indexes = generate_directory_indexes(target, domain, updated_iso)
    print(f"MAVEN_PAGES_REINDEX_OK domain={domain} artifacts={len(sizes)} dirIndexes={dir_indexes}")
    return dir_indexes


def verify_index_links(target: Path) -> tuple[int, int]:
    root_resolved = target.resolve()
    directories = [target, *iter_visible_subdirs(target)]
    verified_links = 0
    for directory in directories:
        index_path = directory / INDEX_FILENAME
        if not index_path.is_file():
            raise AssertionError(f"Missing directory index page: {index_path}")
        parser = HrefCollector()
        parser.feed(index_path.read_text(encoding="utf-8"))
        for raw_href in parser.hrefs:
            if not raw_href:
                raise AssertionError(f"Empty href in {index_path}")
            if raw_href.startswith(("http://", "https://", "mailto:", "#")):
                continue
            rel_href = unquote(raw_href.split("#", 1)[0].split("?", 1)[0])
            resolved = (directory / rel_href).resolve()
            try:
                resolved.relative_to(root_resolved)
            except ValueError as exc:
                raise AssertionError(f"Link escapes repository root in {index_path}: {raw_href}") from exc
            if rel_href.endswith("/"):
                if not resolved.is_dir():
                    raise AssertionError(f"Broken directory link in {index_path}: {raw_href}")
                if not (resolved / INDEX_FILENAME).is_file():
                    raise AssertionError(f"Directory link target missing {INDEX_FILENAME} in {index_path}: {raw_href}")
            else:
                if not resolved.is_file():
                    raise AssertionError(f"Broken file link in {index_path}: {raw_href}")
            verified_links += 1
    return len(directories) - 1, verified_links


def verify_repository(
    target: Path,
    versions_file: Path,
    domain: str,
    include_android: bool = True,
    require_kdoc: bool = False,
) -> None:
    versions = parse_module_versions(versions_file)
    artifacts = expected_artifacts(versions, include_android=include_android)

    cname = (target / "CNAME").read_text(encoding="ascii").strip()
    if cname != domain:
        raise AssertionError(f"CNAME mismatch: {cname!r} != {domain!r}")
    if not (target / ".nojekyll").is_file():
        raise AssertionError("Missing .nojekyll")
    if not (target / INDEX_FILENAME).is_file():
        raise AssertionError(f"Missing {INDEX_FILENAME}")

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
        for alg in CHECKSUM_ALGORITHMS:
            if (ver_dir / f"{INDEX_FILENAME}.{alg}").exists():
                raise AssertionError(f"Unexpected checksum for {INDEX_FILENAME}: {ver_dir / f'{INDEX_FILENAME}.{alg}'}")
        for f in ver_dir.iterdir():
            if not f.is_file() or f.name == INDEX_FILENAME or f.name.endswith(CHECKSUM_SUFFIXES):
                continue
            for alg in CHECKSUM_ALGORITHMS:
                expected_hash = hashlib.new(alg, f.read_bytes()).hexdigest()
                actual_hash = f.with_name(f.name + f".{alg}").read_text(encoding="ascii").strip()
                if actual_hash != expected_hash:
                    raise AssertionError(f"Checksum mismatch on {f}.{alg}")

    dir_indexes, verified_links = verify_index_links(target)
    has_kdoc, kdoc_files = verify_kdoc_site(target, versions, required=require_kdoc)
    kdoc_status = f"kdocFiles={kdoc_files}" if has_kdoc else "kdoc=absent"
    print(
        f"MAVEN_PAGES_VERIFY_OK domain={domain} artifacts={len(artifacts)} "
        f"dirIndexes={dir_indexes} verifiedLinks={verified_links} {kdoc_status} latestOnly=true"
    )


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

    for cmd in ("sync", "sync-kdoc", "reindex", "verify"):
        p = sub.add_parser(cmd)
        if cmd == "sync":
            p.add_argument("--staging", type=Path, required=True)
            p.add_argument("--kdoc", type=Path, default=None)
        elif cmd == "sync-kdoc":
            p.add_argument("--kdoc", type=Path, required=True)
        p.add_argument("--target", type=Path, required=True)
        p.add_argument("--versions", type=Path, required=True)
        p.add_argument("--domain", default="maven.rwpp-team.top")
        p.add_argument("--jvm-only", action="store_true")
        if cmd != "sync-kdoc":
            p.add_argument("--require-kdoc", action="store_true")

    d = sub.add_parser("deploy")
    d.add_argument("--repo", type=Path, required=True)
    d.add_argument("--branch", default="main")
    d.add_argument("--message", required=True)
    d.add_argument("--dry-run", action="store_true")

    args = parser.parse_args()
    if args.command == "sync":
        sync_repository(
            args.staging,
            args.target,
            args.versions,
            args.domain,
            include_android=not args.jvm_only,
            kdoc=args.kdoc,
        )
        verify_repository(
            args.target,
            args.versions,
            args.domain,
            include_android=not args.jvm_only,
            require_kdoc=args.require_kdoc or args.kdoc is not None,
        )
    elif args.command == "sync-kdoc":
        sync_kdoc_repository(
            args.kdoc,
            args.target,
            args.versions,
            args.domain,
            include_android=not args.jvm_only,
        )
        verify_repository(
            args.target,
            args.versions,
            args.domain,
            include_android=not args.jvm_only,
            require_kdoc=True,
        )
    elif args.command == "reindex":
        reindex_repository(args.target, args.versions, args.domain, include_android=not args.jvm_only)
        verify_repository(
            args.target,
            args.versions,
            args.domain,
            include_android=not args.jvm_only,
            require_kdoc=args.require_kdoc,
        )
    elif args.command == "verify":
        verify_repository(
            args.target,
            args.versions,
            args.domain,
            include_android=not args.jvm_only,
            require_kdoc=args.require_kdoc,
        )
    elif args.command == "deploy":
        deploy_orphan_branch(args.repo, args.branch, args.message, push=not args.dry_run)


if __name__ == "__main__":
    main()
