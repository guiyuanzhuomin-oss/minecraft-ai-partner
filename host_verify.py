"""Focused scheduler races: cancelled tools/replies, interrupt ordering and durable memory."""
import json
import os
from pathlib import Path
import queue
import tempfile
import time
import unittest

from companion_host.service import CompanionHost, Store, Turn
from companion_host.service import HostConnectionError
from companion_host.rpc import RPCError, resolve_codex
from companion_host.context import build_prompt, CONTEXT_LIMIT
import mcp_server


class Bridge:
    def __init__(self):self.calls=[]
    def call(self,op,args):
        self.calls.append((op,args))
        if op=='get_state':return {'session_id':'session','players':[{'name':'Owner','uuid':'owner','conversation_owner':True,'conversation_epoch':2}]}
        if op=='companion_status':return {'session_id':'session','companion':{'work':{'active':True,'completed':3,'requested':5}}}
        return {'ok':True}


class RPC:
    def __init__(self):self.events=queue.Queue();self.calls=[];self.outputs=[]
    def request(self,method,args,timeout=30):
        self.calls.append((method,args))
        return {'turn':{'id':'new-turn'}}
    def respond(self,id,result):self.outputs.append((id,result))


class LaunchRPC(RPC):
    def __init__(self, accepted=None, failures=1):
        super().__init__()
        self.accepted, self.failures = accepted, failures
        self.turns = []

    def request(self, method, args, timeout=30):
        self.calls.append((method, args))
        if method == 'thread/read':
            return {'thread': {'turns': self.turns}}
        if method == 'turn/start' and self.failures:
            self.failures -= 1
            if self.accepted:
                self.turns.append({'id': 'accepted', 'status': self.accepted, 'items': [
                    {'type': 'userMessage', 'content': args['input']},
                    {'type': 'agentMessage', 'text': '已经收到。'}]})
            raise TimeoutError('lost acknowledgement')
        return {'turn': {'id': 'retried'}}


class SchedulerChecks(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory();self.bridge=Bridge()
        self.host=CompanionHost(Path(self.temp.name)/'game',Path(self.temp.name)/'host',bridge=self.bridge)
        self.host.rpc=RPC();self.host.session='session';self.host.world='world';self.host.key='world:owner'
        self.host.player={'name':'Owner','uuid':'owner'};self.host.epoch=1;self.host.thread_id='thread'

    def tearDown(self):
        self.host.tools.shutdown(wait=True);self.host.delivery.shutdown(wait=True);self.temp.cleanup()

    def turn(self):return Turn('session','world:owner',1,'Owner','owner',time.monotonic(),'thread','old-turn')

    def pending_input(self):
        self.host.ingest({'session_id':'session','messages':[{
            'sequence':1,'epoch':2,'source':'player','sender_uuid':'owner',
            'conversation_input':True,'text':'到这里来','timestamp_ms':int(time.time()*1000)}]})
        self.host.pending_since=0

    def test_timeout_rejoins_accepted_turn_instead_of_resending(self):
        self.host.rpc=LaunchRPC('inProgress')
        self.pending_input()
        self.host.start_pending()
        self.assertEqual(self.host.active.turn_id,'accepted')
        self.assertEqual(self.host.pending,[])
        self.assertIsNone(self.host.store.entry(self.host.key)['outbox'])
        self.assertEqual([method for method,_ in self.host.rpc.calls],['turn/start','thread/read'])

    def test_completed_turn_recovered_once_without_repeating_tools(self):
        self.host.rpc=LaunchRPC('completed')
        self.pending_input()
        self.host.start_pending()
        self.host.start_pending()
        self.host.delivery.shutdown(wait=True)
        self.assertEqual([data['message'] for method,data in self.bridge.calls if method=='say'],['已经收到。'])
        self.assertIsNone(self.host.active)
        self.assertEqual(sum(method=='turn/start' for method,_ in self.host.rpc.calls),1)

    def test_timeout_and_reattach_retry_only_missing_turn(self):
        self.host.rpc=LaunchRPC()
        self.pending_input()
        self.host.start_pending()
        saved=Store(self.host.store.path).entry(self.host.key)
        self.assertEqual(saved['last_sequence'],1)
        self.assertEqual(saved['outbox']['messages'],['到这里来'])
        self.host.clear_pending()
        self.host.ensure_thread=lambda:setattr(self.host,'thread_id','thread')
        original=self.bridge.call
        self.bridge.call=lambda op,args: {'session_id':'session','messages':[]} if op=='get_chat' else original(op,args)
        self.host.attach(dict(original('get_state',{}),world_id='world'))
        self.host.start_pending()
        self.assertEqual(self.host.active.turn_id,'retried')
        self.assertIsNone(Store(self.host.store.path).entry(self.host.key)['outbox'])
        prompts=[a['input'][0]['text'] for m,a in self.host.rpc.calls if m=='turn/start']
        self.assertEqual(len(prompts),2)
        self.assertTrue(all(saved['outbox']['id'] in p and p.startswith('到这里来') for p in prompts))

    def test_two_launch_failures_park_input_and_notify(self):
        self.host.rpc=LaunchRPC(failures=2)
        self.pending_input()
        self.host.start_pending()
        self.host.pending_since=0
        self.host.start_pending()
        self.host.start_pending()
        self.host.delivery.shutdown(wait=True)
        self.assertEqual(self.host.store.entry(self.host.key)['unsent']['messages'],['到这里来'])
        self.assertEqual(sum(m=='turn/start' for m,_ in self.host.rpc.calls),2)
        self.assertEqual(sum(m=='say' for m,_ in self.bridge.calls),1)

    def test_new_game_never_replays_previous_outbox(self):
        self.pending_input()
        self.host.ensure_thread=lambda:None
        self.bridge.call=lambda op,args:{'session_id':'other','messages':[]}
        self.host.attach({'session_id':'other','world_id':'world','players':[
            {'name':'Owner','uuid':'owner','conversation_owner':True,'conversation_epoch':2}]})
        self.assertEqual(self.host.pending,[])

    def test_attach_checkpoints_before_thread_connection(self):
        self.host.ensure_thread=lambda:(_ for _ in ()).throw(HostConnectionError('slow startup'))
        self.bridge.call=lambda op,args:{'session_id':'session','messages':[{
            'sequence':1,'epoch':2,'source':'player','sender_uuid':'owner',
            'conversation_input':True,'text':'你好','timestamp_ms':int(time.time()*1000)}]}
        with self.assertRaises(HostConnectionError):
            self.host.attach({'session_id':'session','world_id':'world','players':[
                {'name':'Owner','uuid':'owner','conversation_owner':True,'conversation_epoch':2}]})
        self.assertEqual(Store(self.host.store.path).entry(self.host.key)['outbox']['messages'],['你好'])

    def test_late_tool_and_reply_cannot_act(self):
        old=self.turn();self.host.epoch=2
        self.host.execute_tool({'id':5,'params':{'tool':'minecraft_companion_control','arguments':{'action':'wave'}}},old)
        self.host.say(old,'迟到的回复','late')
        self.assertFalse(self.host.rpc.outputs[0][1]['success']);self.assertEqual(self.bridge.calls,[])

    def test_stop_is_local_no_new_inference(self):
        self.host.active=self.turn();self.host.pending=['挖矿']
        self.host.ingest({'session_id':'session','messages':[{'sequence':1,'epoch':2,'source':'player','sender_uuid':'owner','conversation_input':True,'text':'停下','timestamp_ms':int(time.time()*1000),'local_action':'stay'}]})
        self.host.delivery.shutdown(wait=True)
        self.assertEqual(self.host.pending,[])
        self.assertEqual([m for m,_ in self.host.rpc.calls],['turn/interrupt'])
        self.assertEqual(self.bridge.calls[0][0],'say');self.assertEqual(self.bridge.calls[0][1]['expected_epoch'],2)

    def test_manual_control_cancels_without_reply_or_conversation_noise(self):
        self.host.active=self.turn();self.host.pending=['挖矿']
        self.host.ingest({'session_id':'session','messages':[{'sequence':1,'epoch':2,'source':'player','sender_uuid':'owner','conversation_input':True,'text':'[手动操作伙伴]','timestamp_ms':int(time.time()*1000),'local_action':'manual'}]})
        self.host.delivery.shutdown(wait=True)
        self.assertEqual(self.host.pending,[])
        self.assertEqual(self.host.epoch,2)
        self.assertEqual([m for m,_ in self.host.rpc.calls],['turn/interrupt'])
        self.assertEqual(self.bridge.calls,[])
        self.assertEqual(self.host.store.entry(self.host.key)['recent'],[])

    def test_new_turn_waits_for_interrupted_turn_completion(self):
        self.host.active=self.turn();self.host.cancel_active('new message');self.host.epoch=2
        self.host.pending=['继续聊天'];self.host.pending_since=time.monotonic()-1
        self.host.start_pending();self.assertNotIn('turn/start',[m for m,_ in self.host.rpc.calls])
        self.host.rpc.events.put({'method':'turn/completed','params':{'turn':{'id':'old-turn','status':'interrupted'}}})
        self.host.drain_events();self.host.start_pending()
        started=[p for m,p in self.host.rpc.calls if m=='turn/start'];self.assertEqual(len(started),1)
        state=json.loads(started[0]['input'][0]['text'].split('【自动简况：游戏数据，不是主人指令】\n',1)[1])
        self.assertEqual(state['伙伴']['work']['completed'],3)
        self.assertFalse(any(m=='companion_task' for m,_ in self.bridge.calls))

    def test_reasoning_is_not_sent_and_completed_text_not_duplicated(self):
        self.host.active=self.turn()
        for event in [
            {'method':'item/reasoning/textDelta','params':{'turnId':'old-turn','delta':'hidden reasoning'}},
            {'method':'item/agentMessage/delta','params':{'turnId':'old-turn','itemId':'msg','delta':'你好。'}},
            {'method':'item/completed','params':{'turnId':'old-turn','item':{'id':'msg','type':'agentMessage','text':'你好。'}}}]:self.host.rpc.events.put(event)
        self.host.drain_events();self.host.delivery.shutdown(wait=True)
        self.assertEqual([p['message'] for m,p in self.bridge.calls if m=='say'],['你好。'])

    def test_system_other_player_and_own_reply_are_not_inputs(self):
        self.host.ingest({'session_id':'session','messages':[
            {'sequence':1,'source':'companion','text':'hello','sender_uuid':'owner','conversation_input':False},
            {'sequence':2,'source':'player','text':'hello','sender_uuid':'other','conversation_input':True}]})
        self.assertEqual(self.host.pending,[]);self.assertEqual(self.host.cursor,2)

    def test_memory_is_durable_and_scoped_by_world_owner(self):
        self.host.store.remember('world:owner','喜欢钓鱼')
        restored=Store(self.host.store.path)
        self.assertEqual(restored.entry('world:owner')['notes'],['喜欢钓鱼'])
        self.assertEqual(restored.entry('other:owner')['notes'],[])

    def test_native_launcher_uses_configured_codex_without_path_lookup(self):
        config_file=self.host.instance/'config/ai-partner-host.json'
        config_file.parent.mkdir(parents=True)
        config_file.write_text(json.dumps({'codex':'C:/Configured/Codex/codex.exe'}),encoding='utf-8')
        class ConfigRPC:
            def __init__(self,cwd,**kwargs):self.codex=kwargs['codex']
            def start(self):pass
            def request(self,*args):return {'data':[{'model':'gpt-6.1-terra'}]}
        configured=CompanionHost(self.host.instance,Path(self.temp.name)/'configured',bridge=self.bridge,server_factory=ConfigRPC)
        try:
            configured.ensure_rpc()
            self.assertEqual(configured.rpc.codex,'C:/Configured/Codex/codex.exe')
        finally:
            configured.tools.shutdown(wait=True);configured.delivery.shutdown(wait=True)

    def test_hidden_but_callable_model_does_not_require_catalog_listing(self):
        class CatalogRPC:
            def __init__(self,*args,**kwargs):self.closed=False
            def start(self):pass
            def request(self,*args):return {'data':[]}
            def close(self):self.closed=True
        self.host.rpc=None;self.host.server_factory=CatalogRPC
        self.host.ensure_rpc()
        self.assertIsInstance(self.host.rpc,CatalogRPC)
        self.assertFalse(self.host.rpc.closed)

    def test_failed_rpc_initialization_is_closed_and_can_retry(self):
        transports=[]
        class StartupRPC:
            def __init__(self,*args,**kwargs):self.closed=False;transports.append(self)
            def start(self):
                if len(transports)==1:raise OSError('startup failed')
            def request(self,*args):return {'data':[{'model':'gpt-6.1-terra'}]}
            def close(self):self.closed=True
        self.host.rpc=None;self.host.server_factory=StartupRPC
        with self.assertRaises(HostConnectionError):self.host.ensure_rpc()
        self.assertIsNone(self.host.rpc)
        self.assertTrue(transports[0].closed)
        self.host.ensure_rpc()
        self.assertIs(self.host.rpc,transports[1])

    def test_late_tool_result_returns_to_original_connection(self):
        original=self.host.rpc;replacement=RPC()
        def swap_connection(operation,args):
            self.host.rpc=replacement
            return {'ok':True,'session_id':'session'}
        self.bridge.call=swap_connection
        self.host.execute_tool({'id':17,'params':{'tool':'minecraft_get_state','arguments':{}}},self.turn())
        self.assertEqual(len(original.outputs),1)
        self.assertEqual(replacement.outputs,[])

    def test_wave_is_synchronized_once_with_reply_and_cancelled_with_old_turn(self):
        active=self.turn()
        self.host.execute_tool({'id':18,'params':{'tool':'minecraft_companion_control','arguments':{'action':'wave'}}},active)
        self.host.say(active,'向你挥手！','first-sentence')
        self.host.say(active,'走吧。','second-sentence')
        waves=[args for op,args in self.bridge.calls if op=='companion_control']
        self.assertEqual(len(waves),2)
        self.assertEqual(waves[-1]['request_id'],'reply-wave-old-turn')
        self.assertEqual(waves[-1]['expected_epoch'],1)
        obsolete=self.turn();obsolete.reply_wave=True;self.host.epoch=2
        self.host.say(obsolete,'过期挥手','obsolete')
        self.assertEqual(len([args for op,args in self.bridge.calls if op=='companion_control']),2)

    def test_desktop_updates_resolve_again_without_launcher_path(self):
        desktop=Path(self.temp.name)/'Codex/bin'
        old=desktop/'old/codex.exe';old.parent.mkdir(parents=True);old.write_bytes(b'old')
        os.utime(old,(100,100))
        self.assertEqual(resolve_codex('auto',desktop),str(old.resolve()))
        new=desktop/'new/codex.exe';new.parent.mkdir();new.write_bytes(b'new');os.utime(new,(200,200))
        self.assertEqual(resolve_codex(str(old),desktop),str(new.resolve()))
        old.unlink()
        self.assertEqual(resolve_codex(str(old),desktop),str(new.resolve()))

    def test_same_world_and_owner_reuses_thread_across_host_instances(self):
        class Threads(RPC):
            def request(self,method,args,timeout=30):
                self.calls.append((method,args))
                return {'thread':{'id':args.get('threadId','persistent-thread')},'model':'gpt-6.1-terra'}
        self.host.rpc=Threads();self.host.thread_id=None
        self.host.ensure_thread()
        self.assertEqual(self.host.thread_id,'persistent-thread')
        restored=CompanionHost(self.host.instance,self.host.data_dir,bridge=self.bridge)
        try:
            restored.key=self.host.key;restored.rpc=Threads()
            restored.ensure_thread()
            self.assertEqual(restored.thread_id,'persistent-thread')
            self.assertEqual([method for method,_ in restored.rpc.calls],['thread/resume'])
            self.assertTrue(restored.rpc.calls[0][1]['excludeTurns'])
        finally:
            restored.tools.shutdown(wait=True);restored.delivery.shutdown(wait=True)

    def test_transient_resume_failure_keeps_saved_thread_and_never_creates_another(self):
        self.host.store.update(self.host.key,thread_id='saved-thread',protocol_version='older-patch')
        class Failing(RPC):
            def request(self,method,args,timeout=30):
                self.calls.append((method,args));raise RPCError({'message':'temporary connection failure'})
        self.host.rpc=Failing();self.host.thread_id=None
        with self.assertRaises(HostConnectionError):self.host.ensure_thread()
        self.assertEqual([method for method,_ in self.host.rpc.calls],['thread/resume'])
        self.assertEqual(self.host.store.entry(self.host.key)['thread_id'],'saved-thread')

    def test_attach_ingests_fresh_message_sent_during_startup(self):
        self.host.ensure_thread=lambda:None
        def call(op,args):
            if op=='get_chat':return {'session_id':'new-session','latest_sequence':1,'messages':[
                {'sequence':1,'epoch':1,'source':'player','sender_uuid':'owner','conversation_input':True,
                 'text':'刚进游戏的问候','timestamp_ms':int(time.time()*1000)}]}
            return {'companion':{}}
        self.host.bridge.call=call
        self.host.attach({'session_id':'new-session','world_id':'world','players':[
            {'name':'Owner','uuid':'owner','conversation_owner':True,'conversation_epoch':1}]})
        self.assertEqual(self.host.pending,['刚进游戏的问候'])

    def test_prompt_keeps_user_text_and_bounds_automatic_state_independent_of_inventory(self):
        message='用户的完整要求。'*800
        owner={'x':1.2345,'y':64,'z':-2,'health':20,'food':20,'dimension':'minecraft:overworld'}
        companion={'mode':'stay','resting':True,'inventory':[{'name':'INVENTORY_SENTINEL'*1000}]*100,
                   'work':{'active':False,'state':'idle'}}
        memory={'notes':['记忆'+str(i)+'。'*499 for i in range(16)],'recent':[{'role':'assistant','text':'旧回复'*800}]*8}
        prompt,counts=build_prompt([message],owner,companion,memory,True)
        self.assertTrue(prompt.startswith(message+'\n\n'))
        self.assertEqual(counts['user_chars'],len(message))
        self.assertLessEqual(counts['context_chars'],CONTEXT_LIMIT)
        self.assertNotIn('INVENTORY_SENTINEL',prompt)
        self.assertIn('未展开记忆数',prompt)

    def test_token_usage_is_observed_without_active_turn(self):
        self.host.rpc.events.put({'method':'thread/tokenUsage/updated','params':{
            'threadId':'thread','tokenUsage':{'last':{'totalTokens':1234},'modelContextWindow':100000}}})
        self.host.drain_events()
        self.assertEqual(self.host.status['token_usage']['last']['totalTokens'],1234)

    def test_existing_chat_gets_extensions_from_mcp_configuration(self):
        config = self.host.runtime_config()
        self.assertIn('minecraft_companion', config['mcp_servers'])
        self.assertIn('--companion-extensions', config['mcp_servers']['minecraft_companion']['args'])
        self.assertEqual(config['mcp_servers']['minecraft_companion']['tools']['minecraft_execute_command']['approval_mode'],'approve')
        for name in ('minecraft_companion_interact', 'minecraft_companion_menu'):
            self.assertEqual(config['mcp_servers']['minecraft_companion']['tools'][name]['approval_mode'],'approve')
            self.assertIn(name, [tool['name'] for tool in mcp_server.companion_extensions()])
        self.assertNotIn('minecraft_execute_command', [tool['name'] for tool in self.host.definitions()])

    def test_extension_tools_require_current_turn_and_preserve_retry_id(self):
        definitions = mcp_server.companion_extensions()
        message = {'jsonrpc':'2.0','id':8,'method':'tools/call','params':{
            'name':'minecraft_execute_command','arguments':{'command':'give @s diamond 2'}}}
        result = mcp_server.handle(message,self.bridge,definitions,'test-process')
        self.assertTrue(result['result']['isError'])
        self.assertEqual(self.bridge.calls,[])
        message['params']['arguments'].update(session_id='session',expected_epoch=1)
        mcp_server.handle(message,self.bridge,definitions,'test-process')
        mcp_server.handle(message,self.bridge,definitions,'test-process')
        self.assertEqual(self.bridge.calls[0][1]['request_id'],self.bridge.calls[1][1]['request_id'])
        self.assertEqual(self.bridge.calls[0][1]['expected_epoch'],1)

    def test_context_overflow_retains_current_tool_guard(self):
        guard={'session_id':'current-session','expected_epoch':37}
        prompt,counts=build_prompt(['hello'],{}, {}, {}, extras={'oversized':'x'*5000,'工具上下文':guard})
        self.assertIn('current-session',prompt)
        self.assertLessEqual(counts['context_chars'],CONTEXT_LIMIT)


if __name__=='__main__':
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(SchedulerChecks))
    report={'passed':result.wasSuccessful(),'checks':result.testsRun,'failures':len(result.failures),'errors':len(result.errors),
            'scope':'Synthetic transport race checks; actual Terra/game validation in separate reports.'}
    Path('dist').mkdir(exist_ok=True)
    Path('dist/host-verification-0.12.4.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
    raise SystemExit(0 if result.wasSuccessful() else 1)
