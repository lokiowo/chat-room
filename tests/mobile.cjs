const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const base = process.env.CHAT_TEST_URL || 'http://127.0.0.1:18081';
const stamp = Date.now().toString(36);
const names = ['小满','南风','小麦'];
const clients = [], pages = [], errors = [];
const out = process.env.CHAT_SHOTS || 'shots';
fs.mkdirSync(out,{recursive:true});
async function post(path, data, client) {
  const headers = {'Content-Type':'application/json'};
  if(client) headers.Authorization = 'Bearer '+client.token;
  const resp=await fetch(base+'/api/'+path,{method:'POST',headers,body:JSON.stringify(data)});
  const body=await resp.json();
  assert.equal(body.code,0,body.msg);
  return body.data;
}
const rpc = (i,type,data={})=>post('rpc',{type,data},clients[i]);
const shot = async (page,name)=>{await page.waitForTimeout(300); await page.screenshot({path:`${out}/${name}.png`});};
const tap = (p,a)=>p.locator(`.party [data-do="${a}"]`).click();
const view = (p,sel)=>p.locator(sel).first().waitFor({state:'visible'});
const openGroup = async p=>{
  if (await p.locator('#menu-btn').isVisible()) await p.click('#menu-btn');
  await p.click('[data-tab=groups]'); await p.click('.conv');
};
async function checkSize(p) {
  const bad=await p.evaluate(()=>[...document.querySelectorAll('.screen,.table-panel,.table-body,.sidebar,.chat,.composer,.topbar,.hand,.ink,.login-card,.sheet-panel')].filter(el=>el.clientWidth && el.scrollWidth>el.clientWidth+1).map(el=>el.className));
  assert.deepEqual(bad,[]);
}
(async()=>{
 const browser=await chromium.launch({channel:'chrome', headless:true});
 try {
  for(let i=0;i<3;i++){
    const credentials={username:'qa'+stamp+i,password:require('node:crypto').randomUUID(),nickname:names[i]};
    await post('register',credentials);
    clients.push({...credentials,...await post('login',credentials)});
  }
  const ids=clients.map(c=>c.userId);
  for(let i=1;i<=2;i++){
    await rpc(0,'FRIEND_REQUEST',{toUserId:ids[i]});
    const list=await rpc(i,'FRIEND_LIST'); assert.equal(list.requests.length,1);
    await rpc(i,'FRIEND_HANDLE',{fromUserId:ids[0],accept:true});
  }
  const groupId=(await rpc(0,'GROUP_CREATE',{name:'周末小分队'})).group.id;
  for (const userId of ids.slice(1)) await rpc(0,'GROUP_INVITE',{groupId,userId});
  await rpc(2,'CHAT_SEND',{toUserId:ids[0],content:'周末去看展吗？'});
  await rpc(1,'CHAT_SEND',{toUserId:ids[0],content:'今晚有空吗？来下一局五子棋吧。'});
  for(const [i,width] of [390,360,320].entries()) {
    const context=await browser.newContext({viewport:{width,height: i===2?568:812},isMobile:true,hasTouch:true,deviceScaleFactor:1});
    const p=await context.newPage(); pages.push(p); p.setDefaultTimeout(9000);
    p.on('pageerror',e=>{console.log(e.message);errors.push(e.message);});
    p.on('dialog',d=>d.accept());
    await p.goto(base);
    if(i===0) await shot(p,'login');
    await p.fill('#username',clients[i].username);await p.fill('#password',clients[i].password);await p.click('#login-submit');
    await view(p,'.conv'); await checkSize(p);
    assert.equal(await p.inputValue('#password'), '');
    assert.equal(await p.evaluate(pw => JSON.stringify(localStorage).includes(pw),clients[i].password), false);
    if(i===0) await shot(p,'list');
    await p.locator('.conv').filter({hasText:i?'小满':'南风'}).click();
  }
  const [a,b,c]=pages;
  await a.fill('#text','好呀！我先执黑。');await a.click('#send-btn');await view(b,'.bubble:has-text("好呀")');
  await b.fill('#text','等我两分钟，马上来。');await b.click('#send-btn');await view(a,'.bubble:has-text("两分钟")');
  await checkSize(a);await shot(a,'chat');
  await a.fill('#text','还没发完');await a.click('#menu-btn');await a.locator('.conv').filter({hasText:'小麦'}).click();
  assert.equal(await a.inputValue('#text'),'');
  await a.click('#menu-btn');await a.click('#theme-btn');await a.locator('.conv').filter({hasText:'南风'}).click();
  assert.equal(await a.inputValue('#text'),'还没发完');await a.fill('#text','');await a.waitForSelector('#toast',{state:'hidden'});await shot(a,'night');
  await a.setViewportSize({width:320,height:340});await checkSize(a);
  const bounds=await a.locator('#send-btn').boundingBox();assert(bounds.y+bounds.height<=340);
  await a.setViewportSize({width:390,height:812});await a.click('#menu-btn');await a.click('#theme-btn');await a.locator('.conv').filter({hasText:'南风'}).click();
  await a.click('#play-btn');await view(a,'.party .tile-gomoku');await a.waitForSelector('#toast',{state:'hidden'});await shot(a,'game');await tap(a,'gomoku');
  await Promise.all([a,b].map(p=>view(p,'#game-canvas')));
  for(let i=0;i<9;i++){
    const p=pages[i%2];await view(p,'#game-state:has-text("轮到你")');
    const r=await p.locator('#game-canvas').boundingBox();
    const x=(24+(4+Math.floor(i/2))*472/14)*r.width/520;
    const y=(24+(7+i%2)*472/14)*r.height/520;
    await p.mouse.click(r.x+x,r.y+y);
    if (i===3){await a.reload();await view(a,'#game-canvas');}
  }
  await view(a,'#game-state:has-text("你赢了")'); await view(b,'#game-state:has-text("你输了")');
  await a.click('#game-close');await b.click('#game-close');
  console.log('PASS chat, drafts, 320×340 keyboard viewport, gomoku refresh and five in a row');
  await a.locator('.conv').filter({hasText:'南风'}).click();
  await a.click('#play-btn'); await tap(a,'draw'); await view(a,'.players');
  await b.click('#play-btn');await tap(b,'join');await tap(a,'start');await view(a,'#word');await view(b,'#guess');
  const rect=await a.locator('#paint').boundingBox();
  await a.mouse.move(rect.x+30,rect.y+35);await a.mouse.down();await a.mouse.move(rect.x+190,rect.y+135,{steps:9});await a.mouse.up();
  await b.waitForFunction(()=>document.querySelector('#paint').getContext('2d').getImageData(218,170,15,20).data.some(x=>x<200));
  await shot(a,'draw'); await checkSize(b);
  for (let i=0;i<2;i++) {
    const artist=pages[i], guesser=pages[1-i];
    await view(artist,'#word');await view(guesser,'#guess input');
    const word=await artist.textContent('#word');
    await guesser.fill('#guess input',word);await guesser.click('#guess button');await view(guesser,'.guess-log:has-text("猜对了")');
  }
  await view(a,'.party h3:has-text("最高分")');await tap(a,'hide');await tap(b,'hide');
  console.log('PASS drawing sync, correct guesses, role rotation, score and end');
  for (const p of pages) await openGroup(p);
  await a.click('#play-btn');await tap(a,'cards');await view(a,'.players');
  for (const p of [b,c]){await p.click('#play-btn');await tap(p,'join');await view(p,'.exit-row');}
  await tap(a,'start');await tap(a,'bid3');await view(a,'.hand');await a.waitForFunction(()=>document.querySelectorAll('[data-card]').length===20);
  await shot(a,'cards'); await checkSize(c);await shot(c,'smallcards');
  await a.locator('[data-card]').last().click();await tap(a,'play');
  await view(a,'.felt:has-text("等待")');
  await a.locator('[data-card]').last().click();await tap(b,'pass');await tap(c,'pass');
  await view(a,'.felt:has-text("重新领出")');
  assert.equal(await a.locator('[data-card][aria-pressed=true]').count(),1);await tap(a,'reset');
  await b.reload();await view(b,'.conv');await openGroup(b);await b.click('#play-btn');await view(b,'.hand');assert.equal(await b.locator('[data-card]').count(),17);
  for(let i=0;i<19;i++) {
    await view(a,'.felt:has-text("轮到你出牌")');
    await a.locator('[data-card]').last().click();await tap(a,'play');
    if(i<18){await tap(b,'pass');await tap(c,'pass');}
  }
  await Promise.all(pages.map(p=>view(p,'.party h3:has-text("地主获胜")')));
  console.log('PASS three-player landlord bidding, card selection, passes, refresh and win');
  await tap(a,'hide');await a.click('#menu-btn');await a.click('[data-tab=friends]');
  await a.locator('.conv').filter({hasText:'南风'}).click();
  let releaseUpload, started;
  const hold = new Promise(r=>releaseUpload=r), uploading = new Promise(r=>started=r);
  await a.route('**/api/media?name=*',async route=>{ started();await hold;await route.continue(); });
  await a.setInputFiles('#file-input',out+'/login.png');await uploading;
  await a.click('#menu-btn');await a.locator('.conv').filter({hasText:'小麦'}).click();
  const sent=a.waitForResponse(r=>r.url().endsWith('/rpc') && r.request().postDataJSON().type==='CHAT_SEND');
  releaseUpload();const response=await sent;assert.equal(response.request().postDataJSON().data.toUserId,ids[1]);
  assert.equal((await response.json()).code,0);assert.equal(await a.locator('.photo').count(),0);
  await a.setViewportSize({width:1280,height:740});await checkSize(a);await view(a,'.sidebar');await view(a,'.composer');
  await a.setViewportSize({width:390,height:812});
  await a.route('**/api/events?*',route=>route.abort());
  await a.reload(); await view(a,'.conv');await a.locator('.conv').filter({hasText:'小麦'}).click();
  await view(a,'.bubble:has-text("周末去看展吗")');
  for(let i=0;i<24;i++) await rpc(2,'CHAT_SEND',{toUserId:ids[0],content:'批量消息-'+i});
  await view(a,'.bubble:has-text("批量消息-23")');
  assert.equal(await a.locator('.bubble:has-text("批量消息-")').count(),24);
  console.log('PASS delayed image recipient, desktop view, SSE fallback and 24-message pagination');
  assert.deepEqual(errors,[]);
 } catch(e){ for(const [i,p] of pages.entries()){await shot(p,'error'+i);console.log(i,(await p.locator('body').innerText()).slice(-400));} throw e; }
 finally {await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
