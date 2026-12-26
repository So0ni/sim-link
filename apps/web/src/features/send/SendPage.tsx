import { CopyButton } from "../../shared/ui/ListTools.tsx";
import { BackLink } from '../../shared/ui/BackLink.tsx';
import { ConversationTime } from "../../shared/ui/ConversationTime.tsx";
import { RefreshButton } from "../../shared/ui/RefreshButton.tsx";
import { SmsPageHeader } from "../../shared/ui/SmsPageHeader.tsx";
import { useCallback, useEffect, useRef, useState } from 'react';
import { ApiClient, ApiError, errorText } from '../../shared/api/client.ts';
import { ForegroundPoller } from '../../shared/api/polling.ts';
import { listSims, simTitle, type Sim } from '../sims/api.ts';
import { listDevices, type Device } from '../devices/api.ts';
import { recipientNumber, reconcileSubmission, stateLabel, reasonLabel, type Command, type SendRequest } from './model.ts';

export function CommandCard({command:c,api,refresh,compact=false,now=Date.now()}:{command:Command;api:ApiClient;refresh:()=>void;compact?:boolean;now?:number}) {
  const [error,setError]=useState('');const [busy,setBusy]=useState(false);
  return <article data-message-id={`out:${c.id}`} className={compact?"message outgoing command-card chat-command":"live-card command-card"}>
    {!compact&&<strong>{c.recipient}</strong>}<p className={compact?"bubble":"command-body"}>{c.body}</p>
    <div className="message-meta">
      <ConversationTime at={c.createdAt} now={now} detail/>
      <CopyButton compact value={c.body} label="复制发件正文" />
    </div>
    <details className="command-details"><summary>
      <span className="send-state" data-state={c.state} role="status">{stateLabel[c.state] ?? c.state}</span>
      <span className="command-expand">详情</span>
    </summary><p className="field-help">提交：{new Date(c.createdAt).toLocaleString()} · 有效至 {new Date(c.expiresAt).toLocaleTimeString()}</p>
    {c.claimedAt && <p className="field-help">手机领取：{new Date(c.claimedAt).toLocaleString()}</p>}
    {c.parts.length>0 && <details><summary>分段结果（{c.parts.length} 段）</summary><ol>{c.parts.map((result,i)=><li key={i}>{result===null?'尚未确认':result===-1?'系统已发送':`系统失败（代码 ${result}）`}</li>)}</ol></details>}
    {['unknown','partial'].includes(c.state) && <p className="field-help">请先向收件人核对，系统不会自动重发。</p>}
    </details>
    {c.reason && <p className="field-help">{reasonLabel[c.reason] ?? "请检查手机状态"}</p>}
    {c.state==='pending' && <button className="secondary command-cancel" disabled={busy} onClick={async()=>{
      setBusy(true);setError('');try{await api.request(`/commands/${c.id}/cancel`,{method:'POST'});refresh();}
      catch(e){setError(e instanceof ApiError && e.status===409?'手机已领取或任务已结束，无法取消。请刷新状态。':errorText(e));refresh();}finally{setBusy(false);}
    }}>取消待发任务</button>}
    {error && <p role="alert" className="error">{error}</p>}
  </article>;
}
export function CommandHistory({api,commands,refresh,sims}:{api:ApiClient;commands:Command[];refresh:()=>Promise<unknown>;sims:Sim[]}) {
  return <section className="send-history" aria-label="发件记录"><div className="send-history-heading"><h2>发件记录</h2><RefreshButton label="刷新发件状态" onRefresh={refresh}/></div>{commands.length===0 && <p className="field-help">暂无发件记录</p>}{commands.map(c=><div key={c.id}><p className="field-help">发送 SIM：{sims.find(s=>s.id===c.simId) ? simTitle(sims.find(s=>s.id===c.simId)!) : '原 SIM（已不可用）'}</p><CommandCard command={c} api={api} refresh={refresh}/></div>)}<p className="field-help">展示最近 200 条发件。刷新只查询状态，不会重新发送。</p></section>;
}
export function SendPage({api,path,visible,onSent}:{api:ApiClient;path:string;visible:boolean;onSent:(command:Command)=>void}) {
  const cached=api.views.get<{sims:Sim[];devices:Device[];commands:Command[]}>('send');
  const [loaded, setLoaded] = useState(!!cached);
  const [sims,setSims]=useState<Sim[]>(cached?.sims??[]);const [devices,setDevices]=useState<Device[]>(cached?.devices??[]);const [commands,setCommands]=useState<Command[]>(cached?.commands??[]);
  const [simId,setSim]=useState('');const [recipient,setRecipient]=useState('');const [body,setBody]=useState('');
  const [error,setError]=useState('');const [loadError,setLoadError]=useState('');const [busy,setBusy]=useState(false);const [attempt,setAttempt]=useState<SendRequest|null>(null);
  const drafts=useRef(new Map<string,string>());const context=useRef('new');const lastRoute=useRef('');const routeDrafts=useRef(new Map<string,{simId:string;recipient:string;body:string}>());const inFlight=useRef(false);
  const loading=useRef<AbortController|null>(null);
  const pending=useRef<Promise<boolean>|null>(null);
  const refresh=useCallback(():Promise<boolean>=>{
    if(pending.current)return pending.current;
    const run=async()=>{const controller=new AbortController();loading.current=controller;
    try{const [ss,dd,cc]=await Promise.all([listSims(api,controller.signal),listDevices(api,controller.signal),api.request<{commands:Command[]}>('/commands',{signal:controller.signal})]);if(controller.signal.aborted)return false;setSims(ss.sims);setDevices(dd.devices);setCommands(cc.commands);api.views.set('send',{sims:ss.sims,devices:dd.devices,commands:cc.commands});setLoaded(true);setLoadError('');return true;}
    catch(e){if(!controller.signal.aborted)setLoadError(errorText(e));return false;}finally{if(loading.current===controller)loading.current=null;}
    };
    const task=run();pending.current=task;void task.finally(()=>{if(pending.current===task)pending.current=null;});return task;
  },[api]);
  useEffect(()=>{if(!visible)return;const poller=new ForegroundPoller(refresh,()=>document.visibilityState==='visible'&&navigator.onLine);poller.start();document.addEventListener('visibilitychange',poller.wake);window.addEventListener('online',poller.wake);return()=>{poller.stop();loading.current?.abort();loading.current=null;pending.current=null;document.removeEventListener('visibilitychange',poller.wake);window.removeEventListener('online',poller.wake);};},[visible,refresh]);
  useEffect(()=>{
    if(!visible || attempt)return;
    if(lastRoute.current===path)return;
    if(lastRoute.current)routeDrafts.current.set(lastRoute.current,{simId,recipient,body});
    lastRoute.current=path;
    const params=new URLSearchParams(path.split('?')[1]??'');const saved=routeDrafts.current.get(path);
    const sim=saved?.simId??params.get('sim')??'';const to=saved?.recipient??params.get('to')??'';
    const next=JSON.stringify([sim,to]);drafts.current.set(context.current,body);context.current=next;setSim(sim);setRecipient(to);setBody(saved?.body??drafts.current.get(next)??'');setError('');
  },[path,visible]);
  const numberField = useRef<HTMLInputElement>(null);
  const messageField = useRef<HTMLTextAreaElement>(null);
  const available=sims.filter(s=>s.state==="active");
  const selected=sims.find(s=>s.id===simId);const device=devices.find(d=>d.id===selected?.deviceId);
  const enabled=device?.sendCapability===1 && selected?.state==='active';
  const recent=enabled && device?.sendCapabilityAt!=null && (device.serverTime??Date.now())-device.sendCapabilityAt<=60000;
  async function submit() {
    if(inFlight.current)return;
    const normalized=recipientNumber(recipient);
    if (!attempt && !normalized) {
      setError("请输入带国家区号的完整号码，例如 +1 202 555 0100。");
      numberField.current?.focus();
      return;
    }
    if (!attempt && !body.trim()) {
      setError("请填写短信正文。");
      messageField.current?.focus();
      return;
    }
    inFlight.current=true;setBusy(true);setError('');
    const request=attempt??{requestId:crypto.randomUUID(),simId,recipient:normalized!,body};setAttempt(request);
    try{
      const command=attempt?await reconcileSubmission(api,request):await api.request<Command>('/commands',{method:'POST',body:request});
      setAttempt(null);setBody('');drafts.current.delete(context.current);await refresh();onSent(command);
    }catch(e){
      if(e instanceof ApiError && [400,403,409,429].includes(e.status)){setAttempt(null);setError(e.status===409?'发送条件已变化：请检查手机已启用远程发送及 SIM 状态。':errorText(e));}
      else setError('提交结果尚未确认。请核对原请求，勿另建相同短信；草稿已保留。');
    }finally{inFlight.current=false;setBusy(false);}
  }
  return <main className="main live-page send-page" hidden={!visible}><div className="send-content">
    <div><SmsPageHeader action={<BackLink href="#/inbox">返回短信</BackLink>}/></div>
    <section className="live-card"><h2>新建短信</h2>
      <p className="field-help">实体 SIM 发件可能收费，手机可能要求确认。</p>
      <label>发送 SIM<select value={simId} disabled={busy||!!attempt} onChange={e=>{drafts.current.set(JSON.stringify([simId,recipient]),body);const next=JSON.stringify([e.target.value,recipient]);setSim(e.target.value);setBody(drafts.current.get(next) ?? (simId ? "" : body));context.current=next;}}><option value="">请选择发送卡</option>
        {simId && selected?.state !== "active" && <option disabled value={simId}>{selected ? simTitle(selected) : "原 SIM"}（不可用）</option>}
        {available.map(s=><option value={s.id} key={s.id}>{simTitle(s)} · {devices.find(d=>d.id===s.deviceId)?.name??'原设备'}{(s.name || s.phoneNumber) && ` · 卡槽 ${s.slotIndex + 1}`}</option>)}</select></label>
      {!loadError && !attempt && !enabled && (simId || !available.length) && <p className="field-help send-condition">
        {!loaded ? "正在确认发送条件…" : !available.length ? <>暂无可选 SIM，请先<a href="#/devices">检查设备</a>。</> :
          !selected ? "原 SIM 已不可用，请重新选卡。" :
          selected.state !== "active" ? "这张 SIM 当前不可用，请检查设备或换卡。" :
          "发送尚不可用，请在 Android 的「短信与 SIM 权限」中授权并启用远程发送。"}
      </p>}
      <label>收件号码<input ref={numberField} type="tel" autoComplete="off" value={recipient} placeholder="+1 202 555 0100" disabled={busy||!!attempt} onChange={e=>setRecipient(e.target.value)}/></label>
      <label>短信正文<textarea ref={messageField} placeholder="输入短信内容" value={body} maxLength={1600} rows={4} disabled={busy||!!attempt} onChange={e=>setBody(e.target.value)}/></label>
      <p className="field-help">{body.length}/1600 字符 · 实际分段由手机确定</p>
      {enabled && !recent && <p className="field-help">手机近期未检查发件，提交后将排队等待。</p>}
      {loadError && <p role="alert" className="error">{loadError} 已有记录保留。</p>}
      <div className="send-actions"><p className="field-help send-queue-help">1 小时内手机未领取，任务将自动取消。</p>
      <button className="primary send-submit" type="button" disabled={busy||(!attempt&&!enabled)} onClick={()=>void submit()}>{busy?'正在处理…':attempt?'核对原请求并继续提交':selected?`使用 ${simTitle(selected)} 发送`:'请先选择发送 SIM'}</button></div>
      {error && <p className="error" role="alert">{error}</p>}
    </section>
    <CommandHistory api={api} commands={commands} sims={sims} refresh={refresh}/>
  </div></main>;
}
