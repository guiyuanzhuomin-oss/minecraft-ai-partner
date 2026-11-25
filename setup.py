"""Install this mod and its external host into an explicitly selected Windows instance."""
from __future__ import annotations

import argparse
import ctypes
import datetime
import hashlib
import json
import os
from pathlib import Path
import shutil
import sys
import zipfile

from companion_host.rpc import resolve_codex

ROOT = Path(__file__).resolve().parent
JAR_NAMES = {
    '26.3': 'ai-partner-bridge-0.11.0+26.3.jar',
    '1.20.1': 'ai-partner-bridge-0.11.1+1.20.1.jar',
}
JAR_NAME = JAR_NAMES['26.3']


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_jar(path, version='26.3'):
    if not path.is_file():
        raise ValueError('缺少模组JAR。请下载完整发行ZIP，或先从源码构建到dist/。')
    with zipfile.ZipFile(path) as archive:
        if archive.testzip() is not None:
            raise ValueError('JAR校验失败，请重新下载。')
        manifest = json.loads(archive.read('fabric.mod.json'))
        if manifest.get('id') != 'ai_partner_bridge' or manifest.get('depends', {}).get('minecraft') != version:
            raise ValueError('模组JAR与所选Minecraft版本不匹配。')


def check_unlocked(path):
    if os.name != 'nt' or not path.exists():
        return
    from ctypes import wintypes
    kernel = ctypes.WinDLL('kernel32', use_last_error=True)
    kernel.CreateFileW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD,
                                  ctypes.c_void_p, wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
    kernel.CreateFileW.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    handle = kernel.CreateFileW(str(path), 0x80000000, 0, None, 3, 0x80, None)
    if handle == ctypes.c_void_p(-1).value:
        raise ValueError('文件正在使用，请保存并完全退出Minecraft后重试：' + str(path))
    kernel.CloseHandle(handle)


def install(instance, *, codex='auto', dry_run=False, root=ROOT, version=None):
    if sys.version_info < (3, 11):
        raise ValueError('需要Python 3.11或以上。')
    root = Path(root).resolve(strict=True)
    instance = Path(instance).expanduser().resolve(strict=True)
    if not instance.is_dir():
        raise ValueError('--instance需要指向游戏工作目录。')
    available = [v for v, name in JAR_NAMES.items() if (root / 'dist' / name).is_file()]
    if version is None:
        if len(available) != 1:
            raise ValueError('请通过 --version 指定 26.3 或 1.20.1。')
        version = available[0]
    if version not in JAR_NAMES:
        raise ValueError('不支持的Minecraft版本。')
    source = root / 'dist' / JAR_NAMES[version]
    check_jar(source, version)
    if not all((root / name).is_file() for name in ('companion_host.py', 'mcp_server.py', 'companion_host/service.py')):
        raise ValueError('宿主文件不完整，请重新解压完整发行ZIP。')
    executable = resolve_codex(codex)
    settings_file = instance / 'config/ai-partner-host.json'
    previous = json.loads(settings_file.read_text(encoding='utf-8-sig')) if settings_file.exists() else {}
    data = instance / 'ai-partner-host-data'
    if previous.get('data_dir'):
        candidate = Path(previous['data_dir']).expanduser()
        if not candidate.is_absolute():
            raise ValueError('现有data_dir不是绝对路径，请先检查宿主配置，避免丢失会话。')
        data = candidate.resolve()
    interpreter = Path(sys.executable).resolve()
    pythonw = interpreter.with_name('pythonw.exe')
    if os.name == 'nt' and pythonw.is_file():
        interpreter = pythonw
    settings = {'enabled': True, 'python': str(interpreter), 'script': str(root / 'companion_host.py'),
                'data_dir': str(data), 'codex': codex, 'model': 'gpt-6.1-terra', 'effort': 'low'}
    target = instance / 'mods' / JAR_NAMES[version]
    if target.resolve() == source.resolve():
        raise ValueError('请将完整发行包解压在游戏mods目录之外。')
    old_jars = [path for path in (instance / 'mods').glob('*.jar')
                if path.name.startswith('ai-partner-bridge-') or path.name == 'ai-partner-bridge.jar']
    for path in [*old_jars, settings_file]:
        check_unlocked(path)
    plan = {'instance': str(instance), 'minecraft_version': version, 'mod': str(target), 'host_script': settings['script'],
            'data_dir': str(data), 'codex': codex, 'resolved_codex': executable,
            'jar_sha256': sha256(source), 'existing_mods': [path.name for path in old_jars], 'dry_run': dry_run}
    if dry_run:
        return plan
    backup = instance / 'ai-partner-host-backups' / datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%S%fZ')
    backup.mkdir(parents=True)
    saved = {}
    for path in [*old_jars, settings_file]:
        if path.exists():
            copy = backup / path.relative_to(instance)
            copy.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(path, copy)
            if sha256(path) != sha256(copy):
                raise ValueError('备份校验失败：' + str(path))
            saved[path] = copy
    target.parent.mkdir(parents=True, exist_ok=True)
    settings_file.parent.mkdir(parents=True, exist_ok=True)
    temporary_jar = target.with_suffix('.jar.tmp')
    temporary_settings = settings_file.with_suffix('.json.tmp')
    touched = []
    try:
        shutil.copy2(source, temporary_jar)
        if sha256(temporary_jar) != sha256(source):
            raise ValueError('复制后的JAR校验失败。')
        temporary_settings.write_text(json.dumps(settings, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        temporary_jar.replace(target)
        touched.append(target)
        temporary_settings.replace(settings_file)
        touched.append(settings_file)
        for old in old_jars:
            if old != target:
                old.unlink()
                touched.append(old)
    except Exception:
        for path in reversed(touched):
            if path in saved:
                shutil.copy2(saved[path], path)
            else:
                path.unlink(missing_ok=True)
        raise
    finally:
        temporary_jar.unlink(missing_ok=True)
        temporary_settings.unlink(missing_ok=True)
    plan['backup'] = str(backup)
    (backup / 'install-report.json').write_text(json.dumps(plan, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    return plan


def main():
    parser = argparse.ArgumentParser(description='安装Minecraft AI伙伴；请先完全退出游戏。')
    parser.add_argument('--instance', required=True, type=Path, help='启动器实际使用的游戏工作目录')
    parser.add_argument('--codex', default='auto', help='默认每次自动查找桌面端，也可指定独立CLI绝对路径')
    parser.add_argument('--version', choices=tuple(JAR_NAMES), help='包内只有一个版本时自动选择')
    parser.add_argument('--dry-run', action='store_true', help='只检查与显示计划，不写入游戏目录')
    args = parser.parse_args()
    try:
        result = install(args.instance, codex=args.codex, dry_run=args.dry_run, version=args.version)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile) as exc:
        parser.exit(1, str(exc) + '\n')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    if not args.dry_run:
        print('安装完成。请保留发行包目录，启动对应版本的Fabric并进入世界后按T说话。')


if __name__ == '__main__':
    main()
