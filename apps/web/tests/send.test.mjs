import test from 'node:test';
import assert from 'node:assert/strict';
import {reconcileSubmission} from '../src/features/send/api.ts';
import {recipientNumber} from '../src/features/send/model.ts';
import {ApiError} from '../src/shared/api/client.ts';
test('requires explicit international recipient; alphanumeric senders not reply targets',()=>{
 assert.equal(recipientNumber('Example'),null);assert.equal(recipientNumber('13800000000'),null);assert.equal(recipientNumber('+1 (555) 555-0123'),'+15555550123');
});
test('ambiguous submission queries original key; retransmission keeps exact payload',async()=>{
 const request={requestId:'original',simId:'same-sim',recipient:'+15555550123',body:'Fictional'};let posted;
 const api={request:async(path,options)=>{if(!options)throw new ApiError(404);posted=options.body;return{id:'command'};}};
 assert.equal((await reconcileSubmission(api,request)).id,'command');assert.equal(posted,request);
 posted=undefined;assert.equal((await reconcileSubmission({request:async()=>({id:'existing'})},request)).id,'existing');assert.equal(posted,undefined);
 await assert.rejects(()=>reconcileSubmission({request:async()=>{throw new Error('offline');}},request));
});

test('conversation timeline joins only the original device, SIM and recipient, including outbound-only threads',async()=>{
 const {threads,matchesThread}=await import('../src/features/inbox/threads.ts');
 const message={sequence:1,deviceId:'d',simKey:'a',sender:'+1 (202) 555-0123',body:'Fictional incoming',receivedAt:20,isRead:false,readVersion:0};
 const base={id:'sent',deviceId:'d',simKey:'a',recipient:'+12025550123',body:'Fictional reply',createdAt:30};
 const result=threads([message],[base,{...base,id:'other-card',simKey:'b',createdAt:40},{...base,id:'other-device',deviceId:'d2',createdAt:10}]);
 assert.equal(result.length,3);const original=result.find(c=>c.messages.length);
 assert.deepEqual(original.timeline.map(x=>x.id),['in:1','out:sent']);assert.equal(original.messages[0].isRead,false);
 assert.equal(result[0].commands[0].id,'other-card');assert.equal(result[0].messages.length,0);
 assert.ok(matchesThread(original,JSON.stringify(['d','a','+12025550123'])));
 assert.equal(matchesThread(original,JSON.stringify(['d','b','+12025550123'])),false);
 assert.equal(matchesThread(original,'invalid'),false);
});

import { Submission } from '../src/features/send/submission.ts';
test('one draft locks one immutable request across offline retries and SIM switches', async () => {
  const draft = new Submission();
  draft.edit('Fictional');
  let posted;
  const first = draft.submit({ request: async (_, options) => {
    posted = options.body;
    throw new Error('offline');
  }}, {simId:'a', recipient:'+12025550101'});
  assert.equal(await draft.submit({ request: assert.fail }, {simId:'b', recipient:'+12025550102'}), undefined);
  await first;
  draft.edit('must not replace an uncertain submission');
  assert.equal(draft.snapshot().body, 'Fictional');
  assert.equal(draft.snapshot().attempt, posted);
  const paths = [];
  const result = await draft.submit({ request: async (path, options) => {
    paths.push(path);
    if (!options) throw new ApiError(404);
    assert.equal(options.body, posted);
    assert.equal(options.body.simId,'a');
    return {...posted,id:'ack'};
  }}, {simId:'b', recipient:'+12025550102'});
  assert.deepEqual(paths, ['/commands/request/' + posted.requestId, '/commands']);
  assert.equal(result.id, 'ack');
  assert.deepEqual(draft.snapshot(), {body:'',error:'',attempt:null,busy:false});
});
test('definitive conflict unlocks only the affected draft without losing the body', async () => {
  const draft = new Submission();
  const other = new Submission();
  draft.edit('First'); other.edit('Second');
  await draft.submit({ request: async () => { throw new ApiError(409,null,'sim_unavailable'); } }, {simId:'a', recipient:'+12025550101'});
  assert.equal(draft.snapshot().body, 'First');
  assert.ok(draft.snapshot().error);
  assert.equal(draft.snapshot().attempt,null);
  assert.equal(other.snapshot().body, 'Second');
});

import { sendEligibility } from '../src/features/send/model.ts';
test('eligibility requires an exact active mapping even with a history association', () => {
  const sims = [{id:'old',deviceId:'a',state:'inactive',historyTargetId:'new'}, {id:'new',deviceId:'a',state:'active'}];
  const devices = [{id:'a',sendCapability:1,sendCapabilityAt:5,serverTime:61000}];
  assert.equal(sendEligibility('old',sims,devices).enabled,false);
  assert.equal(sendEligibility('',sims,devices).enabled,false);
  assert.equal(sendEligibility('new',sims,devices).enabled,true);
  assert.equal(sendEligibility('new',sims,devices).recent,false);
  assert.equal(sendEligibility('new',sims,[{...devices[0],id:'b'}]).enabled,false);
});

test('throttling a lookup cannot turn an uncertain command into a fresh SMS', async () => {
  const draft = new Submission();
  draft.edit('Example');
  await draft.submit({request: async () => { throw new Error('offline'); }}, {simId:'a', recipient:'+12025550101'});
  const attempt = draft.snapshot().attempt;
  assert.ok(attempt);
  await draft.submit({request: async () => { throw new ApiError(429); }});
  assert.equal(draft.snapshot().attempt, attempt);
  const result = await draft.submit({request: async (path, options) => {
    assert.equal(path, '/commands/request/' + attempt.requestId);
    assert.equal(options, undefined);
    return {...attempt,id:'existing'};
  }});
  assert.equal(result.id, 'existing');
});

test('a confirmed key conflict retains the draft and requires a fresh explicit action', async () => {
  const draft = new Submission();
  draft.edit('Fictional');
  let posts = 0;
  await draft.submit({request: async () => {
    posts++;
    throw new ApiError(409, null, 'idempotency_conflict');
  }}, {simId:'a', recipient:'+12025550101'});
  assert.equal(posts,1);
  assert.match(draft.snapshot().error,/编号/);
  assert.equal(draft.snapshot().attempt,null);
  assert.equal(draft.snapshot().body,'Fictional');
});

test('a mismatched lookup cannot confirm another number, SIM, body or request', async () => {
  for (const changed of [{simId:'b'},{recipient:'+12025550102'},{body:'Other'},{requestId:'other'}]) {
    const draft = new Submission();
    draft.edit('Example');
    await draft.submit({request: async () => { throw new Error('offline'); }},
      {simId:'a',recipient:'+12025550101'});
    const attempt = draft.snapshot().attempt;
    const result = await draft.submit({request: async () => ({...attempt,...changed})});
    assert.equal(result,undefined);
    assert.equal(draft.snapshot().body,'Example');
    assert.ok(draft.snapshot().error);
    assert.equal(draft.snapshot().attempt,changed.requestId ? attempt : null);
  }
});

test('an unknown HTTP 409 cannot release an uncertain command', async () => {
  const draft = new Submission();
  draft.edit('Example');
  await draft.submit({request: async () => {throw new ApiError(409);}},
    {simId:'a',recipient:'+12025550101'});
  assert.ok(draft.snapshot().attempt);
  assert.match(draft.snapshot().error,/尚未确认/);
});
