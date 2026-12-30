'use strict';
const $=id=>document.getElementById(id),n=(tag,text,cls)=>{const e=document.createElement(tag);if(text!==undefined)e.textContent=String(text);if(cls)e.className=cls;return e;};
const date=v=>v?new Date(v).toLocaleString('zh-CN',{hour12:false}):'—';
const size=v=>v>=1048576?(v/1048576).toFixed(1)+' MB':(v/1024).toFixed(1)+' KB';
const roles={admin:'管理员',scorer:'记录员',member:'成员'},access={closed:'网页不开放',public:'永久开放',restricted:'仅指定人员'};
let authenticated=false,sequence=0,controller=null,expiryTimer=null;
function reset(message=''){authenticated=false;sequence++;controller?.abort();clearTimeout(expiryTimer);$('shell').hidden=true;$('login').hidden=false;$('content').replaceChildren();$('message').textContent='';$('login-message').textContent=message;$('password').value='';}
async function api(path,options={}){
 let response;
 try{response=await fetch('/admin/api/'+path,{cache:'no-store',credentials:'same-origin',...options,headers:{'Content-Type':'application/json',...options.headers}});}
 catch(error){if(error.name==='AbortError')throw error;throw Error('网络连接失败，请检查网络后重试。');}
 if(response.status===401&&path!=='login')reset('登录已到期，请重新输入密码。');
 const fallback=response.status===413?'请求内容超过服务器限制。背景图最多 3 MB；若图片未超限，请联系管理员检查上传配置。':response.status===401?'登录已到期，请重新输入密码。':`服务器响应异常（HTTP ${response.status}），请稍后重试。`;
 let data;try{data=await response.json();}catch{throw new Error(fallback);}
 if(!response.ok)throw new Error(typeof data?.error==='string'?data.error:fallback);return data;
}
function enter(data){authenticated=true;$('login').hidden=true;$('shell').hidden=false;clearTimeout(expiryTimer);expiryTimer=setTimeout(()=>reset('登录已到期，请重新输入密码。'),Math.max(0,data.expiresAt-Date.now()));render();}
$('login-form').addEventListener('submit',async event=>{event.preventDefault();const button=event.submitter;button.disabled=true;$('login-message').textContent='正在登录…';try{const data=await api('login',{method:'POST',body:JSON.stringify({password:$('password').value})});$('password').value='';enter(data);}catch(e){$('login-message').textContent=e.message;}finally{button.disabled=false;}});
async function logout(){try{await api('logout',{method:'POST',body:'{}'});}catch{}finally{reset();}}
$('logout').addEventListener('click',logout);$('logout-mobile').addEventListener('click',logout);$('refresh').addEventListener('click',()=>render());window.addEventListener('hashchange',()=>{if(authenticated)render();});
function action(label,fn,cls){const b=n('button',label,cls);b.type='button';b.addEventListener('click',fn);return b;}
function link(label,hash,cls){const a=n('a',label,cls);a.href='#'+hash;return a;}
function header(title,subtitle){const h=n('div',undefined,'page-head'),text=n('div');text.append(n('h1',title),n('p',subtitle));h.append(text);return h;}
function badge(text,cls=''){return n('span',text,'badge '+cls);}
function table(headers,rows){const wrap=n('div',undefined,'table-wrap'),t=n('table'),thead=n('thead'),tr=n('tr'),body=n('tbody');headers.forEach(x=>tr.append(n('th',x)));thead.append(tr);for(const row of rows){const tr=n('tr');for(const cell of row){const td=n('td');if(cell instanceof Node)td.append(cell);else td.textContent=String(cell??'—');tr.append(td);}body.append(tr);}t.append(thead,body);wrap.append(t);return wrap;}
function teamName(row){const e=n('div');e.append(n('strong',row.name),n('small',row.id.slice(0,8)));return e;}
function params(){const raw=location.hash.slice(1)||'overview',index=raw.indexOf('?');return {route:index<0?raw:raw.slice(0,index),query:new URLSearchParams(index<0?'':raw.slice(index+1))};}
function filter(route,query,states){const form=n('form',undefined,'filter'),label=n('label','搜索'),input=n('input');input.name='q';input.placeholder=route==='teams'?'球队名称':'球队或对阵名称';input.maxLength=80;input.value=query.get('q')||'';label.append(input);const statusLabel=n('label','状态'),select=n('select');select.name='state';for(const [value,title]of states){const o=n('option',title);o.value=value;select.append(o);}select.value=query.get('state')||states[0][0];statusLabel.append(select);const b=n('button','筛选');b.type='submit';form.append(label,statusLabel,b);form.addEventListener('submit',event=>{event.preventDefault();const next=new URLSearchParams({q:input.value,state:select.value});if(query.get('team'))next.set('team',query.get('team'));location.hash=route+'?'+next;});return form;}
function pagination(data,route,query){const wrap=n('div',undefined,'pager'),buttons=n('div');wrap.append(n('span',`共 ${data.total} 项 · ${data.total?data.offset+1:0}–${Math.min(data.total,data.offset+data.items.length)}`));for(const [label,offset,disabled]of [['上一页',Math.max(0,data.offset-data.limit),data.offset===0],['下一页',data.offset+data.limit,data.offset+data.limit>=data.total]]){const b=action(label,()=>{const q=new URLSearchParams(query);q.set('offset',offset);location.hash=route+'?'+q;});b.disabled=disabled;buttons.append(b);}wrap.append(buttons);return wrap;}
function matchRows(data,live=false){
 return data.items.map(row=>{
  const name=n('div');
  if(row.purged){
   name.append(n('strong','比赛记录 '+row.id.slice(0,8)),n('small',row.teamName));
   return [name,'—',badge('正文已清理','gray'),date(row.updatedAt),'仅保留目录记录'];
  }
  name.append(n('strong',(row.awayName||'客队')+' vs '+(row.homeName||'主队')),n('small',live?(row.source==='shared'?'共享球队直播':'临时直播'):date(row.playedAt)));
  const buttons=n('div',undefined,'actions');
  buttons.append(action('查看内容',()=>{location.hash=live?`live/${row.source}/${row.id}`:'game/'+row.id;}));
  if(live){
   const watch=n('a','打开观赛页','watch-link');
   watch.href=`/admin/api/live/${row.source}/${encodeURIComponent(row.id)}/watch`;
   watch.target='_blank';
   watch.rel='noopener noreferrer';
   buttons.append(watch);
  }
  if(row.teamID)buttons.append(link(row.teamName,'games?team='+row.teamID));
  const status=row.deleted?'已归档':row.isFinal?'已终场':row.status===2?'待开赛':'进行中';
  return [name,`${row.awayRuns??0} : ${row.homeRuns??0}`,badge(status,row.deleted?'gray':row.isFinal?'orange':''),date(row.updatedAt),buttons];
 });
}
async function download(path,button){button.disabled=true;try{await api('session');const a=n('a');a.href='/admin/api/'+path;a.download='';document.body.append(a);a.click();a.remove();$('message').textContent='已开始下载资料，请在浏览器的下载列表中查看。';}catch(e){$('message').textContent=e.message;}finally{button.disabled=false;}}
function downloadAction(label,path){const b=action(label,()=>download(path,b),'primary');return b;}
function downloadButton(id){return downloadAction('下载球队资料','teams/'+id+'/download');}
function gameContent(data){
 const root=n('div'),s=data.snapshot,g=data.game||{};if(!s){root.append(n('p','这场比赛暂时没有可展示的正文。'));return root;}
 const panel=n('section',undefined,'panel'),score=n('div',undefined,'score');
 for(const [name,value,side]of [[s.away.name,null,'客队'],[null,`${s.away.runs} : ${s.home.runs}`,s.isFinal?'终场':`${s.inning} 局${s.isTop?'上':'下'}`],[s.home.name,null,'主队']]){const x=n('div');x.append(n('strong',name??value,value?'digits':''),n('small',side));score.append(x);}panel.append(score);
 const meta=n('div',undefined,'metadata');meta.append(badge(s.mode==='slowPitch'?'成人慢垒':s.mode==='coachPitch'?'教练投手':'普通比赛'),n('span',`最近同步 ${date(g.updatedAt)}`));if(data.playedAt)meta.append(n('span','比赛时间 '+date(data.playedAt)));if(g.accessMode)meta.append(n('span',access[g.accessMode]));if(g.deleted)meta.append(badge('已归档','orange'));panel.append(meta);
 const count=Math.max(s.home.innings.length,s.away.innings.length);panel.append(table(['球队',...Array.from({length:count},(_,i)=>i+1),'R','H','E'],[s.away,s.home].map(team=>[team.name,...Array.from({length:count},(_,i)=>team.innings[i]??'—'),team.runs,team.hits,team.errors])));
 panel.append(n('p',`${s.balls} 坏球 · ${s.strikes} 好球 · ${s.outs} 出局`,'muted'));
 const player=p=>p?`${p.number?'#'+p.number+' ':''}${p.name}`:'—';panel.append(n('p',`当前打者：${player(s.batter)}　当前投手：${player(s.pitcher)}`,'muted'));if(s.notice)panel.append(n('p',s.notice,'notice'));root.append(panel);
 const rawState=data.payload?.state;
 if(rawState){const box=n('section',undefined,'panel');box.append(n('h2','双方球员'));for(const key of ['awayTeam','homeTeam']){const team=rawState[key];if(!team)continue;box.append(n('h3',team.name));const players=team.players||[];box.append(players.length?table(['姓名','背号'],players.map(p=>[p.chineseName||p.englishName||p.name||'未填写',(p.jerseyNumbers||p.numbers||[]).join(' / ')])):n('p','没有球员资料','muted'));}root.append(box);}
 if(s.away.lineup?.length||s.home.lineup?.length){const box=n('section',undefined,'panel');box.append(n('h2','当前阵容'));for(const side of ['away','home']){box.append(n('h3',s[side].name));const lineup=s[side].lineup||[];box.append(lineup.length?table(['棒次','球员','守位'],lineup.map(p=>[p.order,player(p.player),p.position||'—'])):n('p','尚无阵容资料','muted'));}root.append(box);}
 if(data.box){const box=n('section',undefined,'panel');box.append(n('h2','本场技术统计'));const labels={plateAppearances:'打席',atBats:'打数',hits:'安打',doubles:'二垒打',triples:'三垒打',homeRuns:'本垒打',runs:'得分 / 失分',runsBattedIn:'打点',walks:'四坏',hitByPitch:'触身',strikeouts:'三振',outsRecorded:'投球局数',earnedRuns:'自责分',pitches:'投球数',putouts:'刺杀',assists:'助杀',errors:'失误'};for(const [key,title]of [['batting','打击'],['pitching','投手'],['fielding','守备']]){box.append(n('h3',title));for(const line of data.box[key]||[]){const item=n('details');item.append(n('summary',player(line.player)),table(['项目','数值'],Object.entries(line.values).map(([k,v])=>[labels[k]||k,k==='outsRecorded'?`${Math.floor(v/3)}.${v%3}`:v])));box.append(item);}if(!(data.box[key]||[]).length)box.append(n('p','没有统计记录','muted'));}root.append(box);}
 const timeline=n('section',undefined,'panel'),entries=s.entries||[];timeline.append(n('h2',`比赛文字记录 · ${entries.length} 条`));let shown=0;const list=n('div'),more=action('显示更多记录',appendEntries);function appendEntries(){for(const e of entries.slice(shown,shown+50)){const item=n('details',undefined,'entry');item.append(n('summary',`${e.inning} 局${e.isTop?'上':'下'} · ${e.summary||e.label||'比赛动态'}`));for(const d of e.details||[])item.append(n('p',d.text));list.append(item);}shown+=50;more.hidden=shown>=entries.length;}timeline.append(list,more);appendEntries();if(!entries.length)timeline.append(n('p','尚无文字记录','muted'));root.append(timeline);
 const raw=n('details',undefined,'panel');raw.append(n('summary','完整比赛数据（只读）'));raw.addEventListener('toggle',()=>{if(raw.open&&raw.children.length===1)raw.append(n('pre',JSON.stringify(data,null,2)));});root.append(raw);return root;
}
async function voiceCodePanel(signal) {
 const panel=n('section',undefined,'panel');
 const status=n('p',undefined,'muted');status.setAttribute('role','status');
 const login=n('form',undefined,'filter'),credential=n('input'),loginButton=n('button','登录语音管理','primary');
 credential.type='password';credential.required=true;credential.autocomplete='current-password';
 const credentialLabel=n('label','语音后台管理凭据');credentialLabel.append(credential);login.append(credentialLabel,loginButton);login.hidden=true;
 const content=n('div');content.hidden=true;
 const generate=n('form',undefined,'filter'),count=n('input'),expiry=n('input'),note=n('input'),generateButton=n('button','生成开启码','primary');
 count.type='number';count.min='1';count.max='20';count.value='1';count.required=true;
 expiry.type='number';expiry.min='1';expiry.max='8760';expiry.placeholder='留空为不限期';
 note.type='text';note.maxLength=120;note.placeholder='例如：张教练（同批共用）';
 const countLabel=n('label','数量'),expiryLabel=n('label','有效期（小时）'),noteLabel=n('label','发放备注（选填）');
 countLabel.append(count);expiryLabel.append(expiry);noteLabel.append(note);generate.append(countLabel,expiryLabel,noteLabel,generateButton);
 const codes=n('section',undefined,'notice'),codeList=n('ul');
 codes.hidden=true;
 function clearCodes(){codeList.replaceChildren();codes.hidden=true;}
 codes.append(n('strong','完整开启码仅本次显示'),n('p','请复制后交给需要开通语音的记录员。每个码只能兑换一次。'),codeList,action('清除本页开启码',clearCodes));
 const inviteList=n('div'),deviceList=n('div');
 content.append(n('h2','手动生成开启码'),generate,codes,n('h3','开启码状态'),inviteList,n('h3','已开通设备'),deviceList);
 panel.append(login,content,status);
 signal.addEventListener('abort',()=>{credential.value='';clearCodes();},{once:true});

 async function voiceApi(path,body){
  const response=await fetch('/recording/voice-assistant/api/admin/'+path,{
   cache:'no-store',credentials:'same-origin',redirect:'error',signal,
   ...(body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
  });
  let data;
  try{data=await response.json();}catch{throw new Error('语音管理暂时不可用，请稍后刷新。');}
  if(!response.ok){const error=new Error(data.message||'语音管理请求未完成。');error.status=response.status;throw error;}
  return data;
 }
 function revoke(path,label,prompt){
  const button=action(label,async()=>{
   if(!window.confirm(prompt))return;
   button.disabled=true;status.textContent='';
   try{await voiceApi(path,{});await refresh();status.textContent='已撤回。';}
   catch(error){if(!signal.aborted)status.textContent=error.message;}
   finally{button.disabled=false;}
  });
  return button;
 }
 async function refresh(){
  try{
   const [{invites},{entitlements}]=await Promise.all([voiceApi('invites'),voiceApi('entitlements')]);
   if(signal.aborted)return;
   const now=Date.now();
   inviteList.replaceChildren(invites.length?table(['编号','发放备注','创建时间','有效期','状态','操作'],invites.map(row=>{
    const expired=row.expiresAt!==null&&row.expiresAt<=now;
    const state=row.redeemedAt?'已兑换':row.revokedAt?'已撤回':expired?'已过期':'未使用';
    const control=state==='未使用'?revoke('invites/'+encodeURIComponent(row.id)+'/revoke','撤回开启码','撤回后，这个开启码将无法兑换。确认撤回？'):'—';
    return [row.id.slice(0,8),row.note||'—',date(row.createdAt),row.expiresAt===null?'不限期':date(row.expiresAt),badge(state,state==='未使用'?'':'gray'),control];
   })):n('p','还没有生成开启码。','muted'));
   deviceList.replaceChildren(entitlements.length?table(['设备编号','开通时间','状态','操作'],entitlements.map(row=>[
    (row.deviceId||row.id).slice(0,12),date(row.createdAt),badge(row.active?'有效':'已撤回',row.active?'':'gray'),
    row.active?revoke('entitlements/'+encodeURIComponent(row.id)+'/revoke','撤回设备权限','确认撤回这台设备的语音记分权限？'):'—'
   ])):n('p','还没有设备开通语音。','muted'));
   login.hidden=true;content.hidden=false;
  }catch(error){
   if(signal.aborted)return;
   if(error.status===401){login.hidden=false;content.hidden=true;clearCodes();status.textContent='请使用独立语音后台的管理凭据登录。';}
   else{status.textContent=error.message;}
  }
 }
 login.addEventListener('submit',async event=>{
  event.preventDefault();loginButton.disabled=true;status.textContent='';
  const token=credential.value;credential.value='';
  try{await voiceApi('session',{token});await refresh();}
  catch(error){if(!signal.aborted)status.textContent=error.message;}
  finally{loginButton.disabled=false;}
 });
 generate.addEventListener('submit',async event=>{
  event.preventDefault();generateButton.disabled=true;status.textContent='';
  try{
   const body={count:Number(count.value)};
   if(expiry.value!=='')body.expiresInHours=Number(expiry.value);
   const recipientNote=note.value.trim();
   if(recipientNote)body.note=recipientNote;
   const result=await voiceApi('invites',body);
   if(signal.aborted)return;
   codeList.replaceChildren(...result.codes.map(row=>{
    const item=n('li'),code=n('code',row.code);
    const copy=action('复制',async()=>{try{await navigator.clipboard.writeText(row.code);status.textContent='已复制开启码。';}
      catch{status.textContent='请选择完整开启码后手动复制。';}});
    item.append(code,document.createTextNode(' '),copy);return item;
   }));
   if(note.value.trim()===recipientNote)note.value='';
   codes.hidden=false;status.textContent='已生成 '+result.codes.length+' 个一次性开启码。';
   await refresh();
  }catch(error){if(!signal.aborted)status.textContent=error.message;}
  finally{generateButton.disabled=false;}
 });
 window.addEventListener('pagehide',clearCodes,{signal});
 await refresh();
 return panel;
}

async function render(){
 if(!authenticated)return;const seq=++sequence;controller?.abort();controller=new AbortController();const {signal}=controller;const read=path=>api(path,{signal});
 const {route,query}=params(),base=route.split('/')[0],root=n('div');$('message').textContent='';$('content').setAttribute('aria-busy','true');
 const products=query.getAll('app');
 const drillBuddy=route==='launch/drill-buddy'||products[0]==='drill-buddy';
 const validLaunch=(route==='launch'||route==='launch/drill-buddy')&&
  (products.length===0||(products.length===1&&products[0]==='drill-buddy'));
 const activePage=base==='launch'?(validLaunch?(drillBuddy?'#launch/drill-buddy':'#launch'):''):'#'+(base==='game'?'games':base);
 document.querySelectorAll('nav a').forEach(a=>a.setAttribute('aria-current',a.hash===activePage?'page':'false'));
 // Detach the previous editor while another product loads. Never submit an old draft under a new heading.
 if($('content').querySelector('.launch-form'))$('content').replaceChildren();
 try{
  if(route==='overview'){
   const data=await read('overview');const h=header('云端资料总览','网站总后台 · 登录后可查看和下载全部业务资料，与队内角色无关。');h.append(downloadAction('下载全部云端资料','export'));root.append(h);
   const stats=n('div',undefined,'stats');for(const [label,value,detail,target]of [['球队',data.teams,'当前有效共享球队','teams'],['云端比赛',data.games,'当前有效共享比赛','games'],['正在直播',data.live.ongoing,'两套直播服务合计','live'],['比赛资料',size(data.bytes),'含归档的比赛正文与展示数据','games']]){const c=link(' ',target,'stat');c.replaceChildren(n('p',label),n('strong',value),n('small',detail));stats.append(c);}root.append(stats);if(data.warning)root.append(n('p',data.warning,'notice'));
   const panel=n('section',undefined,'panel');panel.append(n('h2','按球队查看与下载'),n('p','全部云端或单支球队资料可打包为 ZIP；比赛和直播内容可单独下载为 JSON。临时直播请在有效期内单独下载。','muted'),link('打开球队资料 →','teams'));root.append(panel);
   const dataLive=await read('live?limit=8');root.append(n('h2','正在直播'));root.append(dataLive.items.length?table(['对阵','比分','状态','最近同步','操作'],matchRows(dataLive,true)):n('p','当前没有正在进行的直播','empty'));if(data.live.completed)root.append(link(`${data.live.completed} 场已终场直播仍在有效期内 →`,'live?state=completed'));
  }else if(route==='voice-codes'){
   root.append(header('语音开启码','在这里手动生成 App 的一次性开启码，查看兑换状态或撤回设备的语音权限。'));
   root.append(await voiceCodePanel(controller.signal));
  }else if(base==='launch'){
   if(!validLaunch)throw Error('未知的开屏配置。');
   root.append(await window.BMLaunchEditor({read,api,header,drillBuddy}));
  }else if(route==='teams'){
   const data=await read('teams?'+query);root.append(header('球队资料','查看共享球队、球员姓名与背号、成员角色及球队比赛。'),filter(route,query,[['active','有效球队'],['dissolved','已解散球队'],['all','全部球队']]));
   root.append(data.items.length?table(['球队','球员','有效成员','比赛','创建时间','操作'],data.items.map(t=>[teamName(t),t.players||0,t.members,t.games,date(t.createdAt),action('查看球队',()=>{location.hash='teams/'+t.id;})])):n('p','没有符合条件的球队','empty'));root.append(pagination(data,route,query));
  }else if(route.startsWith('teams/')){
   const id=route.split('/')[1],data=await read('teams/'+encodeURIComponent(id)),t=data.team;root.append(link('← 返回球队列表','teams','back'));const h=header(t.name,[t.city,t.dissolvedAt?'已解散':'共享球队',`创建于 ${date(t.createdAt)}`].filter(Boolean).join(' · '));h.append(downloadButton(id));root.append(h,n('p',`球队编号 ${t.id}`,'subline'),n('p',`已保存 ${data.storage.games} 场比赛 · ${size(data.storage.bytes)}。下载包含已归档的比赛。正文已清理的比赛仅保留目录记录。`,'download-note'),link('查看这支球队的比赛 →','games?team='+id));
   const players=n('section',undefined,'panel');players.append(n('h2','球员资料'));players.append(t.players?.length?table(['姓名','英文名','背号','状态'],t.players.map(p=>[p.chineseName||'—',p.englishName||'—',(p.numbers||[]).join(' / '),badge(p.archived?'已停用':'现役',p.archived?'gray':'')])):n('p','还没有球员','muted'));root.append(players);const members=n('section',undefined,'panel');members.append(n('h2','队内成员'),table(['称呼','角色','状态','有效设备'],data.members.map(m=>[m.nickname,roles[m.role]||m.role,m.active?'有效':'已移除',m.devices])));root.append(members);
  }else if(route==='games'||route==='live'){
   const live=route==='live',data=await read(route+'?'+query);let title=live?'实时直播':'云端比赛';if(query.get('team')){const team=await read('teams/'+query.get('team'));title=team.team.name+' · 比赛';root.append(link('← 查看球队资料','teams/'+team.team.id,'back'));}
   root.append(header(title,live?'合并展示共享球队直播与原临时直播，列表每 15 秒刷新。':'查看比赛日期、比分、完整记录与统计。可从球队资料进入对应比赛列表。'),filter(route,query,live?[['ongoing','正在进行'],['completed','已终场 · 链接有效'],['all','全部有效直播']]:[['all','有效比赛'],['ongoing','进行中'],['completed','已结束'],['scheduled','待开赛'],['deleted','已归档'],['purged','正文已清理']]));if(data.warning)root.append(n('p',data.warning,'notice'));root.append(data.items.length?table(['对阵','比分','状态','最近同步','操作'],matchRows(data,live)):n('p',live?'当前没有符合条件的有效直播':'没有符合条件的云端比赛','empty'));root.append(pagination(data,route,query));
  }else if(route.startsWith('game/')||route.startsWith('live/')){
   const live=route.startsWith('live/'),data=await read(live?route:'games/'+route.slice(5));const h=header(live?'直播内容':'比赛内容',data.game?.teamName?`所属球队：${data.game.teamName}`:'当前临时直播');h.append(downloadAction(live?'下载直播内容':'下载比赛内容',(live?route:'games/'+route.slice(5))+'/download'));root.append(link('← 返回列表',live?'live':'games','back'),h);root.append(gameContent(data));
  }else{location.hash='overview';return;}
  if(seq===sequence&&authenticated){$('content').replaceChildren(root);$('content').setAttribute('aria-busy','false');}
 }catch(e){if(e.name==='AbortError')return;if(seq===sequence&&authenticated){$('content').replaceChildren(n('p',e.message,'empty'),action('重试',render));$('content').setAttribute('aria-busy','false');}}
}
setInterval(()=>{if(authenticated&&!document.hidden&&params().route==='live'&&!document.activeElement?.closest('form'))render();},15000);
window.addEventListener('pageshow',e=>{if(e.persisted)api('session').then(enter).catch(()=>reset('请重新登录。'));});
api('session').then(enter).catch(()=>reset());
