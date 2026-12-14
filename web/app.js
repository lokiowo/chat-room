/* 实时聊天室网页端：登录、会话、消息、SSE、图片/手绘/表情上传。 */
(() => {
  'use strict';

  const $ = (selector) => document.querySelector(selector);

  const STICKERS = [
    '😀', '😄', '😅', '😂', '😉', '😍', '😘', '😜',
    '🤔', '😎', '😭', '😡', '👍', '👏', '🎉', '❤️',
    '🔥', '🌙'
  ];
  const COLORS = ['#111111', '#e53935', '#fb8c00', '#43a047', '#1e88e5', '#8e24aa'];

  const state = {
    token: localStorage.getItem('chat.token') || '',
    userId: Number(localStorage.getItem('chat.uid') || 0),
    nickname: localStorage.getItem('chat.nick') || '',
    tab: 'friends',
    friends: [],
    requests: [],
    drafts: new Map(),
    groups: [],
    current: null,
    firstId: 0,
    noMore: false,
    loading: false,
    es: null,
    unread: new Set(),
    convMeta: {},
    lastId: 0,
    sseReady: false,
    historyReady: false,
    pollTimer: null,
    game: null,
    pendingGame: 0,
    gameTimer: null,
    gameSyncing: false,
    invitePrompting: false
  };

  const draw = {
    canvas: null,
    ctx: null,
    drawing: false,
    color: COLORS[0],
    width: 3,
    eraser: false,
    last: null,
    stack: []
  };

  /* ---------- 基础工具 ---------- */

  function escapeHtml(text) {
    return String(text)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  /** 无头像时按名字生成稳定的彩色圆底。 */
  function fallbackColor(text) {
    let hash = 0;
    for (const ch of String(text || '?')) {
      hash = (hash * 31 + ch.codePointAt(0)) % 360;
    }
    return 'hsl(' + hash + ', 42%, 46%)';
  }

  function firstChar(text) {
    return Array.from(String(text || '?'))[0] || '?';
  }

  function toast(message) {
    let tip = $('#toast');
    if (!tip) {
      tip = document.createElement('div');
      tip.id = 'toast';
      tip.className = 'toast';
      document.body.appendChild(tip);
    }
    tip.textContent = message;
    tip.hidden = false;
    clearTimeout(toast.timer);
    toast.timer = setTimeout(() => { tip.hidden = true; }, 2600);
  }

  function mediaUrl(path) {
    return '/api/media?path=' + encodeURIComponent(path)
      + '&token=' + encodeURIComponent(state.token);
  }

  function setSubtitle(text) {
    $('#conv-sub').textContent = text || '';
  }

  function fitHeight() {
    const view = window.visualViewport;
    if (view && view.scale !== 1) return;
    const stick = nearBottom();
    const height = view ? view.height : window.innerHeight;
    document.documentElement.style.setProperty('--app-top', (view?.offsetTop || 0) + 'px');
    if (stick && state.current) scrollBottom();
    document.documentElement.style.setProperty('--app-height', Math.round(height) + 'px');
  }

  async function postJson(url, payload, withToken) {
    const headers = { 'Content-Type': 'application/json' };
    if (withToken) {
      headers.Authorization = 'Bearer ' + state.token;
    }
    const response = await fetch(url, { method: 'POST', headers, body: JSON.stringify(payload) });
    return response.json();
  }

  async function api(type, data) {
    const envelope = await postJson('/api/rpc', { type, data: data || {} }, true);
    if (envelope.code === 1004 && state.token && !$('#app').hidden) {
      clearSession();
      location.reload();
    }
    if (envelope.code !== 0) {
      throw new Error(envelope.msg || ('错误 ' + envelope.code));
    }
    return envelope.data;
  }

  async function upload(blob, name, mime) {
    const response = await fetch(
      '/api/media?name=' + encodeURIComponent(name) + '&mime=' + encodeURIComponent(mime),
      {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + state.token },
        body: blob
      });
    const envelope = await response.json();
    if (envelope.code !== 0) {
      throw new Error(envelope.msg || '上传失败');
    }
    return envelope.data.path;
  }

  /* ---------- 登录 ---------- */

  function bindLogin() {
    $('#register-btn').addEventListener('click', () => {
      const row = $('#nickname-row');
      $('#login-status').textContent = '';
      if (row.hidden) {
        row.hidden = false;
        $('#nickname').focus();
        $('#register-btn').textContent = '返回登录';
        $('#login-submit').textContent = '提交注册';
        $('#password').autocomplete = 'new-password';
        return;
      }
      resetRegistration();
    });
    $('#login-form').addEventListener('submit', (event) => {
      event.preventDefault();
      submitAuth($('#nickname-row').hidden ? '/api/login' : '/api/register');
    });
  }

  function resetRegistration() {
    $('#nickname-row').hidden = true;
    $('#register-btn').textContent = '注册';
    $('#login-submit').textContent = '登录';
    $('#password').autocomplete = 'current-password';
  }

  async function submitAuth(path) {
    const username = $('#username').value.trim();
    const password = $('#password').value;
    const nickname = $('#nickname').value.trim();
    const status = $('#login-status');
    if (!username || !password) {
      status.textContent = '用户名和密码不能为空';
      return;
    }
    try {
      const envelope = await postJson(path, { username, password, nickname }, false);
      if (envelope.code !== 0) {
        status.textContent = envelope.msg;
        return;
      }
      if (path === '/api/register') {
        status.textContent = '注册成功，请登录';
        resetRegistration();
        return;
      }
      $('#password').value = '';
      saveSession(envelope.data);
      showApp();
    } catch (error) {
      status.textContent = '连接失败：' + error.message;
    }
  }

  function saveSession(data) {
    state.token = data.token;
    state.userId = data.userId;
    state.nickname = data.nickname;
    localStorage.setItem('chat.token', state.token);
    localStorage.setItem('chat.uid', String(state.userId));
    localStorage.setItem('chat.nick', state.nickname);
  }

  function clearSession() {
    state.token = '';
    state.userId = 0;
    state.nickname = '';
    localStorage.removeItem('chat.token');
    localStorage.removeItem('chat.uid');
    localStorage.removeItem('chat.nick');
    stopPolling();
    stopGamePoll();
    if (state.es) {
      state.es.close();
      state.es = null;
    }
  }

  let party;
  function showApp() {
    party = window.createParty?.({state, api, toast, inviteGame, openSheet, closeSheet, escapeHtml});
    $('#play-btn').onclick = () => {
      if (party) party.open();
      else if (state.current?.kind === 'friend') inviteGame();
      else toast('请重启新版服务端以开启游戏中心');
    };
    $('#login').hidden = true;
    $('#app').hidden = false;
    $('#conv-title').textContent = '实时聊天室';
    $('#app').classList.remove('chatting');
    setSubtitle(state.nickname + ' · 已登录');
    connectEvents();
    pollPendingGames();
    refreshFriends();
    refreshGroups();
    refreshConversations();
  }

  /* ---------- SSE ---------- */

  function connectEvents() {
    if (state.es) {
      state.es.close();
    }
    state.sseReady = false;
    stopPolling();
    const es = new EventSource('/api/events?token=' + encodeURIComponent(state.token));
    state.es = es;
    es.onerror = () => {
      if (es !== state.es) return;
      state.sseReady = false;
      startPolling();
    };
    es.onmessage = (event) => {
      if (es !== state.es) return;
      state.sseReady = true;
      stopPolling();
      let envelope;
      try {
        envelope = JSON.parse(event.data);
      } catch (error) {
        return;
      }
      if (envelope.type === 'EVENT' && envelope.data) {
        onEvent(envelope.data);
      }
    };
    // 公网隧道可能缓冲 SSE，6 秒内没收到任何事件就切到轮询
    setTimeout(() => {
      if (state.es === es && !state.sseReady) {
        es.close();
        state.es = null;
        startPolling();
      }
    }, 6000);
  }

  function startPolling() {
    if (state.pollTimer) {
      return;
    }
    if (!state.current) setSubtitle(state.nickname + ' · 轮询模式');
    pollOnce();
    state.pollTimer = setInterval(pollOnce, 4000);
  }

  function stopPolling() {
    if (state.pollTimer) {
      clearInterval(state.pollTimer);
      state.pollTimer = null;
    }
  }

  // 断线期间可能积压超过一页。先补齐到上次游标，再按顺序合并推送。
  async function pollOnce() {
    if (state.polling || !state.token) return;
    state.polling = true;
    refreshConversations();
    refreshFriends();
    refreshGroups();
    pollPendingGames();
    const item = state.current;
    const cursor = state.lastId;
    try {
      if (!item || !state.historyReady) return;
      let before = 0;
      const pages = [];
      while (true) {
        const page = await api('CHAT_HISTORY', convArgs(before));
        if (item !== state.current) return;
        const messages = page.messages || [];
        pages.push(messages);
        if (!page.hasMore || !messages.length || messages[0].id <= cursor) break;
        before = messages[0].id;
      }
      for (const message of pages.reverse().flat()) {
        if (message.id > cursor) renderMessage(message);
        else if (message.recalled) markRecalledOnPage(message.id);
      }
      const last = pages.at(-1)?.at(-1);
      if (last && last.id > cursor) markRead(last);
    } catch {
      // 网络恢复后再拉取，失败时保留原游标。
    } finally {
      state.polling = false;
    }
  }

  function onEvent(data) {
    const name = data.event;
    if (name === 'READY') {
      if (!state.current) setSubtitle(state.nickname + ' · 在线');
      if (state.wasReady || state.historyReady) pollOnce();
      state.wasReady = true;
      return;
    }
    if (name === 'PARTY_UPDATE') { party?.notify(data); return; }
    if (name === 'KICKED') {
      if (state.es) {
        state.es.close();
        state.es = null;
      }
      clearSession();
      alert(data.reason || '账号已在其他设备登录');
      location.reload();
      return;
    }
    if (name === 'CHAT_NEW') {
      const message = data.message;
      if (inCurrent(message)) {
        renderMessage(message);
        if (message.convKey) {
          markRead(message);
        }
        if (nearBottom()) {
          scrollBottom();
        } else {
          $('#new-tip').hidden = false;
        }
      } else {
        markUnread(message);
      }
      refreshConversations();
      return;
    }
    if (name === 'PRESENCE') {
      const friend = state.friends.find((item) => item.id === data.userId);
      if (friend) {
        friend.online = data.online;
        renderList();
        if (state.current && state.current.kind === 'friend' && state.current.id === friend.id) {
          setSubtitle(friend.online ? '在线' : '离线');
        }
      }
      return;
    }
    if (name === 'FRIEND_REQUEST') {
      refreshFriends();
      const user = data.user;
      if (confirm(user.nickname + ' 请求加你为好友，同意吗？')) {
        api('FRIEND_HANDLE', { fromUserId: user.id, accept: true })
          .then(() => refreshFriends())
          .catch((error) => toast(error.message));
      }
      return;
    }
    if (name === 'FRIEND_ACCEPT') {
      refreshFriends();
      toast('好友关系已建立');
      return;
    }
    if (name === 'GROUP_INVITE') {
      refreshGroups();
      toast('你被邀请加入群聊');
      return;
    }
    if (name === 'ANON_STATE') {
      const group = state.groups.find((item) => item.id === data.groupId);
      if (group) {
        group.anonymousEnabled = data.enabled;
        renderList();
      }
      if (state.current && state.current.kind === 'group' && state.current.id === data.groupId) {
        state.current.anon = data.enabled;
        setSubtitle(data.enabled ? '匿名中' : '实名');
      }
      return;
    }
    if (name === 'MESSAGE_RECALL') {
      markRecalledOnPage(data.messageId);
      refreshConversations();
      return;
    }
    if (name === 'FRIEND_REMOVE') {
      if (state.current && state.current.kind === 'friend' && state.current.id === data.userId) {
        closeCurrent();
      }
      toast('对方已将你删除好友');
      refreshFriends();
      return;
    }
    if (name === 'GROUP_DISMISS') {
      if (state.current && state.current.kind === 'group' && state.current.id === data.groupId) {
        closeCurrent();
      }
      toast('群已解散');
      refreshGroups();
      return;
    }
    if (name === 'GROUP_MEMBER_QUIT' || name === 'GROUP_MEMBER_JOIN') {
      refreshGroups();
      return;
    }
    if (name === 'GAME_INVITE') {
      handleGameInvite(data);
      return;
    }
    if (name === 'GAME_START') {
      openGameBoard(data);
      return;
    }
    if (name === 'GAME_MOVE') {
      onGameEventMove(data);
      return;
    }
    if (name === 'GAME_END') {
      onGameEnd(data);
      return;
    }
    if (name === 'GAME_DECLINE') {
      if (state.pendingGame === data.gameId) {
        state.pendingGame = 0;
        stopGamePoll();
      }
      toast('对方拒绝或邀请已超时');
    }
  }

  function saveDraft() {
    if (state.current) state.drafts.set(unreadKey(state.current), $('#text').value);
  }

  function closeCurrent() {
    saveDraft();
    party?.hide();
    closeSheet();
    state.current = null;
    state.historyReady = false;
    $('#conv-title').textContent = '实时聊天室';
    $('#app').classList.remove('chatting');
    setSubtitle(state.nickname + (state.sseReady ? ' · 在线' : ' · 轮询模式'));
    $('#messages').innerHTML = '';
    $('#new-tip').hidden = true;
    renderList();
    $('#group-btn').hidden = true;
  }

  function markRecalledOnPage(messageId) {
    const bubble = document.querySelector('[data-message-id="' + messageId + '"]');
    if (!bubble) {
      return;
    }
    const line = document.createElement('div');
    line.className = 'msg system';
    line.dataset.messageId = messageId;
    line.textContent = '已撤回一条消息';
    bubble.replaceWith(line);
  }

  function inCurrent(message) {
    if (!state.current) {
      return false;
    }
    if (message.groupId) {
      return state.current.kind === 'group' && state.current.id === message.groupId;
    }
    return state.current.kind === 'friend' && message.senderId === state.current.id;
  }

  function markRead(message) {
    const item = state.current;
    api('CHAT_READ', { convKey: message.convKey, lastMessageId: message.id })
      .then(() => {
        if (item && state.current === item) {
          const meta = state.convMeta[state.current.kind + ':' + state.current.id];
          if (meta) {
            meta.unread = 0;
            renderList();
          }
        }
      })
      .catch(() => {});
  }

  function markUnread(message) {
    const key = message.groupId ? 'g:' + message.groupId : 'u:' + message.senderId;
    state.unread.add(key);
    renderList();

  }

  function unreadKey(item) {
    return item.kind === 'group' ? 'g:' + item.id : 'u:' + item.id;
  }

  /* ---------- 会话列表 ---------- */

  function bindApp() {
    $('#menu-btn').addEventListener('click', closeCurrent);
    $('#filter').addEventListener('input', renderList);
    $('#logout-btn').onclick = () => { if (confirm('确定退出登录？')) logout(); };
    $('#profile-btn').addEventListener('click', openProfileSheet);
    $('#group-btn').addEventListener('click', openConvSheet);
    $('#plus-btn').addEventListener('click', openPlusSheet);
    $('#send-btn').addEventListener('click', sendText);
    $('#game-resign').addEventListener('click', resignGame);
    $('#game-close').addEventListener('click', closeGame);
    $('#game-canvas').addEventListener('click', onGameClick);
    $('#new-tip').addEventListener('click', () => {
      $('#new-tip').hidden = true;
      scrollBottom();
    });
    $('#text').addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && !event.shiftKey && !event.isComposing && event.keyCode !== 229) {
        event.preventDefault();
        sendText();
      }
    });
    $('#text').addEventListener('input', autoGrow);
    $('#messages').addEventListener('load', event => {
      const box = $('#messages');
      if (event.target.classList.contains('photo') && box.scrollHeight - box.scrollTop - box.clientHeight - event.target.height < 60 && $('#new-tip').hidden) scrollBottom();
    }, true);
    $('#messages').addEventListener('scroll', () => {
      if ($('#messages').scrollTop < 40) {
        loadOlder();
      }
    });
    $('#file-input').addEventListener('change', (event) => {
      const file = event.target.files && event.target.files[0];
      event.target.value = '';
      if (file) {
        sendImage(file);
      }
    });
    $('#viewer').addEventListener('click', () => { $('#viewer').hidden = true; });
    document.querySelectorAll('.tab').forEach((tab) => {
      tab.addEventListener('click', () => {
        state.tab = tab.dataset.tab;
        $('#filter').value = '';
        document.querySelectorAll('.tab').forEach((item) =>
          item.classList.toggle('active', item === tab));
        renderList();
      });
    });
    const theme = () => {
      const dark = document.documentElement.dataset.theme === 'night';
      $('#theme-btn').title = dark ? '切换到薄荷白' : '切换到松林夜';
      $('meta[name="theme-color"]').content = getComputedStyle(document.documentElement).getPropertyValue('--panel').trim();
    };
    $('#theme-btn').onclick = () => {
      const root = document.documentElement;
      root.dataset.theme = root.dataset.theme === 'night' ? 'mint' : 'night';
      localStorage.setItem('chat.theme', root.dataset.theme);
      theme();
      toast(root.dataset.theme === 'night' ? '松林夜' : '薄荷白');
    };
    theme();
    bindDoodle();
  }

  function renderList() {
    const actions = $('#side-actions');
    actions.innerHTML = '';
    const action = document.createElement('button');
    action.textContent = state.tab === 'friends' ? '加好友' : '建群';
    action.addEventListener('click', state.tab === 'friends' ? addFriend : createGroup);
    actions.appendChild(action);
    if (state.tab === 'friends' && state.requests.length) {
      const pending = document.createElement('button');
      pending.textContent = '新申请 · ' + state.requests.length;
      pending.onclick = showRequests;
      actions.appendChild(pending);
    }

    if (state.tab === 'groups' && state.current && state.current.kind === 'group') {
      const manage = document.createElement('button');
      manage.textContent = '群操作';
      manage.addEventListener('click', openGroupSheet);
      actions.appendChild(manage);
    }

    const list = $('#conv-list');
    list.innerHTML = '';
    let items = state.tab === 'friends'
      ? state.friends.map((friend) => ({
        kind: 'friend', id: friend.id, name: friend.nickname, online: friend.online,
        avatarPath: friend.avatarPath
      }))
      : state.groups.map((group) => ({
        kind: 'group', id: group.id, name: group.name, anon: group.anonymousEnabled,
        ownerId: group.ownerId
      }));

    const filter = $('#filter').value.trim().toLowerCase();
    const metaFor = item => state.convMeta[item.kind + ':' + item.id];
    items = items.filter(item => item.name.toLowerCase().includes(filter))
      .sort((a, b) => (metaFor(b)?.lastMessage?.id || 0) - (metaFor(a)?.lastMessage?.id || 0));
    if (!items.length) {
      list.innerHTML = '<li class="empty">' + (filter ? '没有匹配的会话' : state.tab === 'friends'
        ? '还没有好友，点上方「加好友」开始聊天' : '还没有群聊，点上方「建群」邀请好友') + '</li>';
      return;
    }
    for (const item of items) {
      const row = document.createElement('li');
      const active = state.current
        && state.current.kind === item.kind && state.current.id === item.id;
      row.className = 'conv' + (active ? ' active' : '');
      const meta = state.convMeta[item.kind + ':' + item.id];
      const unread = meta && meta.unread
        ? meta.unread
        : (state.unread.has(unreadKey(item)) ? 1 : 0);
      const preview = previewOf(meta?.lastMessage) || (item.kind === 'group' ? '群聊' : item.online ? '在线' : '离线');
      row.tabIndex = 0;
      row.onkeydown = e => { if (e.key === 'Enter') row.click(); };
      const avatarHtml = item.avatarPath
        ? '<img class="avatar" src="' + mediaUrl(item.avatarPath) + '" alt="">'
        : '<span class="avatar avatar-fallback" style="background:'
          + fallbackColor(item.name) + '">' + escapeHtml(firstChar(item.name)) + '</span>';
      row.innerHTML = '<span class="avatar-wrap">' + avatarHtml
        + (item.kind === 'friend'
          ? '<span class="dot' + (item.online ? ' on' : '') + '"></span>' : '')
        + '</span>'
        + '<span class="conv-main"><span class="name">' + escapeHtml(item.name) + '</span>'
        + (preview ? '<span class="preview">' + escapeHtml(preview) + '</span>' : '')
        + '</span>'
        + (meta?.lastMessage ? '<time>' + timeText(meta.lastMessage.createdAt) + '</time>' : '')
        + (item.anon ? '<span class="badge">匿名</span>' : '')
        + (unread > 0 ? '<span class="unread">' + (unread > 99 ? '99+' : unread) + '</span>' : '');
      row.addEventListener('click', () => openConv(item));
      if (item.kind === 'friend') {
        row.addEventListener('contextmenu', (event) => {
          event.preventDefault();
          if (confirm('删除好友「' + item.name + '」？')) {
            deleteFriend(item);
          }
        });
        bindLongPress(row, () => {
          if (confirm('删除好友「' + item.name + '」？')) {
            deleteFriend(item);
          }
        });
      }
      list.appendChild(row);
    }
  }

  function bindLongPress(element, handler) {
    let timer = null;
    element.addEventListener('touchstart', () => {
      timer = setTimeout(handler, 650);
    }, { passive: true });
    const clear = () => {
      if (timer) {
        clearTimeout(timer);
        timer = null;
      }
    };
    element.addEventListener('touchend', clear);
    element.addEventListener('touchmove', clear);
    element.addEventListener('touchcancel', clear);
  }

  async function deleteFriend(item) {
    try {
      await api('FRIEND_DELETE', { friendId: item.id });
      if (state.current && state.current.kind === 'friend' && state.current.id === item.id) {
        closeCurrent();
      }
      await refreshFriends();
      toast('已删除好友');
    } catch (error) {
      toast(error.message);
    }
  }

  let latestFriends = 0;
  async function refreshFriends() {
    const index = ++latestFriends;
    try {
      const data = await api('FRIEND_LIST');
      if (index !== latestFriends) return;
      state.friends = data.friends || [];
      state.requests = data.requests || [];
      if (state.current?.kind === 'friend') {
        const friend = state.friends.find(f => f.id === state.current.id);
        if (friend) {
          state.current.name = friend.nickname;
          $('#conv-title').textContent = friend.nickname;
          setSubtitle(friend.online ? '在线' : '离线');
        } else closeCurrent();
      }
      renderList();
    } catch (error) {
      toast(error.message);
    }
  }

  let latestGroups = 0;
  async function refreshGroups() {
    const index = ++latestGroups;
    try {
      const data = await api('GROUP_LIST');
      if (index !== latestGroups) return;
      state.groups = data.groups || [];
      if (state.current?.kind === 'group') {
        const group = state.groups.find(g => g.id === state.current.id);
        if (group) {
          state.current.ownerId = group.ownerId;
          state.current.anon = group.anonymousEnabled;
          setSubtitle(state.current.anon ? '匿名中' : '实名');
        } else closeCurrent();
      }
      renderList();
    } catch (error) {
      toast(error.message);
    }
  }

  let latestConversations = 0;
  async function refreshConversations() {
    const index = ++latestConversations;
    try {
      const data = await api('CONV_LIST');
      if (index !== latestConversations) return;
      state.convMeta = {};
      for (const item of data.conversations || []) {
        state.convMeta[item.kind + ':' + item.id] = item;
      }
      renderList();
    } catch (error) {
      // 会话摘要失败不影响聊天
    }
  }

  function previewOf(last) {
    if (!last) {
      return '';
    }
    if (last.recalled) {
      return '已撤回一条消息';
    }
    switch (last.kind) {
      case 'image':
      case 'doodle':
        return '[图片]';
      case 'sticker':
        return last.content || '[表情]';
      case 'voice':
        return '[语音]';
      default:
        return last.content || '';
    }
  }

  async function openConv(item) {
    saveDraft();
    state.current = item;
    $('#app').classList.add('chatting');
    $('#text').value = state.drafts.get(unreadKey(item)) || '';
    autoGrow();
    state.lastId = 0;
    state.firstId = 0;
    state.noMore = false;
    state.historyReady = false;
    state.unread.delete(unreadKey(item));
    $('#conv-title').textContent = item.name;
    setSubtitle(item.kind === 'group'
      ? (item.anon ? '匿名中' : '实名')
      : (item.online ? '在线' : '离线'));
    $('#group-btn').hidden = item.kind !== 'group' && item.kind !== 'friend';
    $('#messages').innerHTML = '';
    $('#new-tip').hidden = true;

    renderList();

    try {
      const data = await api('CHAT_HISTORY', convArgs(0));
      if (state.current !== item) {
        return;
      }
      for (const message of data.messages || []) {
        renderMessage(message);
      }
      state.noMore = (data.messages || []).length < 20;
      scrollBottom();

      state.historyReady = true;
      if (data.messages && data.messages.length) {
        markRead(data.messages[data.messages.length - 1]);
      }
      refreshConversations();
    } catch (error) {
      if (state.current === item) {
        toast('加载历史失败：' + error.message);
        setTimeout(() => { if (state.current === item && !state.historyReady) openConv(item); }, 5000);
      }
    }
  }

  function convArgs(beforeId) {
    return state.current.kind === 'group'
      ? { groupId: state.current.id, beforeId }
      : { peerId: state.current.id, beforeId };
  }

  async function loadOlder() {
    if (!state.current || !state.historyReady || !state.firstId || state.loading || state.noMore) {
      return;
    }
    const item = state.current;
    state.loading = true;
    const box = $('#messages');
    try {
      const data = await api('CHAT_HISTORY', convArgs(state.firstId));
      if (state.current !== item) return;
      const previousHeight = box.scrollHeight;
      const fragment = document.createDocumentFragment();
      for (const message of data.messages || []) {
        fragment.appendChild(buildMessage(message));
      }
      box.insertBefore(fragment, box.firstChild);
      if (data.messages && data.messages.length) {
        state.firstId = data.messages[0].id;
      }
      state.noMore = (data.messages || []).length < 20;
      box.scrollTop += box.scrollHeight - previousHeight;
    } catch (error) {
      toast(error.message);
    } finally {
      state.loading = false;
    }
  }

  /* ---------- 消息渲染 ---------- */

  function buildMessage(message, forceMine) {
    const kind = message.kind || 'text';
    if (kind === 'system' || message.recalled) {
      const line = document.createElement('div');
      line.className = 'msg system';
      if (message.id) line.dataset.messageId = message.id;
      line.textContent = message.recalled ? '已撤回一条消息' : (message.content || '');
      return line;
    }

    const mine = forceMine !== undefined
      ? forceMine
      : (message.mine === true
        || (message.senderId !== undefined && message.senderId === state.userId));
    const row = document.createElement('div');
    row.className = 'msg' + (mine ? ' mine' : '');
    if (message.id) {
      row.dataset.messageId = message.id;
      row.addEventListener('contextmenu', (event) => {
        event.preventDefault();
        openMessageActions(message, mine);
      });
      bindLongPress(row, () => openMessageActions(message, mine));
    }

    const meta = document.createElement('div');
    meta.className = 'meta';
    const who = message.displayName
      || (mine ? state.nickname
        : (state.current ? state.current.name : '对方'));
    const avatar = document.createElement('span');
    avatar.className = 'msg-avatar';
    if (message.avatarPath) {
      const image = document.createElement('img');
      image.src = mediaUrl(message.avatarPath);
      image.alt = '';
      avatar.appendChild(image);
    } else {
      avatar.classList.add('avatar-fallback');
      avatar.style.background = fallbackColor(who);
      avatar.textContent = firstChar(who);
    }
    meta.appendChild(avatar);
    meta.appendChild(document.createTextNode(who + ' · ' + timeText(message.createdAt)));
    row.appendChild(meta);

    if (kind === 'image' || kind === 'doodle') {
      const image = document.createElement('img');
      image.className = 'photo';
      image.alt = '图片';
      image.loading = 'lazy';
      image.src = mediaUrl(message.mediaPath);
      image.addEventListener('click', () => {
        $('#viewer-img').src = image.src;
        $('#viewer').hidden = false;
      });
      row.appendChild(image);
    } else if (kind === 'sticker') {
      const sticker = document.createElement('div');
      sticker.className = 'sticker';
      sticker.textContent = message.content || '🙂';
      row.appendChild(sticker);
    } else if (kind === 'voice') {
      const voice = document.createElement('button');
      voice.className = 'voice';
      voice.textContent = '▶ ' + ((message.durationMs || 0) / 1000).toFixed(1) + '″';
      voice.addEventListener('click', () => {
        new Audio(mediaUrl(message.mediaPath)).play()
          .catch((error) => toast('播放失败：' + error.message));
      });
      row.appendChild(voice);
    } else {
      const bubble = document.createElement('div');
      bubble.className = 'bubble';
      bubble.textContent = message.content || '';
      row.appendChild(bubble);
    }
    return row;
  }

  function renderMessage(message, forceMine) {
    const box = $('#messages');
    const id = message.id;
    if (id && box.querySelector(`[data-message-id="${id}"]`)) {
      if (message.recalled) markRecalledOnPage(id);
      return;
    }
    const stick = nearBottom();
    const row = buildMessage(message, forceMine);
    let next = null;
    if (id) {
      if (id < state.lastId) next = [...box.children].find(el => Number(el.dataset.messageId) > id);
      state.firstId = Math.min(state.firstId || id, id);
      state.lastId = Math.max(state.lastId, id);
    }
    box.insertBefore(row, next || null);
    if (stick) scrollBottom();
    else if (!next) $('#new-tip').hidden = false;
  }

  /* ---------- 消息操作 ---------- */

  function openMessageActions(message, mine) {
    const panel = $('#sheet-panel');
    panel.innerHTML = '<p class="sheet-title">消息</p>';
    const list = document.createElement('div');
    list.className = 'sheet-list';
    const kind = message.kind || 'text';
    const entries = [];
    if (kind === 'text' || kind === 'sticker') {
      entries.push(['复制', () => copyText(message.content || '')]);
    }
    entries.push(['转发', () => openForwardSheet(message)]);
    if (mine) {
      entries.push(['撤回', () => confirmRecall(message.id)]);
    }
    for (const [label, handler] of entries) {
      const button = document.createElement('button');
      button.textContent = label;
      button.addEventListener('click', () => {
        closeSheet();
        handler();
      });
      list.appendChild(button);
    }
    panel.appendChild(list);
    openSheet();
  }

  async function copyText(text) {
    if (!text) {
      toast('这条消息没有可复制的文字');
      return;
    }
    try {
      await navigator.clipboard.writeText(text);
      toast('已复制');
    } catch (error) {
      const area = document.createElement('textarea');
      area.value = text;
      area.style.position = 'fixed';
      area.style.opacity = '0';
      document.body.appendChild(area);
      area.select();
      try {
        document.execCommand('copy');
        toast('已复制');
      } catch (fallbackError) {
        toast('复制失败，请手动选择文字');
      }
      area.remove();
    }
  }

  function openForwardSheet(message) {
    const panel = $('#sheet-panel');
    panel.innerHTML = '<p class="sheet-title">转发到</p>';
    const list = document.createElement('div');
    list.className = 'sheet-list';
    const targets = state.friends
      .map((friend) => ({ kind: 'friend', id: friend.id, name: friend.nickname }))
      .concat(state.groups.map((group) => ({ kind: 'group', id: group.id, name: group.name })));
    if (!targets.length) {
      closeSheet();
      toast('还没有可以转发的会话');
      return;
    }
    for (const target of targets) {
      const button = document.createElement('button');
      button.textContent = (target.kind === 'group' ? '群聊 · ' : '好友 · ') + target.name;
      button.addEventListener('click', () => {
        closeSheet();
        forwardMessage(message, target);
      });
      list.appendChild(button);
    }
    panel.appendChild(list);
    openSheet();
  }

  async function forwardMessage(message, target) {
    if (!message.id) {
      toast('这条消息暂时无法转发');
      return;
    }
    const payload = { messageId: message.id };
    if (target.kind === 'group') {
      payload.groupId = target.id;
    } else {
      payload.toUserId = target.id;
    }
    try {
      const data = await api('CHAT_FORWARD', payload);
      if (state.current && state.current.kind === target.kind
        && state.current.id === target.id) {
        renderMessage(data.message, true);
      }
      refreshConversations();
      toast('已转发');
    } catch (error) {
      toast('转发失败：' + error.message);
    }
  }

  /* ---------- 五子棋 ---------- */

  const GAME_SIZE = 15;
  const GAME_PX = 520;
  const GAME_MARGIN = 24;
  const GAME_CELL = (GAME_PX - GAME_MARGIN * 2) / (GAME_SIZE - 1);

  function inviteGame() {
    if (!state.current || state.current.kind !== 'friend') {
      toast('五子棋只在好友会话里发起');
      return;
    }
    if (state.pendingGame || state.inviting) return toast('已有邀请，正在等待对方');
    state.inviting = true;
    api('GAME_INVITE', { toUserId: state.current.id })
      .then((data) => {
        if (state.game?.gameId === data.gameId) return;
        state.pendingGame = data.gameId;
        toast('邀请已发出，等待对方接受');
        startGamePoll();
      })
      .catch((error) => toast(error.message))
      .finally(() => { state.inviting = false; });
  }

  function openGameBoard(data) {
    if (state.game && state.game.gameId === data.gameId) {
      state.pendingGame = 0;
      return;
    }
    state.pendingGame = 0;
    state.game = {
      gameId: data.gameId,
      blackUserId: data.blackUserId,
      whiteUserId: data.whiteUserId,
      blackName: data.blackName || '黑方',
      whiteName: data.whiteName || '白方',
      nextUserId: data.nextUserId,
      board: new Int8Array(GAME_SIZE * GAME_SIZE),
      lastX: -1,
      lastY: -1,
      finished: false
    };
    for (const move of data.moves || []) {
      applyMoveToBoard(move.x, move.y, move.u === 2 ? 2 : 1);
    }
    $('#game').hidden = false;
    $('#game-resign').hidden = false;
    startGamePoll();
    updateGameHead();
    drawGame();
    toast('对局开始 · 你执' + (data.blackUserId === state.userId ? '黑' : '白'));
  }

  function onGameEventMove(data) {
    if (!state.game || state.game.finished || state.game.gameId !== data.gameId) {
      return;
    }
    applyMoveToBoard(data.x, data.y,
      data.userId === state.game.blackUserId ? 1 : 2);
    state.game.nextUserId = data.nextUserId;
    updateGameHead();
    drawGame();
  }

  function applyMoveToBoard(x, y, color) {
    if (!state.game || x < 0 || x >= GAME_SIZE || y < 0 || y >= GAME_SIZE) {
      return;
    }
    state.game.board[y * GAME_SIZE + x] = color;
    state.game.lastX = x;
    state.game.lastY = y;
  }

  function onGameEnd(data) {
    if (!state.game || state.game.finished || state.game.gameId !== data.gameId) {
      return;
    }
    if (data.x !== undefined && data.y !== undefined) {
      applyMoveToBoard(data.x, data.y, data.userId === state.game.blackUserId ? 1 : 2);
    }
    finishGameFromState(data);
    drawGame();
  }

  function finishGameFromState(data) {
    if (!state.game) {
      return;
    }
    state.game.finished = true;
    let text;
    if (data.draw || !data.winnerId) {
      text = data.reason === 'timeout' ? '本局结束 · 超时流局' : '本局结束 · 流局';
    } else {
      text = data.winnerId === state.userId ? '你赢了' : '你输了';
    }
    if (data.reason === 'resign') {
      text += data.winnerId === state.userId ? ' · 对方认输' : ' · 你已认输';
    }
    $('#game-state').textContent = text;
    $('#game-resign').hidden = true;
    stopGamePoll();
    toast(text);
  }

  function handleGameInvite(data) {
    if (state.invitePrompting || (state.game && !state.game.finished) || state.pendingGame) {
      return;
    }
    state.invitePrompting = true;
    const fromName = data.fromName || '对方';
    const accepted = confirm(fromName + ' 邀请你下五子棋，接受吗？');
    const choice = accepted ? acceptGame(data.gameId)
      : api('GAME_DECLINE', { gameId: data.gameId }).catch(() => {});
    choice.finally(() => { state.invitePrompting = false; });
  }

  async function acceptGame(gameId) {
    try {
      const data = await api('GAME_ACCEPT', { gameId });
      openGameBoard(data);
    } catch (error) {
      toast(error.message);
    }
  }

  async function pollPendingGames() {
    if (state.invitePrompting || state.game || state.pendingGame || state.checkingGame) return;
    state.checkingGame = true;
    try {
      const data = await api('GAME_PENDING');
      if (state.game || state.pendingGame) return;
      if (data.activeId || data.outgoingId) {
        state.pendingGame = data.activeId || data.outgoingId;
        startGamePoll();
        syncGame();
        return;
      }
      const invite = (data.invites || [])[0];
      if (invite) {
        handleGameInvite(invite);
      }
    } catch (error) {
      // 下一轮再试
    } finally {
      state.checkingGame = false;
    }
  }

  function updateGameHead() {
    if (!state.game || state.game.finished) {
      return;
    }
    const side = state.game.blackUserId === state.userId ? '黑' : '白';
    const opponent = state.game.blackUserId === state.userId
      ? state.game.whiteName : state.game.blackName;
    $('#game-state').textContent = state.game.nextUserId === state.userId
      ? '轮到你落子 · 你执' + side
      : '等待 ' + opponent + ' 落子 · 你执' + side;
  }

  function onGameClick(event) {
    if (!state.game || state.game.finished) {
      return;
    }
    if (state.game.nextUserId !== state.userId) {
      toast('还没轮到你');
      return;
    }
    const canvas = $('#game-canvas');
    const rect = canvas.getBoundingClientRect();
    if (!rect.width) {
      return;
    }
    const px = (event.clientX - rect.left) * (GAME_PX / rect.width);
    const py = (event.clientY - rect.top) * (GAME_PX / rect.height);
    const x = Math.round((px - GAME_MARGIN) / GAME_CELL);
    const y = Math.round((py - GAME_MARGIN) / GAME_CELL);
    if (x < 0 || x >= GAME_SIZE || y < 0 || y >= GAME_SIZE) {
      return;
    }
    if (state.game.board[y * GAME_SIZE + x]) {
      toast('这里已经有棋子');
      return;
    }
    api('GAME_MOVE', { gameId: state.game.gameId, x, y })
      .catch((error) => toast(error.message));
  }

  function resignGame() {
    if (!state.game || state.game.finished) {
      return;
    }
    if (!confirm('确定认输吗？')) {
      return;
    }
    api('GAME_RESIGN', { gameId: state.game.gameId })
      .then(() => {
        if (state.game) {
          state.game.finished = true;
          $('#game-state').textContent = '你已认输';
          $('#game-resign').hidden = true;
          stopGamePoll();
        }
      })
      .catch((error) => toast(error.message));
  }

  function closeGame() {
    if (state.game && !state.game.finished) {
      if (!confirm('对局还没结束，关闭视为认输，确定吗？')) {
        return;
      }
      api('GAME_RESIGN', { gameId: state.game.gameId }).catch(() => {});
    }
    state.game = null;
    state.pendingGame = 0;
    $('#game').hidden = true;
    stopGamePoll();
  }

  function startGamePoll() {
    if (state.gameTimer) {
      return;
    }
    state.gameTimer = setInterval(syncGame, 2000);
  }

  function stopGamePoll() {
    if (state.gameTimer) {
      clearInterval(state.gameTimer);
      state.gameTimer = null;
    }
  }

  /** SSE 在隧道下可能被缓冲，靠轮询补齐棋盘、开局与终局。 */
  async function syncGame() {
    if (state.gameSyncing) {
      return;
    }
    state.gameSyncing = true;
    try {
      if (state.pendingGame) {
        const pendingId = state.pendingGame;
        try {
          const data = await api('GAME_STATE', { gameId: pendingId });
          if (data.started && data.gameId === pendingId
            && state.pendingGame === pendingId) {
            openGameBoard(data);
            if (data.finished) finishGameFromState(data);
          }
        } catch (error) {
          if (state.pendingGame === pendingId && String(error.message).includes('对局不存在')) {
            state.pendingGame = 0;
            stopGamePoll();
            toast('邀请已失效');
          }
        }
        return;
      }
      if (!state.game || state.game.finished) {
        stopGamePoll();
        return;
      }
      const gameId = state.game.gameId;
      try {
        const data = await api('GAME_STATE', { gameId });
        if (!state.game || state.game.finished || state.game.gameId !== gameId) {
          return;
        }
        applyGameState(data);
        if (data.finished) {
          finishGameFromState(data);
        }
      } catch (error) {
        if (state.game && String(error.message).includes('对局不存在')) {
          state.game.finished = true;
          $('#game-state').textContent = '对局已结束';
          $('#game-resign').hidden = true;
          stopGamePoll();
        }
      }
    } finally {
      state.gameSyncing = false;
    }
  }

  function applyGameState(data) {
    const game = state.game;
    if (!game) {
      return;
    }
    game.nextUserId = data.nextUserId;
    for (const move of data.moves || []) {
      if (!game.board[move.y * GAME_SIZE + move.x]) {
        applyMoveToBoard(move.x, move.y, move.u === 2 ? 2 : 1);
      }
    }
    if (!data.finished) {
      updateGameHead();
    }
    drawGame();
  }

  function drawGame() {
    const canvas = $('#game-canvas');
    const ctx = canvas.getContext('2d');
    ctx.clearRect(0, 0, GAME_PX, GAME_PX);
    ctx.fillStyle = '#E7C891';
    ctx.fillRect(0, 0, GAME_PX, GAME_PX);
    ctx.strokeStyle = '#6B4F2A';
    ctx.lineWidth = 1;
    const end = GAME_MARGIN + GAME_CELL * (GAME_SIZE - 1);
    for (let i = 0; i < GAME_SIZE; i++) {
      const offset = GAME_MARGIN + i * GAME_CELL;
      ctx.beginPath();
      ctx.moveTo(GAME_MARGIN, offset);
      ctx.lineTo(end, offset);
      ctx.stroke();
      ctx.beginPath();
      ctx.moveTo(offset, GAME_MARGIN);
      ctx.lineTo(offset, end);
      ctx.stroke();
    }
    ctx.fillStyle = '#6B4F2A';
    for (const star of [[3, 3], [3, 11], [11, 3], [11, 11], [7, 7]]) {
      ctx.beginPath();
      ctx.arc(GAME_MARGIN + star[0] * GAME_CELL, GAME_MARGIN + star[1] * GAME_CELL,
        3, 0, Math.PI * 2);
      ctx.fill();
    }
    if (!state.game) {
      return;
    }
    const radius = GAME_CELL / 2 - 1.5;
    for (let y = 0; y < GAME_SIZE; y++) {
      for (let x = 0; x < GAME_SIZE; x++) {
        const color = state.game.board[y * GAME_SIZE + x];
        if (!color) {
          continue;
        }
        const cx = GAME_MARGIN + x * GAME_CELL;
        const cy = GAME_MARGIN + y * GAME_CELL;
        ctx.beginPath();
        ctx.arc(cx, cy, radius, 0, Math.PI * 2);
        ctx.fillStyle = color === 1 ? '#1B1D20' : '#FFFFFF';
        ctx.fill();
        ctx.strokeStyle = color === 1 ? '#000000' : '#B0B4BA';
        ctx.lineWidth = 1;
        ctx.stroke();
      }
    }
    if (state.game.lastX >= 0) {
      ctx.beginPath();
      ctx.arc(GAME_MARGIN + state.game.lastX * GAME_CELL,
        GAME_MARGIN + state.game.lastY * GAME_CELL, 3, 0, Math.PI * 2);
      ctx.fillStyle = '#E53935';
      ctx.fill();
    }
  }

  let recallPromptAt = 0;

  function confirmRecall(messageId) {
    const now = Date.now();
    if (now - recallPromptAt < 1200) {
      return;
    }
    recallPromptAt = now;
    if (confirm('撤回这条消息？')) {
      recallMessage(messageId);
    }
  }

  async function recallMessage(messageId) {
    try {
      await api('CHAT_RECALL', { messageId });
      markRecalledOnPage(messageId);
    } catch (error) {
      toast('撤回失败：' + error.message);
    }
  }

  function timeText(millis) {
    const date = new Date(millis || Date.now());
    return String(date.getHours()).padStart(2, '0') + ':'
      + String(date.getMinutes()).padStart(2, '0');
  }

  function nearBottom() {
    const box = $('#messages');
    return box.scrollHeight - box.scrollTop - box.clientHeight < 80;
  }

  function scrollBottom() {
    const box = $('#messages');
    requestAnimationFrame(() => {
      box.scrollTop = box.scrollHeight;
      $('#new-tip').hidden = true;
    });
  }

  function autoGrow() {
    const textarea = $('#text');
    textarea.style.height = 'auto';
    textarea.style.height = Math.min(120, textarea.scrollHeight) + 'px';
  }

  /* ---------- 发送 ---------- */

  async function sendText() {
    const textarea = $('#text');
    const text = textarea.value.trim();
    if (!text) {
      return;
    }
    if (!state.current) {
      toast('先选择一个会话');
      return;
    }
    const target = state.current;
    textarea.value = '';
    autoGrow();
    try {
      const data = await api('CHAT_SEND', Object.assign(
        state.current.kind === 'group' ? { scope: 'group', groupId: state.current.id } : { toUserId: state.current.id },
        { content: text, kind: 'text' }));
      if (state.current === target) renderMessage(data.message, true);
      refreshConversations();
    } catch (error) {
      const key = unreadKey(target);
      if (state.current && unreadKey(state.current) === key) {
        textarea.value = [text, textarea.value].filter(Boolean).join('\n');
        autoGrow();
      } else {
        state.drafts.set(key, [text, state.drafts.get(key)].filter(Boolean).join('\n'));
      }
      toast('发送失败：' + error.message);
    }
  }

  async function sendImage(file) {
    const target = state.current;
    if (!state.current) {
      toast('先选择一个会话');
      return;
    }
    if (file.size > 10 * 1024 * 1024) {
      toast('图片不能超过 10MB');
      return;
    }
    try {
      const path = await upload(file, file.name || 'image.png', file.type || 'image/png');
      await sendMedia('image', path, null, null, target);
    } catch (error) {
      toast('上传失败：' + error.message);
    }
  }

  async function sendMedia(kind, mediaPath, durationMs, content, target = state.current) {
    const payload = Object.assign(
      target.kind === 'group'
        ? { scope: 'group', groupId: target.id }
        : { toUserId: target.id },
      { kind });
    if (mediaPath) {
      payload.mediaPath = mediaPath;
    }
    if (durationMs) {
      payload.durationMs = durationMs;
    }
    if (content) {
      payload.content = content;
    }
    const data = await api('CHAT_SEND', payload);
    if (state.current === target) renderMessage(data.message, true);
    refreshConversations();
  }

  async function sendSticker(sticker) {
    if (!state.current) {
      toast('先选择一个会话');
      return;
    }
    try {
      await sendMedia('sticker', null, null, sticker);
    } catch (error) {
      toast('发送失败：' + error.message);
    }
  }

  /* ---------- 弹层 ---------- */

  function openSheet() {
    $('#sheet').hidden = false;
  }

  function closeSheet() {
    $('#sheet').hidden = true;
    releaseVoice();
  }

  function openPlusSheet() {
    const panel = $('#sheet-panel');
    panel.innerHTML = '<p class="sheet-title">发送</p>';
    const list = document.createElement('div');
    list.className = 'sheet-list';
    const entries = [
      ['图片', () => $('#file-input').click()],
      ['手绘', openDoodle],
      ['语音', openVoiceRecorder],
      ['表情', openStickers],
      ['游戏中心', () => $('#play-btn').click()]
    ];
    for (const [label, handler] of entries) {
      const button = document.createElement('button');
      button.textContent = label;
      button.addEventListener('click', () => {
        closeSheet();
        handler();
      });
      list.appendChild(button);
    }
    panel.appendChild(list);
    openSheet();
  }

  function openStickers() {
    const panel = $('#sheet-panel');
    panel.innerHTML = '<p class="sheet-title">表情</p>';
    const grid = document.createElement('div');
    grid.className = 'sheet-grid';
    for (const sticker of STICKERS) {
      const button = document.createElement('button');
      button.textContent = sticker;
      button.addEventListener('click', () => {
        closeSheet();
        sendSticker(sticker);
      });
      grid.appendChild(button);
    }
    panel.appendChild(grid);
    openSheet();
  }

  function openConvSheet() {
    if (!state.current) {
      return;
    }
    if (state.current.kind === 'group') {
      openGroupSheet();
      return;
    }
    openFriendSheet();
  }

  function openFriendSheet() {
    if (!state.current || state.current.kind !== 'friend') {
      return;
    }
    const panel = $('#sheet-panel');
    panel.innerHTML = '<p class="sheet-title">' + escapeHtml(state.current.name) + '</p>';
    const list = document.createElement('div');
    list.className = 'sheet-list';
    const entries = [
      ['五子棋', inviteGame],
      ['删除好友', () => {
        if (confirm('删除好友「' + state.current.name + '」？')) {
          deleteFriend(state.current);
        }
      }]
    ];
    for (const [label, handler] of entries) {
      const button = document.createElement('button');
      button.textContent = label;
      button.addEventListener('click', () => {
        closeSheet();
        handler();
      });
      list.appendChild(button);
    }
    panel.appendChild(list);
    openSheet();
  }

  function openGroupSheet() {
    if (!state.current || state.current.kind !== 'group') {
      toast('先在群聊里选择一个群');
      return;
    }
    const panel = $('#sheet-panel');
    panel.innerHTML = '<p class="sheet-title">' + escapeHtml(state.current.name) + '</p>';
    const list = document.createElement('div');
    list.className = 'sheet-list';
    const entries = [
      ['群资料', openGroupInfo],
      ['邀请成员', inviteMember],
      ...(state.current.anon ? [['换一个匿名身份', rerollAnon]] : []),
      ['退出群聊', quitGroup]
    ];
    if (state.current.ownerId && state.current.ownerId === state.userId) {
      entries.splice(2, 0, [state.current.anon ? '关闭匿名' : '开启匿名', toggleAnon]);
      entries.push(['解散群聊', dismissGroup]);
    }
    for (const [label, handler] of entries) {
      const button = document.createElement('button');
      button.textContent = label;
      button.addEventListener('click', () => {
        closeSheet();
        handler();
      });
      list.appendChild(button);
    }
    panel.appendChild(list);
    openSheet();
  }

  async function openGroupInfo() {
    try {
      const data = await api('GROUP_INFO', { groupId: state.current.id });
      const panel = $('#sheet-panel');
      panel.innerHTML = '<p class="sheet-title">群资料 · '
        + escapeHtml(data.group.name) + '</p>';
      const list = document.createElement('div');
      list.className = 'sheet-list';
      for (const member of data.members) {
        const row = document.createElement('button');
        row.disabled = true;
        row.style.cursor = 'default';
        row.textContent = member.nickname
          + (member.role === 2 ? ' · 群主' : '')
          + (member.online ? ' · 在线' : ' · 离线');
        list.appendChild(row);
      }
      panel.appendChild(list);
      openSheet();
    } catch (error) {
      toast(error.message);
    }
  }

  async function quitGroup() {
    if (!confirm('退出群「' + state.current.name + '」？')) {
      return;
    }
    try {
      const item = state.current;
      await api('GROUP_QUIT', { groupId: item.id });
      if (state.current === item) closeCurrent();
      await refreshGroups();
      toast('已退群');
    } catch (error) {
      toast(error.message);
    }
  }

  async function dismissGroup() {
    if (!confirm('解散群「' + state.current.name + '」？所有成员都会被移出。')) {
      return;
    }
    try {
      const item = state.current;
      await api('GROUP_DISMISS', { groupId: item.id });
      if (state.current === item) closeCurrent();
      await refreshGroups();
      toast('群已解散');
    } catch (error) {
      toast(error.message);
    }
  }

  $('#sheet') && $('#sheet').addEventListener('click', (event) => {
    if (event.target.id === 'sheet') {
      closeSheet();
    }
  });

  /* ---------- 好友与群操作 ---------- */

  function showRequests() {
    const panel = $('#sheet-panel');
    panel.innerHTML = '<h3>好友申请</h3>';
    for (const user of state.requests) {
      const row = document.createElement('div');
      row.textContent = `${user.nickname} · @${user.username}`;
      const buttons = document.createElement('div');
      buttons.className = 'row';
      for (const accept of [false, true]) {
        const button = document.createElement('button');
        button.className = accept ? 'primary' : 'ghost';
        button.textContent = accept ? '同意' : '拒绝';
        button.onclick = async () => {
          closeSheet();
          try { await api('FRIEND_HANDLE', {fromUserId:user.id, accept}); }
          catch (error) { toast(error.message); }
          refreshFriends();
        };
        buttons.append(button);
      }
      row.append(buttons);
      panel.append(row);
    }
    openSheet();
  }

  function addFriend() { searchUsers(null); }

  function searchUsers(group) {
    const panel = $('#sheet-panel');
    panel.innerHTML = `<h3>${group ? '邀请成员' : '添加好友'}</h3>
      <form class="sheet-form"><input required placeholder="用户名或昵称" aria-label="用户名或昵称">
      <button class="chip primary">搜索</button></form><div class="sheet-list"></div>`;
    openSheet();
    const input = panel.querySelector('input');
    const results = panel.querySelector('.sheet-list');
    input.focus();
    panel.querySelector('form').onsubmit = async e => {
      e.preventDefault();
      try {
        const data = await api('FRIEND_SEARCH', { keyword:input.value.trim() });
        results.textContent = data.users.length ? '' : '没有找到用户';
        for (const user of data.users) {
          const button = document.createElement('button');
          button.disabled = !group && [0,1].includes(user.relation);
          const label = group ? '邀请' : user.relation === 1 ? '已添加' : user.relation === 0 ? '已申请' : '添加';
          button.textContent = `${user.nickname} · @${user.username}　${label}`;
          button.onclick = async () => {
            try {
              if (group) await api('GROUP_INVITE', { groupId:group.id, userId:user.id });
              else await api('FRIEND_REQUEST', { toUserId:user.id });
              closeSheet();
              await refreshFriends();
              toast(group ? '已邀请' : state.friends.some(f => f.id === user.id) ? '已成为好友' : '申请已发送');
            } catch (error) { toast(error.message); }
          };
          results.append(button);
        }
      } catch (error) { toast(error.message); }
    };
  }

  async function createGroup() {
    const name = prompt('群名称');
    if (!name) {
      return;
    }
    try {
      await api('GROUP_CREATE', { name: name.trim() });
      await refreshGroups();
      toast('群已创建');
    } catch (error) {
      toast(error.message);
    }
  }

  function inviteMember() { searchUsers(state.current); }

  async function toggleAnon() {
    try {
      const item = state.current;
      const enabled = !item.anon;
      await api('ANON_TOGGLE', { groupId: item.id, enabled });
      if (state.current !== item) return;
      item.anon = enabled;
      setSubtitle(state.current.anon ? '匿名中' : '实名');
      await refreshGroups();
    } catch (error) {
      toast(error.message);
    }
  }

  async function rerollAnon() {
    try {
      const data = await api('ANON_REROLL', { groupId: state.current.id });
      toast('新身份：' + data.anonName);
    } catch (error) {
      toast(error.message);
    }
  }

  async function logout() {
    try {
      await postJson('/api/logout', {}, true);
    } catch (error) {
      // 本地清理优先
    }
    clearSession();
    location.reload();
  }

  /* ---------- 个人资料 ---------- */

  function openProfileSheet() {
    const panel = $('#sheet-panel');
    panel.innerHTML = '<p class="sheet-title">我的资料</p>';
    const form = document.createElement('div');
    form.className = 'sheet-form';
    form.innerHTML = '<label>昵称<input id="profile-nick" maxlength="32"></label>'
      + '<label>签名<input id="profile-sign" maxlength="128" placeholder="留空则不修改"></label>'
      + '<label>头像<input id="profile-avatar" type="file" '
      + 'accept="image/png,image/jpeg,image/gif,image/webp"></label>'
      + '<div class="row"><button class="ghost" id="profile-cancel">取消</button>'
      + '<button class="primary" id="profile-save">保存</button></div>';
    panel.appendChild(form);
    $('#profile-nick').value = state.nickname;
    openSheet();
    $('#profile-cancel').addEventListener('click', closeSheet);
    $('#profile-save').addEventListener('click', saveProfile);
  }

  async function saveProfile() {
    const nickname = $('#profile-nick').value.trim();
    const signature = $('#profile-sign').value.trim();
    const file = $('#profile-avatar').files[0];
    const payload = {};
    if (nickname) {
      payload.nickname = nickname;
    }
    if (signature) {
      payload.signature = signature;
    }
    try {
      if (file) {
        if (file.size > 10 * 1024 * 1024) {
          toast('头像不能超过 10MB');
          return;
        }
        payload.avatarPath = await upload(file, file.name || 'avatar.png', file.type || 'image/png');
      }
      const data = await api('PROFILE_UPDATE', payload);
      state.nickname = data.user.nickname;
      localStorage.setItem('chat.nick', state.nickname);
      if (!state.current) setSubtitle(state.nickname + ' · 在线');
      closeSheet();
      toast('资料已更新');
    } catch (error) {
      toast('保存失败：' + error.message);
    }
  }

  /* ---------- 网页录音 ---------- */

  const voice = {
    ctx: null, stream: null, source: null, processor: null,
    chunks: [], startedAt: 0, timer: null
  };

  function releaseVoice() {
    clearInterval(voice.timer);
    voice.timer = null;
    if (voice.processor) {
      try {
        voice.processor.disconnect();
      } catch (error) {
        // 已断开
      }
    }
    if (voice.source) {
      try {
        voice.source.disconnect();
      } catch (error) {
        // 已断开
      }
    }
    if (voice.stream) {
      voice.stream.getTracks().forEach((track) => track.stop());
    }
    if (voice.ctx) {
      try {
        voice.ctx.close();
      } catch (error) {
        // 已关闭
      }
    }
    voice.ctx = null;
    voice.stream = null;
    voice.processor = null;
    voice.source = null;
    voice.chunks = [];
  }

  async function openVoiceRecorder() {
    if (!state.current) {
      toast('先选择一个会话');
      return;
    }
    if (!navigator.mediaDevices || !window.AudioContext) {
      toast('当前浏览器不支持录音');
      return;
    }
    releaseVoice();
    voice.target = state.current;
    try {
      voice.stream = await navigator.mediaDevices.getUserMedia({
        audio: { channelCount: 1, sampleRate: 16000 }
      });
    } catch (error) {
      toast('无法访问麦克风');
      return;
    }
    try {
      voice.ctx = new AudioContext({ sampleRate: 16000 });
      if (voice.ctx.state === 'suspended') {
        await voice.ctx.resume();
      }
      voice.chunks = [];
      voice.source = voice.ctx.createMediaStreamSource(voice.stream);
      voice.processor = voice.ctx.createScriptProcessor(4096, 1, 1);
      voice.processor.onaudioprocess = (event) => {
        voice.chunks.push(new Float32Array(event.inputBuffer.getChannelData(0)));
      };
      voice.source.connect(voice.processor);
      voice.processor.connect(voice.ctx.destination);
    } catch (error) {
      releaseVoice();
      toast('录音初始化失败：' + error.message);
      return;
    }
    voice.startedAt = Date.now();

    const panel = $('#sheet-panel');
    panel.innerHTML = '<p class="sheet-title">正在录音…</p>';
    const timer = document.createElement('div');
    timer.className = 'record-timer';
    timer.textContent = '00:00';
    const actions = document.createElement('div');
    actions.className = 'row';
    const cancel = document.createElement('button');
    cancel.className = 'ghost';
    cancel.textContent = '取消';
    const stop = document.createElement('button');
    stop.className = 'primary';
    stop.textContent = '停止并发送';
    actions.appendChild(cancel);
    actions.appendChild(stop);
    panel.appendChild(timer);
    panel.appendChild(actions);
    openSheet();

    const tick = () => {
      const seconds = Math.floor((Date.now() - voice.startedAt) / 1000);
      timer.textContent = String(Math.floor(seconds / 60)).padStart(2, '0') + ':'
        + String(seconds % 60).padStart(2, '0');
      if (seconds >= 60) {
        stopRecording(false);
      }
    };
    voice.timer = setInterval(tick, 250);
    cancel.addEventListener('click', () => stopRecording(true));
    stop.addEventListener('click', () => stopRecording(false));
  }

  async function stopRecording(cancelled) {
    if (!voice.ctx) {
      return;
    }
    const duration = Math.min(60, (Date.now() - voice.startedAt) / 1000);
    const sampleRate = voice.ctx.sampleRate;
    const target = voice.target;
    const chunks = voice.chunks;
    releaseVoice();
    closeSheet();
    if (cancelled) {
      return;
    }
    const merged = mergeChunks(chunks);
    const maxSamples = sampleRate * 60;
    const samples = merged.length > maxSamples ? merged.subarray(0, maxSamples) : merged;
    if (!samples.length) {
      toast('没有录到声音');
      return;
    }
    toast('正在上传语音…');
    try {
      const blob = encodeWav(samples, sampleRate);
      const path = await upload(blob, 'voice.wav', 'audio/wav');
      await sendMedia('voice', path, Math.max(100, Math.round(duration * 1000)), null, target);
    } catch (error) {
      toast('发送语音失败：' + error.message);
    }
  }

  function mergeChunks(chunks) {
    let total = 0;
    for (const chunk of chunks) {
      total += chunk.length;
    }
    const merged = new Float32Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      merged.set(chunk, offset);
      offset += chunk.length;
    }
    return merged;
  }

  function encodeWav(samples, sampleRate) {
    const buffer = new ArrayBuffer(44 + samples.length * 2);
    const view = new DataView(buffer);
    const write = (offset, text) => {
      for (let i = 0; i < text.length; i += 1) {
        view.setUint8(offset + i, text.charCodeAt(i));
      }
    };
    write(0, 'RIFF');
    view.setUint32(4, 36 + samples.length * 2, true);
    write(8, 'WAVE');
    write(12, 'fmt ');
    view.setUint32(16, 16, true);
    view.setUint16(20, 1, true);
    view.setUint16(22, 1, true);
    view.setUint32(24, sampleRate, true);
    view.setUint32(28, sampleRate * 2, true);
    view.setUint16(32, 2, true);
    view.setUint16(34, 16, true);
    write(36, 'data');
    view.setUint32(40, samples.length * 2, true);
    let offset = 44;
    for (let i = 0; i < samples.length; i += 1) {
      const value = Math.max(-1, Math.min(1, samples[i]));
      view.setInt16(offset, value < 0 ? value * 0x8000 : value * 0x7fff, true);
      offset += 2;
    }
    return new Blob([buffer], { type: 'audio/wav' });
  }

  /* ---------- 手绘 ---------- */

  function bindDoodle() {
    $('#swatches').innerHTML = '';
    for (const color of COLORS) {
      const swatch = document.createElement('button');
      swatch.style.background = color;
      swatch.dataset.color = color;
      if (color === COLORS[0]) {
        swatch.className = 'active';
      }
      swatch.addEventListener('click', () => {
        draw.color = color;
        draw.eraser = false;
        $('#eraser-btn').classList.remove('active');
        document.querySelectorAll('#swatches button').forEach((item) =>
          item.classList.toggle('active', item === swatch));
      });
      $('#swatches').appendChild(swatch);
    }

    document.querySelectorAll('#widths .chip').forEach((chip) => {
      chip.addEventListener('click', () => {
        draw.width = Number(chip.dataset.width);
        document.querySelectorAll('#widths .chip').forEach((item) =>
          item.classList.toggle('active', item === chip));
      });
    });

    $('#eraser-btn').addEventListener('click', () => {
      draw.eraser = !draw.eraser;
      $('#eraser-btn').classList.toggle('active', draw.eraser);
    });
    $('#undo-btn').addEventListener('click', undoStroke);
    $('#clear-btn').addEventListener('click', () => {
      pushStroke();
      fillCanvas('#ffffff');
    });
    $('#draw-cancel').addEventListener('click', () => { $('#draw').hidden = true; });
    $('#draw-send').addEventListener('click', sendDoodle);

    const canvas = $('#draw-canvas');
    draw.canvas = canvas;
    canvas.addEventListener('pointerdown', (event) => {
      event.preventDefault();
      canvas.setPointerCapture(event.pointerId);
      pushStroke();
      draw.drawing = true;
      draw.last = pointOf(event);
      stroke(draw.last, { x: draw.last.x + 0.1, y: draw.last.y });
    });
    canvas.addEventListener('pointermove', (event) => {
      if (!draw.drawing) {
        return;
      }
      event.preventDefault();
      const next = pointOf(event);
      stroke(draw.last, next);
      draw.last = next;
    });
    const finish = () => { draw.drawing = false; draw.last = null; };
    canvas.addEventListener('pointerup', finish);
    canvas.addEventListener('pointercancel', finish);
  }

  function openDoodle() {
    draw.target = state.current;
    if (!state.current) {
      toast('先选择一个会话');
      return;
    }
    $('#draw').hidden = false;
    requestAnimationFrame(() => {
      const canvas = draw.canvas;
      const rect = canvas.getBoundingClientRect();
      const ratio = Math.min(2, window.devicePixelRatio || 1, Math.sqrt(1800000 / Math.max(1, rect.width * rect.height)));
      draw.ratio = ratio;
      canvas.width = Math.max(1, Math.floor(rect.width * ratio));
      canvas.height = Math.max(1, Math.floor(rect.height * ratio));
      draw.ctx = canvas.getContext('2d');
      draw.ctx.setTransform(ratio, 0, 0, ratio, 0, 0);
      draw.ctx.lineCap = 'round';
      draw.ctx.lineJoin = 'round';
      draw.stack = [];
      fillCanvas('#ffffff');
    });
  }

  function pointOf(event) {
    const rect = draw.canvas.getBoundingClientRect();
    return {
      x: (event.clientX - rect.left) * draw.canvas.width / (rect.width * draw.ratio),
      y: (event.clientY - rect.top) * draw.canvas.height / (rect.height * draw.ratio)
    };
  }

  function stroke(from, to) {
    const ctx = draw.ctx;
    ctx.strokeStyle = draw.eraser ? '#ffffff' : draw.color;
    ctx.lineWidth = draw.eraser ? draw.width * 2 : draw.width;
    ctx.beginPath();
    ctx.moveTo(from.x, from.y);
    ctx.lineTo(to.x, to.y);
    ctx.stroke();
  }

  function fillCanvas(color) {
    const ctx = draw.ctx;
    ctx.save();
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.fillStyle = color;
    ctx.fillRect(0, 0, draw.canvas.width, draw.canvas.height);
    ctx.restore();
  }

  function pushStroke() {
    if (!draw.ctx) {
      return;
    }
    const maxSteps = Math.max(1, Math.min(12, Math.floor(24 * 1024 * 1024 / (4 * draw.canvas.width * draw.canvas.height))));
    if (draw.stack.length >= maxSteps) {
      draw.stack.shift();
    }
    draw.stack.push(draw.ctx.getImageData(0, 0, draw.canvas.width, draw.canvas.height));
  }

  function undoStroke() {
    if (!draw.stack.length || !draw.ctx) {
      return;
    }
    const image = draw.stack.pop();
    draw.ctx.save();
    draw.ctx.setTransform(1, 0, 0, 1, 0, 0);
    draw.ctx.putImageData(image, 0, 0);
    draw.ctx.restore();
  }

  function sendDoodle() {
    if (!draw.canvas) {
      return;
    }
    const target = draw.target;
    draw.canvas.toBlob(async (blob) => {
      if (!blob) {
        return;
      }
      $('#draw').hidden = true;
      try {
        const path = await upload(blob, 'doodle.png', 'image/png');
        await sendMedia('doodle', path, null, null, target);
      } catch (error) {
        toast('发送手绘失败：' + error.message);
      }
    }, 'image/png');
  }

  /* ---------- 启动 ---------- */

  async function init() {
    fitHeight();
    if (window.visualViewport) {
      window.visualViewport.addEventListener('resize', fitHeight);
      window.visualViewport.addEventListener('scroll', fitHeight);
    }
    window.addEventListener('resize', fitHeight);
    document.addEventListener('visibilitychange', () => {
      if (!document.hidden && state.token) pollOnce();
    });
    bindLogin();
    bindApp();
    if (state.token && state.userId) {
      try {
        await api('FRIEND_LIST');
        showApp();
      } catch (error) {
        clearSession();
      }
    }
  }

  init();
})();
