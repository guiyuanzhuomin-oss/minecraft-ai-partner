"""Two real Terra turns in one persistent thread, across a host-process restart.

Uses a synthetic bridge, never the user's game/save. Archives its single test thread.
"""
import json
from pathlib import Path
import tempfile
import time

from companion_host.service import CompanionHost
from companion_host.version import fingerprint

ROOT = Path(__file__).resolve().parent


class FixtureBridge:
    def __init__(self):
        self.epoch = 1
        self.level = 43
        self.replies = []
        self.calls = []

    def snapshot(self):
        return {'session_id': 'fixture-session', 'world_id': 'fixture-world', 'players': [{
            'name': 'FixtureOwner', 'uuid': 'fixture-owner', 'conversation_owner': True,
            'conversation_epoch': self.epoch, 'dimension': 'minecraft:overworld',
            'x': 1.5, 'y': 64, 'z': 2.5, 'health': 20, 'food': 20, 'game_mode': 'survival',
            'experience_level': self.level}]}

    def call(self, operation, arguments):
        self.calls.append(operation)
        if operation == 'get_state':
            return self.snapshot()
        if operation == 'get_chat':
            return {'session_id': 'fixture-session', 'latest_sequence': 0, 'messages': []}
        if operation == 'companion_status':
            return {'session_id': 'fixture-session', 'companion': {
                'available': True, 'mode': 'stay', 'work': {'active': False, 'state': 'idle'}}}
        if operation == 'say':
            assert arguments['expected_epoch'] == self.epoch
            assert arguments['session_id'] == 'fixture-session'
            self.replies.append(arguments['message'])
            return {'ok': True}
        raise ValueError('No fixture operation: ' + operation)


def shutdown(host):
    host.tools.shutdown(wait=True)
    host.delivery.shutdown(wait=True)
    if host.rpc:
        host.rpc.close()


def run_turn(host, bridge, message):
    host.pending = [message]
    host.pending_since = time.monotonic() - 1
    host.store.message(host.key, 'user', message)
    before = len(bridge.replies)
    host.start_pending()
    deadline = time.monotonic() + 75
    while host.active is not None:
        host.drain_events()
        if time.monotonic() >= deadline:
            host.cancel_active('verification deadline')
            raise TimeoutError('Real Terra turn exceeded 75 seconds')
        time.sleep(.05)
    host.delivery.submit(lambda: None).result(timeout=10)
    reply = ''.join(bridge.replies[before:])
    assert reply, 'No real model reply'
    print('Model replied:', reply, flush=True)
    return reply


def main():
    report = {'passed': False, 'host_sha256': fingerprint(ROOT), 'scope': 'Real local Codex/Terra, synthetic game bridge; no Minecraft launch or user save access'}
    host = None
    thread_id = None
    with tempfile.TemporaryDirectory(prefix='partner-resume-') as temporary:
        directory = Path(temporary)
        instance = directory / 'game'
        config = instance / 'config/ai-partner-host.json'
        config.parent.mkdir(parents=True)
        config.write_text(json.dumps({'codex': 'auto'}), encoding='utf-8')
        bridge = FixtureBridge()
        try:
            host = CompanionHost(instance, directory / 'host', bridge=bridge)
            previous_report = ROOT / 'dist/host-session-verification-20261101.json'
            if previous_report.is_file():
                previous = json.loads(previous_report.read_text(encoding='utf-8'))
                if previous.get('thread_id'):
                    # Reuse this verifier's one thread rather than adding chats on every run.
                    host.ensure_rpc()
                    host.rpc.request('thread/unarchive', {'threadId': previous['thread_id']})
                    host.store.update('fixture-world:fixture-owner', thread_id=previous['thread_id'])
                    report['reused_verification_thread'] = True
            host.attach(bridge.snapshot())
            thread_id = host.thread_id
            report['thread_id'] = thread_id
            report['resolved_codex'] = host.rpc.codex
            print('Using one persistent fixture thread through:', host.rpc.codex, flush=True)
            run_turn(host, bridge, '请原样复述“薄荷风铃57”，不要保存到长期记忆。')
            assert not host.store.entry(host.key).get('notes'), 'Test must rely on conversation history'
            shutdown(host)
            host = None
            print('Restarting host and resuming the same saved conversation', flush=True)
            bridge.epoch = 2
            bridge.level = 71
            bridge.calls.clear()
            host = CompanionHost(instance, directory / 'host', bridge=bridge)
            host.attach(bridge.snapshot())
            assert host.thread_id == thread_id, 'Host restart created a different conversation'
            report['same_thread_after_restart'] = True
            # Experience is deliberately absent from the automatic brief, so it needs a tool.
            second = run_turn(host, bridge, '先调用 minecraft_get_state 工具核实我的经验等级，再回答：上一轮让我复述的短语和我的经验等级。')
            events = [json.loads(line) for line in (directory / 'host/events.jsonl').read_text(encoding='utf-8').splitlines()]
            report['reply_after_resume'] = second
            report['resumed_dynamic_tool_calls'] = [event for event in events if event['kind'] == 'tool_call' and event.get('epoch') == 2]
            report['bridge_state_reads_after_restart'] = bridge.calls.count('get_state')
            assert '薄荷风铃57' in second and '71' in second, second
            assert any(event.get('name') == 'minecraft_get_state' for event in report['resumed_dynamic_tool_calls']), 'Expected resumed dynamic-tool call'
            assert len([event for event in events if event['kind'] == 'thread_started']) == (0 if report.get('reused_verification_thread') else 1)
            report['turns'] = [event for event in events if event['kind'] == 'turn_started']
            report['token_usage'] = host.status.get('token_usage')
            report['passed'] = True
        except Exception as exc:
            report['error'] = str(exc)
            raise
        finally:
            if host:
                if thread_id and host.rpc:
                    try:
                        host.rpc.request('thread/archive', {'threadId': thread_id})
                        report['test_thread_archived'] = True
                    except Exception as exc:
                        report['archive_error'] = str(exc)
                shutdown(host)
            output = ROOT / 'dist/host-session-verification-20261101.json'
            output.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
            print('Report:', output, flush=True)


if __name__ == '__main__':
    main()
