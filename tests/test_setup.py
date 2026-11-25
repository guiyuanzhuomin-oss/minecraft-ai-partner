"""Offline installer boundaries; no game or model process is started."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import setup


class InstallerChecks(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / 'release'
        (self.root / 'dist').mkdir(parents=True)
        (self.root / 'companion_host').mkdir()
        for name in ('companion_host.py', 'mcp_server.py', 'companion_host/service.py'):
            (self.root / name).write_text('# fixture runtime\n', encoding='utf-8')
        self.instance = Path(self.temp.name) / 'game'
        self.instance.mkdir()
        with zipfile.ZipFile(self.root / 'dist' / setup.JAR_NAME, 'w') as archive:
            archive.writestr('fabric.mod.json', json.dumps({'id': 'ai_partner_bridge', 'depends': {'minecraft': '26.3'}}))
        self.patcher = patch.object(setup, 'resolve_codex', return_value='fixture-codex.exe')
        self.patcher.start()
        self.addCleanup(self.patcher.stop)

    def test_dry_run_leaves_instance_untouched(self):
        result = setup.install(self.instance, root=self.root, dry_run=True)
        self.assertTrue(result['dry_run'])
        self.assertEqual(list(self.instance.iterdir()), [])

    def test_install_and_update_preserve_world_and_existing_conversation_data(self):
        world = self.instance / 'saves/Fixture/level.dat'
        world.parent.mkdir(parents=True)
        world.write_bytes(b'WORLD_SENTINEL')
        first = setup.install(self.instance, root=self.root)
        settings_file = self.instance / 'config/ai-partner-host.json'
        settings = json.loads(settings_file.read_text(encoding='utf-8'))
        custom_data = self.instance / 'persistent-conversations'
        custom_data.mkdir()
        (custom_data / 'memory.json').write_text('{"thread_id":"keep-me"}', encoding='utf-8')
        settings['data_dir'] = str(custom_data)
        settings_file.write_text(json.dumps(settings), encoding='utf-8')
        old_mod = self.instance / 'mods/ai-partner-bridge-0.5.0+26.3.jar'
        old_mod.write_bytes(b'OLD_MOD_SENTINEL')
        second = setup.install(self.instance, root=self.root)
        installed = json.loads(settings_file.read_text(encoding='utf-8'))
        self.assertTrue(Path(installed['data_dir']).samefile(custom_data))
        self.assertEqual(installed['codex'], 'auto')
        self.assertEqual(world.read_bytes(), b'WORLD_SENTINEL')
        self.assertEqual(json.loads((custom_data / 'memory.json').read_text())['thread_id'], 'keep-me')
        self.assertFalse(old_mod.exists())
        self.assertEqual((Path(second['backup']) / 'mods' / old_mod.name).read_bytes(), b'OLD_MOD_SENTINEL')
        self.assertTrue(Path(first['mod']).is_file())

    def test_wrong_jar_cannot_modify_game(self):
        with zipfile.ZipFile(self.root / 'dist' / setup.JAR_NAME, 'w') as archive:
            archive.writestr('fabric.mod.json', json.dumps({'id': 'another_mod'}))
        with self.assertRaises(ValueError):
            setup.install(self.instance, root=self.root)
        self.assertEqual(list(self.instance.iterdir()), [])

    def test_1201_package_installs_matching_jar(self):
        (self.root / 'dist' / setup.JAR_NAME).unlink()
        jar = self.root / 'dist' / setup.JAR_NAMES['1.20.1']
        with zipfile.ZipFile(jar, 'w') as archive:
            archive.writestr('fabric.mod.json', json.dumps({
                'id': 'ai_partner_bridge', 'depends': {'minecraft': '1.20.1'}}))
        result = setup.install(self.instance, root=self.root)
        self.assertEqual(result['minecraft_version'], '1.20.1')
        self.assertEqual(Path(result['mod']).read_bytes(), jar.read_bytes())

    def test_invalid_existing_data_location_is_not_silently_replaced(self):
        settings_file = self.instance / 'config/ai-partner-host.json'
        settings_file.parent.mkdir()
        text = '{"data_dir":"relative-history"}'
        settings_file.write_text(text, encoding='utf-8')
        with self.assertRaises(ValueError):
            setup.install(self.instance, root=self.root)
        self.assertEqual(settings_file.read_text(encoding='utf-8'), text)


if __name__ == '__main__':
    unittest.main()
