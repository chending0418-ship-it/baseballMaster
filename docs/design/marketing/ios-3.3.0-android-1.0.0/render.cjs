// Run on macOS with Chrome and Playwright. HTML keeps the approved marks and unaltered simulator screenshots.
const fs = require('node:fs'), path = require('node:path'), { createHash } = require('node:crypto')
const {pathToFileURL,fileURLToPath} = require('node:url')
const {chromium}=require('playwright')
const base=path.resolve(__dirname,'../../../..')
const devices=process.argv.includes('--devices')
const out=path.resolve(base,'output/marketing/3.3.0-1.0.0',devices?'devices':'wechat')
const sha=f=>createHash('sha256').update(fs.readFileSync(f)).digest('hex')
const dir=path.dirname(out)
fs.mkdirSync(out,{recursive:true})
;(async()=>{
 const browser=await chromium.launch({channel:'chrome',headless:true,args:['--allow-file-access-from-files','--disable-background-networking']})
 try{
 const page=await browser.newPage({viewport:{width:2370,height:1490},deviceScaleFactor:1})
 await page.goto(pathToFileURL(path.join(__dirname,'微信配图.html')).href+(devices?'?devices':''))
 const layout=await page.evaluate(async()=>{
  await document.fonts.ready
  await Promise.all(Array.from(document.images, i=>i.decode()))
  return Array.from(document.querySelectorAll('article'),art=>{
   const rect=art.getBoundingClientRect()
   const boxes=Array.from(art.querySelectorAll('h1,p,.mast,footer,.caption,.hint,.sub,.result,.version'),e=>{
    const r=e.getBoundingClientRect()
    return [e.className||e.tagName,r.left-rect.left,r.top-rect.top,r.width,r.height]
   })
   return {name:art.dataset.title,assets:Array.from(art.querySelectorAll('img'),i=>i.src),w:rect.width,h:rect.height,boxes}
  })
 })
 let assets=new Set(),results=[]
 for(const [i,s] of layout.entries()){
  const file=path.join(out,s.name+'.png')
  s.assets.forEach(u=>assets.add(fileURLToPath(u)))
  for(const [name,x,y,w,h] of s.boxes){
   if(x<48||y<46||x+w>s.w-48||y+h>s.h-46){
    if(!['caption','hint'].includes(name))throw Error('Safe area '+s.name+' '+JSON.stringify([name,x,y,w,h]))
   }
  }
  const image=await page.locator('article').nth(i).screenshot({path:file,animations:'disabled'})
  if (image.readUInt32BE(16)!==s.w||image.readUInt32BE(20)!==s.h)throw Error('Unexpected export size')
  results.push({file:path.basename(file),w:s.w,h:s.h,sha256:sha(file)})
 }
 if(devices){
  if(assets.has(path.join(__dirname,'assets/Tage-Olsin-baseball.png')))throw Error('Unexpected photo')
  fs.writeFileSync(path.join(dir,'devices.json'),JSON.stringify(results,null,2)+'\n')
  console.log(results.map(r=>r.file).join('\n'))
  return
 }
 for(const f of fs.readdirSync(path.join(__dirname,'assets')))assets.add(path.join(__dirname,'assets',f))
 const index=Array.from(assets).sort().map(f=>({file:path.relative(__dirname,f),sha256:sha(f)}))
 fs.writeFileSync(path.join(__dirname,'assets.json'),JSON.stringify({brand:'1.5',sources:index},null,2)+'\n')
 fs.writeFileSync(path.join(dir,'wechat.json'),JSON.stringify(results,null,2)+'\n')
 const proof=await browser.newPage({viewport:{width:1464,height:1034},deviceScaleFactor:1})
 const thumbs=results.map((r,i)=>'<img style="height:'+(i<4?463:410)+'px" src="wechat/'+r.file+'">')
 const html='<meta charset="utf-8"><style>body{margin:24px;background:#dedfdc}div{display:flex;gap:10px;justify-content:center;margin-bottom:20px}img{display:block}</style><div>'+thumbs.slice(0,4).join('')+'</div><div>'+thumbs.slice(4).join('')+'</div>'
 fs.writeFileSync(path.join(dir,'wechat-proof.html'),html)
 await proof.goto(pathToFileURL(path.join(dir,'wechat-proof.html')).href)
 await proof.screenshot({path:path.join(dir,'微信配图总览.png'),clip:{x:0,y:0,width:1464,height:942}})
 console.log(results.map(r=>r.file+' '+r.w+'x'+r.h).join('\n'))
 } finally {await browser.close()}
})().catch(error=>{console.error(error);process.exitCode=1})
