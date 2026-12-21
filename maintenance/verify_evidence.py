"""Read-only verification of managed test payloads, including already archived worlds."""
import argparse
import gzip
import hashlib
import json
import sys
from pathlib import Path
from zipfile import ZipFile

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from test_lifecycle import ROOT, TAG, RUN_ID, private, storage, digest


def verify(path):
    path = path.absolute()
    if (path.parent.parent not in {storage('fabric1201'), storage('mc26')}
            or not RUN_ID.fullmatch(path.name)):
        raise ValueError(f'Expected one managed run: {path}')
    private(ROOT, path)
    state = json.loads(private(path, path/'lifecycle.json').read_text(encoding='utf-8'))
    if (state.get('id') != path.name or state.get('format') != TAG or
            state.get('suite') != path.parent.name or state.get('status') != 'passed'):
        raise ValueError(f'Not a completed managed success: {path}')
    catalog=private(path,path/'payload.json.gz',True)
    if not catalog.exists() and state.get('warnings'):
        catalog=private(path,path/'post-check.json.gz')
    with gzip.open(catalog,'rt',encoding='utf-8') as f:
        expected=json.load(f)
    zipped=private(path,path/'evidence.zip',True)
    if zipped.exists():
        with ZipFile(zipped) as z:
            if len(z.namelist())!=len(expected) or set(z.namelist())!=expected.keys():
                raise ValueError(f'Unexpected archive entries: {path}')
            for key,sha in expected.items():
                with z.open(key) as f:
                    if hashlib.file_digest(f,'sha256').hexdigest()!=sha:
                        raise ValueError(f'Invalid archive entry: {key}')
    else:
        for key,sha in expected.items():
            if digest(private(path,path/key))!=sha:
                raise ValueError(f'Invalid payload: {key}')
    result={'run':path.name,'archived':zipped.is_file(),'catalog':catalog.name,'verified_files':len(expected),
            'worlds':[k for k in expected if k.endswith('/level.dat')],
            'warnings':state['warnings']}
    report=path/'verification.json'
    if report.exists():
        data=json.loads(private(path,report).read_text(encoding='utf-8'))
        result.update(checks=len(data.get('checks',[])),passed=data.get('passed'),
                      pack_jars=data.get('pack_jars'),sha256=data.get('sha256'))
    return result


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('runs',nargs='+',type=Path)
    print(json.dumps([verify(p) for p in parser.parse_args().runs],ensure_ascii=False,indent=2))
