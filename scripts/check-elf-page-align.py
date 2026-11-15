#!/usr/bin/env python3
"""Check that every packaged .so can be mapped on a 16 KB page kernel.

Unzips each APK and runs the NDK's llvm-readelf -lW. Every PT_LOAD segment must
have p_align >= 0x4000, and p_offset congruent to p_vaddr modulo 0x4000.
If the NDK cannot be found, the script exits 1 and says why. It does not fall
back to a host readelf, and it does not treat a missing tool as success.
"""

from __future__ import annotations

import os
import platform
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path, PurePosixPath


MIN_ALIGN = 0x4000
PINNED_NDK = "25.2.9519653"


def unescape_property(value: str) -> str:
    output: list[str] = []
    index = 0
    while index < len(value):
        if value[index] == "\\" and index + 1 < len(value):
            output.append(value[index + 1])
            index += 2
        else:
            output.append(value[index])
            index += 1
    return "".join(output).strip()


def local_properties() -> dict[str, str]:
    roots = [Path.cwd(), Path(__file__).resolve().parents[1]]
    seen: set[Path] = set()
    for root in roots:
        candidate = root / "local.properties"
        if candidate in seen or not candidate.is_file():
            continue
        seen.add(candidate)
        found: dict[str, str] = {}
        for line in candidate.read_text(encoding="utf-8", errors="replace").splitlines():
            if line.startswith("sdk.dir=") or line.startswith("ndk.dir="):
                key, _, raw = line.partition("=")
                found[key] = unescape_property(raw)
        if found:
            return found
    return {}


def host_tag() -> str:
    system = platform.system().lower()
    machine = platform.machine().lower()
    if system == "darwin":
        os_name = "darwin"
        arch = "arm64" if machine in {"arm64", "aarch64"} else "x86_64"
    elif system == "windows":
        os_name = "windows"
        arch = "x86_64"
    else:
        os_name = "linux"
        arch = "x86_64" if machine in {"x86_64", "amd64"} else machine
    return f"{os_name}-{arch}"


def readelf_in(ndk: Path) -> Path | None:
    prebuilt = ndk / "toolchains" / "llvm" / "prebuilt"
    if not prebuilt.is_dir():
        return None
    found: list[Path] = []
    for name in ("llvm-readelf", "llvm-readelf.exe"):
        found.extend(path for path in prebuilt.glob(f"*/bin/{name}") if path.is_file())
    runnable = [path for path in found if os.access(path, os.X_OK) or path.name.endswith(".exe")]
    if not runnable:
        return None
    tag = host_tag()
    runnable.sort(key=lambda path: (path.parent.parent.name != tag, str(path)))
    return runnable[0]


def find_readelf() -> Path:
    props = local_properties()
    candidates: list[Path] = []
    searched: list[str] = []
    for key in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT"):
        value = os.environ.get(key)
        if value:
            candidates.append(Path(value))
            searched.append(f"{key}={value}")
    if props.get("ndk.dir"):
        candidates.append(Path(props["ndk.dir"]))
        searched.append(f"local.properties ndk.dir={props['ndk.dir']}")
    sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or props.get("sdk.dir")
    if sdk:
        sdk_path = Path(sdk)
        pinned = sdk_path / "ndk" / PINNED_NDK
        candidates.append(pinned)
        searched.append(str(pinned))
        ndk_root = sdk_path / "ndk"
        if ndk_root.is_dir():
            others = sorted(path for path in ndk_root.iterdir() if path.is_dir() and path != pinned)
            candidates.extend(others)
            searched.extend(str(path) for path in others)
    else:
        searched.append("ANDROID_SDK_ROOT / ANDROID_HOME / local.properties sdk.dir 都没有")
    seen: set[Path] = set()
    for ndk in candidates:
        if ndk in seen:
            continue
        seen.add(ndk)
        tool = readelf_in(ndk)
        if tool is not None:
            return tool
    looked = "；".join(searched) if searched else "没有可查找的 NDK 位置"
    raise SystemExit(
        "未找到 NDK 的 llvm-readelf，不能检查 ELF 段对齐，本次检查失败。\n"
        f"已查找：{looked}。\n"
        "需要 NDK（本仓库固定 25.2.9519653）里的 toolchains/llvm/prebuilt/<host>/bin/llvm-readelf。"
        "没有这个工具时不要把检查当成通过，也不要改用系统 readelf。"
    )


def packaged_libraries(archive: zipfile.ZipFile) -> list[zipfile.ZipInfo]:
    chosen: list[zipfile.ZipInfo] = []
    for info in archive.infolist():
        if info.is_dir():
            continue
        path = PurePosixPath(info.filename)
        if path.is_absolute() or ".." in path.parts:
            continue
        if len(path.parts) == 3 and path.parts[0] == "lib" and path.suffix == ".so":
            chosen.append(info)
    return chosen


def load_problems(readelf: Path, library: Path, display: str) -> list[str]:
    result = subprocess.run(
        [str(readelf), "-lW", str(library)],
        capture_output=True, check=False,
    )
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", "replace").strip() or f"退出码 {result.returncode}"
        return [f"{display}: llvm-readelf 失败：{detail}"]
    problems: list[str] = []
    loads = 0
    for line in result.stdout.decode("utf-8", "replace").splitlines():
        parts = line.split()
        if not parts or parts[0] != "LOAD":
            continue
        if len(parts) < 3:
            return [f"{display}: 无法解析 LOAD 行：{line.strip()}"]
        try:
            offset = int(parts[1], 0)
            vaddr = int(parts[2], 0)
            align = int(parts[-1], 0)
        except ValueError:
            return [f"{display}: 无法解析 LOAD 行：{line.strip()}"]
        loads += 1
        if align < MIN_ALIGN or (offset % MIN_ALIGN) != (vaddr % MIN_ALIGN):
            problems.append(
                f"{display}: LOAD offset {offset:#x} vaddr {vaddr:#x} align {align:#x}，"
                f"需要 Align ≥ {MIN_ALIGN:#x}，且 offset 与 vaddr 模 {MIN_ALIGN:#x} 同余"
            )
    if loads == 0:
        problems.append(f"{display}: 没有 LOAD 段")
    return problems


def check_apk(readelf: Path, apk: Path) -> list[str]:
    try:
        archive = zipfile.ZipFile(apk)
    except zipfile.BadZipFile as exc:
        return [f"{apk}: 不是可用的 APK/zip：{exc}"]
    with archive:
        libraries = packaged_libraries(archive)
        if not libraries:
            return [f"{apk}: 没有 lib/<abi>/*.so，无法确认段对齐"]
        problems: list[str] = []
        with tempfile.TemporaryDirectory(prefix="elf-align-") as temporary:
            root = Path(temporary)
            for info in libraries:
                target = root / str(len(problems)) / PurePosixPath(info.filename).name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.read(info))
                problems.extend(load_problems(readelf, target, f"{apk}: {info.filename}"))
        return problems


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        print("用法：python3 scripts/check-elf-page-align.py APK [APK ...]", file=sys.stderr)
        print("没有 APK 参数，检查失败。", file=sys.stderr)
        return 1
    apks = [Path(item) for item in argv[1:]]
    missing = [str(path) for path in apks if not path.is_file()]
    if missing:
        print("找不到 APK，检查失败：" + "，".join(missing), file=sys.stderr)
        return 1
    readelf = find_readelf()
    problems: list[str] = []
    libraries = 0
    for apk in apks:
        found = check_apk(readelf, apk)
        problems.extend(found)
        if not found:
            with zipfile.ZipFile(apk) as archive:
                libraries += len(packaged_libraries(archive))
    if problems:
        print(f"ELF 段对齐检查失败（llvm-readelf：{readelf}）：", file=sys.stderr)
        for problem in problems:
            print(problem, file=sys.stderr)
        return 1
    print(f"ELF 段对齐通过：{len(apks)} 个 APK，{libraries} 个 .so，llvm-readelf={readelf}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main(sys.argv))
    except SystemExit as exc:
        if isinstance(exc.code, str):
            print(exc.code, file=sys.stderr)
            raise SystemExit(1) from exc
        raise
