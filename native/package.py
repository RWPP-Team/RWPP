"""Build self-contained client payloads. No external game library or C++ runtime."""
import argparse
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
SOURCES = sorted((ROOT / "src").glob("*.c"))
FLAGS = ["-std=c17", "-O3", "-shared", "-fvisibility=hidden", "-fno-fast-math",
         "-ffp-contract=off", "-Wall", "-Wextra", "-Werror", "-DRW_BUILD_SHARED"]
DESKTOP = {
    "windows-x86_64": ("x86_64-windows-gnu", "rwpp.dll"),
    "windows-aarch64": ("aarch64-windows-gnu", "rwpp.dll"),
    "linux-x86_64": ("x86_64-linux-gnu.2.17", "librwpp.so"),
    "linux-aarch64": ("aarch64-linux-gnu.2.17", "librwpp.so"),
    "macos-x86_64": ("x86_64-macos", "librwpp.dylib"),
    "macos-aarch64": ("aarch64-macos", "librwpp.dylib"),
}
ANDROID = {
    "arm64-v8a": "aarch64-linux-android26", "armeabi-v7a": "armv7a-linux-androideabi26",
    "x86_64": "x86_64-linux-android26", "x86": "i686-linux-android26",
}


def compile_lib(command, output):
    output.parent.mkdir(exist_ok=True, parents=True)
    print("Building", output, flush=True)
    subprocess.run([*command, *FLAGS, *SOURCES, "-lm", "-o", output], check=True)


def desktop(out, jdk):
    zig = os.environ.get("RWPP_ZIG") or shutil.which("zig")
    if not zig:
        tools = ROOT.parent / "build" / "native-tools"
        zig = tools / "ziglang" / ("zig.exe" if os.name == "nt" else "zig")
        if not zig.is_file():
            subprocess.run([sys.executable, "-m", "pip", "install", "--no-deps",
                            "--only-binary=:all:", "--target", tools, "ziglang==0.14.1"], check=True)
    for name, (target, filename) in DESKTOP.items():
        cmd = [zig, "cc", "-target", target, "-I", jdk / "include", "-I", ROOT, "-s"]
        if not name.startswith("windows"):
            cmd.append("-fPIC")
        compile_lib(cmd, out / name / filename)


def android(out, sdk):
    ndk = os.environ.get("ANDROID_NDK_HOME") or os.environ.get("ANDROID_NDK_ROOT")
    if not ndk:
        versions = [v for v in (sdk / "ndk").glob("*") if (v / "toolchains/llvm").exists()]
        if not versions:
            raise SystemExit("Install Android NDK r29 or set ANDROID_NDK_HOME")
        ndk = max(versions, key=lambda v: tuple(map(int, v.name.split("."))))
    host = platform.system().lower() + "-x86_64"
    clang = Path(ndk) / "toolchains/llvm/prebuilt" / host / "bin" / ("clang.exe" if os.name == "nt" else "clang")
    for abi, target in ANDROID.items():
        compile_lib([clang, "--target=" + target, "-fPIC", "-Wl,-z,max-page-size=16384",
                     "-Wl,--no-undefined", "-s"], out / ("android-" + abi) / "librwpp.so")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("platform", choices=["jvm", "android"])
    parser.add_argument("output", type=Path)
    parser.add_argument("toolchain", type=Path)
    args = parser.parse_args()
    (desktop if args.platform == "jvm" else android)(args.output, args.toolchain)
