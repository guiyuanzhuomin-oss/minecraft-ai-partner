"""Fingerprint the exact Python code exercised by runtime verification."""
import hashlib
from pathlib import Path


def fingerprint(root=None):
    root=Path(root or Path(__file__).resolve().parents[1])
    files=[root/'companion_host.py',root/'mcp_server.py',*sorted((root/'companion_host').glob('*.py'))]
    digest=hashlib.sha256()
    for path in files:
        digest.update(path.relative_to(root).as_posix().encode('utf-8')+b'\0')
        digest.update(path.read_bytes()+b'\0')
    return digest.hexdigest()
