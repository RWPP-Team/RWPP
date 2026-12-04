#!/usr/bin/env python3
"""Publish the verified release archives to Cloudflare R2 and refresh the runtime registry.

Stable releases also have GitHub fallback links. Preview archives are uploaded
to R2 only. Shared runtime fragments retain their content-addressed names.

Required environment:
    R2_ENDPOINT           https://<account>.r2.cloudflarestorage.com
    R2_ACCESS_KEY_ID      R2 S3 access key id
    R2_SECRET_ACCESS_KEY  R2 S3 secret access key
    RELEASE_TAG           release tag, for example v2.0.0-beta04
    GITHUB_REPOSITORY     owner/repo, used for the fallback address

Optional environment:
    RELEASE_CHANNEL       stable (default) or preview
    R2_BUCKET             defaults to rwpp
    ASSETS_DIR            defaults to release-assets
    REGISTRY_KEY          defaults to extensions/registry.json

Usage:
    python3 scripts/publish-r2.py [--dry-run]
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import hmac
import json
import os
import pathlib
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

REGION = "auto"
SERVICE = "s3"
ARCHIVE_BASE = "https://rwpp-team.top/api/archives"
ENTRY_ID = "io.github.rwpp"
DESCRIPTOR = "META-INF/extension.properties"
PLATFORM_ORDER = ("jvm", "android")
ARTIFACT_ORDER = ("rwpp-api", "rwpp-client")
MANAGED_NAME = re.compile(r"rwpp-(?:(?:api|client)-[0-9A-Za-z.+-]+-(?:jvm|android)\.jar|"
                          r"(?:compose|skia|skiko)-[0-9A-Za-z.+-]+-[0-9a-f]{16}\.jar)")
FRAGMENT_NAME = re.compile(r"rwpp-(?:compose|skia|skiko)-[0-9A-Za-z.+-]+-[0-9a-f]{16}\.jar")
RUNTIME_TAG = "rwpp-runtimes"
# RWML 1.0.5 can browse preview-only entries. Keep 2.0.2 and its parts
# downloadable from existing archive links, but stop offering it as stable.
RETIRED_STABLE_BY_PREVIEW = {"2.1.0-rc02": "2.0.2"}


def required(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise SystemExit(f"missing environment variable: {name}")
    return value


ENDPOINT = os.environ.get("R2_ENDPOINT", "").rstrip("/")
ACCESS_KEY = os.environ.get("R2_ACCESS_KEY_ID", "")
SECRET_KEY = os.environ.get("R2_SECRET_ACCESS_KEY", "")
BUCKET = os.environ.get("R2_BUCKET", "rwpp").strip() or "rwpp"


def hmac_sha256(key: bytes, message: str) -> bytes:
    return hmac.new(key, message.encode("utf-8"), hashlib.sha256).digest()


def signed_headers(method: str, canonical_uri: str, canonical_query: str,
                   payload_hash: str, extra: dict[str, str] | None = None) -> dict[str, str]:
    host = urllib.parse.urlsplit(ENDPOINT).netloc
    now = datetime.datetime.now(datetime.timezone.utc)
    amz_date = now.strftime("%Y%m%dT%H%M%SZ")
    date_stamp = now.strftime("%Y%m%d")
    headers = {
        "host": host,
        "x-amz-content-sha256": payload_hash,
        "x-amz-date": amz_date,
    }
    if extra:
        headers.update({key.lower(): value for key, value in extra.items()})
    canonical_headers = "".join(f"{key}:{headers[key].strip()}\n" for key in sorted(headers))
    signed = ";".join(sorted(headers))
    canonical_request = "\n".join([
        method, canonical_uri, canonical_query, canonical_headers, signed, payload_hash,
    ])
    scope = f"{date_stamp}/{REGION}/{SERVICE}/aws4_request"
    string_to_sign = "\n".join([
        "AWS4-HMAC-SHA256", amz_date, scope,
        hashlib.sha256(canonical_request.encode("utf-8")).hexdigest(),
    ])
    key = hmac_sha256(("AWS4" + SECRET_KEY).encode("utf-8"), date_stamp)
    for part in (REGION, SERVICE, "aws4_request"):
        key = hmac_sha256(key, part)
    signature = hmac.new(key, string_to_sign.encode("utf-8"), hashlib.sha256).hexdigest()
    headers = {key: value for key, value in headers.items() if key != "host"}
    headers["Authorization"] = (
        f"AWS4-HMAC-SHA256 Credential={ACCESS_KEY}/{scope}, "
        f"SignedHeaders={signed}, Signature={signature}"
    )
    return headers


def s3_request(method: str, key: str, body: bytes | None = None,
               content_type: str | None = None, attempts: int = 3) -> tuple[int, bytes]:
    canonical_uri = "/" + BUCKET + "/" + urllib.parse.quote(key, safe="/")
    payload = body if body is not None else b""
    payload_hash = hashlib.sha256(payload).hexdigest()
    extra = {"Content-Type": content_type} if content_type else None
    last_error: Exception | None = None
    for attempt in range(attempts):
        # Sign each attempt: the x-amz-date header must stay inside R2's clock window.
        headers = signed_headers(method, canonical_uri, "", payload_hash, extra)
        request = urllib.request.Request(
            ENDPOINT + canonical_uri,
            data=body,
            headers=headers,
            method=method,
        )
        try:
            with urllib.request.urlopen(request, timeout=900) as response:
                return response.status, response.read()
        except urllib.error.HTTPError as error:
            status, response_body = error.code, error.read()
            if 500 <= status < 600 and attempt + 1 < attempts:
                print(f"retry {method} {key}: HTTP {status}", file=sys.stderr)
                time.sleep(2 ** attempt)
                continue
            return status, response_body
        except (urllib.error.URLError, TimeoutError, OSError) as error:
            last_error = error
            if attempt + 1 < attempts:
                print(f"retry {method} {key}: {type(error).__name__}", file=sys.stderr)
                time.sleep(2 ** attempt)
                continue
    raise SystemExit(f"{method} {key} failed after {attempts} attempts: {last_error}")


def ok(status: int, body: bytes, action: str) -> None:
    if not 200 <= status < 300:
        raise SystemExit(f"{action} failed: HTTP {status} {body[:400].decode('utf-8', 'replace')}")


def digest(path: pathlib.Path) -> tuple[str, int]:
    value = hashlib.sha256()
    size = 0
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            value.update(chunk)
            size += len(chunk)
    return value.hexdigest(), size


def descriptor(path: pathlib.Path) -> dict[str, str]:
    with zipfile.ZipFile(path) as archive:
        raw = archive.read(DESCRIPTOR)
    properties = {}
    for line in raw.decode("utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            properties[key.strip()] = value.strip()
    if not properties.get("id") or not properties.get("version"):
        raise SystemExit(f"{path.name} declares no id or version")
    return properties


def collect(assets: pathlib.Path, version: str) -> list[tuple[str, pathlib.Path, dict[str, str], str, int]]:
    found = []
    for platform in PLATFORM_ORDER:
        for prefix in ARTIFACT_ORDER:
            matches = sorted(assets.glob(f"{prefix}-*-{platform}.jar"))
            if len(matches) != 1:
                raise SystemExit(f"expected one {prefix}-*-{platform}.jar, found {matches}")
            path = matches[0]
            properties = descriptor(path)
            if properties["version"] != version:
                raise SystemExit(f"{path.name} declares {properties['version']}, expected {version}")
            sha, size = digest(path)
            found.append((platform, path, properties, sha, size))
    return found


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--dry-run", action="store_true", help="compute the registry without writing to R2")
    mode.add_argument("--print-version", action="store_true", help="print the archive version without contacting R2")
    arguments = parser.parse_args()
    tag = required("RELEASE_TAG")
    channel = os.environ.get("RELEASE_CHANNEL", "stable")
    tag_pattern = r"v[0-9]+(?:\.[0-9]+)+"
    if channel == "preview":
        tag_pattern += r"(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?"
    if channel not in ("stable", "preview") or not re.fullmatch(tag_pattern, tag):
        raise SystemExit(f"Invalid {channel} release tag: {tag}")
    version = tag[1:]
    if channel == "preview" and "-" not in version:
        version += "-preview"
    if arguments.print_version:
        print(version)
        return 0

    local_input = os.environ.get("DRY_RUN_REGISTRY") if arguments.dry_run else None
    required_env = () if local_input else ("R2_ENDPOINT", "R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY")
    for name in required_env:
        required(name)

    repository = required("GITHUB_REPOSITORY")
    assets = pathlib.Path(os.environ.get("ASSETS_DIR", "release-assets"))
    registry_key = os.environ.get("REGISTRY_KEY", "extensions/registry.json")
    github_base = f"https://github.com/{repository}/releases/download/{tag}"
    runtime_base = f"https://github.com/{repository}/releases/download/{RUNTIME_TAG}"

    archives = collect(assets, version)
    split = json.loads((assets / "rwpp-parts.json").read_text(encoding="utf-8"))
    if local_input:
        body = pathlib.Path(local_input).read_bytes()
    else:
        status, body = s3_request("GET", registry_key)
        ok(status, body, f"read {registry_key}")
    registry = json.loads(body)

    entries = registry.get("extensions")
    if not isinstance(entries, list):
        raise SystemExit("registry has no extensions array")
    stable_entry = next((item for item in entries if item.get("id") == ENTRY_ID), None)
    previews = registry.get("previews", [])
    if not isinstance(previews, list):
        raise SystemExit("registry previews must be an array")
    archived = registry.get("archivedExtensions", [])
    if not isinstance(archived, list):
        raise SystemExit("registry archivedExtensions must be an array")
    preview_entry = next((item for item in previews if item.get("id") == ENTRY_ID), None)
    template = stable_entry or preview_entry
    if template is None:
        raise SystemExit(f"registry has no entry for {ENTRY_ID}")
    if channel == "preview":
        entry = preview_entry
        if entry is None:
            entry = {key: value for key, value in template.items() if key != "artifacts"}
            previews.append(entry)
        registry["previews"] = previews
        retired_version = RETIRED_STABLE_BY_PREVIEW.get(version)
        if retired_version is not None and stable_entry is not None and stable_entry.get("version") == retired_version:
            entries.remove(stable_entry)
            archived.append(stable_entry)
            registry["archivedExtensions"] = archived
            print(f"Archived stable RWPP {stable_entry['version']} outside the install catalog")
    else:
        entry = stable_entry
        if entry is None:
            entry = {key: value for key, value in template.items() if key != "artifacts"}
            entries.append(entry)

    artifacts = []
    sources = {}
    fragments = {}
    old_files = managed_names(entry)
    for platform, path, properties, sha, size in archives:
        name = path.name
        artifact = {
            "id": properties["id"],
            "platform": platform,
            "url": f"{ARCHIVE_BASE}/{urllib.parse.quote(name)}",
            "sha256": sha,
            "size": size,
        }
        if properties["id"] == ENTRY_ID:
            artifact["parts"] = []
            for part in split["parts"][platform]:
                file = part["file"]
                if not FRAGMENT_NAME.fullmatch(file):
                    raise SystemExit(f"Invalid fragment filename: {file}")
                path_part = assets / file
                if digest(path_part) != (part["sha256"], part["size"]):
                    raise SystemExit(f"Fragment does not match manifest: {file}")
                fragments[file] = path_part
                sources[file] = {"size": part["size"], "sha256": part["sha256"]}
                if channel == "stable":
                    sources[file]["github"] = f"{runtime_base}/{urllib.parse.quote(file)}"
                artifact["parts"].append({key: part[key] for key in
                                          ("name", "version", "target", "sha256", "size")} |
                                         {"url": f"{ARCHIVE_BASE}/{urllib.parse.quote(file)}"})
        artifacts.append(artifact)
        sources[name] = {"size": size, "sha256": sha}
        if channel == "stable":
            sources[name]["github"] = f"{github_base}/{urllib.parse.quote(name)}"
        print(f"{platform:7} {properties['id']:24} {size:>10} bytes  {sha[:12]}…")

    entry["version"] = version
    api_versions = [properties.get("apiVersion") for _, _, properties, _, _ in archives if properties.get("apiVersion")]
    if api_versions:
        entry["apiVersion"] = api_versions[0]
    entry["platforms"] = list(PLATFORM_ORDER)
    entry["updatedAt"] = datetime.date.today().isoformat()
    entry["artifacts"] = artifacts
    entry["composeVersion"] = split["compose"]
    entry["skikoVersion"] = split["skiko"]
    obsolete = old_files - set().union(*(managed_names(item) for item in (*entries, *previews, *archived)))
    old_sources = registry.get("sources", {})
    stable_files = set().union(*(managed_names(item) for item in (*entries, *archived)))
    for name in sources.keys() & stable_files:
        previous = old_sources.get(name, {})
        if previous.get("sha256") == sources[name]["sha256"] and previous.get("github"):
            sources[name].setdefault("github", previous["github"])
    registry["sources"] = {name: value for name, value in old_sources.items()
                           if name not in obsolete} | sources
    registry["generatedAt"] = (
        datetime.datetime.now(datetime.timezone.utc)
        .replace(microsecond=0).isoformat().replace("+00:00", "Z")
    )

    payload = (json.dumps(registry, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    github_retirement = retired_github_assets(obsolete, old_sources, repository, tag) if channel == "stable" else []
    print(f"registry: {entry['version']}, {len(artifacts)} archives, {len(payload)} bytes")
    if arguments.dry_run:
        dump = os.environ.get("DRY_RUN_PAYLOAD")
        if dump:
            pathlib.Path(dump).write_bytes(payload)
        print(f"dry run: nothing written. Obsolete RWPP archives: {sorted(obsolete)}")
        print(f"GitHub retirement: {github_retirement}")
        return 0

    for name, path in fragments.items():
        status, body = s3_request("HEAD", f"extensions/{name}")
        if status == 404:
            status, body = s3_request("PUT", f"extensions/{name}", path.read_bytes(), "application/java-archive")
            ok(status, body, f"upload {name}")
        else:
            ok(status, body, f"check {name}")

    for platform, path, _, _, size in archives:
        status, body = s3_request("PUT", f"extensions/{path.name}", path.read_bytes(),
                                  "application/java-archive")
        ok(status, body, f"upload {path.name}")
        print(f"PUT extensions/{path.name}: {size} bytes HTTP {status}")

    status, body = s3_request("PUT", registry_key, payload, "application/json")
    ok(status, body, f"write {registry_key}")
    wanted = hashlib.sha256(payload).hexdigest()
    status, readback = s3_request("GET", registry_key)
    ok(status, readback, f"read back {registry_key}")
    if hashlib.sha256(readback).hexdigest() != wanted:
        raise SystemExit("registry read-back digest mismatch")
    for name in sorted(obsolete):
        status, body = s3_request("DELETE", f"extensions/{name}")
        if status != 404:
            ok(status, body, f"retire {name}")
    report = os.environ.get("OBSOLETE_ARCHIVES")
    if report:
        pathlib.Path(report).write_text(json.dumps(github_retirement), encoding="utf-8")
    print(f"registry published: {wanted}")
    return 0


def retired_github_assets(obsolete, sources, repository, current_tag):
    assets = set()
    prefix = f"https://github.com/{repository}/releases/download/"
    for name in obsolete:
        url = sources.get(name, {}).get("github", "")
        if not url.startswith(prefix) or not url.endswith("/" + urllib.parse.quote(name)):
            continue
        tag = url[len(prefix):].split("/", 1)[0]
        if tag == RUNTIME_TAG:
            assets.add((tag, name))
        elif tag != current_tag and re.fullmatch(r"v[0-9][0-9A-Za-z.+-]*", tag):
            assets.add((tag, name))
            for platform in PLATFORM_ORDER:
                assets.add((tag, f"rwpp-{tag[1:]}-{platform}-extensions.zip"))
    return [{"tag": tag, "file": name} for tag, name in sorted(assets)]


def managed_names(entry):
    result = set()
    for artifact in entry.get("artifacts", []):
        for item in (artifact, *artifact.get("parts", [])):
            url = item.get("url", "")
            if url.startswith(ARCHIVE_BASE + "/"):
                name = urllib.parse.unquote(url[len(ARCHIVE_BASE) + 1:])
                if MANAGED_NAME.fullmatch(name):
                    result.add(name)
    return result


if __name__ == "__main__":
    sys.exit(main())
