"""Small concurrent JSON-lines App Server transport; never handles auth secrets."""
from __future__ import annotations

import json
import os
from pathlib import Path
import queue
import shutil
import subprocess
import threading


class RPCError(RuntimeError):
    def __init__(self, error):
        self.error = error
        super().__init__(str(error))


def resolve_codex(configured=None, desktop_bin=None):
    """Resolve each new process, including desktop updates that remove hashed paths."""
    setting = str(configured or "auto")
    pinned = Path(setting).expanduser()
    desktop = Path(desktop_bin) if desktop_bin else Path(os.environ.get("LOCALAPPDATA", Path.home() / "AppData/Local")) / "OpenAI/Codex/bin"
    # Migrate old desktop-version paths automatically; keep deliberate custom installs pinned.
    packaged = pinned.name.lower() == "codex.exe" and pinned.parent.parent == desktop
    if setting != "auto" and not packaged:
        if pinned.is_file():
            return str(pinned.resolve())
        found = shutil.which(setting)
        if found:
            return found
        raise FileNotFoundError(f"配置的 Codex 程序不存在：{setting}")
    candidates = []
    if desktop.is_dir():
        for candidate in desktop.glob("*/codex.exe"):
            try:
                if candidate.is_file():
                    candidates.append((candidate.stat().st_mtime_ns, candidate.parent.stat().st_mtime_ns, candidate))
            except OSError:
                continue  # An updater may remove a version during discovery.
    if candidates:
        return str(max(candidates, key=lambda item: item[:2])[2].resolve())
    found = shutil.which("codex")
    if found:
        return found
    raise FileNotFoundError("未找到 Codex 程序；请完成 Codex 桌面端更新后重试。")


class AppServer:
    def __init__(self, cwd, codex=None, stderr_path=None, config=None):
        self.cwd = str(Path(cwd).resolve())
        self.configured_codex = codex
        self.codex = None
        self.stderr_path = Path(stderr_path or Path(self.cwd) / "logs" / "app-server.stderr.log")
        self.config = config or {}
        self.events = queue.Queue()
        self._lock = threading.Lock()
        self._pending = {}
        self._next_id = 0
        self.process = None

    def start(self):
        if self.process is not None:
            raise RuntimeError("AppServer has already started")
        self.stderr_path.parent.mkdir(parents=True, exist_ok=True)
        self._stderr = self.stderr_path.open("a", encoding="utf-8")
        try:
            for attempt in range(2):
                self.codex = resolve_codex(self.configured_codex)
                command = [self.codex, "app-server", "--stdio"]
                for key, value in self.config.items():
                    command.extend(["-c", f"{key}={json.dumps(value, ensure_ascii=False)}"])
                try:
                    self.process = subprocess.Popen(command, cwd=self.cwd, stdin=subprocess.PIPE,
                        stdout=subprocess.PIPE, stderr=self._stderr, text=True, encoding="utf-8",
                        bufsize=1, creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0)
                    break
                except FileNotFoundError:
                    if attempt:
                        raise
        except BaseException:
            self._stderr.close()
            raise
        self._reader = threading.Thread(target=self._read, name="codex-rpc-reader", daemon=True)
        self._reader.start()
        result = self.request("initialize", {"clientInfo": {"name": "minecraft_companion",
            "version": "0.6.0"}, "capabilities": {"experimentalApi": True}})
        self.notify("initialized", {})
        return result

    def _write(self, payload):
        with self._lock:
            if self.process is None or self.process.poll() is not None:
                raise RuntimeError("App Server is not running")
            self.process.stdin.write(json.dumps(payload, ensure_ascii=False) + "\n")
            self.process.stdin.flush()

    def _read(self):
        try:
            for line in self.process.stdout:
                try:
                    message = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if "method" not in message and "id" in message:
                    with self._lock:
                        waiter = self._pending.get(message["id"])
                    if waiter:
                        try:
                            waiter.put_nowait(message)
                        except queue.Full:
                            pass
                else:
                    self.events.put(message)
        finally:
            with self._lock:
                waiters = list(self._pending.values())
            for waiter in waiters:
                try:
                    waiter.put_nowait({"error": {"message": "App Server connection closed"}})
                except queue.Full:
                    pass
            self.events.put({"method": "transport/closed", "params": {}})

    def request(self, method, params=None, timeout=30):
        with self._lock:
            self._next_id += 1
            request_id = self._next_id
            waiter = queue.Queue(maxsize=1)
            self._pending[request_id] = waiter
        try:
            self._write({"id": request_id, "method": method, "params": params or {}})
            try:
                result = waiter.get(timeout=timeout)
            except queue.Empty as exc:
                raise TimeoutError(f"App Server request timed out: {method}") from exc
            if "error" in result:
                raise RPCError(result["error"])
            return result.get("result", {})
        finally:
            with self._lock:
                self._pending.pop(request_id, None)

    def notify(self, method, params=None):
        self._write({"method": method, "params": params or {}})

    def respond(self, request_id, result):
        self._write({"id": request_id, "result": result})

    def close(self):
        if self.process is not None:
            if self.process.poll() is None:
                self.process.terminate()
                try:
                    self.process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    self.process.kill()
                    self.process.wait(timeout=5)
            self._reader.join(timeout=2)
            for stream in (self.process.stdin, self.process.stdout):
                if stream:
                    stream.close()
            self._stderr.close()

    def __enter__(self):
        self.start()
        return self

    def __exit__(self, *args):
        self.close()
