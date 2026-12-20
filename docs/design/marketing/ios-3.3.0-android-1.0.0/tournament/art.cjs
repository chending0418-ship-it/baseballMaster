// Run at the application root. Text and score slips are vector-print assets, UI is native.
const fs=require('node:fs'),path=require('node:path'),crypto=require('node:crypto')
const mods=process.env.CODEX_ARTIFACT_NODE_MODULES||path.join(process.env.HOME,'.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules')
const {chromium}=require(path.join(mods,'playwright'))
const base=path.resolve('output/marketing/tournament-330'),folder=path.join(base,'source')
const app=path.resolve('output/validation/3.3.0/five-tabs/五入口实测')
const hashes=JSON.parse(fs.readFileSync(path.join(app,'../proof.json')))
const sources={}, get=(key,src,digest)=>{
  const buf=fs.readFileSync(src),sha256=crypto.createHash('sha256').update(buf).digest('hex')
  if(digest && digest!==sha256)throw Error('source changed '+src)
  sources[key]={file:path.relative('.',src),sha256};return buf
}
fs.mkdirSync(folder,{recursive:true})
const save=(name,buf)=>fs.writeFileSync(path.join(folder,name+'.png'),buf)
for(const file of [
 'iphone-tournament','iphone-cup','iphone-player','iphone-new-game-cup','iphone-scheduled-tournament','iphone-pdf',
 'android-scorer','android-shared-statistics','fold-open-statistics','fold-cover-statistics','android-personal'
]){
 const fileName=(file==='fold-cover-statistics')?'cover-filter':file
 save(fileName,get(fileName,path.join(app,file+'.png'),hashes[file].sha256))
}
save('night',get('night',path.join(__dirname,'night.png')))
const tablet=path.resolve('output/releases/3.3.0/tournament/proof/native/iPad-13-tournament.png')
const receipt=JSON.parse(fs.readFileSync('output/validation/3.3.0/statistics-live/iPad-13.json'))
save('ipad-tournament',get('ipad-tournament',tablet,receipt.screens.tournament.sha256))
const art={
 product:[get('product','../../brand/specifications/1.3/assets/scorekeeper-horizontal-reverse.svg','e3f112c48e6cd58d5f2b4f03d6ac4462095d1f4b0afd416b42008f3b46b19d60').toString('base64'),1489,240],
 parent:[get('parent','../../brand/references/baseballmaster-2026-10-22/baseballmaster-horizontal-reverse.svg','b7be3a77b2d31f8ef5812bf589fa86337898387b716ffc5dd7ab6e5c29d2c933').toString('base64'),1423,264]}
const titles={
 headW:['*三场比赛*，跨了年',96],headX:['*三场球*，跨了年',93],
 hookW:['怎么放进同一届赛会？',57],hookX:['战绩怎么一起算？',63],
 drop:['把三场比赛放进*同一届*',81],drop2:['选好比赛，保存为个人赛会',42,500],
 cupTitle:['*跨年杯*',134],cupSub:['3 支球队     /     3 场比赛',46,600],
 look:['打开*「赛会」*',95],look2:['个人赛会，离线就能建',45,500],
 all:['*三场对阵*，一页看完',85],all2:['12 月 30 日  —  1 月 2 日',46,500],
 see:['点开*海鹰*的战绩',92],see2:['只看它在这届打过的比赛',43,500],
 record:['*2 场*，1 胜 1 负',102],record2:['选择统计球队，不用换记分球队',42,500],
 unfold:['展开，*接着看*',93],unfold2:['海鹰在跨年杯得 7 分，失 6 分',44,500],
 seek:['*7 号林澈*，打得怎样？',82],seek2:['5 打数，2 支安打',51,500],
 batted:['*击球落点*，逐个看',91],batted2:['海鹰  /  林澈  /  跨年杯 2 场',40,500],
 nextX:['下一场，*提前安排*',89],nextX2:['新建比赛时，选好个人赛会',45,500],
 planned:['对阵进了*赛程*',95],planned2:['未开赛的比赛暂不计入战绩',44,500],
 nextW:['*球队赛会*，全队可见',83],nextW2:['管理员创建，记分员添加自己负责的比赛',39,500],
 team:['*两场已选*，一场计入',82],team2:['另一场还在进行，完赛后再计入',43,500],
 end:['*一届赛会*',108],end2:['从第一场记起',91],versions:['iOS 3.3.0    /    Android 1.0.0',39,500],
 sample:['示例比赛',25,500],one:['个人赛会',37],two:['对手统计',37],three:['球员表现',37],
 four:['球队赛会预览',37],fourX:['安排比赛',37]
}
const tickets=[
 ['01','12.30','2026','北岸','5','3','海鹰','#D5FA67'],
 ['02','12.31','2026','海鹰','4','1','南湾','#FFB473'],
 ['03','01.02','2027','南湾','2','2','北岸','#6DE7CD']
]
;(async()=>{
 const browser=await chromium.launch({headless:true,executablePath:'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'})
 try{
  const page=await browser.newPage()
  const imgs=await page.evaluate(async({art,titles,tickets})=>{
   const out={},c=document.createElement('canvas'),ctx=c.getContext('2d',{willReadFrequently:true})
   const dump=name=>out[name]=c.toDataURL().split(',')[1]
   for(const [name,[buf,w,h]] of Object.entries(art)){
    const img=new Image();img.src='data:image/svg+xml;base64,'+buf;await img.decode()
    c.width=w;c.height=h;ctx.drawImage(img,0,0,w,h);dump(name)
   }
   for(const [name,[str,sz,weight]] of Object.entries(titles)){
    const parts=str.split('*'),set=()=>{
     ctx.font=(weight||600)+' '+sz*2+'px Arial,"PingFang SC"';ctx.letterSpacing=sz>=70?(-.054*sz)+'px':'0px'
    }
    set();const spans=parts.map(s=>ctx.measureText(s).width),w=Math.ceil(spans.reduce((a,b)=>a+b,0))
    if(w>1936)throw Error('too wide '+name+' '+w)
    c.width=w+54;c.height=Math.ceil(sz*2.75);set()
    let x=27
    for(const [i,s] of parts.entries()){
     ctx.fillStyle=i%2?'#D5FA67':'#FDFFF7';ctx.fillText(s,x,c.height/2+sz*.73);x+=spans[i]
    }
    dump(name)
   }
   for(const [id,date,year,away,as,hs,home,col] of tickets){
    c.width=2000;c.height=490
    const shade=ctx.createLinearGradient(0,0,1800,700)
    shade.addColorStop(0,'#0f4e44');shade.addColorStop(.57,'#052428');shade.addColorStop(1,'#081c21')
    ctx.fillStyle=shade;ctx.fillRect(0,0,2000,490)
    ctx.fillStyle=col;ctx.fillRect(0,0,340,490)
    ctx.strokeStyle=col;ctx.lineWidth=3;ctx.beginPath();ctx.roundRect(12,12,1976,466,29);ctx.stroke()
    function write(text,x,y,size,clr,bold=600,slant=false){
     ctx.font=(slant?'italic ':'')+bold+' '+size+'px Arial,"PingFang SC"';ctx.textAlign='center'
     ctx.fillStyle=clr;ctx.fillText(text,x,y)
    }
    write(id,158,295,213,'#072a27',900,true);write('GAME',171,385,53,'#072a27',800)
    write(year+'  /  '+date.replace('.', ' . '),672,116,57,col,700)
    write('完 赛',1697,116,49,col)
    ctx.fillStyle='#57877e';ctx.fillRect(425,159,1470,3)
    write(away,601,365,148,'#fff');write(as,990,375,205,col,800);write('∶',1157,361,134,'#b8d8da');write(hs,1324,375,205,col,800);write(home,1711,365,148,'#fff')
    dump('ticket'+id)
   }
   return out
  },{art,titles,tickets})
  for(const [name,buf] of Object.entries(imgs))save(name,Buffer.from(buf,'base64'))
  fs.writeFileSync(path.join(base,'sources.json'),JSON.stringify(sources,null,2)+'\n')
 }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exit(1)})
