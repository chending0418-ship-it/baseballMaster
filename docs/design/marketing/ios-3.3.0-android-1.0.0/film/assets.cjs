// Run from the scorekeeper root. Native UI screenshots stay unchanged.
const fs = require('node:fs')
const path = require('node:path')
const os = require('node:os')
const { createHash } = require('node:crypto')
const { chromium } = require(path.join(process.env.CODEX_ARTIFACT_NODE_MODULES ||
  path.join(os.homedir(), '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules'), 'playwright'))
const root = process.cwd()
const output = path.resolve(process.argv[2], 'source')
fs.mkdirSync(output, { recursive:true })
const assets = path.resolve(__dirname, '../assets')
const brand = path.resolve('../../brand')
const manifest = {}
function use(src, dest) {
  const data = fs.readFileSync(src)
  manifest[dest] = { file: path.relative(root, src), sha256:createHash('sha256').update(data).digest('hex') }
  return data
}
const inputs = ['iphone-all-games','iphone-tournament','iphone-cup','iphone-player','ipad-cup','ipad-player',
  'android-tournament','android-player','cover-filter','open-filter','open-cup']
for (const img of inputs) {
  const name = img+'.png'
  fs.writeFileSync(path.join(output,name),use(path.join(assets,name),name))
}
const art = {
  product: [use(path.resolve(brand, 'specifications/1.3/assets/scorekeeper-horizontal-reverse.svg'), 'product').toString('base64'), 1489,240],
  parent: [use(path.resolve(brand, 'references/baseballmaster-2026-10-22/baseballmaster-horizontal-reverse.svg'), 'parent').toString('base64'),1423,264]
}
const titles = {
  intro: ['跨年杯共 *3 场*',90],
  question: ['*海鹰*打了几场？',112],
  menu: ['点开*赛会管理*',89],
  years: ['三场比赛，*跨了两年*',87],
  tapteam: ['点*海鹰*，看对手战绩',86],
  record: ['*2 场*，1 胜 1 负',108],
  unfold: ['展开手机，*接着筛*',86],
  score: ['得 *7* 分，失 *6* 分',100],
  batter: ['再看 *7 号* 林澈',94],
  line: ['*5* 打数，*2* 支安打',96],
  locations: ['两支安打*落在哪儿？*',85],
  transfer: ['换台设备',86],
  backup: ['*手动导入备份接着记*',99],
  final: ['从整届赛会',88],
  final2: ['*看到每个落点*',104],
  versions: ['iOS 3.3.0     /     Android 1.0.0',39],
  sample: ['跨年杯  ·  比赛数据为示例',25,400],
  cap1:['赛会管理',34],cap2:['对手战绩',34],cap3:['折叠屏筛选',34],
  cap4:['球员统计',34],cap5:['备份交接',34],
}
;(async()=>{
  const browser = await chromium.launch({headless:true,executablePath:process.env.BRAND_CHROMIUM || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'})
  try {
    const page = await browser.newPage()
    const imgs = await page.evaluate(async({art,titles})=>{
      let result = {}
      const canvas = document.createElement('canvas')
      const ctx = canvas.getContext('2d')
      for (const [name,[bytes,w,h]] of Object.entries(art)) {
        const img = new Image()
        img.src = 'data:image/svg+xml;base64,'+bytes
        await img.decode()
        canvas.width=w;canvas.height=h
        ctx.drawImage(img,0,0,w,h)
        result[name] = canvas.toDataURL().split(',')[1]
      }
      for (const [name,[string,size,weight]] of Object.entries(titles)) {
        const parts = string.split('*')
        ctx.font = (weight||600)+' '+(size*2)+'px Arial,"PingFang SC"'
        ctx.letterSpacing = size>=80 ? -0.06*size+'px' : '0px'
        const spans = parts.map(txt=>ctx.measureText(txt).width)
        const width = Math.ceil(spans.reduce((a,b)=>a+b,0))
        canvas.width=width+48; canvas.height=Math.ceil(size*2.6)
        ctx.font = (weight||600)+' '+(size*2)+'px Arial,"PingFang SC"'
        ctx.letterSpacing = size>=80 ? -0.06*size+'px' : '0px'
        ctx.textBaseline='alphabetic'
        let x=24
        for (const [i,part] of parts.entries()) {
          ctx.fillStyle = i%2===1?'#D7FC60':'#FAFAF2'
          ctx.fillText(part,x,canvas.height/2+size*0.73)
          x+=spans[i]
        }
        if(width>1940) throw Error('line too long '+name)
        result[name] = canvas.toDataURL().split(',')[1]
      }
      return result
    },{art,titles})
    for (const [name,b64] of Object.entries(imgs)) fs.writeFileSync(path.join(output,name+'.png'),Buffer.from(b64,'base64'))
    fs.writeFileSync(path.join(output,'sources.json'), JSON.stringify(manifest,null,2)+'\n')
  } finally {await browser.close()}
})()
