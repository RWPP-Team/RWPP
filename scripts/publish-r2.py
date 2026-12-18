#!/usr/bin/env python3
"""Publish the verified release archives to Cloudflare R2 and refresh the runtime registry.

Stable releases also have GitHub fallback links. Preview archives are uploaded
to R2 only. Shared per-module fragments retain their content-addressed names and
are skipped via HEAD when unchanged. Official optional extensions (map editor,
diplomacy, late join, graphics, and official themes) are published alongside the
unified RWPP client extension.
"""

from __future__ import annotations

import argparse
import concurrent.futures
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
DEFAULT_PUBLIC_INDEX_URL = "https://rwpp-team.top/api/v1/index.json"
ENTRY_ID = "io.github.rwpp"
DESCRIPTOR = "META-INF/extension.properties"
PLATFORM_ORDER = ("jvm", "android")
MANAGED_NAME = re.compile(
    r"rwpp-(?:(?:api|client|extension-[0-9A-Za-z-]+|api-legacy-tombstone)-[0-9A-Za-z.+-]+-(?:jvm|android)(?:-[0-9a-f]{16})?\.jar|"
    r"(?:part-[0-9A-Za-z-]+|compose|skia|skiko)-[0-9A-Za-z.+-]+-[0-9a-f]{16}\.jar)"
)
FRAGMENT_NAME = re.compile(
    r"rwpp-(?:part-[0-9A-Za-z-]+|compose|skia|skiko)-[0-9A-Za-z.+-]+-[0-9a-f]{16}\.jar"
)
RUNTIME_TAG = "rwpp-runtimes"
RETIRED_STABLE_BY_PREVIEW = {"2.1.0-rc02": "2.0.2"}

OFFICIAL_OPTIONAL_EXTENSIONS: tuple[dict[str, object], ...] = (
    {
        "id": "io.github.rwpp.mapeditor",
        "file_prefix": "rwpp-extension-mapeditor",
        "name": "RWPP 地图编辑器",
        "summary": "内置于主菜单的 Compose TMX 地图编辑器，支持自动拼接地形、图层、单位对象、生存波次与一键沙盒试玩。",
        "description": "全屏 Compose TMX 地图编辑器（移植自 RELAY-CN/TMX-Web-Edit，Apache-2.0），支持桌面与 Android 平台直接编辑并一键进入沙盒试玩。依赖 RWPP 客户端（io.github.rwpp）。",
        "authors": ["RWPP Team"],
        "categories": ["工具"],
        "license": "Apache-2.0",
        "homepage": "https://github.com/RWPP-Team/RWPP",
        "notes": "需安装 RWPP {version} 或更高版本，并在 RWML 扩展页启用。",
    },
    {
        "id": "io.github.rwpp.diplomacy",
        "file_prefix": "rwpp-extension-diplomacy",
        "name": "RWPP 外交模式",
        "summary": "基于房主纯数据通道的外交玩法扩展，支持结盟、领土与停战条约，访客免装即可游玩。",
        "description": "为 RWPP 专属房间提供完整外交规则与条约系统，支持 20+ 人对局优化；借助通用房主纯数据通道同步界面与地图叠层，访客无需安装本扩展。依赖 RWPP 客户端（io.github.rwpp）。",
        "authors": ["RWPP Team"],
        "categories": ["玩法模式"],
        "license": "Apache-2.0",
        "homepage": "https://github.com/RWPP-Team/RWPP",
        "notes": "需安装 RWPP {version} 或更高版本，房主启用后访客免装即可游玩。",
    },
    {
        "id": "io.github.rwpp.latejoin",
        "file_prefix": "rwpp-extension-latejoin",
        "name": "RWPP 中途加入",
        "summary": "允许玩家或观察者在对局进行中途加入 RWPP 房间，支持快速同步快照与出生点分配。",
        "description": "为 RWPP 专属房间提供中途以玩家或观察者身份加入对局的可选游戏模式。依赖 RWPP 客户端（io.github.rwpp）。",
        "authors": ["RWPP Team"],
        "categories": ["玩法模式"],
        "license": "Apache-2.0",
        "homepage": "https://github.com/RWPP-Team/RWPP",
        "notes": "需安装 RWPP {version} 或更高版本。",
    },
    {
        "id": "io.github.rwpp.graphics",
        "file_prefix": "rwpp-extension-graphics",
        "name": "RWPP 增强画质与特效",
        "summary": "官方世界光影、战斗视觉特效、天气、高清重绘材质与社区 DLSS 控制器扩展，支持桌面与 Android。",
        "description": "为 RWPP 提供可选的动态光影、水面/地面反射、武器过热、核弹/激光/热浪等战斗视觉特效、动态天气、高清重绘材质与桌面端外部社区 DLSS 控制器入口，针对桌面与移动端专项优化。依赖 RWPP 客户端（io.github.rwpp）。",
        "authors": ["RWPP Team"],
        "categories": ["画质特效"],
        "license": "Apache-2.0",
        "homepage": "https://github.com/RWPP-Team/RWPP",
        "notes": "需安装 RWPP {version} 或更高版本，并在 RWML 扩展页启用。",
    },
    {
        "id": "io.github.rwpp.theme.gemini",
        "file_prefix": "rwpp-extension-theme-gemini",
        "name": "RWPP 星辉主题（Gemini）",
        "summary": "星空与月光风格的官方 Aero 扩展主题，提供深邃星辉配色与质感组件。",
        "description": "RWPP 官方扩展主题，安装并重启后可在客户端「设置 → 外观」中切换使用。依赖 RWPP 客户端（io.github.rwpp）。",
        "authors": ["RWPP Team"],
        "categories": ["主题"],
        "license": "Apache-2.0",
        "homepage": "https://github.com/RWPP-Team/RWPP",
        "notes": "需安装 RWPP {version} 或更高版本。",
    },
    {
        "id": "io.github.rwpp.theme.librocket",
        "file_prefix": "rwpp-extension-theme-librocket",
        "name": "RWPP 原版风格主题（libRocket）",
        "summary": "还原原版铁锈战争 libRocket 装甲石板与森林绿斜角边框风格的官方主题。",
        "description": "RWPP 官方经典怀旧主题扩展，安装并重启后可在客户端「设置 → 外观」中切换使用。依赖 RWPP 客户端（io.github.rwpp）。",
        "authors": ["RWPP Team"],
        "categories": ["主题"],
        "license": "Apache-2.0",
        "homepage": "https://github.com/RWPP-Team/RWPP",
        "notes": "需安装 RWPP {version} 或更高版本。",
    },
)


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


def signed_headers(
    method: str,
    canonical_uri: str,
    canonical_query: str,
    payload_hash: str,
    extra: dict[str, str] | None = None,
) -> dict[str, str]:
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


ARCHIVE_CACHE_CONTROL = "public, max-age=31536000, immutable"
REGISTRY_CACHE_CONTROL = "public, max-age=60, must-revalidate"


def s3_request_full(
    method: str,
    key: str,
    body: bytes | None = None,
    content_type: str | None = None,
    cache_control: str | None = None,
    attempts: int = 3,
) -> tuple[int, bytes, dict[str, str]]:
    canonical_uri = "/" + BUCKET + "/" + urllib.parse.quote(key, safe="/")
    payload = body if body is not None else b""
    payload_hash = hashlib.sha256(payload).hexdigest()
    extra: dict[str, str] = {}
    if content_type:
        extra["Content-Type"] = content_type
    if cache_control:
        extra["Cache-Control"] = cache_control
    last_error: Exception | None = None
    for attempt in range(attempts):
        headers = signed_headers(method, canonical_uri, "", payload_hash, extra or None)
        request = urllib.request.Request(
            ENDPOINT + canonical_uri,
            data=body,
            headers=headers,
            method=method,
        )
        try:
            with urllib.request.urlopen(request, timeout=900) as response:
                resp_headers = {k.lower(): v for k, v in response.headers.items()}
                return response.status, response.read(), resp_headers
        except urllib.error.HTTPError as error:
            status, response_body = error.code, error.read()
            resp_headers = {k.lower(): v for k, v in error.headers.items()}
            if 500 <= status < 600 and attempt + 1 < attempts:
                print(f"retry {method} {key}: HTTP {status}", file=sys.stderr)
                time.sleep(2 ** attempt)
                continue
            return status, response_body, resp_headers
        except (urllib.error.URLError, TimeoutError, OSError) as error:
            last_error = error
            if attempt + 1 < attempts:
                print(f"retry {method} {key}: {type(error).__name__}", file=sys.stderr)
                time.sleep(2 ** attempt)
                continue
    raise SystemExit(f"{method} {key} failed after {attempts} attempts: {last_error}")


def s3_request(
    method: str,
    key: str,
    body: bytes | None = None,
    content_type: str | None = None,
    cache_control: str | None = None,
    attempts: int = 3,
) -> tuple[int, bytes]:
    status, body_out, _ = s3_request_full(method, key, body, content_type, cache_control, attempts)
    return status, body_out


def s3_ensure_immutable(name: str, path: pathlib.Path, expected_size: int) -> None:
    """Upload a content-addressed archive to R2 if missing or mismatched, then verify size via HEAD."""
    key = f"extensions/{name}"
    status, body, headers = s3_request_full("HEAD", key)
    if status == 200 and headers.get("content-length") == str(expected_size):
        print(f"SKIP {key}: already present ({expected_size} bytes)")
        return
    if status not in (200, 404):
        ok(status, body, f"check {name}")
    status, body, _ = s3_request_full(
        "PUT",
        key,
        path.read_bytes(),
        "application/java-archive",
        cache_control=ARCHIVE_CACHE_CONTROL,
    )
    ok(status, body, f"upload {name}")
    h_status, h_body, h_headers = s3_request_full("HEAD", key)
    ok(h_status, h_body, f"verify HEAD {name}")
    actual_len = h_headers.get("content-length")
    if actual_len != str(expected_size):
        raise SystemExit(f"R2 size mismatch after PUT {key}: expected {expected_size}, got {actual_len}")
    print(f"PUT  {key}: {expected_size} bytes HTTP {status}")


def published_archive_name(path: pathlib.Path, sha: str) -> str:
    """Return a content-addressed filename so immutable CDN/Worker caches never collide on rebuild."""
    if path.name.endswith(".jar"):
        stem = path.name[:-4]
        if re.search(r"-[0-9a-f]{16}$", stem):
            return path.name
        return f"{stem}-{sha[:16]}.jar"
    return path.name


def verify_single_download(
    url: str,
    expected_size: int,
    expected_sha: str,
    label: str,
) -> tuple[bool, str]:
    """Stream-download a public archive URL (via GET, bypassing HEAD-only shortcuts) and check size + SHA-256."""
    req = urllib.request.Request(url, method="GET", headers={"User-Agent": "RWPP-PublishVerify/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=300) as resp:
            if resp.status != 200:
                return False, f"HTTP {resp.status} for {label}"
            cf = resp.headers.get("CF-Cache-Status", "-")
            eo = resp.headers.get("EO-Cache-Status", "-")
            rw = resp.headers.get("X-RWPP-Cache", "-")
            lm = resp.headers.get("Last-Modified", "-")
            hasher = hashlib.sha256()
            received = 0
            while True:
                chunk = resp.read(1 << 20)
                if not chunk:
                    break
                received += len(chunk)
                if expected_size > 0 and received > expected_size:
                    return (
                        False,
                        f"SIZE_TOO_LARGE {label}: received>{expected_size} declared={expected_size} "
                        f"cf={cf} eo={eo} rw={rw} lm={lm}",
                    )
                hasher.update(chunk)
            if expected_size > 0 and received != expected_size:
                return (
                    False,
                    f"SIZE_MISMATCH {label}: got={received} declared={expected_size} "
                    f"cf={cf} eo={eo} rw={rw} lm={lm}",
                )
            actual_sha = hasher.hexdigest()
            if expected_sha and actual_sha.lower() != expected_sha.lower():
                return (
                    False,
                    f"SHA256_MISMATCH {label}: got={actual_sha[:12]} declared={expected_sha[:12]} "
                    f"size={received} cf={cf} eo={eo} rw={rw} lm={lm}",
                )
            return True, f"OK {label}: {received} bytes sha={actual_sha[:12]} cf={cf} eo={eo} rw={rw}"
    except Exception as exc:
        return False, f"ERROR {label}: {exc}"


def fetch_public_index(index_url: str) -> dict:
    sep = "&" if "?" in index_url else "?"
    req = urllib.request.Request(
        f"{index_url}{sep}_verify={int(time.time())}",
        headers={"User-Agent": "RWPP-PublishVerify/1.0", "Cache-Control": "no-cache"},
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read().decode("utf-8"))


def collect_index_downloads(
    index_doc: dict,
    sections: tuple[str, ...],
    id_prefix: str | None = ENTRY_ID,
) -> dict[str, tuple[str, int, str, str]]:
    """Return mapping of archive basename -> (url, size, sha256, label)."""
    targets: dict[str, tuple[str, int, str, str]] = {}
    for section in sections:
        for ext in index_doc.get(section, []):
            eid = str(ext.get("id", ""))
            if id_prefix and not (eid == id_prefix or eid.startswith(id_prefix + ".")):
                continue
            for art in ext.get("artifacts", []):
                items = [(f"{eid}({art.get('platform')})", art)] + [
                    (f"{eid}({art.get('platform')}):part:{p.get('name')}", p)
                    for p in art.get("parts", [])
                ]
                for label, item in items:
                    url = str(item.get("url", ""))
                    if not url:
                        continue
                    fname = urllib.parse.unquote(url.split("?", 1)[0].rsplit("/", 1)[-1])
                    targets[fname] = (
                        url,
                        int(item.get("size") or 0),
                        str(item.get("sha256") or ""),
                        f"{fname} [{label}]",
                    )
    return targets


def verify_public_index(
    index_url: str,
    sections: tuple[str, ...],
    expected_sources: dict[str, dict[str, object]] | None = None,
    wait_seconds: int = 0,
    id_prefix: str | None = ENTRY_ID,
) -> None:
    """Poll the public RWML index until expected entries are visible, then GET+SHA-256 every archive."""
    deadline = time.monotonic() + max(0, wait_seconds)
    targets: dict[str, tuple[str, int, str, str]] = {}
    last_missing: list[str] = []
    while True:
        try:
            doc = fetch_public_index(index_url)
            targets = collect_index_downloads(doc, sections, id_prefix=id_prefix)
            if not expected_sources:
                break
            missing = []
            for name, meta in expected_sources.items():
                got = targets.get(name)
                if got is None or got[1] != int(meta["size"]) or got[2].lower() != str(meta["sha256"]).lower():
                    missing.append(name)
            if not missing:
                break
            last_missing = missing
        except Exception as exc:
            last_missing = [f"index fetch error: {exc}"]
        if time.monotonic() >= deadline:
            raise SystemExit(
                f"public index {index_url} did not reflect published release within {wait_seconds}s; "
                f"missing/stale: {last_missing[:10]}"
            )
        print(f"waiting for public index refresh ({len(last_missing)} pending)...", flush=True)
        time.sleep(5)

    if not targets:
        raise SystemExit(f"no archives found in {index_url} for sections={sections} id_prefix={id_prefix}")

    print(f"verifying {len(targets)} public archives via GET from {index_url}...", flush=True)
    failures: list[str] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        future_map = {
            pool.submit(verify_single_download, url, size, sha, label): fname
            for fname, (url, size, sha, label) in sorted(targets.items())
        }
        for fut in concurrent.futures.as_completed(future_map):
            passed, message = fut.result()
            print(f"  {message}", flush=True)
            if not passed:
                failures.append(message)
    if failures:
        raise SystemExit(f"public download verification FAILED ({len(failures)}/{len(targets)}):\n" + "\n".join(failures))
    print(f"public download verification PASSED ({len(targets)}/{len(targets)}).", flush=True)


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


def collect(assets: pathlib.Path, version: str, platforms: tuple[str, ...]) -> list[tuple[str, pathlib.Path, dict[str, str], str, int]]:
    found = []
    for platform in platforms:
        tombstones = sorted(assets.glob(f"rwpp-api-legacy-tombstone-*-{platform}.jar"))
        clients = sorted(assets.glob(f"rwpp-extension-client-*-{platform}.jar"))
        if len(clients) != 1:
            raise SystemExit(f"expected one rwpp-extension-client-*-{platform}.jar, found {clients}")
        for path in (*clients, *tombstones):
            properties = descriptor(path)
            if properties["version"] != version:
                raise SystemExit(f"{path.name} declares {properties['version']}, expected {version}")
            if properties["id"] == ENTRY_ID:
                main_class = properties.get("mainClass", "").replace(".", "/") + ".class"
                with zipfile.ZipFile(path) as archive:
                    names = set(archive.namelist())
                if main_class in names or any(re.fullmatch(r"classes\d*\.dex", n) for n in names):
                    raise SystemExit(
                        f"{path.name} must be fail-closed (must not contain {main_class} or classes*.dex before parts join)"
                    )
            sha, size = digest(path)
            found.append((platform, path, properties, sha, size))
    return found


def collect_optional_extensions(
    assets: pathlib.Path,
    client_version: str,
    platforms: tuple[str, ...],
) -> list[tuple[dict[str, object], list[tuple[str, pathlib.Path, dict[str, str], str, int]]]]:
    collected = []
    expected_dep = f"{ENTRY_ID}>={client_version}"
    for spec in OFFICIAL_OPTIONAL_EXTENSIONS:
        prefix = str(spec["file_prefix"])
        ext_id = str(spec["id"])
        per_platform = []
        for platform in platforms:
            matches = sorted(assets.glob(f"{prefix}-*-{platform}.jar"))
            if not matches:
                continue
            if len(matches) != 1:
                raise SystemExit(f"expected one {prefix}-*-{platform}.jar, found {matches}")
            path = matches[0]
            properties = descriptor(path)
            if properties["id"] != ext_id:
                raise SystemExit(f"{path.name} declares id={properties['id']}, expected {ext_id}")
            if properties.get("dependsOn") != expected_dep:
                raise SystemExit(
                    f"{path.name} declares dependsOn={properties.get('dependsOn')!r}, expected {expected_dep!r}"
                )
            sha, size = digest(path)
            per_platform.append((platform, path, properties, sha, size))
        if per_platform:
            versions = {props["version"] for _, _, props, _, _ in per_platform}
            if len(versions) != 1:
                raise SystemExit(f"{ext_id} platform archives declare mismatched versions: {versions}")
            collected.append((spec, per_platform))
    return collected


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--dry-run", action="store_true", help="compute the registry without writing to R2")
    mode.add_argument("--print-version", action="store_true", help="print the archive version without contacting R2")
    mode.add_argument("--verify-public", action="store_true", help="download and verify every archive in the public index (no R2 credentials required)")
    parser.add_argument(
        "--verify-index-url",
        default=os.environ.get("PUBLIC_INDEX_URL", DEFAULT_PUBLIC_INDEX_URL),
        help="public RWML index.json URL to verify after publishing",
    )
    parser.add_argument(
        "--verify-channel",
        choices=("stable", "preview", "both"),
        default=None,
        help="which catalog section(s) to verify with --verify-public (default: both)",
    )
    parser.add_argument(
        "--verify-all",
        action="store_true",
        help="verify all extensions in the public index instead of only io.github.rwpp*",
    )
    parser.add_argument(
        "--verify-wait-seconds",
        type=int,
        default=None,
        help="seconds to wait for the public index to reflect a new publish (default: 150 on publish, 0 on --verify-public)",
    )
    parser.add_argument(
        "--skip-verify-public",
        action="store_true",
        help="skip automatic post-publish public download verification (not recommended)",
    )
    arguments = parser.parse_args()
    if arguments.verify_public:
        vchan = arguments.verify_channel or "both"
        sections = ("extensions", "previews") if vchan == "both" else ("previews",) if vchan == "preview" else ("extensions",)
        wait_sec = 0 if arguments.verify_wait_seconds is None else arguments.verify_wait_seconds
        verify_public_index(
            arguments.verify_index_url,
            sections=sections,
            wait_seconds=wait_sec,
            id_prefix=None if arguments.verify_all else ENTRY_ID,
        )
        return 0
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

    split = json.loads((assets / "rwpp-parts.json").read_text(encoding="utf-8"))
    platforms = tuple(p for p in PLATFORM_ORDER if p in split["parts"])
    archives = collect(assets, version, platforms)
    optional_bundles = collect_optional_extensions(assets, version, platforms)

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

    managed_ids = {ENTRY_ID, *(str(spec["id"]) for spec, _ in optional_bundles)}
    old_files = set()
    for item in (*entries, *previews):
        if item.get("id") in managed_ids:
            old_files |= managed_names(item)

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
        # Retire superseded prereleases for this exact stable version (e.g. 2.1.0-rc02 when 2.1.0 ships).
        superseded_prefix = f"{version}-"
        previews[:] = [
            item for item in previews
            if not (item.get("id") in managed_ids and str(item.get("version", "")).startswith(superseded_prefix))
        ]
        registry["previews"] = previews

    today = datetime.date.today().isoformat()
    artifacts = []
    sources = {}
    fragments: dict[str, tuple[pathlib.Path, int]] = {}
    upload_archives: list[tuple[str, pathlib.Path, int]] = []

    for platform, path, properties, sha, size in archives:
        name = published_archive_name(path, sha)
        artifact = {
            "id": properties["id"],
            "version": properties["version"],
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
                fragments[file] = (path_part, int(part["size"]))
                sources[file] = {"size": part["size"], "sha256": part["sha256"]}
                artifact["parts"].append(
                    {key: part[key] for key in ("name", "version", "target", "sha256", "size")}
                    | {"url": f"{ARCHIVE_BASE}/{urllib.parse.quote(file)}"}
                )
        artifacts.append(artifact)
        upload_archives.append((name, path, size))
        sources[name] = {"size": size, "sha256": sha}
        print(f"{platform:7} {properties['id']:28} {size:>10} bytes  {sha[:12]}...  -> {name}")

    entry["version"] = version
    entry["summary"] = "Rusted Warfare 统一客户端扩展与扩展平台，提供 Aero 界面、自定义 HUD、建造辅助、沙盒工具与模块化 API。"
    entry["description"] = (
        "自 2.1.0 起，RWPP 将核心 API、UI API 与客户端整合为统一的 RWML 扩展（io.github.rwpp），"
        "提供 Aero 界面、双端可定制 HUD、矩形建筑规划、安全守护、房主纯数据通道、战绩回放与沙盒编辑工具。"
    )
    entry["license"] = "Apache-2.0 / RWPP-Team Shield 1.0.0"
    api_versions = [properties.get("apiVersion") for _, _, properties, _, _ in archives if properties.get("apiVersion")]
    if api_versions:
        entry["apiVersion"] = api_versions[0]
    entry["platforms"] = list(platforms)
    entry["updatedAt"] = today
    entry["artifacts"] = artifacts
    entry["composeVersion"] = split["compose"]
    entry["skikoVersion"] = split["skiko"]

    target_list = previews if channel == "preview" else entries
    for spec, per_platform in optional_bundles:
        ext_id = str(spec["id"])
        ext_entry = next((item for item in target_list if item.get("id") == ext_id), None)
        if ext_entry is None:
            ext_entry = {"id": ext_id, "downloads": 0, "icon": ""}
            target_list.append(ext_entry)

        first_props = per_platform[0][2]
        ext_artifacts = []
        ext_platforms = []
        for platform, path, properties, sha, size in per_platform:
            name = published_archive_name(path, sha)
            ext_platforms.append(platform)
            ext_artifacts.append({
                "id": properties["id"],
                "version": properties["version"],
                "platform": platform,
                "url": f"{ARCHIVE_BASE}/{urllib.parse.quote(name)}",
                "sha256": sha,
                "size": size,
            })
            upload_archives.append((name, path, size))
            sources[name] = {"size": size, "sha256": sha}
            print(f"{platform:7} {properties['id']:28} {size:>10} bytes  {sha[:12]}...  -> {name}")

        tags = [t.strip() for t in first_props.get("tags", "").split(",") if t.strip()]
        ext_entry["name"] = str(spec["name"])
        ext_entry["version"] = first_props["version"]
        if first_props.get("apiVersion"):
            ext_entry["apiVersion"] = first_props["apiVersion"]
        if first_props.get("minRwmlVersion"):
            ext_entry["minRwmlVersion"] = first_props["minRwmlVersion"]
        if first_props.get("dependsOn"):
            ext_entry["dependsOn"] = [first_props["dependsOn"]]
        ext_entry["summary"] = str(spec["summary"])
        ext_entry["description"] = str(spec["description"])
        ext_entry["authors"] = list(spec["authors"])
        ext_entry["tags"] = tags
        ext_entry["categories"] = list(spec["categories"])
        ext_entry["license"] = str(spec["license"])
        ext_entry["homepage"] = str(spec["homepage"])
        ext_entry["platforms"] = ext_platforms
        ext_entry["updatedAt"] = today
        ext_entry["notes"] = str(spec["notes"]).format(version=version)
        ext_entry["artifacts"] = ext_artifacts

    obsolete = old_files - set().union(*(managed_names(item) for item in (*entries, *previews, *archived)))
    old_sources = registry.get("sources", {})
    for name, meta in sources.items():
        previous = old_sources.get(name)
        if previous and (previous.get("sha256") != meta["sha256"] or previous.get("size") != meta["size"]):
            raise SystemExit(
                f"refusing to overwrite immutable archive key {name}: "
                f"existing=({previous.get('size')}, {previous.get('sha256')}) "
                f"new=({meta['size']}, {meta['sha256']})"
            )
    stable_files = set().union(*(managed_names(item) for item in (*entries, *archived)))
    for name in sources.keys() & stable_files:
        previous = old_sources.get(name, {})
        if previous.get("sha256") == sources[name]["sha256"] and previous.get("github"):
            sources[name].setdefault("github", previous["github"])
    registry["sources"] = {name: value for name, value in old_sources.items() if name not in obsolete} | sources
    registry["generatedAt"] = (
        datetime.datetime.now(datetime.timezone.utc)
        .replace(microsecond=0).isoformat().replace("+00:00", "Z")
    )

    payload = (json.dumps(registry, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    github_retirement = retired_github_assets(obsolete, old_sources, repository, tag) if channel == "stable" else []
    print(
        f"registry: {entry['version']}, {1 + len(optional_bundles)} extensions, "
        f"{len(upload_archives)} archives, {len(fragments)} fragments, {len(payload)} bytes"
    )
    if arguments.dry_run:
        dump = os.environ.get("DRY_RUN_PAYLOAD")
        if dump:
            pathlib.Path(dump).write_bytes(payload)
        print(f"dry run: nothing written. Obsolete RWPP archives: {sorted(obsolete)}")
        print(f"GitHub retirement: {github_retirement}")
        return 0

    for name, (path, size) in fragments.items():
        s3_ensure_immutable(name, path, size)

    for name, path, size in upload_archives:
        s3_ensure_immutable(name, path, size)

    status, body = s3_request(
        "PUT",
        registry_key,
        payload,
        "application/json",
        cache_control=REGISTRY_CACHE_CONTROL,
    )
    ok(status, body, f"write {registry_key}")
    wanted = hashlib.sha256(payload).hexdigest()
    status, readback = s3_request("GET", registry_key)
    ok(status, readback, f"read back {registry_key}")
    if hashlib.sha256(readback).hexdigest() != wanted:
        raise SystemExit("registry read-back digest mismatch")

    if not arguments.skip_verify_public:
        sections = ("previews",) if channel == "preview" else ("extensions",)
        wait_sec = 150 if arguments.verify_wait_seconds is None else arguments.verify_wait_seconds
        verify_public_index(
            arguments.verify_index_url,
            sections=sections,
            expected_sources=sources,
            wait_seconds=wait_sec,
            id_prefix=ENTRY_ID,
        )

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
