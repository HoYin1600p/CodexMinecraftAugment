"""Cross-OS 4-tier Minecraft JVM detection, detached launch, graceful close, and session.lock probing."""

from __future__ import annotations

import ctypes
import errno
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import time
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Callable, Mapping, Sequence

from .config import is_windows
from .contract import SafetyError

DEFAULT_GAME_IMAGE_PATTERN = r"^javaw?$"
START_TIME_TOLERANCE_SECONDS = 3.0
REGISTRY_UPDATE_GRACE_SECONDS = 5.0

_PRISM_ENTRY_RE = re.compile(
    r"(?i)NewLaunch\.jar|org\.prismlauncher\.EntryPoint|org\.multimc\.EntryPoint"
)
_GAME_DIR_OPT_RE = re.compile(r'(?:^|\s)(?:(")--gameDir=|--gameDir(?:\s+|=))')
_JAVA_LIB_PATH_RE = re.compile(
    r'"-Djava\.library\.path=([^"]+)"|(?:^|\s)-Djava\.library\.path=(\S+)'
)
_PS_JSON_DATE_RE = re.compile(r"^/Date\((-?\d+)(?:[+-]\d{4})?\)/$")
_DOTNET_TICKS_PREFIX_RE = re.compile(r"(?i)^ticks:(\d+)$")
_DOTNET_TICKS_18_RE = re.compile(r"^\d{18}$")
_ISO_FRAC_RE = re.compile(r"\.(\d+)(?=(?:[+-]\d{2}:?\d{2})?$)")
_ISO_COMPACT_TZ_RE = re.compile(r"([+-]\d{2})(\d{2})$")
_PS_LSTART_LINE_RE = re.compile(
    r"^\s*(\d+)\s+([A-Z][a-z]{2}\s+[A-Z][a-z]{2}\s+\d{1,2}\s+\d{2}:\d{2}:\d{2}\s+\d{4})\s+(.*)$"
)
_PS_STATE_LSTART_COMM_RE = re.compile(
    r"^\s*(\S+)\s+([A-Z][a-z]{2}\s+[A-Z][a-z]{2}\s+\d{1,2}\s+\d{2}:\d{2}:\d{2}\s+\d{4})\s+(.*)$"
)
_ZOMBIE_STATES = frozenset({"Z", "X", "x"})

# Windows FILETIME epoch offset: 100-ns intervals between 1601-01-01 and 1970-01-01.
_WINDOWS_EPOCH_TICKS = 116444736000000000
# .NET DateTime epoch offset: 100-ns intervals between 0001-01-01 and 1970-01-01.
_DOTNET_EPOCH_TICKS = 621355968000000000
_DOTNET_MAX_TICKS = 3155378975999999999


@dataclass(frozen=True)
class ProcessInfo:
    """Snapshot record for a single OS process."""

    pid: int
    name: str
    command_line: str
    start_time_utc: datetime | None = None


@dataclass(frozen=True)
class LivePidInfo:
    """Live verification record for one PID."""

    pid: int
    name: str
    start_time_utc: datetime | None = None
    command_line: str = ""


@dataclass(frozen=True)
class GameProcessMatch:
    """Result of 4-tier game-process resolution for one instance."""

    running: bool
    pid: int
    method: str
    image_name: str
    start_time_utc: datetime | None
    stale_registry_pid: int = 0
    stale_reason: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "running": self.running,
            "pid": self.pid,
            "processId": self.pid,
            "method": self.method,
            "imageName": self.image_name,
            "startTimeUtc": format_iso_utc(self.start_time_utc),
            "staleRegistryPid": self.stale_registry_pid,
            "staleReason": self.stale_reason,
        }


def get_game_image_pattern() -> str:
    """Return the image-name regex for a game JVM (supports CMA_GAME_PROCESS_PATTERN test seam)."""
    override = os.environ.get("CMA_GAME_PROCESS_PATTERN", "").strip()
    return override if override else DEFAULT_GAME_IMAGE_PATTERN


def image_base_name(name: str | None) -> str:
    """Strip whitespace and trailing .exe suffix from an image name."""
    if not name:
        return ""
    cleaned = name.strip()
    if cleaned.lower().endswith(".exe"):
        cleaned = cleaned[:-4]
    return cleaned


def comparable_directory(path: str | Path | None) -> str:
    """Return a normalized directory path for cross-platform equality comparison."""
    if path is None:
        return ""
    text = str(path).strip().strip('"')
    if not text:
        return ""
    try:
        text = os.path.abspath(text)
    except (OSError, ValueError):
        pass
    if is_windows():
        return text.replace("/", "\\").rstrip("\\").lower()
    return text.rstrip("/")


def _dotnet_ticks_to_utc(ticks: int) -> datetime | None:
    if ticks < 0 or ticks > _DOTNET_MAX_TICKS:
        return None
    try:
        delta_ticks = ticks - _DOTNET_EPOCH_TICKS
        secs, rem = divmod(delta_ticks, 10_000_000)
        micros = rem // 10
        return datetime(1970, 1, 1, tzinfo=timezone.utc) + timedelta(seconds=secs, microseconds=micros)
    except (OSError, OverflowError, ValueError):
        return None


def parse_utc_timestamp(value: Any) -> datetime | None:
    """Parse a datetime, ISO-8601 string, PowerShell /Date(...)/ string, .NET ticks, or epoch into UTC."""
    if value is None or isinstance(value, bool):
        return None
    if isinstance(value, datetime):
        if value.tzinfo is None:
            return value.replace(tzinfo=timezone.utc)
        return value.astimezone(timezone.utc)
    if isinstance(value, int):
        if 10**17 <= value <= _DOTNET_MAX_TICKS:
            return _dotnet_ticks_to_utc(value)
        try:
            return datetime.fromtimestamp(float(value), tz=timezone.utc)
        except (OSError, OverflowError, ValueError):
            return None
    if isinstance(value, float):
        try:
            return datetime.fromtimestamp(value, tz=timezone.utc)
        except (OSError, OverflowError, ValueError):
            return None
    text = str(value).strip()
    if not text:
        return None
    ticks_match = _DOTNET_TICKS_PREFIX_RE.match(text)
    if ticks_match:
        return _dotnet_ticks_to_utc(int(ticks_match.group(1)))
    if _DOTNET_TICKS_18_RE.match(text):
        return _dotnet_ticks_to_utc(int(text))
    ps_match = _PS_JSON_DATE_RE.match(text)
    if ps_match:
        try:
            millis = int(ps_match.group(1))
            return datetime.fromtimestamp(millis / 1000.0, tz=timezone.utc)
        except (OSError, OverflowError, ValueError):
            return None
    iso = text[:-1] + "+00:00" if text.endswith(("Z", "z")) else text
    # Normalize compact timezone offsets (+HHMM -> +HH:MM) for Python 3.10 compatibility.
    iso = _ISO_COMPACT_TZ_RE.sub(r"\1:\2", iso)
    # Pad or trim fractional seconds (1-9+ digits) to exactly 6 digits for Python 3.10 compatibility.
    iso = _ISO_FRAC_RE.sub(lambda m: "." + m.group(1)[:6].ljust(6, "0"), iso)
    try:
        dt = datetime.fromisoformat(iso)
    except ValueError:
        return None
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def format_iso_utc(value: Any) -> str:
    """Format a timestamp as ISO-8601 UTC with trailing 'Z', or '' if absent."""
    dt = parse_utc_timestamp(value)
    if dt is None:
        return ""
    return dt.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")


# --- 4-tier command-line matchers (matching scripts/cma-game-process.ps1) ---


def extract_game_dir_values(command_line: str) -> list[tuple[bool, str]]:
    """Extract (is_quoted, value_or_tail) tuples for every --gameDir option in a command line."""
    results: list[tuple[bool, str]] = []
    if not command_line:
        return results
    for match in _GAME_DIR_OPT_RE.finditer(command_line):
        rest = command_line[match.end() :]
        if match.group(1) == '"':
            close = rest.find('"')
            if close > 0:
                results.append((True, rest[:close]))
        elif rest.startswith('"'):
            close = rest.find('"', 1)
            if close > 0:
                results.append((True, rest[1:close]))
        else:
            results.append((False, rest))
    return results


def matches_game_dir(command_line: str, game_root: str | Path) -> bool:
    """Tier 1: exact --gameDir match (quoted or unquoted, including paths with spaces)."""
    if not command_line or not game_root:
        return False
    target = comparable_directory(game_root)
    if not target:
        return False
    win = is_windows()
    for quoted, value in extract_game_dir_values(command_line):
        if quoted:
            if comparable_directory(value) == target:
                return True
            continue
        normalized = value.replace("/", "\\").lower() if win else value
        if normalized.startswith(target):
            rest = normalized[len(target) :]
            if re.match(r"^\s*$", rest) or re.match(r"^\s+-", rest):
                return True
    return False


def _instance_root_from_game_root(game_root: str | Path) -> str:
    cleaned = str(game_root).strip().strip('"').rstrip("\\/")
    if not cleaned:
        return ""
    parent = os.path.dirname(cleaned)
    return parent


def matches_prism_natives(command_line: str, game_root: str | Path) -> bool:
    """Tier 2: Prism/MultiMC entry point with -Djava.library.path=<instanceRoot>/natives."""
    if not command_line or not game_root:
        return False
    if not _PRISM_ENTRY_RE.search(command_line):
        return False
    instance_root = _instance_root_from_game_root(game_root)
    if not instance_root:
        return False
    target = comparable_directory(os.path.join(instance_root, "natives"))
    if not target:
        return False
    for match in _JAVA_LIB_PATH_RE.finditer(command_line):
        raw_val = match.group(1) if match.group(1) is not None else match.group(2)
        if comparable_directory(raw_val) == target:
            return True
    return False


def matches_prism_instance_dir(command_line: str, game_root: str | Path) -> bool:
    """Tier 3: Prism/MultiMC entry point mentioning <instanceRoot> on a standalone path boundary."""
    if not command_line or not game_root:
        return False
    if not _PRISM_ENTRY_RE.search(command_line):
        return False
    instance_root = _instance_root_from_game_root(game_root)
    if not instance_root:
        return False
    needle = comparable_directory(instance_root)
    if not needle:
        return False
    haystack = command_line.replace("/", "\\").lower() if is_windows() else command_line
    start = 0
    needle_len = len(needle)
    hay_len = len(haystack)
    while start <= hay_len - needle_len:
        idx = haystack.find(needle, start)
        if idx < 0:
            break
        before_ok = (idx == 0) or (haystack[idx - 1] in ' \t\r\n"\'=;:')
        end = idx + needle_len
        after_ok = (end >= hay_len) or (haystack[end] in "\"'\\/")
        if before_ok and after_ok:
            return True
        start = idx + 1
    return False


# --- OS-specific process inspection ---


def _windows_live_pid_info(pid: int) -> LivePidInfo | None:
    if pid <= 0:
        return None
    from ctypes import wintypes

    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    SYNCHRONIZE = 0x00100000
    WAIT_OBJECT_0 = 0x00000000
    STILL_ACTIVE = 259

    class FILETIME(ctypes.Structure):
        _fields_ = [
            ("dwLowDateTime", wintypes.DWORD),
            ("dwHighDateTime", wintypes.DWORD),
        ]

    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel32.OpenProcess.restype = wintypes.HANDLE
    kernel32.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    kernel32.WaitForSingleObject.restype = wintypes.DWORD
    kernel32.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
    kernel32.GetExitCodeProcess.restype = wintypes.BOOL
    kernel32.GetProcessTimes.argtypes = [
        wintypes.HANDLE,
        ctypes.POINTER(FILETIME),
        ctypes.POINTER(FILETIME),
        ctypes.POINTER(FILETIME),
        ctypes.POINTER(FILETIME),
    ]
    kernel32.GetProcessTimes.restype = wintypes.BOOL
    kernel32.QueryFullProcessImageNameW.argtypes = [
        wintypes.HANDLE,
        wintypes.DWORD,
        wintypes.LPWSTR,
        ctypes.POINTER(wintypes.DWORD),
    ]
    kernel32.QueryFullProcessImageNameW.restype = wintypes.BOOL
    kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel32.CloseHandle.restype = wintypes.BOOL

    ERROR_ACCESS_DENIED = 5
    has_sync = True
    handle = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, False, int(pid))
    if not handle:
        first_err = ctypes.get_last_error()
        has_sync = False
        handle = kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, int(pid))
        if not handle:
            err = ctypes.get_last_error() or first_err
            if err == ERROR_ACCESS_DENIED:
                return LivePidInfo(pid=pid, name="", start_time_utc=None, command_line="")
            return None
    try:
        # Confirm process has not already exited (guards against lingering handles).
        if has_sync:
            if kernel32.WaitForSingleObject(handle, 0) == WAIT_OBJECT_0:
                return None
        else:
            exit_code = wintypes.DWORD(0)
            if kernel32.GetExitCodeProcess(handle, ctypes.byref(exit_code)) and exit_code.value != STILL_ACTIVE:
                return None

        start_utc: datetime | None = None
        creation = FILETIME()
        exit_ft = FILETIME()
        kernel_ft = FILETIME()
        user_ft = FILETIME()
        if kernel32.GetProcessTimes(
            handle,
            ctypes.byref(creation),
            ctypes.byref(exit_ft),
            ctypes.byref(kernel_ft),
            ctypes.byref(user_ft),
        ):
            ticks = (creation.dwHighDateTime << 32) | creation.dwLowDateTime
            if ticks >= _WINDOWS_EPOCH_TICKS:
                micros = (ticks - _WINDOWS_EPOCH_TICKS) / 10.0
                start_utc = datetime(1970, 1, 1, tzinfo=timezone.utc) + timedelta(microseconds=micros)

        buf_len = wintypes.DWORD(32768)
        buf = ctypes.create_unicode_buffer(buf_len.value)
        image_name = ""
        if kernel32.QueryFullProcessImageNameW(handle, 0, buf, ctypes.byref(buf_len)):
            image_name = image_base_name(os.path.basename(buf.value))

        return LivePidInfo(pid=pid, name=image_name, start_time_utc=start_utc)
    finally:
        kernel32.CloseHandle(handle)


def _posix_boot_time() -> float | None:
    try:
        with open("/proc/stat", "r", encoding="utf-8", errors="replace") as handle:
            for line in handle:
                if line.startswith("btime "):
                    return float(line.split()[1])
    except (OSError, ValueError, IndexError):
        return None
    return None


def _posix_clk_tck() -> float:
    try:
        val = os.sysconf("SC_CLK_TCK")
        if isinstance(val, int) and val > 0:
            return float(val)
    except (AttributeError, OSError, ValueError):
        pass
    return 100.0


def _posix_read_stat(
    pid: int, btime: float | None = None, clk_tck: float | None = None
) -> tuple[str, datetime | None] | None:
    try:
        stat_text = Path(f"/proc/{pid}/stat").read_text(encoding="utf-8", errors="replace")
    except OSError:
        return None
    rparen = stat_text.rfind(")")
    if rparen < 0:
        return None
    fields = stat_text[rparen + 2 :].split()
    if not fields:
        return None
    state = fields[0]
    start_utc: datetime | None = None
    # Field 22 (starttime) is index 19 after field 2 `(comm)`.
    if len(fields) > 19:
        if btime is None:
            btime = _posix_boot_time()
        if btime is not None:
            if clk_tck is None:
                clk_tck = _posix_clk_tck()
            try:
                starttime_ticks = int(fields[19])
                epoch = btime + (starttime_ticks / clk_tck)
                start_utc = datetime.fromtimestamp(epoch, tz=timezone.utc)
            except (OSError, OverflowError, ValueError):
                start_utc = None
    return state, start_utc


def _posix_pid_start_time(pid: int, btime: float | None = None, clk_tck: float | None = None) -> datetime | None:
    parsed = _posix_read_stat(pid, btime=btime, clk_tck=clk_tck)
    if parsed is None:
        return None
    return parsed[1]


def _posix_read_cmdline(pid: int) -> str:
    try:
        raw = Path(f"/proc/{pid}/cmdline").read_bytes()
    except OSError:
        return ""
    if not raw:
        return ""
    parts = [p.decode("utf-8", errors="replace") for p in raw.split(b"\x00") if p]
    formatted: list[str] = []
    for part in parts:
        if any(ch.isspace() for ch in part) and '"' not in part:
            formatted.append(f'"{part}"')
        else:
            formatted.append(part)
    return " ".join(formatted)


def _parse_ps_lstart(lstart_text: str) -> datetime | None:
    cleaned = " ".join(lstart_text.strip().split())
    if not cleaned:
        return None
    try:
        local_dt = datetime.strptime(cleaned, "%a %b %d %H:%M:%S %Y")
        return local_dt.astimezone(timezone.utc)
    except (OSError, OverflowError, ValueError):
        return None


def _posix_live_pid_info_via_ps(pid: int) -> LivePidInfo | None:
    ps_env = dict(os.environ)
    ps_env["LC_ALL"] = "C"
    try:
        res = subprocess.run(
            ["ps", "-ww", "-p", str(pid), "-o", "state=,lstart=,comm="],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=10,
            check=False,
            env=ps_env,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    if res.returncode != 0:
        return None
    line = (res.stdout or "").strip()
    if not line:
        return None
    m = _PS_STATE_LSTART_COMM_RE.match(line)
    if m:
        state = m.group(1)
        if state and state[0] in _ZOMBIE_STATES:
            return None
        start_utc = _parse_ps_lstart(m.group(2))
        comm = os.path.basename(m.group(3).strip())
        return LivePidInfo(pid=pid, name=image_base_name(comm), start_time_utc=start_utc)
    # Fallback without lstart if ps variant differs.
    try:
        res2 = subprocess.run(
            ["ps", "-ww", "-p", str(pid), "-o", "state=,comm="],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=10,
            check=False,
            env=ps_env,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    if res2.returncode != 0:
        return None
    line2 = (res2.stdout or "").strip()
    if not line2:
        return None
    parts = line2.split(None, 1)
    if parts and parts[0] and parts[0][0] in _ZOMBIE_STATES:
        return None
    comm = os.path.basename(parts[1].strip()) if len(parts) > 1 else ""
    return LivePidInfo(pid=pid, name=image_base_name(comm), start_time_utc=None)


def _posix_live_pid_info(pid: int) -> LivePidInfo | None:
    if pid <= 0:
        return None
    if not Path("/proc").is_dir():
        return _posix_live_pid_info_via_ps(pid)
    proc_dir = Path(f"/proc/{pid}")
    if not proc_dir.is_dir():
        return None
    stat_info = _posix_read_stat(pid)
    if stat_info is not None and stat_info[0] in _ZOMBIE_STATES:
        return None
    try:
        comm = (proc_dir / "comm").read_text(encoding="utf-8", errors="replace").strip()
    except OSError:
        return None
    start_utc = stat_info[1] if stat_info is not None else _posix_pid_start_time(pid)
    return LivePidInfo(pid=pid, name=image_base_name(comm), start_time_utc=start_utc)


def get_live_pid_info(pid: int) -> LivePidInfo | None:
    """Inspect one PID directly without enumerating the full process table."""
    if is_windows():
        return _windows_live_pid_info(pid)
    return _posix_live_pid_info(pid)


def _find_powershell() -> str:
    for candidate in ("powershell.exe", "pwsh.exe", "powershell", "pwsh"):
        found = shutil.which(candidate)
        if found:
            return found
    return "powershell.exe"


def _list_windows_processes(image_pattern: str, *, strict: bool = False) -> list[ProcessInfo]:
    utf8_prefix = (
        "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8;"
        "$OutputEncoding = [System.Text.Encoding]::UTF8;"
        "$ErrorActionPreference='Stop';"
    )
    if image_pattern == DEFAULT_GAME_IMAGE_PATTERN:
        cim_expr = "Get-CimInstance Win32_Process -Filter \"Name='java.exe' OR Name='javaw.exe'\""
    else:
        cim_expr = "Get-CimInstance Win32_Process"
    query = (
        utf8_prefix
        + f"$p=@({cim_expr} | "
        "ForEach-Object { [pscustomobject]@{"
        "ProcessId=[int]$_.ProcessId; Name=[string]$_.Name; CommandLine=[string]$_.CommandLine; "
        "StartTimeUtc=if($null -ne $_.CreationDate){([datetime]$_.CreationDate).ToUniversalTime().ToString('o')}else{''}"
        "} }); ConvertTo-Json -InputObject $p -Compress"
    )
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        res = subprocess.run(
            [_find_powershell(), "-NoProfile", "-NonInteractive", "-Command", query],
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=15,
            check=False,
            creationflags=flags,
        )
    except (OSError, subprocess.SubprocessError) as exc:
        if strict:
            raise SafetyError(
                f"Failed to enumerate running Windows processes: {exc}",
                code="process_enumeration_failed",
            ) from exc
        return []
    if res.returncode != 0:
        if strict:
            err_detail = (res.stderr or res.stdout or "").strip()
            raise SafetyError(
                f"Windows process enumeration failed (exit {res.returncode}): {err_detail}",
                code="process_enumeration_failed",
            )
        return []
    raw = (res.stdout or "").strip()
    if not raw:
        if strict:
            raise SafetyError(
                "Windows process enumeration returned empty output.",
                code="process_enumeration_failed",
            )
        return []
    try:
        parsed = json.loads(raw)
    except json.JSONDecodeError as exc:
        if strict:
            raise SafetyError(
                f"Windows process enumeration returned invalid JSON: {exc}",
                code="process_enumeration_failed",
            ) from exc
        return []
    rows = parsed if isinstance(parsed, list) else ([parsed] if isinstance(parsed, dict) else [])
    compiled = re.compile(image_pattern, re.IGNORECASE)
    out: list[ProcessInfo] = []
    for row in rows:
        if not isinstance(row, dict):
            continue
        name = image_base_name(str(row.get("Name") or ""))
        if image_pattern != DEFAULT_GAME_IMAGE_PATTERN and not compiled.search(name):
            continue
        cmd = str(row.get("CommandLine") or "")
        if not cmd.strip():
            if strict:
                raise SafetyError(
                    f"Cannot inspect command line for running process '{name or 'java'}' "
                    f"(PID {row.get('ProcessId')}); it may be elevated or owned by another user. "
                    "Refusing to assume the client is stopped — close that process or run this command elevated.",
                    code="process_enumeration_failed",
                )
            continue
        try:
            pid = int(row.get("ProcessId") or 0)
        except (TypeError, ValueError):
            continue
        if pid <= 0:
            continue
        start_utc = parse_utc_timestamp(row.get("StartTimeUtc"))
        out.append(ProcessInfo(pid=pid, name=name, command_line=cmd, start_time_utc=start_utc))
    return out


def _extract_ps_image_name(args_text: str, comm_hint: str = "") -> str:
    if comm_hint:
        hint_base = image_base_name(os.path.basename(comm_hint.strip()))
        if hint_base:
            return hint_base
    stripped = args_text.strip()
    if not stripped:
        return ""
    before_flag = re.split(r"\s+[-@]", stripped, maxsplit=1)[0].strip().strip("\"'")
    if before_flag:
        candidate = image_base_name(os.path.basename(before_flag))
        if candidate:
            return candidate
    first = stripped.split(None, 1)[0].strip("\"'")
    return image_base_name(os.path.basename(first))


def _list_posix_processes_via_ps(image_pattern: str, *, strict: bool = False) -> list[ProcessInfo]:
    compiled = re.compile(image_pattern, re.IGNORECASE)
    ps_env = dict(os.environ)
    ps_env["LC_ALL"] = "C"

    commands: list[tuple[list[str], bool]] = [
        (["ps", "-ww", "-eo", "pid=,lstart=,args="], True),
        (["ps", "-ww", "-ax", "-o", "pid=,lstart=,args="], True),
        (["ps", "-ww", "-ax", "-o", "pid=,comm=,args="], False),
    ]
    last_error = ""
    res: subprocess.CompletedProcess[str] | None = None
    has_lstart = True
    for argv, uses_lstart in commands:
        try:
            attempt = subprocess.run(
                argv,
                stdin=subprocess.DEVNULL,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=15,
                check=False,
                env=ps_env,
            )
        except (OSError, subprocess.SubprocessError) as exc:
            last_error = str(exc)
            continue
        if attempt.returncode == 0:
            res = attempt
            has_lstart = uses_lstart
            break
        last_error = (attempt.stderr or "").strip() or f"ps exited {attempt.returncode}"

    if res is None:
        if strict:
            raise SafetyError(
                f"Failed to enumerate POSIX processes via ps: {last_error or 'ps unavailable'}",
                code="process_enumeration_failed",
            )
        return []

    out: list[ProcessInfo] = []
    for raw_line in (res.stdout or "").splitlines():
        line = raw_line.strip()
        if not line:
            continue
        pid = 0
        start_utc: datetime | None = None
        comm_hint = ""
        cmd = ""
        if has_lstart:
            m = _PS_LSTART_LINE_RE.match(line)
            if not m:
                continue
            pid = int(m.group(1))
            start_utc = _parse_ps_lstart(m.group(2))
            cmd = m.group(3).strip()
        else:
            parts = line.split(None, 2)
            if len(parts) < 3 or not parts[0].isdigit():
                continue
            pid = int(parts[0])
            comm_hint = parts[1]
            cmd = parts[2].strip()
        if pid <= 0 or not cmd:
            continue
        name = _extract_ps_image_name(cmd, comm_hint=comm_hint)
        first_tok = image_base_name(os.path.basename(cmd.split(None, 1)[0].strip("\"'")))
        matched_name = name if compiled.search(name) else (first_tok if compiled.search(first_tok) else "")
        if not matched_name:
            continue
        out.append(ProcessInfo(pid=pid, name=matched_name, command_line=cmd, start_time_utc=start_utc))
    return out


def _list_posix_processes(image_pattern: str, *, strict: bool = False) -> list[ProcessInfo]:
    proc_root = Path("/proc")
    if not proc_root.is_dir():
        return _list_posix_processes_via_ps(image_pattern, strict=strict)
    compiled = re.compile(image_pattern, re.IGNORECASE)
    btime = _posix_boot_time()
    clk_tck = _posix_clk_tck()
    geteuid_fn = getattr(os, "geteuid", None)
    my_euid = geteuid_fn() if callable(geteuid_fn) else None
    out: list[ProcessInfo] = []
    try:
        entries = list(os.scandir(proc_root))
    except OSError:
        return _list_posix_processes_via_ps(image_pattern, strict=strict)
    for entry in entries:
        if not entry.name.isdigit():
            continue
        pid = int(entry.name)
        stat_info = _posix_read_stat(pid, btime=btime, clk_tck=clk_tck)
        if stat_info is not None and stat_info[0] in _ZOMBIE_STATES:
            continue
        try:
            comm = (Path(entry.path) / "comm").read_text(encoding="utf-8", errors="replace").strip()
        except PermissionError as exc:
            try:
                entry_stat = os.stat(entry.path)
            except OSError:
                continue
            if my_euid is not None and entry_stat.st_uid != my_euid:
                continue
            if strict:
                raise SafetyError(
                    f"Cannot inspect /proc/{pid}/comm ({exc}; /proc may be mounted with hidepid); "
                    "refusing to assume the client is stopped.",
                    code="process_enumeration_failed",
                ) from exc
            continue
        except OSError:
            continue
        name = image_base_name(comm)
        if not compiled.search(name):
            continue
        cmd = _posix_read_cmdline(pid)
        if not cmd.strip():
            recheck_stat = _posix_read_stat(pid, btime=btime, clk_tck=clk_tck)
            if recheck_stat is not None and recheck_stat[0] in _ZOMBIE_STATES:
                continue
            if strict and Path(entry.path).exists():
                raise SafetyError(
                    f"Cannot inspect /proc/{pid}/cmdline for running process '{name}' (PID {pid}); "
                    "refusing to assume the client is stopped — close that process or run with sufficient permissions.",
                    code="process_enumeration_failed",
                )
            continue
        start_utc = stat_info[1] if stat_info is not None else _posix_pid_start_time(pid, btime=btime, clk_tck=clk_tck)
        out.append(ProcessInfo(pid=pid, name=name, command_line=cmd, start_time_utc=start_utc))
    return out


def list_candidate_processes(image_pattern: str | None = None, *, strict: bool = False) -> list[ProcessInfo]:
    """Enumerate live candidate game processes across Windows and Linux/POSIX."""
    pattern = image_pattern or get_game_image_pattern()
    if is_windows():
        return _list_windows_processes(pattern, strict=strict)
    return _list_posix_processes(pattern, strict=strict)


def resolve_game_process(
    game_root: str | Path,
    *,
    processes: Sequence[ProcessInfo] | None = None,
    registry_pid: int = 0,
    registry_started_at: Any = None,
    registry_updated_at: Any = None,
    image_pattern: str | None = None,
    pid_lookup: Callable[[int], LivePidInfo | None] | None = None,
    strict: bool = False,
) -> GameProcessMatch:
    """Resolve the running game JVM for one instance using 4-tier matching.

    Tiers:
      1. --gameDir exact/unquoted-with-spaces
      2. Prism/MultiMC NewLaunch + -Djava.library.path=<instance>/natives
      3. Prism/MultiMC NewLaunch + standalone <instance> path component
      4. Runtime registry PID + image pattern + start-time verification (+/- 3s)
    Stale registry PIDs are reported cleanly and never counted as running.
    """
    pattern = image_pattern or get_game_image_pattern()
    compiled = re.compile(pattern, re.IGNORECASE)
    candidates = list(processes) if processes is not None else list_candidate_processes(pattern, strict=strict)

    matched: list[ProcessInfo] = []
    for proc in candidates:
        name_ok = (not proc.name) or bool(compiled.search(image_base_name(proc.name)))
        if not name_ok:
            continue
        if (
            matches_game_dir(proc.command_line, game_root)
            or matches_prism_natives(proc.command_line, game_root)
            or matches_prism_instance_dir(proc.command_line, game_root)
        ):
            matched.append(proc)

    if matched:
        chosen = next((p for p in matched if p.pid == registry_pid), matched[0])
        if matches_game_dir(chosen.command_line, game_root):
            method = "gameDir"
        elif matches_prism_natives(chosen.command_line, game_root):
            method = "prismNatives"
        else:
            method = "prismInstanceDir"

        start_utc = chosen.start_time_utc
        if start_utc is None and processes is None:
            live = pid_lookup(chosen.pid) if pid_lookup is not None else get_live_pid_info(chosen.pid)
            if live is not None:
                start_utc = live.start_time_utc

        stale_pid = 0
        stale_reason = ""
        if registry_pid > 0 and registry_pid != chosen.pid:
            stale_pid = registry_pid
            stale_reason = "registry_pid_differs_from_game_dir_match"

        return GameProcessMatch(
            running=True,
            pid=chosen.pid,
            method=method,
            image_name=image_base_name(chosen.name),
            start_time_utc=start_utc,
            stale_registry_pid=stale_pid,
            stale_reason=stale_reason,
        )

    if registry_pid <= 0:
        return GameProcessMatch(
            running=False,
            pid=0,
            method="none",
            image_name="",
            start_time_utc=None,
        )

    info = pid_lookup(registry_pid) if pid_lookup is not None else get_live_pid_info(registry_pid)
    stale = ""
    if info is None:
        stale = "process_not_found"
    elif pattern and not compiled.search(image_base_name(info.name)):
        stale = f"image_mismatch:{info.name}"
    else:
        own = next((p for p in candidates if p.pid == registry_pid), None)
        if own is not None and extract_game_dir_values(own.command_line):
            stale = "game_dir_mismatch"

    if not stale and info is not None and info.start_time_utc is not None:
        actual_utc = parse_utc_timestamp(info.start_time_utc)
        recorded_utc = parse_utc_timestamp(registry_started_at)
        if actual_utc is not None:
            if recorded_utc is not None:
                if abs((actual_utc - recorded_utc).total_seconds()) > START_TIME_TOLERANCE_SECONDS:
                    stale = "start_time_mismatch"
            else:
                updated_utc = parse_utc_timestamp(registry_updated_at)
                if updated_utc is not None and actual_utc > updated_utc + timedelta(
                    seconds=REGISTRY_UPDATE_GRACE_SECONDS
                ):
                    stale = "started_after_registry_update"

    if stale:
        return GameProcessMatch(
            running=False,
            pid=0,
            method="none",
            image_name="",
            start_time_utc=None,
            stale_registry_pid=registry_pid,
            stale_reason=stale,
        )

    assert info is not None
    return GameProcessMatch(
        running=True,
        pid=registry_pid,
        method="registry",
        image_name=image_base_name(info.name),
        start_time_utc=info.start_time_utc,
    )


def is_same_process_alive(
    pid: int,
    expected_start_time_utc: Any = None,
    *,
    tolerance_seconds: float = START_TIME_TOLERANCE_SECONDS,
    pid_lookup: Callable[[int], LivePidInfo | None] | None = None,
) -> bool:
    """Verify that the exact process identity (PID + optional UTC start time) is still alive."""
    if pid <= 0:
        return False
    info = pid_lookup(pid) if pid_lookup is not None else get_live_pid_info(pid)
    if info is None:
        return False
    expected = parse_utc_timestamp(expected_start_time_utc)
    if expected is None:
        return True
    actual = parse_utc_timestamp(info.start_time_utc)
    if actual is None:
        return False
    return abs((actual - expected).total_seconds()) <= tolerance_seconds


def wait_for_process_exit(
    pid: int,
    expected_start_time_utc: Any = None,
    *,
    timeout_seconds: float = 60.0,
    poll_interval: float = 0.5,
    pid_lookup: Callable[[int], LivePidInfo | None] | None = None,
) -> bool:
    """Wait until the exact process identity exits or timeout_seconds elapses."""
    deadline = time.monotonic() + max(0.0, timeout_seconds)
    while True:
        if not is_same_process_alive(pid, expected_start_time_utc, pid_lookup=pid_lookup):
            return True
        if time.monotonic() >= deadline:
            return False
        time.sleep(min(poll_interval, max(0.05, deadline - time.monotonic())))


# --- Detached process spawn ---


def spawn_detached(
    argv: Sequence[str],
    *,
    log_dir: Path | None = None,
    log_name: str = "cma-detached",
    cwd: str | Path | None = None,
    env: Mapping[str, str] | None = None,
) -> tuple[int, Path | None]:
    """Launch a detached child process that outlives the CLI and inherits no caller pipes."""
    log_path: Path | None = None
    log_fp = None
    try:
        if log_dir is not None:
            log_dir.mkdir(parents=True, exist_ok=True)
            stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%f")[:-3] + "Z"
            log_path = log_dir / f"{stamp}-{log_name}.log"
            log_fp = open(log_path, "ab")
        stdout_target = log_fp if log_fp is not None else subprocess.DEVNULL
        stderr_target = subprocess.STDOUT if log_fp is not None else subprocess.DEVNULL

        kwargs: dict[str, Any] = {
            "stdin": subprocess.DEVNULL,
            "stdout": stdout_target,
            "stderr": stderr_target,
            "close_fds": True,
        }
        if cwd is not None:
            kwargs["cwd"] = str(cwd)
        if env is not None:
            kwargs["env"] = dict(env)

        if is_windows():
            create_new_process_group = getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0x00000200)
            detached_process = getattr(subprocess, "DETACHED_PROCESS", 0x00000008)
            kwargs["creationflags"] = create_new_process_group | detached_process
        else:
            kwargs["start_new_session"] = True

        proc = subprocess.Popen(list(argv), **kwargs)
        return proc.pid, log_path
    finally:
        if log_fp is not None:
            log_fp.close()


# --- Graceful main-window close (NEVER force-kills) ---


def close_main_window(pid: int) -> bool:
    """Post WM_CLOSE (0x0010) to the main window of `pid` on Windows; return False on POSIX.

    This is strictly equivalent to clicking the window's close button and NEVER calls
    TerminateProcess or sends SIGKILL/SIGTERM.
    """
    if pid <= 0 or not is_windows():
        return False

    from ctypes import wintypes

    WM_CLOSE = 0x0010
    GW_OWNER = 4

    user32 = ctypes.WinDLL("user32", use_last_error=True)
    WNDENUMPROC = ctypes.WINFUNCTYPE(wintypes.BOOL, wintypes.HWND, ctypes.c_ssize_t)

    user32.EnumWindows.argtypes = [WNDENUMPROC, ctypes.c_ssize_t]
    user32.EnumWindows.restype = wintypes.BOOL
    user32.GetWindowThreadProcessId.argtypes = [wintypes.HWND, ctypes.POINTER(wintypes.DWORD)]
    user32.GetWindowThreadProcessId.restype = wintypes.DWORD
    user32.IsWindowVisible.argtypes = [wintypes.HWND]
    user32.IsWindowVisible.restype = wintypes.BOOL
    user32.GetWindow.argtypes = [wintypes.HWND, wintypes.UINT]
    user32.GetWindow.restype = wintypes.HWND
    user32.PostMessageW.argtypes = [wintypes.HWND, wintypes.UINT, ctypes.c_size_t, ctypes.c_ssize_t]
    user32.PostMessageW.restype = wintypes.BOOL

    top_level: list[int] = []
    any_visible: list[int] = []

    def _callback(hwnd: int, _lparam: int) -> bool:
        proc_id = wintypes.DWORD(0)
        user32.GetWindowThreadProcessId(hwnd, ctypes.byref(proc_id))
        if proc_id.value == pid and user32.IsWindowVisible(hwnd):
            any_visible.append(hwnd)
            if not user32.GetWindow(hwnd, GW_OWNER):
                top_level.append(hwnd)
        return True

    cb = WNDENUMPROC(_callback)
    user32.EnumWindows(cb, 0)

    targets = top_level if top_level else any_visible
    if not targets:
        return False

    sent = False
    for hwnd in targets:
        if user32.PostMessageW(hwnd, WM_CLOSE, 0, 0):
            sent = True
    return sent


# --- World session.lock non-destructive probe ---


def probe_session_lock(world_dir: str | Path) -> str:
    """Probe Minecraft's `<world_dir>/session.lock` non-destructively.

    Returns one of: 'locked', 'unlocked', 'missing', 'indeterminate'.
    """
    base = Path(world_dir)
    lock_path = base if (base.name == "session.lock" and base.is_file()) else (base / "session.lock")
    if not lock_path.exists():
        return "missing"
    if lock_path.is_dir():
        return "indeterminate"
    if is_windows():
        return _probe_session_lock_windows(lock_path)
    return _probe_session_lock_posix(lock_path)


def _probe_session_lock_windows(lock_path: Path) -> str:
    from ctypes import wintypes

    GENERIC_READ = 0x80000000
    GENERIC_WRITE = 0x40000000
    FILE_SHARE_READ = 0x00000001
    FILE_SHARE_WRITE = 0x00000002
    FILE_SHARE_DELETE = 0x00000004
    OPEN_EXISTING = 3
    FILE_ATTRIBUTE_NORMAL = 0x00000080
    LOCKFILE_FAIL_IMMEDIATELY = 0x00000001
    LOCKFILE_EXCLUSIVE_LOCK = 0x00000002
    ERROR_FILE_NOT_FOUND = 2
    ERROR_PATH_NOT_FOUND = 3
    ERROR_SHARING_VIOLATION = 32
    ERROR_LOCK_VIOLATION = 33
    INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value

    class OVERLAPPED(ctypes.Structure):
        _fields_ = [
            ("Internal", ctypes.c_size_t),
            ("InternalHigh", ctypes.c_size_t),
            ("Offset", wintypes.DWORD),
            ("OffsetHigh", wintypes.DWORD),
            ("hEvent", wintypes.HANDLE),
        ]

    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.CreateFileW.argtypes = [
        wintypes.LPCWSTR,
        wintypes.DWORD,
        wintypes.DWORD,
        wintypes.LPVOID,
        wintypes.DWORD,
        wintypes.DWORD,
        wintypes.HANDLE,
    ]
    kernel32.CreateFileW.restype = wintypes.HANDLE
    kernel32.LockFileEx.argtypes = [
        wintypes.HANDLE,
        wintypes.DWORD,
        wintypes.DWORD,
        wintypes.DWORD,
        wintypes.DWORD,
        ctypes.POINTER(OVERLAPPED),
    ]
    kernel32.LockFileEx.restype = wintypes.BOOL
    kernel32.UnlockFileEx.argtypes = [
        wintypes.HANDLE,
        wintypes.DWORD,
        wintypes.DWORD,
        wintypes.DWORD,
        ctypes.POINTER(OVERLAPPED),
    ]
    kernel32.UnlockFileEx.restype = wintypes.BOOL
    kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel32.CloseHandle.restype = wintypes.BOOL

    handle = kernel32.CreateFileW(
        str(lock_path),
        GENERIC_READ | GENERIC_WRITE,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        None,
        OPEN_EXISTING,
        FILE_ATTRIBUTE_NORMAL,
        None,
    )
    if handle == INVALID_HANDLE_VALUE or not handle:
        err = ctypes.get_last_error()
        if err in (ERROR_FILE_NOT_FOUND, ERROR_PATH_NOT_FOUND):
            return "missing"
        if err in (ERROR_SHARING_VIOLATION, ERROR_LOCK_VIOLATION):
            return "locked"
        return "indeterminate"

    try:
        overlapped = OVERLAPPED()
        acquired = kernel32.LockFileEx(
            handle,
            LOCKFILE_EXCLUSIVE_LOCK | LOCKFILE_FAIL_IMMEDIATELY,
            0,
            1,
            0,
            ctypes.byref(overlapped),
        )
        if acquired:
            kernel32.UnlockFileEx(handle, 0, 1, 0, ctypes.byref(overlapped))
            return "unlocked"
        err = ctypes.get_last_error()
        if err in (ERROR_LOCK_VIOLATION, ERROR_SHARING_VIOLATION):
            return "locked"
        return "indeterminate"
    finally:
        kernel32.CloseHandle(handle)


def _probe_session_lock_posix(lock_path: Path) -> str:
    import fcntl

    fd: int | None = None
    try:
        try:
            fd = os.open(str(lock_path), os.O_RDWR)
        except PermissionError:
            fd = os.open(str(lock_path), os.O_RDONLY)
    except FileNotFoundError:
        return "missing"
    except OSError:
        return "indeterminate"

    try:
        # Non-destructive POSIX lock query via F_GETLK (never acquires LOCK_EX).
        if sys.platform == "darwin" or "bsd" in sys.platform:
            # BSD/macOS struct flock: off_t l_start, off_t l_len, pid_t l_pid, short l_type, short l_whence
            flock_buf = struct.pack("qqihh", 0, 0, 0, fcntl.F_WRLCK, os.SEEK_SET)
            res = fcntl.fcntl(fd, fcntl.F_GETLK, flock_buf)
            l_type = struct.unpack("qqihh", res)[3]
        else:
            # Linux struct flock: short l_type, short l_whence, off_t l_start, off_t l_len, pid_t l_pid (+ padding)
            flock_buf = struct.pack("hhqqi", fcntl.F_WRLCK, os.SEEK_SET, 0, 0, 0) + b"\x00" * 8
            res = fcntl.fcntl(fd, fcntl.F_GETLK, flock_buf)
            l_type = struct.unpack_from("h", res, 0)[0]
        return "unlocked" if l_type == fcntl.F_UNLCK else "locked"
    except OSError as exc:
        if exc.errno in (errno.EAGAIN, errno.EACCES, errno.EWOULDBLOCK):
            return "locked"
        return "indeterminate"
    finally:
        if fd is not None:
            try:
                os.close(fd)
            except OSError:
                pass
