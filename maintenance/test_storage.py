"""Small isolated lifecycle tests, no Minecraft or real user paths."""
import gzip
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import test_lifecycle as life

class StorageTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root=Path(temp.name).resolve()
        self.src=self.root/'from.jar'
        self.src.write_bytes(b'input')
        mock=patch.object(life,'ROOT',self.root);mock.start();self.addCleanup(mock.stop)
        env=patch.dict(os.environ,{'AI_PARTNER_PIN':'0'});env.start();self.addCleanup(env.stop)
        policy=life.config();policy['recent_uncompressed']=2
        mock=patch.object(life,'config',return_value=policy);mock.start();self.addCleanup(mock.stop)
        self.opts=policy

    def session(self,**kw):return life.TestRun('mc26','demo',**kw)
    def fill(self,s):
        path=s.run/'mods/dep.jar'
        path.parent.mkdir()
        s.copy(self.src,path)
        (s.run/'config').mkdir()
        (s.run/'config/private.json').write_bytes(b'private')
        (s.run/'saves/fixture').mkdir(parents=True)
        (s.run/'saves/fixture/level.dat').write_bytes(b'world')
        (s.run/'output.log').write_bytes(b'log')
        (s.run/'natives').mkdir()
        (s.run/'natives/test.dll').write_bytes(b'native')
        return path

    def test_cold_warm_and_archive(self):
        with life.lease('mc26'):
            past=[]
            for n in range(3):
                with self.session() as s:
                    dep=self.fill(s);past.append(s.run)
                    self.assertEqual(dep.read_bytes(),b'input')
                    self.assertEqual(dep.stat().st_nlink,1)
                    self.assertFalse((s.pool/life.digest(self.src)).exists())
                self.assertFalse(dep.exists())
                self.assertFalse((s.run/'natives/test.dll').exists())
                self.assertEqual(s.info['reused_bytes'],5 if n else 0)
            self.assertEqual(len(set(past)),3)
            with zipfile.ZipFile(past[0]/'evidence.zip') as z:
                self.assertEqual(z.read('saves/fixture/level.dat'),b'world')
                self.assertEqual(z.read('config/private.json'),b'private')
            self.assertEqual((past[0]/'output.log').read_bytes(),b'log')
            self.assertTrue((past[-1]/'saves/fixture/level.dat').is_file())

    def test_modified_input_stays_local_and_quota_zero(self):
        with life.lease('mc26'):
            with self.session() as s:
                original=self.fill(s);original.write_bytes(b'changed')
            self.assertEqual(original.read_bytes(),b'changed')
            self.assertEqual(self.src.read_bytes(),b'input')
            self.opts['pool_mib']['mc26']=0
            with self.session() as s:
                self.assertEqual(self.fill(s).read_bytes(),b'input')
            self.assertEqual(s.info['pool_bytes'],0)

    def test_failure_and_pin(self):
        with life.lease('mc26'):
            with self.assertRaisesRegex(RuntimeError,'fixture'):
                with self.session() as s:
                    dep=self.fill(s);raise RuntimeError('fixture')
            self.assertTrue(dep.exists());self.assertEqual(s.info['status'],'failed')
            with self.session(pin=True) as p:pin=self.fill(p)
            self.assertTrue(pin.exists())

    def test_report_isolation_and_run_markers(self):
        with life.lease('mc26'),patch.dict(os.environ,{'AI_PARTNER_STAGING':'1'}):
            released=self.root/'dist/verification.json'
            released.parent.mkdir()
            released.write_bytes(b'original')
            for n in range(3):
                with self.session() as s:
                    self.fill(s)
                    s.publish(released,{'number':n})
                    if n==0:
                        (s.run/'KEEP').touch()
                        pinned=s.run
            self.assertEqual(released.read_bytes(),b'original')
            self.assertEqual(json.loads((self.root/'build/validation-dist/verification.json').read_text()),{'number':2})
            self.assertEqual(json.loads((pinned/'verification.json').read_text()),{'number':0})
            self.assertTrue((pinned/'saves/fixture/level.dat').is_file())

    def test_live_process_and_nonzero_exit(self):
        from unittest.mock import Mock
        with life.lease('mc26'):
            for rc,status in [(None,'busy'),(7,'failed')]:
                with self.assertRaises(RuntimeError):
                    with self.session() as s:
                        dep=self.fill(s)
                        child=Mock(returncode=rc)
                        child.poll.return_value=rc
                        s.track(child)
                self.assertEqual(s.info['status'],status)
                self.assertTrue(dep.exists())

    def test_resource_pool_scope(self):
        for rel in ('resourcepacks/example.jar','shaderpacks/pack/shaders/block.properties',
                    'config/fancymenu/assets/audio/test.wav'):
            self.assertTrue(life.reusable(rel),rel)
        for rel in ('config/ai-partner-bridge.json','mods/ai-partner-bridge.jar','saves/a/b.jar',
                    'figura/cache/resources/assets/icons/test.png','shaderpacks/pack.properties',
                    'kubejs/server_scripts/test.js','resourcepacks/utopia-zh-a.zip'):
            self.assertFalse(life.reusable(rel),rel)

    def test_unknown_or_modified_history(self):
        with life.lease('mc26'):
            with self.session() as s:self.fill(s)
            (s.run/'config/private.json').write_bytes(b'experiment')
            unmarked=s.run.parent/'19990101T001122-abcd1234abcd'
            unmarked.mkdir();(unmarked/'original.txt').write_text('intact')
            for _ in range(3):
                with self.session() as t:self.fill(t)
            self.assertFalse((s.run/'evidence.zip').exists())
            self.assertTrue((unmarked/'original.txt').exists())

    def test_damaged_catalog_does_not_remove_world(self):
        with life.lease('mc26'):
            with self.session() as s:self.fill(s)
            (s.run/'payload.json.gz').write_bytes(b'broken')
            for _ in range(2):
                with self.session() as t:self.fill(t)
            self.assertTrue((s.run/'saves/fixture/level.dat').is_file())
            self.assertFalse((s.run/'evidence.zip').exists())

    def test_other_process_cannot_enter(self):
        program='''import sys,test_lifecycle as life
from pathlib import Path
life.ROOT=Path(sys.argv[1])
try:
 with life.lease("mc26",timeout=0):sys.exit(8)
except TimeoutError:sys.exit(0)
'''
        with life.lease('mc26'):
            r=subprocess.run([sys.executable,'-B','-c',program,str(self.root)],cwd=Path(life.__file__).parent)
        self.assertEqual(r.returncode,0)
        with life.lease('mc26',timeout=0):pass
        with self.assertRaises(ValueError):life.private(self.root,self.root/'..'/'outside',True)

if __name__=='__main__':unittest.main()
