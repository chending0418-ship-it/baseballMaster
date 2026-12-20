// Typeset the campaign around the original 3D still and unmodified UI captures.
const fs=require('node:fs'),path=require('node:path'),crypto=require('node:crypto'),assert=require('node:assert/strict')
const {pathToFileURL}=require('node:url')
const mods=process.env.CODEX_ARTIFACT_NODE_MODULES||path.join(process.env.HOME,'.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules')
const {chromium}=require(path.join(mods,'playwright'))
const base=path.resolve('output/marketing/tournament-330')
const output=path.join(base,'publish')
const brand=path.resolve('../../brand'), image=(f)=>pathToFileURL(f).href
const shots=k=>image(path.join(base,'source',k+'.png'))
const hero=image(path.join(base,'preview/封面主视觉.png'))
const inputs={}
function brandURL(f){
 const file=path.join(brand,f)
 inputs[f]=crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex')
 return image(file)
}
function logos(dark=true,extra=''){
 const opt=dark?'-reverse':''
 return `<img class="logo" src="${brandURL('specifications/1.3/assets/scorekeeper-horizontal'+opt+'.svg')}">
  <footer><img src="${brandURL('references/baseballmaster-2026-10-22/baseballmaster-horizontal'+opt+'.svg')}"><div>${extra}</div></footer>`
}
const css=`
*{box-sizing:border-box}body,html,h1,h2,p,figure{margin:0}body{background:#092a2a;color:#f9f9f2;font-family:Arial,"PingFang SC",sans-serif;-webkit-font-smoothing:antialiased}
main{position:relative;isolation:isolate;overflow:hidden;width:100vw;height:100vh;--tone:#d7fa70;--muted:#d4dfd7;--line:#b7e3c338;background:radial-gradient(ellipse at 15% 84%,#1a5043,transparent 58%),linear-gradient(147deg,#071f23,#0a312c)}
main.light{background:linear-gradient(155deg,#f9f8f0 5%,#f0f2e8 75%,#e3ebde);--tone:#187751;--muted:#405b50;--line:#1d655733;color:#0b342b}
.logo{height:80px;position:absolute;left:50%;top:64px;transform:translateX(-50%);z-index:5}
footer{position:absolute;left:64px;bottom:56px;right:64px;height:48px;display:flex;align-items:center;justify-content:space-between;z-index:9}
footer img{height:44px}footer div{font-size:20px;color:var(--muted);letter-spacing:.5px;font-weight:500}
.title{position:absolute;left:66px;top:216px;z-index:4}
h1{font-size:91px;line-height:1.18;letter-spacing:-3.7px;font-weight:600;white-space:nowrap}
em{color:var(--tone);font-style:normal}
p{font-size:33px;line-height:1.52;color:var(--muted);font-weight:400;margin-top:19px;white-space:nowrap}
.title b{font-size:25px;font-weight:600;line-height:1.4;display:block;letter-spacing:2px;margin-bottom:19px;color:var(--tone)}
.photo{position:absolute;inset:0;width:100%;height:100%;object-fit:cover;z-index:-2}
.cover{left:64px;top:207px;width:952px;text-align:center}
.cover p{font-size:34px;margin-top:15px;color:#e2eadd}
.shade{position:absolute;inset:auto 0 0;height:186px;background:linear-gradient(transparent,#02191ada 60%,#021a1b);z-index:-1}
.ui{position:absolute;border-radius:39px;overflow:hidden;box-shadow:0 28px 65px -14px #001a1d47,0 0 0 5px #132626,0 0 0 7px #68837d;line-height:0;background:#0c1c24}
.ui img{width:100%;height:auto;display:block}
.pane{position:absolute;left:66px;top:540px;width:404px}
.row{border-bottom:1px solid var(--line);padding:27px 0 30px}
.row:last-child{border-bottom:none}
.row b{font-size:25px;font-weight:500;line-height:1.3;color:var(--tone);letter-spacing:1.2px}
.row h2{font-weight:600;font-size:40px;line-height:1.26;letter-spacing:-1.3px;margin-top:13px;white-space:nowrap}
.row p{font-size:27px;white-space:normal;margin-top:9px;line-height:1.53}
.metric{font-size:149px;letter-spacing:-6px;font-weight:800;line-height:1;color:var(--tone);margin-bottom:12px;font-variant-numeric:tabular-nums}
.metric span{font-weight:500;font-size:38px;letter-spacing:1px;margin-left:12px}
.plate{position:absolute;z-index:-1;width:1550px;height:1550px;border-radius:50%;border:2px solid var(--line);top:520px;left:-210px;opacity:.56}
.plate:before,.plate:after{content:'';position:absolute;width:590px;height:590px;border:2px solid var(--line);left:474px;top:514px;transform:rotate(45deg)}
.plate:after{width:140px;height:140px;left:696px;top:733px;border-radius:50%}
.ridge{position:absolute;left:78px;right:78px;top:511px;height:740px;border-radius:31px;overflow:hidden;box-shadow:0 16px 68px #00151859;border:1px solid #a8c6ae52}
.ridge img{display:block;width:100%;margin-top:-8px}
.ridge:after{content:'';position:absolute;inset:auto 0 0;height:92px;background:linear-gradient(transparent,#18332d25)}
.band{position:absolute;top:500px;left:66px;width:948px;height:420px;overflow:hidden;border-radius:26px;box-shadow:0 15px 52px #03171435}
.band img{width:100%;display:block}
.band.bottom{top:978px;height:238px}
.band.top img{margin-top:-1430px}
.band.bottom img{margin-top:-1069px}
.picTitle{position:absolute;z-index:5}
`
const phone=(key,left,top,w)=>`<div class="ui" style="left:${left}px;top:${top}px;width:${w}px"><img alt="${key}" src="${shots(key)}"></div>`
const heading=(tag,t,d)=>`<div class="title"><b>${tag}</b><h1>${t}</h1><p>${d}</p></div><div class="plate"></div>`
const row=(t,h,p)=>`<div class="row"><b>${t}</b><h2>${h}</h2>${p?'<p>'+p+'</p>':''}</div>`
function plans(red){
 const channel=red?'小红书':'微信'
 const album=[]
 const paint=(name,dark,inside,caption='',w=1080,h=1440)=>{
  album.push({channel,name,w,h,doc:`<!DOCTYPE html><html lang="zh-CN"><meta charset="utf-8"><style>${css}</style><body><main class="${dark?'':'light'}">${inside}${logos(dark,caption)}</main></body></html>`})
 }
 const stamp=red?'示例比赛':'iOS 3.3.0    /    Android 1.0.0     ·     示例比赛'
 const title=red?'三场球，<em>跨了年</em>':'三场比赛，<em>一届赛会</em>'
 const lead=red?'想看整届战绩，该怎么算？':'把不同日期的比赛放在一起看'
 const heroBlock=`<img class="photo" src="${hero}"><div class="shade"></div>`
 paint('01-三场一届',true,heroBlock+`<div class="title cover"><h1>${title}</h1><p>${lead}</p></div>`,stamp)
 paint('02-个人赛会',false,heading('01     /     个人赛会',red?'把三场球<em>放到一起</em>':'个人赛会，<em>离线就能建</em>','在「赛会」新建个人赛会，勾选已有比赛，保存。')+
  `<div class="pane"><div class="metric">3<span>场比赛</span></div>
    ${row('12 月 30 日','北岸　5 ∶ 3　海鹰','')}
    ${row('12 月 31 日','海鹰　4 ∶ 1　南湾','')}
    ${row('1 月 2 日','南湾　2 ∶ 2　北岸','')}
    <p style="font-size:27px">个人赛会只保存在本机。</p></div>`+phone('iphone-tournament',568,484,375),
    '跨年杯  ·  示例比赛')
 paint('03-对手战绩',true,heading('02     /     对手统计',red?'海鹰怎么只打了<em>两场</em>':'点开对手，<em>看这届战绩</em>','海鹰出赛两场，1 胜 1 负，得 7 分，失 6 分。')+
    `<div class="ridge"><img src="${shots('fold-open-statistics')}"></div>`,
    '跨年杯  ·  海鹰  ·  折叠屏界面局部')
 paint('04-击球落点',false,heading('03     /     球员表现',red?'这两支安打<em>落在哪</em>':'点开球员，<em>看击球落点</em>','从球队统计进入球员详情，回看每一棒的结果。')+
   phone('iphone-player',106,484,375)+`<div class="pane" style="left:566px;top:536px">
   <div style="font-weight:600;font-size:31px">海鹰 　/　 7 号林澈</div>
   <div class="metric" style="margin-top:56px">.400</div>
   <p>打击率 AVG</p>
   ${row('跨年杯 · 出场 2 场','5 打数，2 支安打','')}
   ${row('击球分布','5 个落点','轻点落点，查看打席结果。')}</div>`,'跨年杯  ·  示例球员')
 paint('05-提前安排',true,heading('04     /     新建比赛','下一场，<em>先排进赛会</em>','安排未来比赛时选好个人赛会，开赛前就能看到对阵。')+
   `<div class="band top"><img src="${shots('iphone-new-game-cup')}"></div><div class="band bottom"><img src="${shots('iphone-scheduled-tournament')}"></div>`,
   '另一届赛会示例  ·  未开赛暂不计入战绩  ·  界面局部')
 if(red) {
   paint('06-统计报告',false,heading('05     /     复盘','赛后，<em>带走一份报告</em>','选好球队和比赛范围，就能导出这几场的 PDF 报告。')+
     `<div class="pane" style="top:525px">${row('第一步','先选球队','在「统计」切换到参加过这届赛会的球队。')+
     row('第二步','再选赛会','用下拉菜单选好赛会。还想缩小范围，可以再选日期和场次。')+
     row('第三步','导出 PDF','点右上角的分享按钮，把报告发给队友。')}</div>`+phone('iphone-pdf',566,484,375),'跨年杯  ·  示例报告')
 } else {
   paint('06-球队赛会预览',false,heading('05     /     球队赛会预览','同一支球队，<em>一起看</em>','共享球队内的赛会，全队可见。个人赛会仍留在本机。')+
      phone('android-scorer',103,490,372)+`<div class="pane" style="top:512px;left:560px;width:425px">${row('管理员','创建和管理','为本队的正式比赛建赛会，管理对阵和分组。')+
        row('记分员','追加自己的场次','只能加入自己负责、已获授权的本队正式比赛。')+
        row('其他成员','查看本队赛会','看对阵和统计，不能修改赛会。')}</div>`,'共享球队功能预览  ·  需联网  ·  示例数据')
   paint('07-公众号横版头图',true,`<div style="position:absolute;inset:0;background:linear-gradient(110deg,#031b20,#0b3b33)"></div>
      <img src="${hero}" style="position:absolute;width:1030px;right:43px;top:-354px;mask-image:linear-gradient(90deg,transparent,#000 12%,#000 92%,transparent)">
      <div style="position:absolute;inset:0;background:linear-gradient(#052427 0%,transparent 24%,transparent 83%,#052425)"></div>
      <div class="picTitle" style="left:167px;top:242px"><h1 style="font-size:154px">三场比赛<br><em>一届赛会</em></h1><p style="font-size:49px;margin-top:47px">跨年的比赛，放在一起看战绩</p></div>
      <style>main .logo{left:170px;transform:none;top:83px;height:88px}footer{left:170px;bottom:80px}</style>`,'',2350,1000)
   paint('08-方形分享图',true,heroBlock+`<style>main{background:#051b1c}main img.photo{width:866px;height:auto;top:-66px;left:107px;mask-image:linear-gradient(90deg,transparent,#000 7%,#000 93%,transparent)}main .logo{height:65px}main .shade{height:150px}</style><div class="title cover" style="top:160px"><h1 style="font-size:79px">三场比赛，<em>一届赛会</em></h1></div>`,'',1080,1080)
 }
 paint('视频封面-竖版',true,`<div style="position:absolute;inset:0;background:#061f22"></div>
 <img src="${hero}" style="position:absolute;top:210px;width:1080px;mask-image:linear-gradient(transparent,#000 13%,#000 87%,transparent)">
 <div class="title cover" style="top:279px"><h1>${title}</h1><p>${lead}</p></div>
 <style>main .logo{top:115px}footer{bottom:159px}</style>`,stamp,1080,1920)
 return album
}
;(async()=>{
 const browser=await chromium.launch({headless:true,executablePath:'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'})
 const manifest=[]
 try{
  for(const card of [...plans(false),...plans(true)]){
   const {channel,name,w,h,doc}=card
   const file=path.join(output,channel,name+'.png')
   fs.mkdirSync(path.dirname(file),{recursive:true})
   const temp=path.join(base,'work',channel+name+'.html')
   fs.writeFileSync(temp,doc)
   const page=await browser.newPage({viewport:{width:w,height:h}})
   await page.goto(image(temp))
   const issues=await page.evaluate(async()=>{
    await document.fonts.ready;await Promise.all([...document.images].map(i=>i.decode()))
    return [...document.querySelectorAll('h1,h2,p,footer,.logo,.ui,.band,.ridge,.row')].filter(el=>{
      const r=el.getBoundingClientRect()
      return r.x<30||r.right>innerWidth-30||r.y<28||r.bottom>innerHeight-28||(!el.matches('.ui,.band,.ridge')&&el.scrollWidth>el.clientWidth+2)
    }).map(n=>[n.className,n.innerText])
   })
   if(issues.length)throw Error(name+JSON.stringify(issues))
   await page.screenshot({path:file})
   await page.close()
   manifest.push({channel,name,w,h,sha256:crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex')})
  }
 }finally{await browser.close()}
 fs.writeFileSync(path.join(base,'posters.json'),JSON.stringify({inputs,manifest},null,2)+'\n')
})().catch(e=>{console.error(e);process.exit(1)})
