import {test} from 'node:test';
import assert from 'node:assert/strict';
import {initialConversations,filterConversations,validRecipient,canSubmit,deliveryLabel} from '../src/demo/model.ts';
test('SIM and unread filters intersect without mutating source',()=>{const result=filterConversations(initialConversations,'home',true);assert.deepEqual(result.map(c=>c.id),['mobile']);assert.equal(initialConversations.find(c=>c.id==='mobile').unread,true);assert.equal(filterConversations(initialConversations,'all',true).length,3)});
test('recipient requires explicit international country code',()=>{assert.equal(validRecipient('+65 8123 4567'),true);assert.equal(validRecipient('81234567'),false);assert.equal(validRecipient('+01234'),false);assert.equal(validRecipient('+65 <script>'),false)});
test('offline, pending and empty sends cannot be submitted',()=>{assert.equal(canSubmit('Hi',true,false),true);assert.equal(canSubmit('Hi',false,false),false);assert.equal(canSubmit('Hi',true,true),false);assert.equal(canSubmit('  ',true,false),false)});
test('unknown and sent never claim delivery',()=>{assert.match(deliveryLabel('unknown'),/可能已发出/);assert.match(deliveryLabel('sent'),/暂无送达报告/);assert.equal(deliveryLabel('processing'),'正在发送')});

import {conversationTime} from '../src/shared/ui/time.ts';
test('conversation times follow relative thresholds and preserve detail clock',()=>{
 const now=new Date(2026,9,1,18,0).getTime();
 assert.equal(conversationTime(now-59000,now),'刚刚');
 assert.equal(conversationTime(now-60000,now),'1 分钟前');
 assert.equal(conversationTime(now-3600000,now),'1 小时前');
 assert.equal(conversationTime(now-3*3600000,now,true),'3 小时前 · 15:00');
 assert.equal(conversationTime(now-6*3600000,now),'12:00');
 assert.equal(conversationTime(new Date(2026,8,30,20,35).getTime(),now),'昨天 20:35');
 assert.equal(conversationTime(now-24*3600000,now),'9月30日');
 assert.equal(conversationTime(now-24*3600000,now,true),'9月30日 18:00');
 assert.equal(conversationTime(new Date(2025,8,28,14,35).getTime(),now,true),'2025年9月28日 14:35');
 assert.equal(conversationTime(now+60000,now),'10月1日 18:01');
 assert.equal(conversationTime(NaN,now),'时间未知');
});
test('relative labels age without new messages and handle calendar year boundaries',()=>{
 const at=new Date(2025,11,31,20,0).getTime();
 assert.equal(conversationTime(at,at+5*3600000),'5 小时前');
 assert.equal(conversationTime(at,at+6*3600000),'昨天 20:00');
 assert.equal(conversationTime(at,at+24*3600000),'2025年12月31日');
});

import { localSearch } from '../src/shared/ui/search.ts';
test('local search matches formatted numbers and literal text without combining unrelated digits in the body', () => {
  assert.ok(localSearch('202555')('+1 (202) 555-0100'));
  assert.ok(localSearch('  abc ')('Phone', 'Example ABC'));
  assert.ok(localSearch('[test]')('Example', '[test]'));
  assert.ok(localSearch('  ')('号码未提供'));
  assert.equal(localSearch('1234')('Example', '12 items, 34 boxes'), false);
  assert.equal(localSearch('202')('号码未提供'), false);
});

import {messageDay} from '../src/shared/ui/time.ts';

test('conversation dates follow the local calendar including year boundaries', () => {
 const now = new Date(2027,0,1,0,10).getTime();
 assert.equal(messageDay(now,now),'今天');
 assert.equal(messageDay(new Date(2026,11,31,23,55).getTime(),now),'昨天');
 assert.equal(messageDay(new Date(2026,11,30,12).getTime(),now),'2026年12月30日');
 assert.equal(messageDay(new Date(2027,0,2).getTime(),now),'1月2日');
 assert.equal(messageDay(NaN,now),'日期未知');
});
