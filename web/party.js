'use strict';
/* 每次打开只绑定一个会话。收起后保留座位，重新进入会从服务端恢复。 */
window.createParty = function ({state, api, toast, inviteGame, openSheet, closeSheet, escapeHtml: esc}) {

  const panel = document.createElement('section');
  panel.className = 'party';
  panel.hidden = true;
  panel.setAttribute('role', 'dialog');
  panel.setAttribute('aria-label', '游戏中心');
  panel.innerHTML = `<div class="table-panel"><div class="table-head"><strong>游戏中心</strong>
    <span class="clock"></span><button data-do="hide">收起</button></div><div class="table-body"></div></div>`;
  document.querySelector('#app').append(panel);
  const $ = selector => panel.querySelector(selector);
  const body = $('.table-body');
  const palettes = ['#202932','#dc4147','#f49622','#078754','#2866db','#9b4bcc','#ffffff'];
  const titles = {draw:'你画我猜',cards:'斗地主',gomoku:'五子棋'};
  let session, timer, queued = Promise.resolve();
  const button = (action, label, disabled = false, primary = false) =>
    `<button data-do="${action}" ${disabled ? 'disabled' : ''} class="${primary ? 'primary' : 'ghost'}">${label}</button>`;
  function hide() {
    clearInterval(timer);
    panel.hidden = true;
    session = null;
    body.replaceChildren();
  }
  function open() {
    const item = state.current;
    if (!item) {
      const sheet = document.querySelector('#sheet-panel');
      sheet.innerHTML = `<h2>游戏中心</h2><p>先打开会话，再点右上角的游戏手柄发起或加入。</p>
        <div class="choices">${tile('gomoku','好友单聊 · 2 人')}${tile('draw','好友或群聊 · 2–6 人')}${tile('cards','群聊 · 3 人')}</div>
        <div class="row"><button class="primary">选择会话</button></div>`;
      sheet.querySelector('button').onclick = closeSheet;
      openSheet();
      return;
    }
    hide();
    session = {item, target:item.kind === 'group' ? {groupId:item.id} : {peerId:item.id},
      data:{}, selected:new Set(), ink:0, busy:0, until:0};
    panel.hidden = false;
    document.querySelector('#play-btn').classList.remove('waiting');
    $('.table-head strong').textContent = item.name;
    $('.clock').textContent = '';
    body.textContent = '正在读取牌桌和画室…';
    request('state');
    timer = setInterval(() => {
      if (!session || document.hidden) return;
      const d = session.data;
      $('.clock').textContent = d.room && d.phase !== 'end' ? Math.max(0, Math.ceil((session.until - Date.now()) / 1000)) + ' 秒' : '';
      if (d.phase !== 'end') sync();
    }, 1000);
  }
  function sync() {
    if (!session || session.busy || session.pending) return;
    request('state');
  }
  function notify(event) {
    const group = !!event.groupId;
    const id = event.groupId || event.peerId;
    if (session && (group ? session.target.groupId : session.target.peerId) === id) {
      if (session.busy) session.dirty = true; else sync();
    }
    else if (event.created) {
      const item = (group ? state.groups : state.friends).find(i => i.id === id);
      toast(`${item?.name || item?.nickname || '好友'} 发起了${titles[event.kind]}，点会话里的手柄加入`);
      document.querySelector('#play-btn').classList.add('waiting');
    }
  }
  async function request(action, extra = {}, s = session) {
    if (!s || session !== s) return;
    const prev = s.data;
    s.busy++;
    try {
      const data = await api('PARTY', {...s.target, action, room:prev.room, version:prev.version, round:prev.round, ...extra});
      if (s !== session || data.unchanged) return;
      if (action === 'state' && prev !== s.data) return;
      if (data.room && data.room === s.data.room && data.version <= s.data.version) return;
      if (!data.room && s.rendered && !prev.room) return;
      if (action === 'leave') { hide(); return; }
      s.until = Date.now() + (data.remaining || 0);
      $('.clock').textContent = data.room && data.phase !== 'end' ? Math.ceil(data.remaining/1000)+' 秒' : '';
      s.data = data;
      s.rendered = true;
      if (data.phase === 'draw' && prev.phase === 'draw' && data.room === prev.room && data.round === prev.round && $('#paint')) {
        $('.guess-log').textContent = data.notice || '还没有人猜词';
        if (!data.word || (!s.line && !s.pending)) repaint(data);
        return;
      }
      s.line = null;
      if (data.phase === 'cards' && prev.room === data.room) {
        s.selected = new Set([...s.selected].filter(n => data.hand?.includes(n)));
      } else s.selected.clear();
      render(s);
    } catch (error) {
      if (session !== s) return;
      if (!s.rendered) {
        body.innerHTML = `<p>${esc(error.message)}</p>${button('hide','返回会话')}`;
        if (s.item.kind === 'friend') body.innerHTML += button('gomoku','邀请下五子棋');
      } else if (action !== 'state' || s.error !== error.message) toast(error.message);
      s.error = error.message;
      if (action === 'stroke' && $('#paint')) repaint(s.data);
    } finally {
      s.busy--;
      if (!s.busy && s.dirty && s === session) { s.dirty = false; sync(); }
    }
  }
  function tile(kind, subtitle, active = false, disabled = false) {
    const symbol = {draw:'✎',cards:'♠',gomoku:'⚫'}[kind];
    const tag = active ? 'button' : 'div';
    return `<${tag} class="choice tile-${kind}" data-do="${kind}" ${disabled ? 'disabled' : ''}>
      <i aria-hidden="true">${symbol}</i><span><b>${titles[kind]}</b><small>${subtitle}</small></span>${active && !disabled ? '›' : ''}</${tag}>`;
  }
  function menu(s) {
    const group = !!s.target.groupId;
    return `<div class="choices">${tile('gomoku',group ? '请在好友单聊中邀请' : '2 人 · 邀请好友对弈',true,group)}
      ${tile('draw','2–6 人 · 轮流画画，限时猜词',true)}
      ${tile('cards',group ? '3 人 · 叫分抢地主' : '请在群聊中组局',true,!group)}</div>`;
  }
  function players(d) {
    return '<div class="players">' + d.names.map((name,i) => {
      let status = i === 0 ? '房主' : '已入座';
      if (d.scores) status = `${d.scores[i]} 分`;
      if (d.counts) status = `${d.landlord < 0 ? '待定' : d.landlord === i ? '地主' : '农民'} · ${d.counts[i]} 张`;
      return `<div class="${[d.turn,d.round].includes(i) ? 'turn' : ''}"><b>${i+1} ${esc(name)}${i===d.seat?'（我）':''}</b><small>${status}</small></div>`;
    }).join('') + '</div>';
  }
  function render(s) {
    const d = s.data;
    $('.table-head strong').textContent = d.room ? titles[d.kind] + ' · ' + s.item.name : '游戏中心 · ' + s.item.name;
    if (!d.room) { body.innerHTML = menu(s); return; }
    const end = d.phase === 'end';
    const draw = d.kind === 'draw';
    const capacity = draw ? 6 : 3;
    const min = draw ? 2 : 3;
    let html = players(d);
    if (end) {
      html += `<h3>${esc(d.notice)}</h3>${menu(s)}`;
    } else if (d.phase === 'wait') {
      html += `<h3>已入座 ${d.names.length} / ${capacity}</h3><p>让朋友打开同一个会话，点游戏手柄加入。</p>
        <p>${draw ? '每人画一轮，每轮 90 秒。先猜中得 2 分，画手得 1 分。' : '每人 17 张牌。最高叫分者拿 3 张底牌，先出完的一方获胜。'}</p>`;
      if (d.seat < 0) html += button('join','加入游戏',d.names.length >= capacity,true);
      else if (d.seat === 0) html += button('start',d.names.length < min ? `还差 ${min-d.names.length} 人` : '开始游戏',d.names.length < min,true);
      else html += '<p>已入座，等待房主开始</p>';
    } else if (d.seat < 0) html += '<p>游戏进行中，请等待下一局。</p>';
    else html += draw ? drawing(d) : poker(d);
    if (!end && d.seat >= 0) html += `<div class="exit-row">${button('leave', d.phase === 'wait' && d.seat > 0 ? '离开座位' : '结束本局')}</div>`;
    body.innerHTML = html;
    if ($('#paint')) {
      repaint(d);
      if (d.word) bindPen(s);
      if ($('#guess')) $('#guess').onsubmit = e => {
        e.preventDefault();
        const input = $('#guess input');
        if (!input.value.trim()) return;
        request('guess',{guess:input.value});
        input.value = '';
      };
    }
  }
  function drawing(d) {
    let prompt = d.word ? `请画「<b id="word">${esc(d.word)}</b>」` : `${esc(d.names[d.round])} 在画 · ${d.length} 个字`;
    if (d.phase === 'reveal') prompt = '本轮结束';
    return `<h3>第 ${d.round+1} 轮 · ${prompt}</h3><canvas id="paint" width="720" height="480"></canvas>
      <p class="guess-log">${esc(d.notice || '还没有人猜词')}</p>` + (d.phase === 'reveal' ? '' : d.word ?
      `<div class="ink">${palettes.map((color,i) => `<button data-ink="${i}" aria-label="${['黑','红','橙','绿','蓝','紫','橡皮'][i]}" style="--ink:${color}" aria-pressed="${session.ink===i}">${i===6?'擦':''}</button>`).join('')}</div>
      <div class="row">${button('clear','清空')}${button('skip','跳过')}</div>` :
      '<form id="guess"><input placeholder="猜猜这是什么" maxlength="24" autocomplete="off" required><button class="primary">猜词</button></form>');
  }
  function trace(ctx, line) {
    ctx.lineCap = ctx.lineJoin = 'round';
    ctx.strokeStyle = palettes[line[0]];
    ctx.lineWidth = line[1];
    ctx.beginPath();
    ctx.moveTo(line[2],line[3]);
    if (line.length === 4) ctx.lineTo(line[2]+.1,line[3]);
    for (let i=4;i<line.length;i+=2) ctx.lineTo(line[i],line[i+1]);
    ctx.stroke();
  }
  function repaint(d) {
    const ctx = $('#paint').getContext('2d');
    ctx.fillStyle = '#fff';
    ctx.fillRect(0,0,720,480);
    d.strokes.forEach(line => trace(ctx,line));
  }
  function bindPen(s) {
    const canvas = $('#paint');
    const ctx = canvas.getContext('2d');
    const round = s.data.round;
    const point = e => {
      const r = canvas.getBoundingClientRect();
      const scale = (x, n) => Math.max(0,Math.min(n,Math.round(x*n)));
      return [scale((e.clientX-r.left)/r.width,720),scale((e.clientY-r.top)/r.height,480)];
    };
    function flush(continued) {
      const line = s.line;
      s.line = continued ? [...line.slice(0,2),...line.slice(-2)] : null;
      s.pending = (s.pending || 0) + 1;
      queued = queued.then(async () => {
        s.pending--;
        if (s.data.round === round && s.data.word) await request('stroke',{line,round},s);
      });
    }
    canvas.onpointerdown = e => {
      if (s.line || !e.isPrimary) return;
      canvas.setPointerCapture(e.pointerId);
      s.line = [s.ink,s.ink===6?28:6,...point(e)];
      trace(ctx,s.line);
    };
    canvas.onpointermove = e => {
      if (!s.line || !e.isPrimary) return;
      const xy = point(e);
      trace(ctx,[...s.line.slice(0,2),...s.line.slice(-2),...xy]);
      s.line.push(...xy);
      if (s.line.length >= 42) flush(true);
    };
    canvas.onlostpointercapture = canvas.onpointerup = canvas.onpointercancel = e => {
      if (s.line && e.isPrimary) flush(false);
    };
  }
  function card(n, selectable = false) {
    const rank = n >= 52 ? (n === 52 ? '小王' : '大王') : '3 4 5 6 7 8 9 10 J Q K A 2'.split(' ')[Math.floor(n/4)];
    const suit = n >= 52 ? '★' : ['♠','♥','♣','♦'][n%4];
    const tag = selectable ? 'button' : 'span';
    return `<${tag} class="playing-card ${n%2?'red':''} ${n>=52?'joker':''}" ${selectable ? `data-card="${n}" aria-pressed="${session.selected.has(n)}"` : ''}>${rank}<small>${suit}</small></${tag}>`;
  }
  function poker(d) {
    const mine = d.turn === d.seat;
    const bid = d.landlord < 0;
    const hand = [...d.hand].sort((a,b) => b-a);
    const controls = bid ? [0,1,2,3].map(n => button('bid'+n,n ? n+' 分' : '不叫',!mine || (n && n <= d.score),n===3)).join('') :
      button('pass','不要',!mine || !d.table.length) + button('reset','重选') + button('play','出牌',!mine,true);
    return `<div class="felt"><div>底牌　${d.kitty ? d.kitty.map(n=>card(n)).join('') : '◆　◆　◆'}　${d.score} 分</div>
      <p>${esc(d.log)}</p><div class="trick">${d.table.map(n=>card(n)).join('')}</div>
      <strong>${mine ? '轮到你' : '等待 ' + esc(d.names[d.turn])}${bid?'叫分':'出牌'}</strong></div>
      <div class="row">${controls}</div><div class="hand">${hand.map(n=>card(n,true)).join('')}</div>`;
  }
  panel.addEventListener('click', event => {
    const el = event.target.closest('button');
    if (!el || el.disabled || !session) return;
    const s = session;
    if (el.dataset.card !== undefined) {
      const n = Number(el.dataset.card);
      if (s.selected.has(n)) s.selected.delete(n); else s.selected.add(n);
      el.setAttribute('aria-pressed', s.selected.has(n));
      return;
    }
    if (el.dataset.ink !== undefined) {
      s.ink = Number(el.dataset.ink);
      panel.querySelectorAll('[data-ink]').forEach(b=>b.setAttribute('aria-pressed',b===el));
      return;
    }
    const action = el.dataset.do;
    if (!action) return;
    if (action === 'hide') return hide();
    if (action === 'gomoku') { hide(); if (state.current === s.item) inviteGame(); return; }
    if (action === 'draw' || action === 'cards') return request('create',{kind:action});
    if (action === 'leave' && !confirm('确定退出？房主退出或开局后离开会结束本局。')) return;
    if (action === 'reset') {
      s.selected.clear();
      panel.querySelectorAll('[data-card]').forEach(b=>b.setAttribute('aria-pressed',false));
    } else if (action === 'play') request('play',{cards:[...s.selected].sort((a,b)=>b-a)});
    else if (action.startsWith('bid')) request('bid',{score:Number(action.slice(-1))});
    else if (action === 'clear') queued = queued.then(()=>request('clear',{round:s.data.round},s));
    else request(action);
  });
  return {open, notify, hide};
};

