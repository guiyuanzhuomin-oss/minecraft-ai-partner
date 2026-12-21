"""Build standalone Fabric/vanilla 1.20.1 resource packs, without redistributing mod files."""
from pathlib import Path
import json
import zipfile

ROOT = Path(__file__).resolve().parent
OUT = ROOT.parents[1] / 'dist' / 'zh_cn'


def build():
    OUT.mkdir(parents=True, exist_ok=True)
    keys = set()
    for pack in sorted(ROOT.glob('utopia-zh-*')):
        if not pack.is_dir():
            continue
        metadata = (pack / 'pack.mcmeta').read_bytes()
        assert json.loads(metadata)['pack']['pack_format'] == 15
        files = {'pack.mcmeta': metadata}
        total = 0
        for path in sorted(pack.glob('assets/*/lang/zh_cn.json')):
            data = json.loads(path.read_bytes())
            assert not keys.intersection(data), path
            assert all(isinstance(v,str) and v.strip() for v in data.values()), path
            keys.update(data)
            total += len(data)
            files[path.relative_to(pack).as_posix()] = path.read_bytes()
        assert total > 0
        dest = OUT / (pack.name + '.zip')
        with zipfile.ZipFile(dest, 'w', zipfile.ZIP_DEFLATED) as archive:
            for name, content in files.items():
                archive.writestr(name, content)
        with zipfile.ZipFile(dest) as archive:
            assert archive.testzip() is None
        print(dest.name, total)


if __name__ == '__main__':
    build()
