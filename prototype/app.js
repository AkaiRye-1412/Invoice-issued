/* 发票 PDF 抓取工具 · 页面原型
 * 仅演示交互与状态流转，不连接任何服务端。
 */

const $ = (id) => document.getElementById(id);

// ---------- 配置相关 ----------
const CONFIG_FIELDS = [
  'mailAccount', 'authCode', 'senders', 'keywords',
  'dateFrom', 'dateTo', 'saveDir'
];

const DEFAULTS = {
  mailAccount: '88888888@qq.com',
  authCode: '',
  senders: 'invoice@meituan.com, service@sina.com',
  keywords: '发票',
  dateFrom: '',
  dateTo: '',
  saveDir: 'D:\\发票\\2026'
};

/* 已保存的配置快照（模拟后端库中的当前值） */
let savedConfig = { ...DEFAULTS };
let savedSnapshot = JSON.stringify(readForm());
let running = false;

function readForm() {
  const o = {};
  CONFIG_FIELDS.forEach((f) => { o[f] = $(f).value.trim(); });
  return o;
}

function writeForm(cfg) {
  CONFIG_FIELDS.forEach((f) => { $(f).value = cfg[f] ?? ''; });
}

function isDirty() {
  return JSON.stringify(readForm()) !== savedSnapshot;
}

// 邮箱账号变了 → 授权码必须重填，输入框保持必填（评审 D4）
function updateAuthHint() {
  // 模拟 hasAuthCode：页面初始状态默认已有保存好的授权码（后端不回显明文）
  const hasAuth = true;
  const changed = $('mailAccount').value.trim() !== savedConfig.mailAccount;
  $('authCode').placeholder = changed
    ? '更换邮箱后必须重新填写'
    : (hasAuth ? '已保存，留空则不变' : '填写 IMAP 授权码');
  $('authNote').hidden = !changed;
}

// 配置变更 → 提示未保存
function markDirty() {
  updateAuthHint();
  const current = JSON.stringify(readForm());
  const el = $('saveState');
  if (current === savedSnapshot) {
    el.textContent = '配置已保存';
    el.classList.remove('changed');
  } else {
    el.textContent = '有未保存的修改';
    el.classList.add('changed');
  }
}

// ---------- 校验 ----------
function validate() {
  const cfg = readForm();
  const errors = [];

  const mail = $('mailAccount');
  const code = $('authCode');
  mail.classList.remove('error');
  code.classList.remove('error');

  if (!cfg.mailAccount) errors.push('请填写邮箱地址');
  else if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(cfg.mailAccount)) {
    mail.classList.add('error');
    errors.push('邮箱地址格式不正确');
  }

  // 授权码留空 = 保持已保存的密文不变；仅当"更换邮箱账号"时强制重填（评审 D4）
  const mailChanged = cfg.mailAccount !== savedConfig.mailAccount;
  if (!cfg.authCode && mailChanged) {
    code.classList.add('error');
    errors.push('更换邮箱后必须重新填写授权码');
  }

  if (!cfg.saveDir) errors.push('请选择保存目录');

  if (cfg.dateFrom && cfg.dateTo && cfg.dateFrom > cfg.dateTo) {
    errors.push('起始日期不能晚于结束日期');
  }

  return errors;
}

// ---------- Toast ----------
function toast(msg, type = '') {
  let wrap = document.querySelector('.toast-wrap');
  if (!wrap) {
    wrap = document.createElement('div');
    wrap.className = 'toast-wrap';
    document.body.appendChild(wrap);
  }
  const t = document.createElement('div');
  t.className = 'toast ' + type;
  t.textContent = msg;
  wrap.appendChild(t);
  setTimeout(() => {
    t.classList.add('fade');
    setTimeout(() => t.remove(), 300);
  }, 2400);
}

// ---------- 状态栏 ----------
function setStatus(text, isError = false) {
  const el = $('statusText');
  el.textContent = text;
  el.classList.toggle('error', isError);
}

// ---------- 抓取流程（模拟） ----------
let abortFlag = false;

const LINES_OK = ['发票.pdf', '电子发票_20261112.pdf', '住宿费增值税专用发票.pdf'];
const LINES_FAIL = ['附件过大超时.pdf', '网络中断时未完成的发票.pdf'];

/* 中止状态：true 表示用户点了「停止抓取」，用于区分"用户中止"与"连接中断" */
let userStopped = false;

function buildTaskList() {
  // 模拟一轮扫描：命中若干邮件，部分已抓过（跳过），部分成功，少量失败
  const total = 12;
  return Array.from({ length: total }, (_, i) => {
    if (i < 3) return { type: 'skip', name: `已抓过_${i + 1}.pdf` };
    if (i === total - 1) return { type: 'fail', name: LINES_FAIL[i % LINES_FAIL.length] };
    return { type: 'ok', name: LINES_OK[i % LINES_OK.length] };
  });
}

const logEntries = [];

function addLog(level, text) {
  logEntries.push({ level, text });
}

async function runGrab() {
  const errs = validate();
  if (errs.length) {
    toast(errs[0], 'err');
    setStatus(errs[0], true);
    return;
  }

  running = true;
  abortFlag = false;
  userStopped = false;
  logEntries.length = 0;

  // 中止后再次开始时，按钮要从「正在停止…」恢复为「停止抓取」
  const startBtn = $('startBtn');
  startBtn.disabled = false;
  startBtn.textContent = '停止抓取';
  startBtn.classList.add('stop-mode');

  $('emptyHint').hidden = true;
  $('progressBlock').hidden = false;
  $('resultSummary').hidden = true;

  const fill = $('progressFill');
  fill.className = 'progress-fill';
  fill.style.width = '0%';

  const cfg = readForm();
  addLog('info', `开始抓取 · 账户 ${cfg.mailAccount}`);
  addLog('info', `筛选：发件人=[${cfg.senders || '不限'}] 关键词=[${cfg.keywords || '不限'}] 时间=[${cfg.dateFrom || '不限'} ~ ${cfg.dateTo || '不限'}]`);
  addLog('info', `保存目录：${cfg.saveDir}（按 年/月 归档）`);

  // 阶段零：保存目录预检（R23）——整体不可用则直接中止，不开始下载
  $('stageText').textContent = '检查保存目录…';
  $('countText').textContent = '—';
  await sleep(500);

  if (cfg.saveDir.includes('已拔出')) {
    addLog('fail', `[预检失败] 保存目录不可写：${cfg.saveDir}`);
    finishPrecheckFail(cfg.saveDir);
    return;
  }
  if (abortFlag) {
    // 预检阶段就点了停止：不进入连接，直接走中止收尾（三种中止统一归中）
    $('stageText').textContent = '已取消，本轮未开始';
    addLog('info', '[停止] 在预检阶段取消，本轮未开始抓取');
    finish(0, 0, 0, true);
    return;
  }
  fill.style.width = '8%';
  addLog('info', '保存目录预检通过');

  // 阶段一：连接与扫描（每阶段边界都检查中止信号，对应状态机 2.3）
  const stages = [
    { label: '连接邮箱（IMAP）…', pct: 18 },
    { label: '扫描收件箱并筛选邮件…', pct: 30 },
  ];
  for (const s of stages) {
    if (abortFlag) break;
    $('stageText').textContent = s.label;
    $('countText').textContent = '0 / 0';
    await sleep(600);
    fill.style.width = s.pct + '%';
  }
  if (abortFlag) {
    addLog('info', '[停止] 在扫描阶段中止；未处理到的邮件不写记录、不计失败');
    finish(0, 0, 0, true);
    return;
  }

  const tasks = buildTaskList();
  const total = tasks.length;
  let ok = 0, fail = 0, skip = 0;

  $('stageText').textContent = '下载附件…';
  setStatus('抓取中…');

  for (let i = 0; i < total; i++) {
    if (abortFlag) {
      // 中止：未处理到的邮件不写记录、不计失败（R22）。注意这里不能与"跳过（已抓过）"混用 —— 未处理项不计入 skip 汇总
      addLog('info', `[未处理] 剩余 ${total - i} 个 PDF 本轮未处理，下次运行自动补上`);
      break;
    }

    const t = tasks[i];
    $('countText').textContent = `${i + 1} / ${total}`;
    fill.style.width = (30 + 65 * ((i + 1) / total)) + '%';

    await sleep(320);

    if (t.type === 'ok') {
      ok++;
      addLog('ok', `[成功] ${t.name} → 已保存`);
    } else if (t.type === 'skip') {
      skip++;
      addLog('skip', `[跳过] ${t.name} → 本地记录已存在`);
    } else {
      fail++;
      addLog('fail', `[失败] ${t.name} → 下载失败，下轮自动重试`);
    }
  }

  finish(ok, fail, skip, abortFlag);
}

// 保存目录整体不可用：中止并提示，不开始下载（R23）
function finishPrecheckFail(dir) {
  running = false;
  const startBtn = $('startBtn');
  startBtn.disabled = false;
  startBtn.textContent = '开始抓取';
  startBtn.classList.remove('stop-mode');

  const fill = $('progressFill');
  fill.className = 'progress-fill aborted';
  $('progressBlock').hidden = false;
  $('stageText').textContent = '保存目录不可写，本轮中止';
  $('resultSub').textContent = '已中止';
  setStatus(`保存目录不可用：${dir}`, true);
  toast('保存目录不可用（不存在或无写入权限），请重新选择后再抓取', 'err');
}

function finish(ok, fail, skip, aborted) {
  running = false;
  const fill = $('progressFill');
  const startBtn = $('startBtn');
  startBtn.disabled = false;
  startBtn.textContent = '开始抓取';
  startBtn.classList.remove('stop-mode');

  // 用户主动中止 ≠ 连接中断，两种提示不同（R22 / R20）
  const byUser = userStopped;
  userStopped = false;

  $('okNum').textContent = ok;
  $('failNum').textContent = fail;
  $('skipNum').textContent = skip;
  $('resultSummary').hidden = false;

  if (aborted) {
    // 中断时保留进度条，让用户看清停在哪；未处理项不计入汇总（成功+失败+跳过 ≤ 命中总数）
    $('progressBlock').hidden = false;
    if (byUser) {
      fill.className = 'progress-fill';
      $('stageText').textContent = '已手动停止，本轮中止';
      $('resultSub').textContent = '已停止';
      setStatus('已手动停止；已完成的保留，未处理的下次自动补上', false);
      addLog('info', '[停止] 用户中止本轮；未处理到的邮件不写记录、不计失败，下次运行自动补上');
      toast('已停止：已下载的保留，未处理的下次会自动补上', 'warn');
    } else {
      fill.className = 'progress-fill aborted';
      $('stageText').textContent = '连接中断，本轮已中止';
      $('resultSub').textContent = '已中止';
      setStatus('连接中断，已完成部分已保留', true);
      addLog('fail', '[中止] 与邮箱的连接中断，本轮停止；已完成的文件不受影响');
      toast('连接中断，本轮已中止；已下载的文件已保留，可稍后重跑', 'err');
    }
  } else {
    // 正常完成：收起进度条，只留汇总
    $('progressBlock').hidden = true;
    fill.className = 'progress-fill done';
    $('stageText').textContent = '抓取完成';
    $('resultSub').textContent = '抓取完成';
    setStatus(`抓取完成：成功 ${ok}，失败 ${fail}，跳过 ${skip}`);
    addLog('info', `完成：成功 ${ok}，失败 ${fail}，跳过 ${skip}`);
    if (fail > 0) toast(`完成：成功 ${ok} 个，失败 ${fail} 个（详见日志）`, 'warn');
    else toast(`完成：成功下载 ${ok} 个 PDF`, 'ok');
  }

  $('emptyHint').hidden = true;
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
}

// ---------- 弹层 ----------
function openModal(title, bodyHtml, footHtml = '') {
  const mask = document.createElement('div');
  mask.className = 'modal-mask';
  mask.innerHTML = `
    <div class="modal" role="dialog">
      <div class="modal-head">
        <span>${title}</span>
        <button class="modal-close" type="button" aria-label="关闭">✕</button>
      </div>
      <div class="modal-body">${bodyHtml}</div>
      ${footHtml ? `<div class="modal-foot">${footHtml}</div>` : ''}
    </div>`;
  document.body.appendChild(mask);

  const close = () => mask.remove();
  mask.querySelector('.modal-close').onclick = close;
  mask.onclick = (e) => { if (e.target === mask) close(); };
  document.addEventListener('keydown', function esc(e) {
    if (e.key === 'Escape') { close(); document.removeEventListener('keydown', esc); }
  });

  return { mask, close };
}

// 目录选择
const FOLDER_TREE = [
  { path: 'D:\\发票\\2026', label: '发票 / 2026' },
  { path: 'D:\\发票\\2025', label: '发票 / 2025' },
  { path: 'C:\\Users\\Administrator\\Documents\\报销', label: '文档 / 报销' },
  { path: 'E:\\财务资料\\发票归档', label: '财务资料 / 发票归档' },
];

function openFolderPicker() {
  let selected = $('saveDir').value;
  const list = FOLDER_TREE.map(
    (f) => `<li class="folder-item ${f.path === selected ? 'active' : ''}" data-path="${f.path}">
              <span class="folder-icon">📁</span><span>${f.label}</span>
            </li>`
  ).join('');

  const { mask, close } = openModal(
    '选择保存目录',
    `<ul class="folder-list">${list}</ul>
     <div class="path-input-row">
       <input type="text" id="manualPath" placeholder="或直接输入目录路径" value="${selected}">
     </div>`,
    `<button class="ghost-btn" data-act="cancel">取消</button>
     <button class="primary-btn" data-act="ok" style="height:36px;padding:0 18px">确定</button>`
  );

  mask.querySelectorAll('.folder-item').forEach((el) => {
    el.onclick = () => {
      selected = el.dataset.path;
      mask.querySelectorAll('.folder-item').forEach((x) => x.classList.remove('active'));
      el.classList.add('active');
      mask.querySelector('#manualPath').value = selected;
    };
  });

  mask.querySelector('[data-act="cancel"]').onclick = close;
  mask.querySelector('[data-act="ok"]').onclick = () => {
    const manual = mask.querySelector('#manualPath').value.trim();
    const finalPath = manual || selected;
    if (!finalPath) { toast('请选择一个目录', 'err'); return; }
    const dirChanged = finalPath !== savedConfig.saveDir;
    $('saveDir').value = finalPath;
    markDirty();
    setStatus('保存目录已更新');
    // 去重按保存目录隔离：换目录后已抓过的附件会在新目录重新下载一份（04 §3.3 规则 2）
    toast(dirChanged
      ? `保存目录已设置为 ${finalPath}（新目录下已抓过的附件会重新下载一次）`
      : `保存目录已设置为 ${finalPath}`, dirChanged ? 'warn' : 'ok');
    close();
  };
}

// 日志查看
function openLog() {
  if (!logEntries.length) {
    openModal('日志文件', '<p style="color:#6b7685">本轮还没有产生日志。先点击「开始抓取」。</p>');
    return;
  }
  const html = logEntries
    .map((e) => {
      const cls = { ok: 'log-ok', fail: 'log-fail', skip: 'log-skip', info: 'log-info' }[e.level] || '';
      const icon = { ok: '✓', fail: '✗', skip: '-', info: 'i' }[e.level] || '';
      return `<span class="${cls}">${icon} ${escapeHtml(e.text)}</span>`;
    })
    .join('\n');

  const { mask } = openModal(
    '本轮日志',
    `<div class="log-box">${html}</div>`,
    `<button class="ghost-btn" data-act="close">关闭</button>`
  );
  mask.querySelector('[data-act="close"]').onclick = () => mask.remove();
}

function escapeHtml(s) {
  return s.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
}

// ---------- 演示：模拟断线 ----------
function simulateBreak() {
  if (!running) {
    toast('当前没有进行中的抓取任务，无法模拟断线', 'warn');
    return;
  }
  abortFlag = true;
  userStopped = false; // 断线属于 R20，不是用户中止
  toast('模拟：网络连接中断…', 'err');
}

// 用户点击「停止抓取」（R22）
function stopGrab() {
  if (!running) return;
  abortFlag = true;
  userStopped = true;
  $('startBtn').disabled = true;
  $('startBtn').textContent = '正在停止…';
  setStatus('正在停止…');
}

// ---------- 事件绑定 ----------
function bindEvents() {
  CONFIG_FIELDS.forEach((f) => {
    $(f).addEventListener('input', () => {
      markDirty();
      $(f).classList.remove('error');
    });
  });

  $('togglePwd').onclick = (e) => {
    const input = $('authCode');
    const isPwd = input.type === 'password';
    input.type = isPwd ? 'text' : 'password';
    e.target.textContent = isPwd ? '隐藏' : '显示';
  };

  $('pickDirBtn').onclick = openFolderPicker;
  $('openLogBtn').onclick = openLog;

  $('saveBtn').onclick = () => {
    const errs = validate();
    if (errs.length) { toast(errs[0], 'err'); setStatus(errs[0], true); return; }
    const cfg = readForm();
    savedConfig = { ...cfg };
    // 已保存的授权码以"留空 = 沿用原值"表示（后端只回 hasAuthCode，不回明文）
    $('authCode').value = '';
    savedSnapshot = JSON.stringify(readForm());
    markDirty();
    toast('配置已保存', 'ok');
    setStatus('配置已保存');
  };

  $('resetBtn').onclick = () => {
    writeForm(DEFAULTS);
    markDirty();
    toast('已恢复默认配置（未保存）', 'warn');
  };

  // 同一个按钮两种角色：空闲时「开始抓取」，抓取中变「停止抓取」（U5 / R22）
  $('startBtn').onclick = () => {
    if (running) { stopGrab(); return; }
    // Q1 已确认：未保存的修改不静默生效，先提示保存（对应 start 只用已保存配置）
    if (isDirty()) {
      toast('有未保存的配置修改，请先「保存配置」再开始抓取', 'warn');
      setStatus('请先保存配置', true);
      return;
    }
    runGrab();
  };

  // 演示辅助：Ctrl+Alt+B 模拟中途断线
  document.addEventListener('keydown', (e) => {
    if (e.ctrlKey && e.altKey && e.key.toLowerCase() === 'b') simulateBreak();
  });

  // 页面加载时的状态
  markDirty();
  setStatus('就绪');
}

bindEvents();
