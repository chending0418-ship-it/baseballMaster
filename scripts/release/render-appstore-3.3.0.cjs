'use strict';
// App Store creative placements; original App UI and approved brand assets only.
const fs = require('node:fs'), path = require('node:path'), crypto = require('node:crypto'), assert = require('node:assert/strict');
const root = path.resolve(__dirname, '../..');
const modules = process.env.CODEX_ARTIFACT_NODE_MODULES || path.join(process.env.HOME, '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules');
const {chromium} = require(path.join(modules,'playwright')), sharp = require(path.join(modules,'sharp'));
const release = path.join(root, 'output/releases/3.3.0');
const tournament = process.argv.includes('--tournament');
const out = path.join(release, tournament ? 'tournament/proof/artwork' : 'proof/artwork-build4');
const current = path.join(release, 'tournament/proof/native');
const proof = path.join(release, 'proof');
const teamCups = path.join(proof, 'team-cups-build4');
const previous = path.join(proof, 'artwork-build3');
const approved = tournament ? null : JSON.parse(fs.readFileSync(path.join(previous,'manifest.json')));
const receipts = tournament ? JSON.parse(fs.readFileSync(path.join(current,'sources.json'))) : {};
const image63 = path.join(proof, 'iphone-63');
const dark = path.join(proof, 'iphone-63-dark');
const sources = {};
function imageURL(src, digest) {
 const buf = fs.readFileSync(src), hash = sha(buf);
 if (digest) assert.equal(hash,digest,src);
 sources[path.relative(root,src)]=hash;
 return 'data:image/'+(src.endsWith('.svg')?'svg+xml':'png')+';base64,'+buf.toString('base64');
}
// Bounds inset from the green ART SAFE AREA in Apple's downloaded PSD composites.
const variants = [
 {id:'header-5244x2950',placement:'header',w:5244,h:2950,safe:[1922,661,1400,960],title:'标题 · 通用比例'},
 {id:'header-3840x1646',placement:'header',w:3840,h:1646,safe:[1098,494,1644,658],title:'标题 · 宽幅'},
 {id:'search-5244x2950',placement:'search',w:5244,h:2950,safe:[1922,661,1400,960],title:'搜索结果 · 通用比例'},
 {id:'search-3840x2560',placement:'search',w:3840,h:2560,safe:[837,766,2166,1028],title:'搜索结果 · 标准比例'},
 {id:'search-1920x1280',placement:'search',w:1920,h:1280,safe:[418.5,383,1083,514],title:'搜索结果 · 标准比例小文件'}
];
const sha=b=>crypto.createHash('sha256').update(b).digest('hex');
function art(v) {
 const [sx,sy,sw,sh]=v.safe, universal=v.w===5244, isHeader=v.placement==='header';
 const u=sw/1400, inset=30*u, phoneH=Math.min(sh-100*u,840*u), phoneW=phoneH*1206/2622;
 const phoneX=sw-inset-phoneW,phoneY=(sh-phoneH)/2;
 const brandY=isHeader?(universal?90:66)*u:(universal?75:70)*u;
 const brandIcon=94*u, brandWord=38*u, brandSub=25*u;
 const titleY=brandY+brandIcon+65*u;
 const titleSize=(isHeader?(universal?99:94):135)*u;
 const titleLine=isHeader?1.24:1.12;
 const descY=titleY+titleSize*titleLine*2+34*u;
 const copyW=phoneX-70*u;
 const headline=tournament ? (isHeader?'三场比赛，<br><span>一届赛会。</span>':'棒球记分<br><span>赛会战绩</span>') :
   (isHeader?'几场比赛，<br><span>一届赛会。</span>':'棒球记分<br><span>赛会统计</span>');
 const sub=tournament ? (isHeader?'赛程、对阵和比分，一页看完。':'逐球记录 · 对手统计') :
   (isHeader?'选好比赛，就能看各队战绩。':'逐球记录 · 球队共享');
 const icon=imageURL(path.join(root,'BaseballMaster/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png'));
 const file=isHeader?'dark-tournament.png':'dark-loaded.png';
 const shot=tournament?imageURL(path.join(current,file),receipts[file].sha256):
   imageURL(path.join(dark,isHeader?'stats/screens/iphone-tournament.png':'official-desk/screens/dark-phone-loaded.png'));
 // The universal layout has a higher focal area because Store metadata may cover the bottom.
 const fieldX=v.w*.64,fieldY=v.h*1.19,fieldR=v.w*.70;
 return `<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>BaseballMaster 3.0 ${v.title}</title><style>
 *{box-sizing:border-box}html,body{margin:0;width:${v.w}px;height:${v.h}px;overflow:hidden}body{background:#092a2a;color:#fff;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC',sans-serif;-webkit-font-smoothing:antialiased}
 .canvas{position:relative;width:100%;height:100%;isolation:isolate;background:radial-gradient(ellipse at 72% 25%,#255b4760,transparent 57%),linear-gradient(115deg,#061f24 0%,#092a2a 37%,#164639 100%)}
 .field{position:absolute;inset:0;width:100%;height:100%;opacity:.6}.wash{position:absolute;inset:0;background:radial-gradient(ellipse at 49% 43%,#092a2a66 8%,transparent 54%),linear-gradient(90deg,#041d2355,transparent 52%)}
 .scene{position:absolute;left:${sx}px;top:${sy}px;width:${sw}px;height:${sh}px}
 .brand{position:absolute;left:${inset}px;top:${brandY}px;display:flex;align-items:center;gap:${brandIcon*12/42}px}
 .brand img{width:${brandIcon}px;height:${brandIcon}px;border-radius:${brandIcon*10/42}px}.word{font-family:Arial,sans-serif;font-size:${brandWord}px;font-weight:800;line-height:1;letter-spacing:-.045em}.word span{font-weight:400}.word small{display:block;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC',sans-serif;font-size:${brandSub}px;font-weight:450;letter-spacing:.2em;margin-top:${brandSub*5/11}px;color:#c6d5cc}
 h1{position:absolute;left:${inset-4*u}px;top:${titleY}px;margin:0;width:${copyW}px;font-size:${titleSize}px;font-weight:650;line-height:${titleLine};letter-spacing:-.045em;white-space:nowrap}h1 span{color:#cde6b6}
 .description{position:absolute;left:${inset}px;top:${descY}px;font-size:${(isHeader?30:35)*u}px;font-weight:400;color:#cadbd0;margin:0;line-height:1.5;letter-spacing:.05em;white-space:nowrap}
 .screen{position:absolute;left:${phoneX}px;top:${phoneY}px;width:${phoneW}px;height:${phoneH}px;border-radius:${phoneW*.074}px;box-shadow:0 ${32*u}px ${70*u}px #001412aa,0 0 0 ${2*u}px #aecfbb66,0 0 0 ${8*u}px #122b2b;overflow:hidden;background:#101923}
 .screen img{display:block;width:100%;height:100%;object-fit:contain}
 .rule{position:absolute;left:${inset}px;top:${descY+82*u}px;width:${90*u}px;height:${3*u}px;border-radius:99px;background:#89b7a399}
 </style><main class="canvas">
 <svg class="field" viewBox="0 0 ${v.w} ${v.h}" xmlns="http://www.w3.org/2000/svg" aria-hidden="true"><defs><linearGradient id="grass" x1="0" y1="1" x2="1" y2="0"><stop stop-color="#447b55" stop-opacity=".48"/><stop offset="1" stop-color="#29664f" stop-opacity=".1"/></linearGradient><linearGradient id="clay" x1="0" y1="1" x2="1" y2="0"><stop stop-color="#bda777" stop-opacity=".16"/><stop offset="1" stop-color="#bda777" stop-opacity=".04"/></linearGradient></defs>
 <g transform="translate(${fieldX} ${fieldY}) rotate(15)"><path d="M0 0 L${-fieldR*.707} ${-fieldR*.707} A${fieldR} ${fieldR} 0 0 1 ${fieldR*.707} ${-fieldR*.707}Z" fill="url(#grass)" stroke="#9cc1a633" stroke-width="${v.w*.001}"/>
 ${[.68,.84,.99].map(r=>`<path d="M${-fieldR*r*.707} ${-fieldR*r*.707} A${fieldR*r} ${fieldR*r} 0 0 1 ${fieldR*r*.707} ${-fieldR*r*.707}" fill="none" stroke="#a9cfb31c" stroke-width="${v.w*.0005}"/>`).join('')}
 <path d="M0 0 L${-fieldR*.707} ${-fieldR*.707} M0 0 L${fieldR*.707} ${-fieldR*.707}" stroke="#e4efd044" stroke-width="${v.w*.0013}" fill="none"/>
 <path d="M0 0 L${-fieldR*.23} ${-fieldR*.23} L0 ${-fieldR*.46} L${fieldR*.23} ${-fieldR*.23}Z" fill="url(#clay)" stroke="#d3d8ac32" stroke-width="${v.w*.0013}"/>
 <path d="M0 ${-fieldR*.028} L${-fieldR*.205} ${-fieldR*.233} L0 ${-fieldR*.438} L${fieldR*.205} ${-fieldR*.233}Z" fill="#15543d55"/>
 ${[[-.23,-.23],[0,-.46],[.23,-.23]].map(([x,y])=>`<rect x="${fieldR*x-10*u}" y="${fieldR*y-10*u}" width="${20*u}" height="${20*u}" fill="#e9ead180" transform="rotate(45 ${fieldR*x} ${fieldR*y})"/>`).join('')}
 <circle cx="0" cy="${-fieldR*.23}" r="${fieldR*.027}" fill="#d3cc8c18" stroke="#e7dfab30" stroke-width="${v.w*.0008}"/></g></svg>
 <div class="wash"></div><section class="scene"><div class="brand critical"><img src="${icon}" alt="BaseballMaster 图标"><div class="word">BASEBALL<span>MASTER</span><small>棒球比赛记录大师</small></div></div><h1 class="critical">${headline}</h1><p class="description critical">${sub}</p><div class="rule"></div><div class="screen critical"><img src="${shot}" alt="${isHeader?'赛会管理':'现场记分'}实际界面"></div></section></main></html>`;
}

// The 3.1.4 device layout and the original 3.0 Apple editorial layout above are
// separate deliverables. Neither is a substitute for the other or the native PNG.
const product = imageURL(path.resolve(root,'../../brand/specifications/1.3/assets/scorekeeper-horizontal-reverse.svg'),
 'e3f112c48e6cd58d5f2b4f03d6ac4462095d1f4b0afd416b42008f3b46b19d60');
const bm = imageURL(path.resolve(root,'../../brand/references/baseballmaster-2026-10-22/baseballmaster-horizontal-reverse.svg'),
 'b7be3a77b2d31f8ef5812bf589fa86337898387b716ffc5dd7ab6e5c29d2c933');
const devices = [
 ['iPhone-6.3',1206,2622,'iphone',image63,path.join(image63,'stats')],
 ['iPad-13',2064,2752,'ipad',proof,path.join(proof,'stats')],
 ['iPhone-6.9',1320,2868,'iphone',proof,path.join(root,'output/validation/3.3.0/season-handoff/ui')],
];
const pages = tournament ? [
 ['loaded','现场记分','每一球，都记在场上','比分、垒况与场上球员，同屏查看。'],
 ['tournament','个人赛会','三场比赛，一届赛会','跨年的比赛也能放在一起，离线就能建。'],
 ['cup','对手统计','对手这次打得怎样','选一支参赛队，看它在这届的胜负和得失分。'],
 ['player','球员表现','这一棒，打到哪里','看击球落点，回顾球员在这届赛会的表现。'],
 ['filter','筛选比赛','想看哪几场，自己选','按赛会、日期筛选，也能逐场勾选。'],
 ['pdf','统计报告','带一份报告回去复盘','导出 PDF，和队友一起看球队与球员表现。'],
] : [
 ['loaded','现场记分','每一球，都记在场上','比分、垒况与场上球员，同屏查看。'],
 ['tournament','赛会管理','跨年的比赛，也算一届','选好比赛，就能一起看赛程和各队战绩。'],
 ['cup','对手统计','对手的战绩也能看','切换到对手球队，查看这届赛会的表现。'],
 ['player','球员表现','这一棒，打到哪里','查看击球落点，回顾每次安打。'],
 ['home-list','筛选比赛','只看选中的比赛','按日期或赛会筛选，也能逐场勾选。'],
 ['pdf','统计报告','把全队表现带回去','导出 PDF，和队友一起复盘。'],
];
function pageHtml(device, scene, shot) {
 const [,w,h,type] = device, pad=type==='ipad';
 let [id,label,title,desc] = scene;
 if (pad && id==='loaded') {
   title='球场和比分，同屏查看';
   desc='看清垒况和场上球员，记录每个打席。';
 }
 const left = w*.08;
 return `<!doctype html><html lang="zh-CN"><meta charset="UTF-8"><style>
 *{margin:0;box-sizing:border-box}
 body{width:${w}px;height:${h}px;overflow:hidden;color:#fff;font-family:"PingFang SC","Hiragino Sans GB",sans-serif;
 background:radial-gradient(ellipse 61% 72% at 61% 88%,#24493e 0%,#163b35 41%,#092a2b 100%)}
 img,div,h1,p{position:absolute;display:block;white-space:nowrap}
 .brand{width:${w*(pad ? .23 : .375)}px;left:50%;transform:translateX(-50%);top:${h*.037}px}
 .label,h1,p,.bm{left:${left}px}
 .label{top:${h*.105}px;font-size:${h*(pad ? .0185 : .0145)}px;line-height:1.3;font-weight:500;color:#b8dabd}
 h1{top:${h*(pad ? .144 : .139)}px;font-size:${w*(pad ? .064 : .079)}px;font-weight:600;line-height:1.25;letter-spacing:-.014em}
 p{top:${h*(pad ? .218 : .199)}px;font-size:${w*(pad ? .023 : .030)}px;color:#c4d8d1;line-height:1.38}
 .native{height:${Math.round(.657*h)}px;width:auto;left:50%;transform:translateX(-50%);top:${Math.round(.275*h)}px}
 .bm{bottom:${h*.03}px;width:${w*(pad ? .096 : .15)}px}
 </style><body><img class="brand" src="${product}"><div class="label">${pad?'iPad ':''}${label}</div>
 <h1>${title}</h1><p>${desc}</p><img class="native" src="${shot}"><img class="bm" src="${bm}"></body></html>`;
}
async function main() {
 fs.mkdirSync(out,{recursive:true});
 const browser=await chromium.launch({executablePath:process.env.BM_CHROME||'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',headless:true});
 const files=[];
 async function render(w,h,html,relative,safe) {
   const page=await browser.newPage({viewport:{width:w,height:h},deviceScaleFactor:1});
   await page.setContent(html);
   const bounds=await page.evaluate(async editorial=>{
      await document.fonts.ready;
      await Promise.all([...document.images].map(img=>img.decode()));
      return [...document.querySelectorAll(editorial?'.critical':'.brand,.label,h1,p,.native,.bm')].map(el=>{
        const {left,top,right,bottom,width,height}=el.getBoundingClientRect();
        return {name:el.className||el.tagName,left,top,right,bottom,width,height,overflow:el.scrollWidth>el.clientWidth+1};
      });
   },!!safe);
   const [x,y,sw,sh]=safe||[0,0,w,h];
   for(const b of bounds) {
     assert.ok(b.left>=x-.5&&b.right<=x+sw+.5&&b.top>=y-.5&&b.bottom<=y+sh+.5&&!b.overflow,relative+' '+JSON.stringify(b));
   }
   if (!safe) {
     assert.equal(bounds.length,6);
     for (let i=1;i<bounds.length;i++) assert(bounds[i-1].bottom < bounds[i].top,relative);
     assert(bounds[2].right<=.938*w&&bounds[3].right<=.938*w,relative);
     assert(Math.abs(bounds[4].width / bounds[4].height - w/h)<.001);
   }
   const dest=path.join(out,relative);
   fs.mkdirSync(path.dirname(dest),{recursive:true});
   // The Build 4 rerun retains its approved images. The five-tab release has its own complete set.
   if (tournament || relative.endsWith('/03-对手统计.png')) {
     await sharp(await page.screenshot()).removeAlpha().withIccProfile('srgb').png().toFile(dest);
   } else {
     const old=approved.files.find(f=>f.relative===relative);
     const data=fs.readFileSync(path.join(previous,relative));
     assert.equal(sha(data),old.sha256,relative);
     assert.deepEqual([w,h,safe,bounds],[old.width,old.height,old.safe,old.bounds],relative);
     fs.writeFileSync(dest,data);
   }
   await page.close();
   const meta=await sharp(dest).metadata();
   assert.deepEqual([meta.width,meta.height,meta.channels,meta.hasAlpha,meta.space,meta.depth],[w,h,3,false,'srgb','uchar']);
   files.push({relative,width:w,height:h,sha256:sha(fs.readFileSync(dest)),bounds,safe});
   console.log(relative);
 }
 async function contact(name,paths,width,cols){
   const parts=await Promise.all(paths.map(async file=>sharp(path.join(out,file)).resize(width).toBuffer()));
   const height=(await sharp(parts[0]).metadata()).height, rows=Math.ceil(parts.length/cols);
   const gap=12;
   const inputs=parts.map((input,i)=>({input,left:(width+gap)*(i%cols),top:(height+gap)*Math.floor(i/cols)}));
   await sharp({create:{width:(width+gap)*cols-gap,height:(height+gap)*rows-gap,channels:3,background:'#f1f3f0'}})
      .composite(inputs).jpeg({quality:94}).toFile(path.join(out,name+'.jpg'));
 }
 try {
   for(const d of devices) {
     const [folder,w,h,platform,base,stats]=d, paths=[];
     const log=tournament ? null : JSON.parse(fs.readFileSync(path.join(stats,platform+'.json')));
     for(const [i,scene] of pages.entries()) {
       const [id,label]=scene;
       const direct = id==='cup';
       const key=folder+'-'+id+'.png';
       const src=tournament?path.join(current,key):direct?path.join(teamCups,'screens',folder+'-direct-cups.png'):
         id==='loaded'?path.join(base,'desk/screens/'+platform.slice(1)+'-loaded.png'):path.join(stats,'screens/'+platform+'-'+id+'.png');
       const meta=await sharp(src).metadata();
       assert.deepEqual([meta.width,meta.height],[w,h],src);
       const screen=tournament?receipts[key]:direct?JSON.parse(fs.readFileSync(path.join(teamCups,folder+'.json'))).screens['direct-cups']:log.screens[id];
       const shot=imageURL(src,tournament?screen.sha256:id==='loaded'?undefined:screen.sha256);
       const relative='screenshots/'+folder+'/0'+(i+1)+'-'+label+'.png';
       await render(w,h,pageHtml(d,scene,shot),relative);
       paths.push(relative);
     }
     await contact(folder,paths,platform==='ipad'?590:385,3);
   }
   for(const v of variants){
     const src=tournament?path.join(current,v.placement==='header'?'dark-tournament.png':'dark-loaded.png'):
       path.join(dark,v.placement==='header'?'stats/screens/iphone-tournament.png':'official-desk/screens/dark-phone-loaded.png');
     const meta=await sharp(src).metadata();
     assert.deepEqual([meta.width,meta.height],[1206,2622],src);
     const data=await sharp(src).removeAlpha().resize(40).raw().toBuffer();
     assert(data.reduce((s,n)=>s+n,0)/data.length<130,'Expected the dark interface for '+src);
     await render(v.w,v.h,art(v),'creative/'+(v.placement==='header'?'标题':'搜索结果')+'/'+v.id+'.png',v.safe);
   }
   assert.equal(new Set(files.map(f=>f.sha256)).size,23);
   for (const [src,hash] of Object.entries(sources)) {
     if (!tournament && !src.includes('/team-cups-build4/')) assert.equal(hash,approved.sources[src],src);
   }
   fs.writeFileSync(path.join(out,'manifest.json'),JSON.stringify({sources,files},null,2));
 } finally {await browser.close()}
}
main().catch(error=>{console.error(error);process.exitCode=1});
