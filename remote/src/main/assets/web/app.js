// kbot 电脑端遥控网页。原生 JS，不依赖任何外部资源。协议见 remote/README.md。
(function () {
  'use strict';

  var TOKEN_KEY = 'kbot_remote_token';
  var STATE_LABEL = {
    IDLE: '空闲', RUNNING: '进行中', AWAITING_CONFIRMATION: '等你确认', COMPLETED: '已完成', FAILED: '失败',
  };
  var KIND_LABEL = {
    PAYMENT: '付款', SEND_MESSAGE: '发送消息', DELETE: '删除', PERMISSION: '授权', ACCOUNT: '账号', OTHER: '敏感操作',
  };

  var S = {
    token: null,
    bots: [],
    sessions: [],
    filter: { botId: '', archived: 'exclude', q: '' },
    currentId: null,
    raw: [],          // 当前对话已拉到的消息（服务端原样）
    streaming: '',    // 正在流出来的助手文字
    liveNote: '',     // 正在做的事
    step: null,       // { step, maxSteps }
    view: 'chat',
    confirms: [],     // 待处理的确认请求
    dashboard: null,
    online: false,
    ws: null,
    wsTimer: null,
    wsBackoff: 1000,
    pingTimer: null,
    thumbs: {},       // sessionId -> { url }
  };

  var root = document.getElementById('app');

  // ---------- 小工具 ----------

  function h(tag, props) {
    var el = document.createElement(tag);
    props = props || {};
    Object.keys(props).forEach(function (k) {
      var v = props[k];
      if (v == null || v === false) return;
      if (k === 'class') el.className = v;
      else if (k === 'text') el.textContent = v;
      else if (k.indexOf('on') === 0) el.addEventListener(k.slice(2), v);
      else if (k === 'value') el.value = v;
      else if (v === true) el.setAttribute(k, '');
      else el.setAttribute(k, v);
    });
    for (var i = 2; i < arguments.length; i++) {
      var c = arguments[i];
      if (c == null || c === false) continue;
      el.appendChild(typeof c === 'string' ? document.createTextNode(c) : c);
    }
    return el;
  }

  function toast(text) {
    var box = document.querySelector('.toasts');
    if (!box) { box = h('div', { class: 'toasts' }); document.body.appendChild(box); }
    var t = h('div', { class: 'toast', text: text });
    box.appendChild(t);
    setTimeout(function () { t.remove(); }, 3000);
  }

  function timeLabel(ms) {
    var d = Date.now() - ms;
    if (d < 60000) return '刚刚';
    if (d < 3600000) return Math.floor(d / 60000) + ' 分钟前';
    if (d < 86400000) return Math.floor(d / 3600000) + ' 小时前';
    var dt = new Date(ms);
    return (dt.getMonth() + 1) + '月' + dt.getDate() + '日';
  }

  function debounce(fn, ms) {
    var t = null;
    return function () { clearTimeout(t); t = setTimeout(fn, ms); };
  }

  function guessDeviceName() {
    var ua = navigator.userAgent;
    var os = /Mac/.test(ua) ? 'Mac' : /Windows/.test(ua) ? 'Windows' : /Linux/.test(ua) ? 'Linux' : '电脑';
    var br = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : '浏览器';
    return os + ' ' + br;
  }

  function saveToken(t) {
    try { if (t) localStorage.setItem(TOKEN_KEY, t); else localStorage.removeItem(TOKEN_KEY); } catch (e) { /* 隐私模式 */ }
  }
  function loadToken() {
    try { return localStorage.getItem(TOKEN_KEY); } catch (e) { return null; }
  }

  // ---------- 接口 ----------

  function api(path, opts) {
    opts = opts || {};
    var headers = { Authorization: 'Bearer ' + S.token };
    if (opts.body !== undefined) headers['Content-Type'] = 'application/json';
    return fetch(path, {
      method: opts.method || 'GET',
      headers: headers,
      body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
    }).then(function (res) {
      if (res.status === 401) { logout('配对已失效，请重新配对'); throw new Error('unauthorized'); }
      var json = (res.headers.get('content-type') || '').indexOf('json') >= 0;
      return (json ? res.json() : Promise.resolve(null)).then(function (data) {
        if (!res.ok) {
          var err = new Error((data && data.message) || ('请求失败（' + res.status + '）'));
          err.status = res.status;
          throw err;
        }
        return data;
      });
    });
  }

  function logout(message) {
    S.token = null;
    saveToken(null);
    closeWs();
    S.currentId = null; S.raw = []; S.sessions = []; S.confirms = [];
    if (confirmOverlay) { confirmOverlay.remove(); confirmOverlay = null; }
    renderPair(message);
  }

  // ---------- 配对页 ----------

  function renderPair(message) {
    root.replaceChildren();
    var code = h('input', { type: 'text', class: 'code-input', inputmode: 'numeric', maxlength: '6', autocomplete: 'off', placeholder: '······', 'aria-label': '配对码' });
    var name = h('input', { type: 'text', maxlength: '40', value: guessDeviceName(), 'aria-label': '这台电脑的名字' });
    var err = h('div', { class: 'form-error', text: message || '' });
    var btn = h('button', { class: 'btn primary', text: '配对' });
    var lockTimer = null;

    function submit() {
      var c = code.value.trim();
      if (!/^\d{6}$/.test(c)) { err.textContent = '请输入手机上显示的 6 位数字'; return; }
      btn.disabled = true;
      err.textContent = '';
      fetch('/api/pair', {
        method: 'POST', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ code: c, name: name.value.trim() }),
      }).then(function (res) {
        return res.json().catch(function () { return {}; }).then(function (data) { return { res: res, data: data }; });
      }).then(function (r) {
        if (r.res.ok) {
          S.token = r.data.token;
          saveToken(S.token);
          start();
          return;
        }
        err.textContent = r.data.message || '配对失败';
        if (r.res.status === 429 && r.data.retryAfterSeconds) {
          var left = r.data.retryAfterSeconds;
          clearInterval(lockTimer);
          lockTimer = setInterval(function () {
            left--;
            if (left <= 0) { clearInterval(lockTimer); err.textContent = ''; btn.disabled = false; return; }
            err.textContent = '输错次数太多，请 ' + left + ' 秒后再试';
          }, 1000);
          return;
        }
        btn.disabled = false;
      }).catch(function () {
        err.textContent = '连不上手机，请确认手机上的遥控开关还开着';
        btn.disabled = false;
      });
    }
    btn.addEventListener('click', submit);
    code.addEventListener('keydown', function (e) { if (e.key === 'Enter') submit(); });
    code.addEventListener('input', function () { code.value = code.value.replace(/\D/g, ''); });

    root.appendChild(h('div', { class: 'pair-wrap' },
      h('div', { class: 'pair-card' },
        h('h1', { text: '连接你的手机' }),
        h('p', { text: '在手机 kbot 的「设置 → 电脑端遥控」里查看配对码。' }),
        h('label', { text: '配对码' }), code,
        h('label', { text: '给这台电脑起个名字（手机上会显示）' }), name,
        btn, err,
        h('div', { class: 'tip', text: '配对只需要一次，之后这台电脑会记住。请只在信任的 Wi‑Fi 下使用。' }))));
    code.focus();
  }

  // ---------- 主框架 ----------

  function start() {
    renderShell();
    Promise.all([api('/api/bots'), api('/api/confirmations')]).then(function (r) {
      S.bots = r[0];
      S.confirms = r[1].map(function (c) { return { requestId: c.requestId, sessionId: c.sessionId, kind: c.kind, summary: c.summary }; });
      renderShell();
      connectWs();
      loadSessions().then(function () {
        var want = location.hash.match(/^#s=(.+)$/);
        if (want) openSession(decodeURIComponent(want[1]));
      });
      showConfirm();
      if (S.view === 'board') loadDashboard();
    }).catch(function (e) { if (e.message !== 'unauthorized') toast('加载失败：' + e.message); });
  }

  var shell = {};

  function renderShell() {
    root.replaceChildren();
    shell.dot = h('span', { class: 'dot' + (S.online ? ' on' : '') });
    shell.statusText = h('span', { text: S.online ? '已连接' : '连接中…' });
    shell.tabChat = h('button', { class: 'tab' + (S.view === 'chat' ? ' active' : ''), text: '对话', onclick: function () { setView('chat'); } });
    shell.tabBoard = h('button', { class: 'tab' + (S.view === 'board' ? ' active' : ''), text: '任务看板', onclick: function () { setView('board'); } });
    shell.banner = h('div', { class: 'banner hidden', text: '和手机的连接断开了，正在重连…' });
    shell.main = h('div', { class: 'main' });
    root.appendChild(h('div', { class: 'shell' },
      h('div', { class: 'topbar' },
        h('span', { class: 'brand', text: 'kbot 遥控' }),
        h('div', { class: 'tabs' }, shell.tabChat, shell.tabBoard),
        h('span', { class: 'spacer' }),
        h('span', { class: 'status' }, shell.dot, shell.statusText),
        h('button', { class: 'btn small', text: '退出配对', onclick: function () {
          if (confirm('退出后需要重新输入配对码才能再次连接。继续吗？')) logout(''); } })),
      shell.banner, shell.main));
    renderView();
  }

  function setOnline(on) {
    S.online = on;
    if (shell.dot) shell.dot.className = 'dot' + (on ? ' on' : '');
    if (shell.statusText) shell.statusText.textContent = on ? '已连接' : '连接中…';
    if (shell.banner) shell.banner.classList.toggle('hidden', on);
  }

  function setView(v) {
    S.view = v;
    shell.tabChat.classList.toggle('active', v === 'chat');
    shell.tabBoard.classList.toggle('active', v === 'board');
    renderView();
  }

  function renderView() {
    stopThumbTimer();
    shell.main.replaceChildren();
    if (S.view === 'chat') renderChatView();
    else renderBoardView();
  }

  // ---------- 对话页 ----------

  var chatEls = {};

  function renderChatView() {
    var layout = h('div', { class: 'chat-layout' + (S.currentId ? ' has-session' : '') });
    chatEls.layout = layout;

    var botSel = h('select', { 'aria-label': '按 bot 筛选', onchange: function () { S.filter.botId = botSel.value; loadSessions(); } },
      h('option', { value: '', text: '全部 bot' }));
    S.bots.forEach(function (b) { botSel.appendChild(h('option', { value: b.id, text: (b.avatarEmoji || '') + ' ' + b.name })); });
    botSel.value = S.filter.botId;

    var search = h('input', { type: 'search', placeholder: '搜索对话', value: S.filter.q, 'aria-label': '搜索对话' });
    search.addEventListener('input', debounce(function () { S.filter.q = search.value.trim(); loadSessions(); }, 300));

    var archived = h('input', { type: 'checkbox' });
    archived.checked = S.filter.archived !== 'exclude';
    archived.addEventListener('change', function () { S.filter.archived = archived.checked ? 'include' : 'exclude'; loadSessions(); });

    chatEls.list = h('div', { class: 'session-list' });
    layout.appendChild(h('div', { class: 'side' },
      h('div', { class: 'side-head' },
        h('div', { class: 'side-row' }, botSel, h('button', { class: 'btn primary', text: '＋ 新对话', onclick: newSessionDialog })),
        search,
        h('label', { class: 'check' }, archived, '显示已归档')),
      chatEls.list));

    chatEls.chat = h('div', { class: 'chat' });
    layout.appendChild(chatEls.chat);
    shell.main.appendChild(layout);
    renderSessionList();
    renderChat();
  }

  function loadSessions() {
    var q = '?archived=' + S.filter.archived;
    if (S.filter.botId) q += '&botId=' + encodeURIComponent(S.filter.botId);
    if (S.filter.q) q += '&q=' + encodeURIComponent(S.filter.q);
    return api('/api/sessions' + q).then(function (list) {
      S.sessions = list;
      if (S.view === 'chat') { renderSessionList(); updateChatHead(); }
    }).catch(function (e) { if (e.message !== 'unauthorized') toast(e.message); });
  }

  function renderSessionList() {
    if (!chatEls.list) return;
    chatEls.list.replaceChildren();
    if (!S.sessions.length) {
      chatEls.list.appendChild(h('div', { class: 'empty', text: S.filter.q ? '没有找到匹配的对话' : '还没有对话，点右上角「新对话」开始' }));
      return;
    }
    S.sessions.forEach(function (s) {
      chatEls.list.appendChild(h('div', { class: 'session-item' + (s.id === S.currentId ? ' active' : ''), onclick: function () { openSession(s.id); } },
        h('div', { class: 'si-top' },
          s.pinned ? h('span', { class: 'pin', text: '📌' }) : null,
          h('span', { class: 'si-title', text: s.title || '新对话' }),
          h('span', { class: 'badge ' + s.state, text: STATE_LABEL[s.state] || s.state })),
        h('div', { class: 'si-sub' },
          h('span', { text: s.botName || '已删除的 bot' }),
          s.displayMode === 'VIRTUAL' ? h('span', { text: '后台虚拟屏' }) : null,
          s.archived ? h('span', { text: '已归档' }) : null,
          h('span', { text: timeLabel(s.updatedAtMillis) })),
        s.lastPreview ? h('div', { class: 'si-preview', text: s.lastPreview }) : null));
    });
  }

  function currentSession() {
    return S.sessions.filter(function (s) { return s.id === S.currentId; })[0] || null;
  }

  function newSessionDialog() {
    if (!S.bots.length) { toast('手机上还没有 bot，请先在手机上创建一个'); return; }
    var bot = h('select', null);
    S.bots.forEach(function (b) { bot.appendChild(h('option', { value: b.id, text: (b.avatarEmoji || '') + ' ' + b.name })); });
    if (S.filter.botId) bot.value = S.filter.botId;
    var mode = h('select', null,
      h('option', { value: 'MAIN', text: '主屏（会占用手机屏幕）' }),
      h('option', { value: 'VIRTUAL', text: '后台虚拟屏（不打扰你用手机）' }));
    modal('新对话', null, [
      h('label', { text: '选择 bot' }), bot,
      h('label', { text: '操作手机时用哪块屏' }), mode,
    ], [
      { text: '取消' },
      { text: '创建', primary: true, run: function () {
        return api('/api/sessions', { method: 'POST', body: { botId: bot.value, displayMode: mode.value } }).then(function (s) {
          return loadSessions().then(function () { openSession(s.id); });
        }).catch(function (e) { toast(e.message); });
      } },
    ]);
  }

  function openSession(id) {
    S.currentId = id;
    S.raw = []; S.streaming = ''; S.liveNote = ''; S.step = null;
    try { history.replaceState(null, '', '#s=' + encodeURIComponent(id)); } catch (e) { /* 忽略 */ }
    if (S.view !== 'chat') { setView('chat'); }
    chatEls.layout && chatEls.layout.classList.add('has-session');
    renderSessionList();
    renderChat();
    var mine = id;
    api('/api/sessions/' + encodeURIComponent(id)).then(function (s) {
      var found = false;
      S.sessions = S.sessions.map(function (x) { if (x.id === s.id) { found = true; return s; } return x; });
      if (!found) S.sessions.unshift(s);
      if (S.currentId === mine) { renderSessionList(); updateChatHead(); }
    }).catch(function () {});
    api('/api/sessions/' + encodeURIComponent(id) + '/messages').then(function (r) {
      if (S.currentId !== mine) return;
      mergeMessages(r.messages);
      renderMessages(true);
    }).catch(function (e) { if (e.message !== 'unauthorized') toast(e.message); });
  }

  function renderChat() {
    var el = chatEls.chat;
    if (!el) return;
    el.replaceChildren();
    if (!S.currentId) {
      el.appendChild(h('div', { class: 'placeholder-main', text: '从左边选一个对话，或新建一个' }));
      return;
    }
    chatEls.title = h('h2');
    chatEls.badge = h('span', { class: 'badge' });
    chatEls.stop = h('button', { class: 'btn danger', text: '停止', onclick: stopCurrent });
    chatEls.messages = h('div', { class: 'messages' });
    chatEls.input = h('textarea', { rows: '1', placeholder: '发消息，Enter 发送', 'aria-label': '消息' });
    chatEls.send = h('button', { class: 'btn primary', text: '发送', onclick: sendCurrent });
    chatEls.input.addEventListener('keydown', function (e) {
      if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); sendCurrent(); }
    });
    chatEls.input.addEventListener('input', function () {
      chatEls.input.style.height = 'auto';
      chatEls.input.style.height = Math.min(chatEls.input.scrollHeight, 160) + 'px';
    });
    el.appendChild(h('div', { class: 'chat-head' },
      h('button', { class: 'btn small back', text: '‹ 返回', onclick: function () {
        S.currentId = null; chatEls.layout.classList.remove('has-session'); history.replaceState(null, '', location.pathname); renderSessionList(); renderChat();
      } }),
      chatEls.title, chatEls.badge, chatEls.stop));
    el.appendChild(chatEls.messages);
    el.appendChild(h('div', { class: 'composer' }, chatEls.input, chatEls.send));
    updateChatHead();
    renderMessages(true);
  }

  function updateChatHead() {
    var s = currentSession();
    if (!s || !chatEls.title) return;
    chatEls.title.textContent = (s.botName ? s.botName + ' · ' : '') + (s.title || '新对话');
    chatEls.badge.className = 'badge ' + s.state;
    chatEls.badge.textContent = STATE_LABEL[s.state] || s.state;
    var active = s.state === 'RUNNING' || s.state === 'AWAITING_CONFIRMATION';
    chatEls.stop.classList.toggle('hidden', !active);
    chatEls.send.disabled = active;
  }

  function sendCurrent() {
    var text = chatEls.input.value.trim();
    var s = currentSession();
    if (!text || !s) return;
    if (s.state === 'RUNNING' || s.state === 'AWAITING_CONFIRMATION') { toast('这个对话正在运行，请先停止或等它结束'); return; }
    chatEls.send.disabled = true;
    api('/api/sessions/' + encodeURIComponent(s.id) + '/send', { method: 'POST', body: { text: text } }).then(function () {
      chatEls.input.value = '';
      chatEls.input.style.height = 'auto';
      fetchNewMessages();
    }).catch(function (e) { if (e.message !== 'unauthorized') toast(e.message); }).then(updateChatHead);
  }

  function stopCurrent() {
    if (!S.currentId) return;
    api('/api/sessions/' + encodeURIComponent(S.currentId) + '/stop', { method: 'POST', body: {} })
      .catch(function (e) { if (e.message !== 'unauthorized') toast(e.message); });
  }

  // 同时有多个拉取在途时按序号去重：只接下一条该来的消息
  function mergeMessages(list) {
    var added = false;
    list.forEach(function (m) {
      if (m.index === S.raw.length) { S.raw.push(m); added = true; }
    });
    return added;
  }

  function fetchNewMessages() {
    var id = S.currentId;
    if (!id) return Promise.resolve();
    return api('/api/sessions/' + encodeURIComponent(id) + '/messages?from=' + S.raw.length).then(function (r) {
      if (S.currentId !== id) return;
      if (mergeMessages(r.messages)) {
        S.streaming = '';
        renderMessages(false);
      }
    }).catch(function () {});
  }

  // 消息渲染：助手消息里的工具调用折叠成「执行了 N 个步骤」，结果按 toolUseId 对上
  function renderMessages(forceBottom) {
    var box = chatEls.messages;
    if (!box) return;
    var nearBottom = forceBottom || box.scrollHeight - box.scrollTop - box.clientHeight < 80;
    box.replaceChildren();

    var results = {};
    S.raw.forEach(function (m) {
      m.blocks.forEach(function (b) { if (b.type === 'tool_result') results[b.toolUseId] = b; });
    });

    var bot = null;
    var s = currentSession();
    if (s) bot = S.bots.filter(function (b) { return b.id === s.botId; })[0];
    if (!S.raw.length && bot && bot.greeting) {
      box.appendChild(h('div', { class: 'msg assistant' }, h('div', { class: 'bubble greeting', text: bot.greeting })));
    }

    S.raw.forEach(function (m) {
      if (m.role === 'user') {
        var texts = m.blocks.filter(function (b) { return b.type === 'text'; }).map(function (b) { return b.text; }).join('\n');
        var images = m.blocks.filter(function (b) { return b.type === 'image'; }).length;
        var label = (images ? '[图片 ×' + images + '] ' : '') + texts;
        if (label.trim()) box.appendChild(h('div', { class: 'msg user' }, h('div', { class: 'bubble', text: label })));
        return;
      }
      var steps = [];
      function flushSteps() {
        if (!steps.length) return;
        box.appendChild(stepsBlock(steps));
        steps = [];
      }
      m.blocks.forEach(function (b) {
        if (b.type === 'text') {
          flushSteps();
          if (b.text.trim()) box.appendChild(assistantBubble(b.text));
        } else if (b.type === 'tool_use') {
          steps.push({ use: b, result: results[b.toolUseId] });
        }
      });
      flushSteps();
    });

    if (S.streaming) box.appendChild(assistantBubble(S.streaming));
    var cur = currentSession();
    var active = cur && (cur.state === 'RUNNING' || cur.state === 'AWAITING_CONFIRMATION');
    if (active) {
      var note = S.liveNote || (cur.state === 'AWAITING_CONFIRMATION' ? '等你确认' : '思考中');
      if (S.step && S.step.maxSteps) note += '（第 ' + S.step.step + '/' + S.step.maxSteps + ' 步）';
      box.appendChild(h('div', { class: 'live', text: note }));
    } else if (cur && cur.state === 'FAILED' && cur.lastError) {
      box.appendChild(h('div', { class: 'error-line', text: '出错：' + cur.lastError }));
    }
    if (nearBottom) box.scrollTop = box.scrollHeight;
  }

  function assistantBubble(text) {
    var b = h('div', { class: 'bubble' });
    b.innerHTML = KMd.render(text); // 渲染器已经转义了所有 HTML
    return h('div', { class: 'msg assistant' }, b);
  }

  function stepsBlock(steps) {
    var d = h('details', { class: 'steps' }, h('summary', { text: '执行了 ' + steps.length + ' 个步骤' }));
    steps.forEach(function (st) {
      var r = st.result;
      var cls = 'step' + (r ? (r.ok === false ? ' bad' : ' ok') : '');
      d.appendChild(h('div', { class: cls },
        h('span', { class: 'mark', text: r ? (r.ok === false ? '✕' : '✓') : '…' }),
        h('div', null,
          h('div', { text: st.use.text || st.use.name }),
          r && r.text ? h('div', { class: 'detail', text: r.text.length > 300 ? r.text.slice(0, 300) + '…' : r.text }) : null)));
    });
    return d;
  }

  var scheduleStreamRender = (function () {
    var pending = false;
    return function () {
      if (pending) return;
      pending = true;
      requestAnimationFrame(function () { pending = false; if (S.view === 'chat') renderMessages(false); });
    };
  })();

  // ---------- 确认弹窗 ----------

  var confirmOverlay = null;

  function showConfirm() {
    if (confirmOverlay) { confirmOverlay.remove(); confirmOverlay = null; }
    var c = S.confirms[0];
    if (!c) return;
    var s = S.sessions.filter(function (x) { return x.id === c.sessionId; })[0];
    function answer(approve) {
      api('/api/confirmations/' + encodeURIComponent(c.requestId), { method: 'POST', body: { approve: approve } })
        .catch(function (e) { if (e.status !== 404 && e.message !== 'unauthorized') toast(e.message); })
        .then(function () { removeConfirm(c.requestId); });
    }
    confirmOverlay = h('div', { class: 'overlay' },
      h('div', { class: 'dialog', role: 'alertdialog' },
        h('h3', { text: '需要你确认：' + (KIND_LABEL[c.kind] || '敏感操作') }),
        h('p', { class: 'body', text: c.summary }),
        h('p', { class: 'card-sub', text: '请在手机上确认。出于安全，电脑上不能同意敏感操作，只能拒绝。' }),
        s ? h('p', { class: 'card-sub', text: '来自对话：' + (s.botName ? s.botName + ' · ' : '') + s.title }) : null,
        S.confirms.length > 1 ? h('p', { class: 'card-sub', text: '还有 ' + (S.confirms.length - 1) + ' 个等着' }) : null,
        h('div', { class: 'actions' },
          h('button', { class: 'btn', text: '拒绝', onclick: function () { answer(false); } }),
          h('button', { class: 'btn primary', text: '知道了，去手机上确认', onclick: function () { removeConfirm(c.requestId); } }))));
    document.body.appendChild(confirmOverlay);
  }

  function removeConfirm(requestId) {
    S.confirms = S.confirms.filter(function (c) { return c.requestId !== requestId; });
    showConfirm();
    if (S.view === 'board') loadDashboard();
  }

  function modal(title, bodyText, bodyNodes, buttons) {
    var overlay = h('div', { class: 'overlay' });
    var actions = h('div', { class: 'actions' });
    buttons.forEach(function (b) {
      actions.appendChild(h('button', { class: 'btn' + (b.primary ? ' primary' : ''), text: b.text, onclick: function () {
        var r = b.run ? b.run() : null;
        Promise.resolve(r).then(function () { overlay.remove(); });
      } }));
    });
    var dlg = h('div', { class: 'dialog' }, h('h3', { text: title }));
    if (bodyText) dlg.appendChild(h('p', { class: 'body', text: bodyText }));
    (bodyNodes || []).forEach(function (n) { dlg.appendChild(n); });
    dlg.appendChild(actions);
    overlay.appendChild(dlg);
    overlay.addEventListener('click', function (e) { if (e.target === overlay) overlay.remove(); });
    document.body.appendChild(overlay);
    return overlay;
  }

  // ---------- 看板页 ----------

  var boardEls = {};
  var thumbTimer = null;

  function renderBoardView() {
    boardEls.displays = h('div', { class: 'displays' });
    boardEls.cards = h('div', { class: 'cards' });
    boardEls.recent = h('div', { class: 'recent' });
    shell.main.appendChild(h('div', { class: 'board' }, h('div', { class: 'board-inner' },
      h('h2', { text: '屏幕' }), boardEls.displays,
      h('h2', { text: '进行中的任务' }), boardEls.cards,
      h('h2', { text: '刚结束' }), boardEls.recent)));
    if (S.dashboard) paintBoard();
    loadDashboard();
    thumbTimer = setInterval(function () {
      if (document.hidden) return;
      loadDashboard();
    }, 3000);
  }

  function stopThumbTimer() {
    clearInterval(thumbTimer);
    thumbTimer = null;
  }

  function loadDashboard() {
    return api('/api/dashboard').then(function (d) {
      S.dashboard = d;
      if (S.view === 'board') paintBoard();
    }).catch(function () {});
  }

  function displayName(key) {
    if (key === 'main') return '主屏';
    return '后台虚拟屏 #' + key.replace('virtual:', '');
  }

  function paintBoard() {
    var d = S.dashboard;
    boardEls.displays.replaceChildren();
    if (!d.displays.length) boardEls.displays.appendChild(h('div', { class: 'display-chip', text: '没有屏幕被占用' }));
    d.displays.forEach(function (x) {
      var t = displayName(x.target) + '：' + (x.holderTitle ? x.holderTitle + ' 正在操作' : '空闲');
      if (x.queue.length) t += '，' + x.queue.length + ' 个在排队';
      boardEls.displays.appendChild(h('div', { class: 'display-chip', text: t }));
    });

    boardEls.cards.replaceChildren();
    if (!d.running.length) boardEls.cards.appendChild(h('div', { class: 'empty', text: '现在没有任务。让 bot 去操作手机，进度会出现在这里。' }));
    var keep = {};
    d.running.forEach(function (t) {
      keep[t.session.id] = true;
      boardEls.cards.appendChild(taskCard(t));
    });
    Object.keys(S.thumbs).forEach(function (id) {
      if (!keep[id]) { URL.revokeObjectURL(S.thumbs[id].url); delete S.thumbs[id]; }
    });

    boardEls.recent.replaceChildren();
    if (!d.recent.length) boardEls.recent.appendChild(h('div', { class: 'empty', text: '还没有结束的任务' }));
    d.recent.forEach(function (s) {
      boardEls.recent.appendChild(h('div', { class: 'recent-item', onclick: function () { openSession(s.id); } },
        h('span', { class: 't', text: (s.botName ? s.botName + ' · ' : '') + s.title }),
        h('span', { class: 'badge ' + s.state, text: STATE_LABEL[s.state] }),
        h('span', { class: 'card-sub', text: timeLabel(s.updatedAtMillis) })));
    });
  }

  function taskCard(t) {
    var s = t.session;
    var awaiting = s.state === 'AWAITING_CONFIRMATION';
    var bar = h('div', { class: 'progress' }, h('div', null));
    var pct = t.maxSteps ? Math.min(100, Math.round(t.step * 100 / t.maxSteps)) : 0;
    bar.firstChild.style.width = pct + '%';
    var where = t.queuePosition ? '主屏排队中，第 ' + t.queuePosition + ' 位'
      : t.display ? displayName(t.display) : '';
    var body = h('div', { class: 'card-body' },
      h('div', { class: 'card-title', text: s.title, onclick: function () { openSession(s.id); } }),
      h('div', { class: 'card-sub', text: (s.botName || '已删除的 bot') + (where ? ' · ' + where : '') }),
      t.maxSteps ? bar : null,
      h('div', { class: 'card-sub', text: t.maxSteps ? '第 ' + t.step + '/' + t.maxSteps + ' 步' : '准备中' }),
      t.note ? h('div', { class: 'card-note', text: t.note }) : null,
      t.confirmation ? h('div', { class: 'confirm-box', text: t.confirmation.summary }) : null,
      h('div', { class: 'card-actions' },
        t.confirmation ? h('span', { class: 'card-sub', text: '请在手机上确认' }) : null,
        t.confirmation ? h('button', { class: 'btn small', text: '拒绝', onclick: function () { answerFromBoard(t.confirmation.requestId, false); } }) : null,
        h('button', { class: 'btn small danger', text: '停止', onclick: function () {
          api('/api/sessions/' + encodeURIComponent(s.id) + '/stop', { method: 'POST', body: {} }).then(loadDashboard).catch(function () {});
        } })));
    var thumb = h('div', { class: 'thumb' });
    if (t.hasScreen) {
      var cached = S.thumbs[s.id];
      if (cached) thumb.appendChild(h('img', { src: cached.url, alt: '虚拟屏画面' }));
      else thumb.appendChild(h('div', { class: 'none', text: '正在取画面…' }));
      refreshThumb(s.id, thumb);
    } else {
      thumb.appendChild(h('div', { class: 'none', text: t.display === 'main' ? '主屏画面不对外显示' : '暂无画面' }));
    }
    return h('div', { class: 'card' + (awaiting ? ' awaiting' : '') }, thumb, body);
  }

  function refreshThumb(id, holder) {
    fetch('/api/sessions/' + encodeURIComponent(id) + '/screen?w=360', { headers: { Authorization: 'Bearer ' + S.token } })
      .then(function (res) {
        if (res.status === 401) { logout('配对已失效，请重新配对'); throw new Error('unauthorized'); }
        if (!res.ok) throw new Error('no screen');
        return res.blob();
      }).then(function (blob) {
        if (S.view !== 'board' || !holder.isConnected) return;
        var old = S.thumbs[id];
        var url = URL.createObjectURL(blob);
        S.thumbs[id] = { url: url };
        holder.replaceChildren(h('img', { src: url, alt: '虚拟屏画面' }));
        if (old) setTimeout(function () { URL.revokeObjectURL(old.url); }, 1000);
      }).catch(function () {
        if (holder.isConnected && !holder.querySelector('img')) holder.replaceChildren(h('div', { class: 'none', text: '暂时取不到画面' }));
      });
  }

  function answerFromBoard(requestId, approve) {
    api('/api/confirmations/' + encodeURIComponent(requestId), { method: 'POST', body: { approve: approve } })
      .catch(function (e) { if (e.status !== 404 && e.message !== 'unauthorized') toast(e.message); })
      .then(function () { removeConfirm(requestId); });
  }

  // ---------- WebSocket ----------

  function closeWs() {
    clearTimeout(S.wsTimer);
    clearInterval(S.pingTimer);
    if (S.ws) { S.ws.onclose = null; S.ws.onmessage = null; try { S.ws.close(); } catch (e) { /* 忽略 */ } }
    S.ws = null;
    setOnline(false);
  }

  function connectWs() {
    clearTimeout(S.wsTimer);
    if (!S.token) return;
    var ws = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
    S.ws = ws;
    ws.onopen = function () { ws.send(JSON.stringify({ type: 'auth', token: S.token })); };
    ws.onmessage = function (ev) {
      var msg;
      try { msg = JSON.parse(ev.data); } catch (e) { return; }
      onEvent(msg);
    };
    ws.onclose = function (ev) {
      clearInterval(S.pingTimer);
      setOnline(false);
      if (ev.code === 1008) {
        // 令牌被撤销：先确认一下是不是真的失效
        api('/api/me').then(function () { schedule(); }).catch(function () {});
        return;
      }
      schedule();
    };
    function schedule() {
      S.wsTimer = setTimeout(connectWs, S.wsBackoff);
      S.wsBackoff = Math.min(S.wsBackoff * 2, 15000);
    }
  }

  var refreshSessions = debounce(function () { loadSessions(); }, 400);
  var refreshBoard = debounce(function () { if (S.view === 'board') loadDashboard(); }, 500);

  function patchSession(id, patch) {
    S.sessions = S.sessions.map(function (s) { return s.id === id ? Object.assign({}, s, patch) : s; });
  }

  function onEvent(m) {
    switch (m.type) {
      case 'ready':
        S.wsBackoff = 1000;
        setOnline(true);
        clearInterval(S.pingTimer);
        S.pingTimer = setInterval(function () {
          if (S.ws && S.ws.readyState === 1) S.ws.send('{"type":"ping"}');
        }, 25000);
        // 断线期间可能错过了事件，重新拉一遍
        loadSessions();
        if (S.currentId) fetchNewMessages();
        if (S.view === 'board') loadDashboard();
        api('/api/confirmations').then(function (list) {
          S.confirms = list.map(function (c) { return { requestId: c.requestId, sessionId: c.sessionId, kind: c.kind, summary: c.summary }; });
          showConfirm();
        }).catch(function () {});
        break;
      case 'text_delta':
        if (m.sessionId === S.currentId) { S.streaming += m.text; scheduleStreamRender(); }
        break;
      case 'message':
        if (m.sessionId === S.currentId) fetchNewMessages();
        refreshSessions();
        refreshBoard();
        break;
      case 'state':
        patchSession(m.sessionId, { state: m.to });
        if (m.sessionId === S.currentId) {
          if (m.to === 'RUNNING' && m.from !== 'AWAITING_CONFIRMATION') { S.step = null; S.liveNote = ''; }
          if (m.to !== 'RUNNING' && m.to !== 'AWAITING_CONFIRMATION') { S.liveNote = ''; S.step = null; }
          updateChatHead();
          renderMessages(false);
          if (m.to === 'FAILED') loadSessions();
        }
        if (S.view === 'chat') renderSessionList();
        refreshBoard();
        break;
      case 'tool_started':
        if (m.sessionId === S.currentId) { S.liveNote = m.summary || m.name; renderMessages(false); }
        break;
      case 'tool_finished':
        if (m.sessionId === S.currentId) { S.liveNote = ''; }
        break;
      case 'progress':
        if (m.sessionId === S.currentId) { S.step = { step: m.step, maxSteps: m.maxSteps }; if (m.note) S.liveNote = m.note; renderMessages(false); }
        refreshBoard();
        break;
      case 'confirmation':
        if (!S.confirms.some(function (c) { return c.requestId === m.requestId; })) {
          S.confirms.push({ requestId: m.requestId, sessionId: m.sessionId, kind: m.kind, summary: m.summary });
        }
        if (!confirmOverlay) showConfirm();
        refreshBoard();
        break;
      case 'confirmation_resolved':
        removeConfirm(m.requestId);
        break;
      case 'sessions_changed':
        refreshSessions();
        refreshBoard();
        break;
      case 'display':
        refreshBoard();
        break;
      default:
        break;
    }
  }

  // ---------- 启动 ----------

  S.token = loadToken();
  if (S.token) start();
  else renderPair('');
})();
