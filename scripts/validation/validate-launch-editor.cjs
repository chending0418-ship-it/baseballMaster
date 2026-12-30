// Local synthetic data only. No production requests or deployment commands.
const fs=require('node:fs'),path=require('node:path');
const {pathToFileURL}=require('node:url');
const root=path.resolve(__dirname,'../..');
const modules=process.env.CODEX_ARTIFACT_NODE_MODULES;
const {chromium,webkit}=require(modules?path.join(modules,'playwright'):'playwright');
const assert=require('node:assert/strict');
const engine=process.env.BM_LAUNCH_BROWSER==='webkit'?webkit:chromium;
const output=process.env.BM_LAUNCH_VALIDATION_OUTPUT?path.resolve(process.env.BM_LAUNCH_VALIDATION_OUTPUT):path.join(root,'output/validation/launch-screen',engine.name());
(async()=>{
 const {adminFixture}=await import(pathToFileURL(path.join(root,'collaboration/test/admin-fixture.mjs')).href);
 const fixture=await adminFixture();let browser;
 try{
  browser=await engine.launch({headless:true,...(process.env.BM_LAUNCH_BROWSER_PATH?{executablePath:process.env.BM_LAUNCH_BROWSER_PATH}:{})});
  fs.mkdirSync(output,{recursive:true});
  const page=await browser.newPage({viewport:{width:1440,height:1100},deviceScaleFactor:1});
  page.setDefaultTimeout(10000);
  const errors=[],blocked=[];page.on('pageerror',e=>errors.push(e.message));
  await page.route('**/*',route=>{if(new URL(route.request().url()).origin===fixture.origin)return route.continue();blocked.push(route.request().url());return route.abort();});
  await page.goto(fixture.origin+'/admin/#launch/drill-buddy');
  await page.locator('#password').fill(fixture.password);await page.locator('#login-form button').click();
  const score=page.locator('nav a[href="#launch"]'),buddy=page.locator('nav a[href="#launch/drill-buddy"]');
  await page.getByRole('heading',{name:'训练助手开屏配置',exact:true}).waitFor();
  assert.equal(await buddy.getAttribute('aria-current'),'page');
  await score.click();
  await page.getByRole('heading',{name:'开屏配置',exact:true}).waitFor();
  const uploadURL=fixture.origin+'/admin/api/launch-screen/image';
  for(const [status,text]of [[413,'请求内容超过服务器限制。背景图最多 3 MB；若图片未超限，请联系管理员检查上传配置。'],[502,'服务器响应异常（HTTP 502），请稍后重试。']]){
   await page.route(uploadURL,route=>route.fulfill({status,contentType:'text/html',body:`<html><h1>${status}</h1></html>`}));
   await page.locator('input[type=file]').setInputFiles(path.join(root,'collaboration/test/fixtures/launch-background.png'));
   await page.getByText(text,{exact:true}).waitFor();
   if(await page.getByRole('button',{name:'发布配置',exact:true}).isDisabled())throw Error('Upload failure left editor locked');
   assert.equal(await page.locator('input[type=file]').inputValue(),'');
   if(fixture.store.launchScreen.get().revision!==0)throw Error('Failed upload changed published config');
   await page.unroute(uploadURL);
  }
  await page.locator('input[type=file]').setInputFiles(path.join(root,'collaboration/test/fixtures/launch-background.png'));
  await page.getByText('背景已上传，点击“发布配置”后生效。',{exact:true}).waitFor();
  await page.locator('textarea').fill('每一场热爱 都值得记录');await page.locator('input[type=number]').fill('1.2');
  await page.locator('input[type=datetime-local]').nth(0).fill('2026-10-24T00:00');
  await page.locator('input[type=datetime-local]').nth(1).fill('2026-10-31T23:59');
  await page.getByRole('button',{name:'发布配置',exact:true}).click();
  await page.getByText('配置已发布。App 下载完成后，在下次启动时生效。',{exact:true}).waitFor();
  const config=await page.evaluate(()=>fetch('/api/v3/app/launch-screen').then(r=>r.json()));
  if(config.message!=='每一场热爱 都值得记录'||config.displayDurationMs!==1200||config.startsAt!==Date.parse('2026-10-24T00:00+08:00'))throw Error('Published config mismatch');
  await page.screenshot({path:path.join(output,'后台开屏配置-桌面.png'),fullPage:true});
  await page.setViewportSize({width:390,height:844});
  await page.screenshot({path:path.join(output,'后台开屏配置-手机.png'),fullPage:true});
  if(await page.evaluate(()=>document.documentElement.scrollWidth>window.innerWidth))throw Error('Mobile horizontal overflow');
  await page.locator('input[type=checkbox]').uncheck();await page.getByRole('button',{name:'发布配置',exact:true}).click();
  await page.getByText('配置已发布。App 下载完成后，在下次启动时生效。',{exact:true}).waitFor();
  const disabled=await page.evaluate(()=>fetch('/api/v3/app/launch-screen').then(r=>r.json()));if(disabled.enabled)throw Error('Disable failed');
  await page.getByRole('button',{name:'恢复默认内容',exact:true}).click();await page.getByRole('button',{name:'发布配置',exact:true}).click();
  await page.getByText('配置已发布。App 下载完成后，在下次启动时生效。',{exact:true}).waitFor();
  const defaults=await page.evaluate(()=>fetch('/api/v3/app/launch-screen').then(r=>r.json()));if(defaults.startsAt!==null||defaults.endsAt!==null||defaults.backgroundImage!==null||!defaults.enabled||defaults.message!=='每一球 都有迹可循')throw Error('Reset failed');
  // Switch products on a small screen and verify the full preview, including the reverse logo.
  const buddyURL=fixture.origin+'/admin/api/launch-screen?app=drill-buddy';
  const buddyImage=uploadURL+'?app=drill-buddy';
  const choose=page.locator('.launch-form input[type=file]');
  const save=page.getByRole('button',{name:'发布配置',exact:true});
  const field=page.locator('.launch-form textarea');
  const logo=page.locator('.launch-preview.drill-buddy .launch-fixed-brand');
  await buddy.click();
  await logo.waitFor();
  assert.equal(await field.inputValue(),'');
  assert.equal(await logo.getAttribute('src'),'/admin/drill-buddy-launch-identity.png');
  await page.locator('.launch-preview img:not([hidden])').evaluateAll(images=>Promise.all(images.map(img=>img.decode())));
  await page.screenshot({path:path.join(output,'训练助手默认开屏-手机.png'),fullPage:true});
  for(const width of [320,390,768,861,1024,1440]){
   await page.setViewportSize({width,height:940});
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true,'Layout overflow at '+width);
  }
  await page.route(buddyImage,route=>route.abort('internetdisconnected'),{times:1});
  await choose.setInputFiles(path.join(root,'collaboration/test/fixtures/launch-background.jpg'));
  await page.getByText('网络连接失败，请检查网络后重试。',{exact:true}).waitFor();
  assert.equal(await choose.inputValue(),'');
  assert.equal(fixture.store.drillBuddyLaunchScreen.get().revision,0);
  await choose.setInputFiles(path.join(root,'collaboration/test/fixtures/launch-background.jpg'));
  await page.getByText('背景已上传，点击“发布配置”后生效。',{exact:true}).waitFor();
  assert.equal(await logo.getAttribute('src'),'/admin/drill-buddy-launch-identity-reverse.png');
  await field.fill('投球动作练习');
  await page.screenshot({path:path.join(output,'训练助手自定义开屏-桌面.png'),fullPage:true});

  // Pause the response after the server accepts the PUT, then leave the editor.
  const deadline=promise=>Promise.race([promise,new Promise((_,reject)=>setTimeout(()=>reject(Error('Slow save did not finish')),10000).unref())]);
  const received=Promise.withResolvers(),resume=Promise.withResolvers(),sent=Promise.withResolvers();
  await page.route(buddyURL,async route=>{
   const response=await route.fetch();
   received.resolve(response.status());
   await deadline(resume.promise);
   await route.fulfill({response});
   sent.resolve();
  },{times:1});
  await save.click();
  assert.equal(await deadline(received.promise),200);
  assert.equal(await page.locator('.launch-form :enabled').count(),0);
  await score.click();
  await page.getByRole('heading',{name:'开屏配置',exact:true}).waitFor();
  await field.fill('尚未发布的记录大师文案');
  resume.resolve();
  await deadline(sent.promise);
  await page.waitForLoadState('networkidle');
  assert.equal(await field.inputValue(),'尚未发布的记录大师文案');
  assert.deepEqual(fixture.store.launchScreen.get(),defaults);
  const savedBuddy=await page.evaluate(()=>fetch('/api/v3/app/drill-buddy/launch-screen').then(r=>r.json()));
  assert.equal(savedBuddy.message,'投球动作练习');
  assert.ok(savedBuddy.backgroundImage.path.startsWith('/api/v3/app/drill-buddy/launch-assets/'));

  for(const invalid of ['#launch/unknown','#launch?app=unknown','#launch/drill-buddy?app=other','#launch?app=drill-buddy&app=other']){
   await page.evaluate(hash=>{location.hash=hash;},invalid);
   await page.getByText('未知的开屏配置。',{exact:true}).waitFor();
   assert.equal(await page.locator('.launch-form').count(),0);
   await score.click();
   await page.getByRole('heading',{name:'开屏配置',exact:true}).waitFor();
  }
  await page.evaluate(()=>{location.hash='#launch?app=drill-buddy';});
  await logo.waitFor();
  assert.equal(await buddy.getAttribute('aria-current'),'page');
  assert.equal(await field.inputValue(),savedBuddy.message);
  await page.getByRole('button',{name:'恢复默认内容',exact:true}).click();
  await save.click();
  await page.getByText('配置已发布。App 下载完成后，在下次启动时生效。',{exact:true}).waitFor();
  assert.equal(fixture.store.drillBuddyLaunchScreen.get().message,'');
  assert.equal(fixture.store.drillBuddyLaunchScreen.get().backgroundImage,null);
  assert.deepEqual(fixture.store.launchScreen.get(),defaults);
  await score.click();
  await page.getByRole('heading',{name:'开屏配置',exact:true}).waitFor();
  await page.route(uploadURL,route=>route.fulfill({status:401,contentType:'text/html',body:'<html>Unauthorized</html>'}));
  await page.locator('input[type=file]').setInputFiles(path.join(root,'collaboration/test/fixtures/launch-background.png'));
  await page.locator('#login').waitFor({state:'visible'});
  if(await page.locator('#login-message').innerText()!=='登录已到期，请重新输入密码。')throw Error('HTML 401 did not reset session');
  if(errors.length||blocked.length)throw Error(JSON.stringify({errors,blocked}));
  fs.writeFileSync(path.join(output,'browser-checks.json'),JSON.stringify({localOnly:true,productionRequests:0,engine:engine.name(),passed:['Drill Buddy bookmark after login','query alias and navigation state','reject unknown and ambiguous products','owner login','HTML 413 upload feedback and retry','HTML 502 upload feedback and retry','PNG upload and preview','message and duration publication','Beijing schedule serialization','desktop and mobile layout','disable','restore bundled defaults','Drill Buddy default and custom previews','320 to 1440 px layout','offline upload and retry','locked during slow save','late response after product switch','independent reads, assets and reset','HTML 401 resets session'],config},null,2)+'\n');
  console.log('Local launch-editor browser checks passed.');
 }finally{await browser?.close();await fixture.close();}
})().catch(e=>{console.error(e);process.exitCode=1});
