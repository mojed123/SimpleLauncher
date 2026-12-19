/* 简易桌面 · 设备后台脚本（lede 风格重构版） */
var PAGES = 5;
var PAGE_TITLES = ['首页', 'WiFi 设置', '网页投屏', '应用管理', '短信与转发'];
var screenTimer = null, screenRunning = false;
var touchStart = null, longPressTimer = null;
var screenCfg = { display: 0, rotation: 0, background: true };
var updateInfo = null, updateTimer = null;

function toast(t) {
  var e = document.getElementById('toast');
  if (!e) return;
  e.textContent = t;
  e.style.opacity = 1;
  clearTimeout(e._t);
  e._t = setTimeout(function () { e.style.opacity = 0; }, 2600);
}
function esc(s) {
  return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;')
    .replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}
function showTab(i) {
  for (var n = 0; n < PAGES; n++) {
    var pg = document.getElementById('page' + n);
    if (pg) pg.style.display = (n === i ? 'block' : 'none');
    var tab = document.getElementById('tab' + n);
    if (tab) tab.className = 'nav-item' + (n === i ? ' active' : '');
  }
  var title = document.getElementById('pageTitle');
  if (title) title.textContent = PAGE_TITLES[i] || '设备后台';
  var sj = document.getElementById('subJumps');
  if (sj) sj.style.display = (i === 0 ? '' : 'none');
  if (i === 0) showSub('sub-home', '');
}
/* 首页子页切换：每个跳转按钮对应一个独立节点（子页），只显示所选那个 */
function showSub(id, label) {
  var pages = document.querySelectorAll('.subpage');
  for (var i = 0; i < pages.length; i++) {
    pages[i].style.display = (pages[i].id === id ? '' : 'none');
  }
  var pills = document.querySelectorAll('.sub-jumps .pill');
  for (var j = 0; j < pills.length; j++) {
    pills[j].className = 'pill' + (pills[j].getAttribute('data-sub') === id ? ' active' : '');
  }
  var t = document.getElementById('pageTitle');
  if (t) t.textContent = '首页' + (label ? ' · ' + label : '');
  window.scrollTo(0, 0);
}
function jumpSec(btn, id) {
  showSub(id, btn ? btn.textContent : '');
}
function setSw(btn, on) { if (btn) btn.className = 'switch' + (on ? ' on' : ''); }
function sigBar(l) {
  var p = Math.max(0, Math.min(4, Math.round(l)));
  var s = '';
  for (var i = 0; i < 4; i++) s += (i < p ? '●' : '○');
  return s;
}
function cell(k, v) {
  return '<div class="cell"><b>' + esc(k) + '</b><span>' + esc(v) + '</span></div>';
}
function fmtMB(kb) {
  if (!kb) return '0 MB';
  var mb = kb / 1024;
  return mb >= 1024 ? (mb / 1024).toFixed(1) + ' GB' : Math.round(mb) + ' MB';
}
function fmtBytes(b) {
  if (!b || b < 0) return '0 MB';
  var mb = b / 1048576;
  return mb >= 1024 ? (mb / 1024).toFixed(1) + ' GB' : Math.round(mb) + ' MB';
}
/* 总量显示用：保留两位小数（3.64 GB） */
function fmtGB2(b) {
  if (!b || b < 0) return '0 MB';
  var mb = b / 1048576;
  return mb >= 1024 ? (mb / 1024).toFixed(2) + ' GB' : Math.round(mb) + ' MB';
}

/* ---------- 资源仪表盘（环形进度） ---------- */
var GAUGE_C = 2 * Math.PI * 42;
function setGauge(id, pct, val, unit, sub, color) {
  var arc = document.getElementById('g' + id + 'Arc');
  var v = document.getElementById('g' + id + 'Val');
  var u = document.getElementById('g' + id + 'Unit');
  var s = document.getElementById('g' + id + 'Sub');
  pct = Math.max(0, Math.min(100, Number(pct) || 0));
  if (arc) {
    arc.style.strokeDasharray = (GAUGE_C * pct / 100).toFixed(2) + ' ' + GAUGE_C.toFixed(2);
    if (color) arc.setAttribute('stroke', color);
  }
  if (v) v.textContent = (val === null || val === undefined || val === '') ? '—' : val;
  if (u) u.textContent = unit || '';
  if (s) s.textContent = sub || '';
}
function refreshDash() {
  loadMetrics();
  loadDevice();
  toast('已刷新');
}

/* ---------- 设备信息 ---------- */
async function loadDevice() {
  try {
    var d = await (await fetch('/device')).json();
    var sig = (d.signalDbm === null) ? '无信号' : (d.signalDbm + ' dBm · ' + sigBar(d.signalLevel));
    var h = cell('信号强度', sig) + cell('网络制式', d.networkType) + cell('运营商', d.operator)
      + cell('VoLTE', d.volte || '未知')
      + cell('IMEI', d.imei) + cell('WiFi SSID', d.ssid) + cell('MAC 地址', d.mac)
      + cell('设备型号', d.model) + cell('Android 版本', d.android)
      + cell('Root 权限', d.root ? '已获取' : '未获取') + cell('Magisk 版本', d.magisk)
      + cell('飞行模式', d.airplaneMode ? '已开启' : '已关闭')
      + cell('无障碍服务', d.accessibilityEnabled ? '已开启' : '未开启');
    var devBox = document.getElementById('deviceInfo');
    if (devBox) devBox.innerHTML = h;
    var about = cell('基带版本', d.baseband) + cell('设备型号', d.model) + cell('厂商', d.manufacturer)
      + cell('硬件平台', d.hardware) + cell('内核版本', d.kernel) + cell('Android 版本', d.android)
      + cell('设备类别（APK 识别）', d.deviceLabel || '未知')
      + cell('VoLTE 检测', (d.volte || '未知') + '（' + (d.volteDetail || '') + '）');
    document.getElementById('aboutInfo').innerHTML = about;
    setSw(document.getElementById('wifiSw'), d.wifiEnabled);
    setSw(document.getElementById('dataSw'), d.dataEnabled);
    setSw(document.getElementById('dataAutoSw'), d.dataAuto);
    setSw(document.getElementById('apSw'), d.wifiApEnabled);
    setSw(document.getElementById('stayonSw'), d.screenAlwaysOn);
    setSw(document.getElementById('airplaneSw'), d.airplaneMode);
    setSw(document.getElementById('autocloseSw'), d.autoCloseAirplane);
    document.getElementById('wifiState').textContent = d.wifiEnabled ? ('已连接 ' + (d.ssid || '')) : '已关闭';
    document.getElementById('dataState').textContent = d.dataEnabled ? '已开启' : '已关闭';
    document.getElementById('dataAutoState').textContent = d.dataAuto ? '已开启' : '已关闭';
    document.getElementById('apState').textContent = d.wifiApEnabled ? '已开启' : '已关闭';
    document.getElementById('stayonState').textContent = d.screenAlwaysOn ? '已常亮' : '系统默认';
    document.getElementById('airplaneState').textContent = d.airplaneMode ? '已开启' : '已关闭';
    document.getElementById('autocloseState').textContent = autoCloseText(d.autoCloseAirplane, d.autoCloseUserSet, d.deviceLabel);
    var rb = document.getElementById('rootBadge');
    rb.className = 'badge ' + (d.root ? 'ok' : 'no');
    rb.textContent = d.root ? '已获取 Root 权限' : '未获取 Root 权限';
    document.getElementById('modeAp').className = 'mode-btn' + (d.wifiApEnabled ? ' active' : '');
    document.getElementById('modeSta').className = 'mode-btn' + (!d.wifiApEnabled ? ' active' : '');
    document.getElementById('simSlot0').className = 'mode-btn' + (d.simSlot === 0 ? ' active' : '');
    document.getElementById('simSlot1').className = 'mode-btn' + (d.simSlot === 1 ? ' active' : '');
    document.getElementById('simState').textContent = '当前卡：' + (d.simSlot === 0 ? '卡一（外置）' : (d.simSlot === 1 ? '卡二（内置）' : '未知'));
    /* 首页顶部状态卡与趋势图 */
    var netStat = document.getElementById('netStat');
    if (netStat) netStat.textContent = d.airplaneMode ? '飞行模式' : ((d.networkType || '未知') + (d.operator ? ' · ' + d.operator : ''));
    var ifW = document.getElementById('ifWifi');
    if (ifW) ifW.textContent = d.wifiEnabled ? (d.ssid || '已开启') : '已关闭';
    var ifD = document.getElementById('ifData');
    if (ifD) ifD.textContent = d.dataEnabled ? (d.networkType || '已开启') : '已关闭';
    var sf = document.getElementById('sigFill');
    if (sf) sf.style.width = (d.signalDbm === null ? 0 : Math.max(0, Math.min(100, Math.round((d.signalDbm + 125) / 55 * 100)))) + '%';
    var sv = document.getElementById('sigVal');
    if (sv) sv.textContent = d.signalDbm === null ? '无信号' : (d.signalDbm + ' dBm · 强度 ' + d.signalLevel + '/4');
    /* 资源仪表盘：信号 */
    var sp = d.signalDbm === null ? 0 : Math.max(0, Math.min(100, Math.round((d.signalDbm + 125) / 55 * 100)));
    var sColor = d.signalDbm === null ? '#9aa3b8' : (d.signalLevel <= 1 ? '#ef4444' : (d.signalLevel === 2 ? '#f59e0b' : '#5b6bfa'));
    setGauge('Sig', sp, d.signalDbm === null ? '无' : String(d.signalDbm), 'dBm',
      d.signalDbm === null ? '无信号' : ('强度 ' + d.signalLevel + '/4 · ' + (d.networkType || '未知')), sColor);
  } catch (e) {
    var box = document.getElementById('deviceInfo');
    if (box) box.innerHTML = '<div class="muted">读取失败</div>';
  }
}
async function loadMetrics() {
  try {
    var m = await (await fetch('/system/metrics')).json();
    var cf = document.getElementById('cpuFill'), cv = document.getElementById('cpuVal');
    if (cf) cf.style.width = (m.cpuPct || 0) + '%';
    if (cv) cv.textContent = (m.cpuPct || 0) + '% · 负载 ' + m.load1 + '（' + m.cores + ' 核）';
    var mf = document.getElementById('memFill'), mv = document.getElementById('memVal');
    if (mf) mf.style.width = (m.memPct || 0) + '%';
    if (mv) mv.textContent = (m.memPct || 0) + '% · ' + fmtMB(m.memUsed) + ' / ' + fmtMB(m.memTotal);
    var ut = document.getElementById('metaUptime');
    if (ut) ut.textContent = m.uptime || '—';
    /* 资源仪表盘：CPU / 运存 / 储存 / 温度 / 电量 */
    setGauge('Cpu', m.cpuPct || 0, (m.cpuPct || 0) + '', '%',
      '负载 ' + m.load1 + ' · ' + m.cores + ' 核',
      (m.cpuPct || 0) >= 85 ? '#ef4444' : ((m.cpuPct || 0) >= 60 ? '#f59e0b' : '#38bdf8'));
    setGauge('Mem', m.memPct || 0, (m.memPct || 0) + '', '%',
      fmtMB(m.memUsed) + ' / ' + fmtMB(m.memTotal),
      (m.memPct || 0) >= 85 ? '#ef4444' : ((m.memPct || 0) >= 65 ? '#f59e0b' : '#8b5cf6'));
    var stTotal = Number(m.storageTotal) || 0;
    var stUsed = Number(m.storageUsed) || 0;
    var stFree = Number(m.storageFree);
    if (isNaN(stFree)) stFree = Math.max(0, stTotal - stUsed);
    stFree = Math.max(0, stFree);
    var stRemainPct = stTotal > 0 ? Math.max(0, Math.min(100, Math.round(stFree * 100 / stTotal))) : 0;
    setGauge('Store', stRemainPct, stTotal > 0 ? stRemainPct + '' : '—', '%',
      stTotal > 0 ? ('剩余 ' + fmtBytes(stFree) + ' / ' + fmtGB2(stTotal)) : '读取不到',
      stRemainPct <= 10 ? '#ef4444' : (stRemainPct <= 30 ? '#f59e0b' : '#22c55e'));
    var hasT = m.tempC !== null && m.tempC !== undefined && m.tempC > 0;
    var tPct = hasT ? Math.max(0, Math.min(100, Math.round((m.tempC - 20) / 70 * 100))) : 0;
    var tSub = hasT ? (m.batteryTemp > 0 ? ('电池 ' + m.batteryTemp + ' °C') : '系统传感器') : '读取不到传感器';
    setGauge('Temp', tPct, hasT ? m.tempC + '' : '—', '°C', tSub,
      hasT && m.tempC >= 65 ? '#ef4444' : (hasT && m.tempC >= 50 ? '#f59e0b' : '#f97316'));
    var hasB = m.batteryPct !== null && m.batteryPct !== undefined && m.batteryPct >= 0;
    var bSub = !hasB ? '未知' : (m.charging ? '充电中' : '未充电');
    setGauge('Bat', hasB ? m.batteryPct : 0, hasB ? m.batteryPct + '' : '—', '%', bSub,
      !hasB ? '#9aa3b8' : (m.charging ? '#38bdf8' : (m.batteryPct <= 20 ? '#ef4444' : '#22c55e')));
    var ds = document.getElementById('dashSub');
    if (ds) {
      var now = new Date();
      var hh = ('0' + now.getHours()).slice(-2), mm = ('0' + now.getMinutes()).slice(-2), ss = ('0' + now.getSeconds()).slice(-2);
      ds.textContent = '实时采样 · 更新于 ' + hh + ':' + mm + ':' + ss;
    }
  } catch (e) {
    var cv2 = document.getElementById('cpuVal');
    if (cv2) cv2.textContent = '读取失败';
  }
}
async function toggleWifi() {
  var b = document.getElementById('wifiSw');
  try {
    var w = await (await fetch('/wifi/toggle')).json();
    setSw(b, w.enabled);
    document.getElementById('wifiState').textContent = w.enabled ? ('已连接 ' + (w.ssid || '')) : '已关闭';
    toast(w.enabled ? 'WiFi 已开启' : 'WiFi 已关闭');
  } catch (e) { toast('操作失败'); }
}
async function toggleData() {
  var b = document.getElementById('dataSw');
  try {
    var d = await (await fetch('/data/toggle')).json();
    setSw(b, d.enabled);
    document.getElementById('dataState').textContent = d.enabled ? '已开启' : '已关闭';
    toast(d.enabled ? '数据已开启' : '数据已关闭');
  } catch (e) { toast('操作失败'); }
}
async function toggleDataAuto() {
  var b = document.getElementById('dataAutoSw');
  var cur = b.className.indexOf('on') >= 0;
  try {
    var d = await (await fetch('/data/auto?on=' + (!cur))).json();
    setSw(b, d.auto);
    document.getElementById('dataAutoState').textContent = d.auto ? '已开启' : '已关闭';
    toast(d.auto ? '已开启自动关流量' : '已关闭自动关流量');
  } catch (e) { toast('操作失败'); }
}
async function toggleAp() {
  var b = document.getElementById('apSw');
  toast('切换热点中…');
  try {
    var d = await (await fetch('/wifi/ap/toggle')).json();
    setSw(b, d.enabled);
    document.getElementById('apState').textContent = d.enabled ? '已开启' : '已关闭';
    toast(d.enabled ? '热点已开启' : '热点已关闭');
    setTimeout(loadDevice, 1200);
  } catch (e) { toast('操作失败'); }
}
async function toggleStayOn() {
  var b = document.getElementById('stayonSw');
  var cur = b.className.indexOf('on') >= 0;
  toast(cur ? '关闭常亮中…' : '开启常亮中…');
  try {
    var d = await (await fetch('/screen/stayon?on=' + (!cur))).json();
    setSw(b, d.alwaysOn);
    document.getElementById('stayonState').textContent = d.alwaysOn ? '已常亮' : '系统默认';
    toast(d.alwaysOn ? '已强制常亮' : '已恢复系统默认');
  } catch (e) { toast('操作失败'); }
}
async function toggleAirplane() {
  var b = document.getElementById('airplaneSw');
  var cur = b.className.indexOf('on') >= 0;
  toast(cur ? '关闭飞行模式中…' : '开启飞行模式中…');
  try {
    var d = await (await fetch('/airplane/toggle')).json();
    setSw(b, d.on);
    document.getElementById('airplaneState').textContent = d.on ? '已开启' : '已关闭';
    toast(d.on ? '飞行模式已开启' : '飞行模式已关闭');
    if (!d.ok) toast(d.msg || '');
  } catch (e) { toast('操作失败'); }
}
function autoCloseText(auto, userSet, label) {
  if (auto) return userSet ? '已开启 · 手动' : '已开启 · 设备默认';
  return userSet ? '已关闭 · 手动' : '已关闭 · ' + (label || '非纸盒设备') + ' 默认';
}
async function toggleAutoClose() {
  var b = document.getElementById('autocloseSw');
  var cur = b.className.indexOf('on') >= 0;
  try {
    var d = await (await fetch('/airplane/autoclose?on=' + (!cur))).json();
    setSw(b, d.autoClose);
    document.getElementById('autocloseState').textContent = autoCloseText(d.autoClose, d.autoCloseUserSet, d.deviceLabel);
    toast(d.autoClose ? '已开启自动关闭' : '已关闭自动关闭');
  } catch (e) { toast('操作失败'); }
}

/* ---------- SIM / 网络模式 / ADB ---------- */
async function loadSim() {
  try {
    var d = await (await fetch('/sim/current')).json();
    document.getElementById('simSlot0').className = 'mode-btn' + (d.slot === 0 ? ' active' : '');
    document.getElementById('simSlot1').className = 'mode-btn' + (d.slot === 1 ? ' active' : '');
    document.getElementById('simState').textContent = '当前卡：' + (d.slot === 0 ? '卡一（外置）' : (d.slot === 1 ? '卡二（内置）' : '未知')) + ' · 卡状态：' + d.state;
  } catch (e) { document.getElementById('simState').textContent = '读取失败'; }
}
async function switchSim(slot) {
  toast('切卡中，请耐心等待…');
  try {
    var r = await (await fetch('/sim/switch?slot=' + slot)).json();
    toast(r.msg || '已提交');
    setTimeout(loadSim, 3000);
  } catch (e) { toast('切卡请求失败'); }
}
async function loadSimAuto() {
  try {
    var d = await (await fetch('/sim/auto')).json();
    setSw(document.getElementById('simAutoSw'), d.auto);
    document.getElementById('simAutoState').textContent = d.auto ? '已开启' : '已关闭';
  } catch (e) { }
}
async function toggleSimAuto() {
  var b = document.getElementById('simAutoSw');
  var cur = b.className.indexOf('on') >= 0;
  try {
    var d = await (await fetch('/sim/auto?on=' + (!cur))).json();
    setSw(b, d.auto);
    document.getElementById('simAutoState').textContent = d.auto ? '已开启' : '已关闭';
    toast(d.auto ? '已开启开机自动切外置卡' : '已关闭开机自动切外置卡');
  } catch (e) { toast('操作失败'); }
}
async function loadNetMode() {
  try {
    var d = await (await fetch('/netmode/state')).json();
    var box = document.getElementById('netmodeBtns');
    var html = '';
    (d.modes || []).forEach(function (m) {
      html += '<button class="mode-btn' + (m.active ? ' active' : '') + '" onclick="setNetMode(\'' + m.key + '\',this)">' + m.label + '</button>';
    });
    box.innerHTML = html;
    document.getElementById('netmodeState').textContent = '当前模式：' + d.label;
  } catch (e) { document.getElementById('netmodeState').textContent = '读取失败'; }
}
async function setNetMode(key, btn) {
  toast('切换网络模式中，基带会重新搜网…');
  if (btn) btn.disabled = true;
  try {
    var r = await (await fetch('/netmode/set?key=' + key)).json();
    toast(r.ok ? ((r.msg || '已生效') + '：' + r.label) : (r.msg || '切换失败'));
    setTimeout(loadNetMode, 2500);
  } catch (e) { toast('切换请求失败'); }
  finally { if (btn) btn.disabled = false; }
}
async function loadAdb() {
  try {
    var d = await (await fetch('/adb/state')).json();
    setSw(document.getElementById('adbSw'), d.enabled);
    setSw(document.getElementById('adbAutoSw'), d.auto);
    document.getElementById('adbState').textContent = d.enabled ? (d.listening ? ('已开启 · 端口 ' + d.port) : '已开启 · 端口未监听(重启adbd中)') : '已关闭';
    document.getElementById('adbAutoState').textContent = d.auto ? '已开启' : '已关闭';
    var ips = d.ips || [];
    var addr = ips.map(function (ip) { return ip + ':' + d.port; }).join('  ');
    document.getElementById('adbInfo').textContent = d.enabled
      ? ('连接地址：' + (addr || '未知') + '  · 手机需与设备同一网络(连设备热点)，再用「甲壳虫 ADB」输入该地址')
      : '开启后，手机连上设备热点、用「甲壳虫 ADB 助手」输入地址即可连接/投屏';
  } catch (e) { document.getElementById('adbInfo').textContent = '读取失败'; }
}
async function toggleAdb() {
  var b = document.getElementById('adbSw');
  var cur = b.className.indexOf('on') >= 0;
  toast(cur ? '关闭无线 ADB 中…' : '开启无线 ADB 中…');
  try {
    var d = await (await fetch('/adb/toggle')).json();
    setSw(b, d.enabled);
    loadAdb();
    toast(d.enabled ? '无线 ADB 已开启' : '无线 ADB 已关闭');
  } catch (e) { toast('操作失败'); }
}
async function toggleAdbAuto() {
  var b = document.getElementById('adbAutoSw');
  var cur = b.className.indexOf('on') >= 0;
  try {
    var d = await (await fetch('/adb/auto?on=' + (!cur))).json();
    setSw(b, d.auto);
    document.getElementById('adbAutoState').textContent = d.auto ? '已开启' : '已关闭';
    toast(d.auto ? '已开启开机自动' : '已关闭开机自动');
  } catch (e) { toast('操作失败'); }
}

/* ---------- 证书 / 软件更新 ---------- */
async function loadCert() {
  try {
    var d = await (await fetch('/cert/state')).json();
    var sel = document.getElementById('certMode');
    (d.modes || []).forEach(function (m) {
      var o = null;
      for (var i = 0; i < sel.options.length; i++) {
        if (sel.options[i].value === m.value) o = sel.options[i];
      }
      if (!o) {
        o = document.createElement('option');
        o.value = m.value;
        sel.add(o);
      }
      o.text = (m.value === 'once') ? '一次更新（立即更新一次，之后不再自动）' : m.label;
    });
    sel.value = d.mode;
    document.getElementById('certState').textContent = d.updating ? '正在更新证书…' : d.lastResult;
    document.getElementById('certInfo').innerHTML =
      cell('当前证书包', d.source) + cell('发布日期', d.bundleDate)
      + cell('根证书', d.count + ' 张') + cell('上次更新', d.lastUpdate)
      + cell('下次检查', d.nextCheck) + cell('HTTPS 自检', d.test);
    if (d.updating) setTimeout(loadCert, 2000);
  } catch (e) { document.getElementById('certState').textContent = '读取失败'; }
}
async function setCertMode(v) {
  try {
    var r = await (await fetch('/cert/mode?value=' + encodeURIComponent(v))).json();
    toast(r.msg);
    setTimeout(loadCert, 1500);
  } catch (e) { toast('设置失败'); }
}
async function updateCertOnce() {
  try {
    var r = await (await fetch('/cert/update')).json();
    toast(r.msg);
    setTimeout(loadCert, 1500);
  } catch (e) { toast('更新请求失败'); }
}
function renderUpdateState(d) {
  var cur = d.currentVersion || '';
  var st = document.getElementById('updateState');
  if (!st) return;
  var info = d.info || updateInfo;
  if (d.state === 'downloading' || d.state === 'verifying') {
    var pct = d.total > 0 ? Math.floor(d.done * 100 / d.total) : d.progress;
    st.textContent = '当前版本：v' + cur + ' · ' + (d.message || '正在下载…') + (pct >= 0 ? (' ' + pct + '%') : '');
  } else if (d.state === 'installing') {
    st.textContent = '当前版本：v' + cur + ' · ' + (d.message || '正在安装…');
  } else if (d.state === 'error') {
    st.textContent = '当前版本：v' + cur + ' · ' + (d.message || '操作失败');
  } else {
    st.textContent = '当前版本：v' + cur + ' · 更新源：' + (d.mirrorLabel || '自动');
  }
  var sel = document.getElementById('updateMirror');
  if (sel && d.mirrors) {
    if (!sel.options.length) {
      d.mirrors.forEach(function (m) {
        var o = document.createElement('option');
        o.value = m.id;
        o.text = m.label;
        sel.add(o);
      });
    }
    sel.value = d.mirror || 'auto';
  }
  var cw = document.getElementById('updateCustomWrap');
  if (cw) cw.style.display = (d.mirror === 'custom') ? 'block' : 'none';
  var cp = document.getElementById('updateCustomPrefix');
  if (cp && document.activeElement !== cp) cp.value = d.customPrefix || '';
  var pr = document.getElementById('updateProgress');
  if (pr) pr.textContent = (d.message && d.state !== 'idle') ? d.message : '';
  if (info) {
    var btn = document.getElementById('updateInstallBtn');
    if (btn) btn.style.display = (info.hasUpdate && d.state !== 'downloading' && d.state !== 'verifying' && d.state !== 'installing') ? 'inline-block' : 'none';
    var nt = document.getElementById('updateNotes');
    if (nt) {
      if (info.hasUpdate) {
        nt.textContent = '发现新版本 v' + (info.latestVersion || '') + ' · 来源：' + (info.source || '')
          + (info.publishedAt ? (' · ' + info.publishedAt) : '') + (info.notes ? ('\n' + info.notes) : '');
      } else if (info.ok) {
        nt.textContent = '已是最新版本（来源：' + (info.source || '') + '）';
      } else {
        nt.textContent = '';
      }
    }
  }
}
async function loadUpdate() {
  try {
    var d = await (await fetch('/update/state')).json();
    if (d.info) updateInfo = d.info;
    renderUpdateState(d);
    clearTimeout(updateTimer);
    if (d.state === 'downloading' || d.state === 'verifying' || d.state === 'installing') {
      updateTimer = setTimeout(loadUpdate, 1500);
    }
  } catch (e) {
    var st = document.getElementById('updateState');
    if (st) st.textContent = '状态读取失败（若正在安装，桌面重启后刷新页面即可）';
  }
}
async function checkUpdate() {
  var st = document.getElementById('updateState');
  if (st) st.textContent = '正在检测更新…';
  toast('正在检查更新…');
  try {
    var info = await (await fetch('/update/check')).json();
    updateInfo = info;
    if (!info.ok) toast('检测失败：' + (info.error || '网络不可用'));
    else if (info.hasUpdate) toast('发现新版本 v' + info.latestVersion);
    else toast('已是最新版本 v' + info.currentVersion);
    loadUpdate();
  } catch (e) { toast('检测请求失败'); loadUpdate(); }
}
async function installUpdate() {
  if (!updateInfo || !updateInfo.hasUpdate) { toast('请先检测更新'); return; }
  toast('开始下载更新…');
  try {
    var r = await (await fetch('/update/install')).json();
    toast(r.msg || '');
    loadUpdate();
  } catch (e) { toast('请求失败'); loadUpdate(); }
}
async function setUpdateMirror(v) {
  try {
    var r = await (await fetch('/update/mirror?id=' + encodeURIComponent(v))).json();
    toast(r.ok ? '已切换更新源：' + (r.mirrorLabel || v) : '设置失败');
    loadUpdate();
  } catch (e) { toast('设置失败'); }
}
async function saveUpdateCustom() {
  var el = document.getElementById('updateCustomPrefix');
  var v = el ? el.value : '';
  try {
    var r = await (await fetch('/update/custom?prefix=' + encodeURIComponent(v))).json();
    toast(r.msg || '');
    loadUpdate();
  } catch (e) { toast('保存失败'); }
}

/* ---------- WiFi 设置 ---------- */
async function setMode(mode) {
  toast('切换模式中…');
  try {
    var r = await (await fetch('/wifi/mode?mode=' + mode)).json();
    toast(r.msg || '完成');
    setTimeout(loadDevice, 1500);
  } catch (e) { toast('切换失败'); }
}
async function scanWifi() {
  var box = document.getElementById('wifiList');
  box.innerHTML = '<div class="muted">扫描中…</div>';
  try {
    var d = await (await fetch('/wifi/scan')).json();
    var ns = d.networks || [];
    if (!ns.length) {
      box.innerHTML = '<div class="muted">未发现 WiFi（请确认定位权限已开启）</div>';
      return;
    }
    ns.sort(function (a, b) {
      if (a.saved != b.saved) return a.saved ? -1 : 1;
      return b.level - a.level;
    });
    var h = '';
    for (var i = 0; i < ns.length; i++) {
      var n = ns[i];
      h += '<div class="wifi-item"><div class="ssid">' + esc(n.ssid)
        + (n.saved ? ' <span class="badge ok">已保存</span>' : '')
        + '<span class="sig">' + sigBar(Math.round((n.level + 100) / 20)) + ' ' + n.level + 'dBm</span></div>'
        + '<div><span class="sec">' + n.sec + '</span>'
        + '<button class="pick" onclick="pickSaved(this)" data-ssid="' + esc(n.ssid) + '" data-sec="' + n.sec + '">选定</button>'
        + '<button class="go" onclick="connectWifi(this)" data-ssid="' + esc(n.ssid) + '" data-sec="' + n.sec + '">连接</button></div></div>';
    }
    box.innerHTML = h;
  } catch (e) { box.innerHTML = '<div class="muted">扫描失败</div>'; }
}
function pickSaved(btn) {
  var ssid = btn.getAttribute('data-ssid');
  var sec = btn.getAttribute('data-sec');
  var e = document.getElementById('autoWifiSsid');
  if (e) e.value = ssid;
  var s = document.getElementById('autoWifiSec');
  if (s && sec) s.value = sec;
  toast('已选定 ' + ssid + '，请填写密码后点「保存」');
}
async function connectWifi(btn) {
  var ssid = btn.getAttribute('data-ssid');
  var sec = btn.getAttribute('data-sec');
  var pwd = '';
  if (sec !== 'OPEN') {
    pwd = prompt('请输入 ' + ssid + ' 的密码：');
    if (pwd === null) return;
  }
  toast('连接中…');
  try {
    var r = await (await fetch('/wifi/connect?ssid=' + encodeURIComponent(ssid) + '&sec=' + sec + '&pwd=' + encodeURIComponent(pwd))).json();
    toast(r.msg || '已提交');
  } catch (e) { toast('连接请求失败'); }
}
async function loadAutoWifi() {
  try {
    var d = await (await fetch('/wifi/autoconnect')).json();
    setSw(document.getElementById('autoWifiSw'), d.enabled);
    document.getElementById('autoWifiState').textContent = d.enabled ? '已开启' : '已关闭';
    var g = function (id, v) {
      var e = document.getElementById(id);
      if (e) e.value = v || '';
    };
    g('autoWifiSsid', d.ssid);
    g('autoWifiPwd', d.pwd);
    g('autoWifiSec', d.sec);
    document.getElementById('autoWifiInfo').textContent = d.connected
      ? ('当前已连接：' + d.connected)
      : (d.ssid ? ('目标热点：' + d.ssid + ' · 未连接') : '请填写目标热点信息');
    try {
      var sv = await (await fetch('/wifi/saved')).json();
      var ss = sv.saved || [];
      var cb = document.getElementById('savedWifiChips');
      if (!ss.length) {
        cb.innerHTML = '<div class="muted">本机暂无已保存的 WiFi</div>';
      } else {
        var ch = '<span class="chip-lbl">本机已保存：</span>';
        for (var i = 0; i < ss.length; i++) {
          ch += '<button class="chip" onclick="pickSaved(this)" data-ssid="' + esc(ss[i].ssid) + '" data-sec="' + ss[i].sec + '">' + esc(ss[i].ssid) + '</button>';
        }
        cb.innerHTML = ch;
      }
    } catch (e) { }
  } catch (e) { }
}
async function toggleAutoWifi() {
  var b = document.getElementById('autoWifiSw');
  var cur = b.className.indexOf('on') >= 0;
  var next = !cur;
  setSw(b, next);
  document.getElementById('autoWifiState').textContent = next ? '已开启' : '已关闭';
  try {
    await fetch('/wifi/autoconnect/save?enabled=' + (next ? 1 : 0));
    toast(next ? '已开启自动连接' : '已关闭自动连接');
    loadAutoWifi();
  } catch (e) {
    setSw(b, cur);
    document.getElementById('autoWifiState').textContent = cur ? '已开启' : '已关闭';
    toast('操作失败');
  }
}
async function saveAutoWifi() {
  var g = function (id) {
    var e = document.getElementById(id);
    return e ? e.value : '';
  };
  var ssid = g('autoWifiSsid').trim();
  if (!ssid) { toast('请填写 WiFi 名称'); return; }
  try {
    await fetch('/wifi/autoconnect/save?ssid=' + encodeURIComponent(ssid)
      + '&pwd=' + encodeURIComponent(g('autoWifiPwd')) + '&sec=' + g('autoWifiSec'));
    toast('已保存');
    loadAutoWifi();
  } catch (e) { toast('保存失败'); }
}
async function connectAutoWifiNow() {
  toast('正在连接…');
  try {
    var r = await (await fetch('/wifi/autoconnect/connect')).json();
    toast(r.msg || '已提交');
    setTimeout(loadAutoWifi, 3000);
  } catch (e) { toast('连接失败'); }
}
async function loadUsb() {
  try {
    var d = await (await fetch('/usb/state')).json();
    setSw(document.getElementById('usbAutoSw'), d.auto);
    document.getElementById('usbAutoState').textContent = d.auto ? '已开启' : '已关闭';
    document.getElementById('usbInfo').textContent = d.enabled
      ? 'USB 网络已连接电脑' : 'USB 网络未连接（开机将自动开启）';
  } catch (e) { }
}
async function toggleUsbAuto() {
  var b = document.getElementById('usbAutoSw');
  var cur = b.className.indexOf('on') >= 0;
  try {
    await fetch('/usb/auto?on=' + (!cur));
    loadUsb();
    toast(cur ? '已关闭开机自动开启 USB 网络' : '已开启开机自动开启 USB 网络');
  } catch (e) { toast('操作失败'); }
}
async function usbToggle() {
  toast('正在开启 USB 网络共享…');
  try {
    var r = await (await fetch('/usb/toggle')).json();
    toast(r.msg || '已提交');
    setTimeout(loadUsb, 4000);
  } catch (e) { toast('操作失败'); }
}

/* ---------- 投屏 ---------- */
function applyScreenCfg() {
  var img = document.getElementById('screenImg');
  var box = document.getElementById('screenBox');
  if (img) img.style.transform = screenCfg.rotation ? ('rotate(' + screenCfg.rotation + 'deg)') : 'none';
  if (box) box.style.background = screenCfg.background ? '#0f172a' : '#ffffff';
}
function updateScreenCfgUi() {
  document.getElementById('rotBtn').textContent = '方向：' + (screenCfg.rotation ? '横屏' : '竖屏');
  document.getElementById('dispBtn').textContent = '屏幕：' + (screenCfg.display ? '副屏' : '主屏');
  document.getElementById('bgBtn').textContent = '背景：' + (screenCfg.background ? '深色' : '浅色');
  applyScreenCfg();
}
async function saveScreenCfg() {
  try {
    await fetch('/screen/config/save?display=' + screenCfg.display
      + '&rotation=' + screenCfg.rotation + '&background=' + (screenCfg.background ? 1 : 0));
  } catch (e) { }
}
async function loadScreenConfig() {
  try {
    var d = await (await fetch('/screen/config')).json();
    screenCfg = d;
    updateScreenCfgUi();
  } catch (e) { }
}
function toggleRotation() {
  screenCfg.rotation = screenCfg.rotation ? 0 : 90;
  updateScreenCfgUi();
  saveScreenCfg();
  toast(screenCfg.rotation ? '已切换横屏' : '已切换竖屏');
}
function toggleDisplay() {
  screenCfg.display = screenCfg.display ? 0 : 1;
  updateScreenCfgUi();
  saveScreenCfg();
  toast(screenCfg.display ? '已切换副屏' : '已切换主屏');
}
function toggleBackground() {
  screenCfg.background = !screenCfg.background;
  updateScreenCfgUi();
  saveScreenCfg();
  toast(screenCfg.background ? '已启用深色背景' : '已启用浅色背景');
}
async function toggleScreen() {
  var btn = document.getElementById('screenBtn');
  if (!screenRunning) {
    screenRunning = true;
    btn.textContent = '停止投屏';
    document.getElementById('screenState').textContent = '运行中';
    document.getElementById('screenEmpty').style.display = 'none';
    document.getElementById('screenImg').style.display = 'block';
    tickScreen();
  } else {
    screenRunning = false;
    clearTimeout(screenTimer);
    btn.textContent = '开始投屏';
    document.getElementById('screenState').textContent = '已停止';
  }
}
async function tickScreen() {
  if (!screenRunning) return;
  var img = document.getElementById('screenImg');
  img.onerror = function () { img.style.opacity = .3; };
  img.onload = function () { img.style.opacity = 1; };
  img.src = '/screen?t=' + Date.now();
  screenTimer = setTimeout(tickScreen, 1200);
}
function refreshScreen() {
  if (screenRunning) {
    var img = document.getElementById('screenImg');
    img.src = '/screen?t=' + Date.now();
  } else { toast('请先开始投屏'); }
}
function doTap(cx, cy) {
  if (!screenRunning) return;
  var img = document.getElementById('screenImg');
  var r = img.getBoundingClientRect();
  if (!r.width || !r.height) return;
  var x = Math.round((cx - r.left) / r.width * img.naturalWidth);
  var y = Math.round((cy - r.top) / r.height * img.naturalHeight);
  toast('点击 (' + x + ',' + y + ')');
  fetch('/tap?x=' + x + '&y=' + y).catch(function () { });
}
function showCtx(x, y) {
  var m = document.getElementById('ctxMenu');
  m.style.display = 'block';
  var mw = m.offsetWidth || 140, mh = m.offsetHeight || 180;
  m.style.left = Math.min(x, window.innerWidth - mw - 8) + 'px';
  m.style.top = Math.min(y, window.innerHeight - mh - 8) + 'px';
}
function hideCtx() { document.getElementById('ctxMenu').style.display = 'none'; }
function bindScreen() {
  var img = document.getElementById('screenImg');
  var box = document.getElementById('screenBox');
  img.addEventListener('dragstart', function (e) { e.preventDefault(); });
  img.addEventListener('mousedown', function (e) { touchStart = { x: e.clientX, y: e.clientY }; });
  img.addEventListener('mouseup', function (e) {
    if (!touchStart) return;
    var dx = e.clientX - touchStart.x, dy = e.clientY - touchStart.y;
    if (Math.abs(dx) < 10 && Math.abs(dy) < 10) doTap(e.clientX, e.clientY);
    touchStart = null;
  });
  img.addEventListener('touchstart', function (e) {
    var t = e.touches[0];
    touchStart = { x: t.clientX, y: t.clientY };
  }, { passive: true });
  img.addEventListener('touchend', function (e) {
    var t = e.changedTouches[0];
    if (!touchStart) return;
    var dx = t.clientX - touchStart.x, dy = t.clientY - touchStart.y;
    if (Math.abs(dx) < 10 && Math.abs(dy) < 10) doTap(t.clientX, t.clientY);
    touchStart = null;
  }, { passive: true });
  box.addEventListener('contextmenu', function (e) { e.preventDefault(); showCtx(e.clientX, e.clientY); });
  box.addEventListener('touchstart', function (e) {
    var t = e.touches[0];
    longPressTimer = setTimeout(function () { showCtx(t.clientX, t.clientY); }, 550);
  }, { passive: true });
  box.addEventListener('touchend', function () { clearTimeout(longPressTimer); }, { passive: true });
  box.addEventListener('touchmove', function () { clearTimeout(longPressTimer); }, { passive: true });
  document.addEventListener('click', function (e) {
    if (!e.target.closest || !e.target.closest('#ctxMenu')) hideCtx();
  });
}

/* ---------- 应用 / 按键 / Root ---------- */
async function launch(pkg) {
  try {
    var r = await fetch('/launch?pkg=' + encodeURIComponent(pkg));
    toast(await r.text());
  } catch (err) { toast('请求失败：' + err); }
}
async function sendKey(code) {
  try {
    var r = await (await fetch('/key?code=' + code)).json();
    toast(r.msg === 'ok' ? '已发送按键' : '发送失败（需 root）');
  } catch (e) { toast('请求失败'); }
}
async function checkRoot() {
  var b = document.getElementById('rootBadge');
  b.className = 'badge unk';
  b.textContent = '检测中…';
  try {
    var r = await (await fetch('/root/check')).json();
    b.className = 'badge ' + (r.root ? 'ok' : 'no');
    b.textContent = r.root ? '已获取 Root 权限' : '未获取 Root 权限';
  } catch (e) {
    b.className = 'badge no';
    b.textContent = '检测失败';
  }
}

/* ---------- 短信 ---------- */
async function loadSms() {
  var box = document.getElementById('smsList');
  try {
    var d = await (await fetch('/sms/list')).json();
    if (!d.length) {
      box.innerHTML = '<div class="muted">暂无短信（收/发后自动显示，最多保留 200 条）</div>';
      return;
    }
    var h = '';
    for (var i = 0; i < d.length; i++) {
      var s = d[i];
      var isSend = s.type === 'send';
      var tag = isSend
        ? '<span class="tag ok">已发出</span>'
        : '<span class="tag ' + (s.pushed ? 'ok' : 'no') + '">' + (s.pushed ? '已推送' : '未推送') + '</span>';
      h += '<div class="sms-item"><div class="head"><span class="from">'
        + (isSend ? '发 → ' : '收 ← ') + esc(s.from || '未知号码') + '</span>'
        + '<span class="time">' + esc(s.time) + '</span></div>'
        + '<div class="body">' + esc(s.body) + '</div>' + tag + '</div>';
    }
    box.innerHTML = h;
  } catch (e) { box.innerHTML = '<div class="muted">读取失败</div>'; }
}
async function delSms(days) {
  days = Number(days);
  if (!window.confirm('确认删除 ' + days + ' 天前的短信记录？此操作不可恢复。')) return;
  try {
    var r = await (await fetch('/sms/delete?days=' + encodeURIComponent(days))).json();
    if (r && r.ok) {
      toast(r.msg || ('已删除 ' + (r.deleted || 0) + ' 条短信'));
      loadSms();
    } else {
      toast((r && r.msg) || '删除失败');
    }
  } catch (e) { toast('删除失败'); }
}
async function loadSmsConfig() {
  try {
    var d = await (await fetch('/sms/config')).json();
    setSw(document.getElementById('smsSw'), d.enabled);
    setSw(document.getElementById('hideLocalSw'), d.hideLocal);
    setSw(document.getElementById('maskSenderSw'), d.maskSender);
    document.getElementById('smsState').textContent = d.enabled ? '已开启' : '已关闭';
    document.getElementById('smsEnabledState').textContent = d.enabled ? '· 已开启' : '· 已关闭';
    var sv = function (id, v) {
      var e = document.getElementById(id);
      if (e) e.value = v || '';
    };
    sv('barkKey', d.barkKey);
    sv('barkServer', d.barkServer);
    sv('webhookUrl', d.webhookUrl);
    sv('dingtalkToken', d.dingtalkToken);
    sv('dingtalkSecret', d.dingtalkSecret);
    sv('wecomKey', d.wecomKey);
    sv('emailHost', d.emailHost);
    sv('emailPort', d.emailPort);
    sv('emailUser', d.emailUser);
    sv('emailPass', d.emailPass);
    sv('emailTo', d.emailTo);
    sv('smsPhone', d.smsPhone);
    sv('serverchanKey', d.serverchanKey);
    sv('telegramToken', d.telegramToken);
    sv('telegramChatid', d.telegramChatid);
    sv('localNumber', d.localNumber);
    pickChannel(d.channel || 'bark');
  } catch (e) { }
}
function pickChannel(c) {
  var ids = ['bark', 'webhook', 'dingtalk', 'wecom', 'email', 'sms', 'serverchan', 'telegram'];
  for (var i = 0; i < ids.length; i++) {
    var el = document.getElementById('f_' + ids[i]);
    if (el) el.style.display = (ids[i] === c ? 'block' : 'none');
  }
  var s = document.getElementById('chSelect');
  if (s) s.value = c;
}
async function saveSms() {
  var ch = document.getElementById('chSelect').value;
  var g = function (id) {
    var e = document.getElementById(id);
    return e ? e.value : '';
  };
  var q = 'channel=' + ch
    + '&barkKey=' + encodeURIComponent(g('barkKey')) + '&barkServer=' + encodeURIComponent(g('barkServer'))
    + '&webhookUrl=' + encodeURIComponent(g('webhookUrl'))
    + '&dingtalkToken=' + encodeURIComponent(g('dingtalkToken')) + '&dingtalkSecret=' + encodeURIComponent(g('dingtalkSecret'))
    + '&wecomKey=' + encodeURIComponent(g('wecomKey'))
    + '&emailHost=' + encodeURIComponent(g('emailHost')) + '&emailPort=' + encodeURIComponent(g('emailPort'))
    + '&emailUser=' + encodeURIComponent(g('emailUser'))
    + '&emailPass=' + encodeURIComponent(g('emailPass')) + '&emailTo=' + encodeURIComponent(g('emailTo'))
    + '&smsPhone=' + encodeURIComponent(g('smsPhone')) + '&serverchanKey=' + encodeURIComponent(g('serverchanKey'))
    + '&telegramToken=' + encodeURIComponent(g('telegramToken')) + '&telegramChatid=' + encodeURIComponent(g('telegramChatid'))
    + '&localNumber=' + encodeURIComponent(g('localNumber'))
    + '&hideLocal=' + (document.getElementById('hideLocalSw').className.indexOf('on') >= 0)
    + '&maskSender=' + (document.getElementById('maskSenderSw').className.indexOf('on') >= 0);
  try {
    var r = await (await fetch('/sms/save?' + q)).json();
    toast(r.ok ? '配置已保存' : '保存失败');
  } catch (e) { toast('保存失败'); }
}
async function testSms() {
  toast('正在发送测试推送…');
  try {
    var r = await (await fetch('/sms/test')).json();
    toast(r.msg || '已发送');
  } catch (e) { toast('测试失败'); }
}
async function toggleSms() {
  var b = document.getElementById('smsSw');
  var cur = b.className.indexOf('on') >= 0;
  try {
    var d = await (await fetch('/sms/toggle?on=' + (!cur))).json();
    setSw(b, d.enabled);
    document.getElementById('smsState').textContent = d.enabled ? '已开启' : '已关闭';
    document.getElementById('smsEnabledState').textContent = d.enabled ? '· 已开启' : '· 已关闭';
    toast(d.enabled ? '短信转发已开启' : '短信转发已关闭');
  } catch (e) { toast('操作失败'); }
}
async function toggleHideLocal() {
  var b = document.getElementById('hideLocalSw');
  var cur = b.className.indexOf('on') >= 0;
  try {
    var d = await (await fetch('/sms/hidelocal?on=' + (!cur))).json();
    setSw(b, d.hideLocal);
    toast(d.hideLocal ? '已开启本机号码隐藏' : '已关闭本机号码隐藏');
  } catch (e) { toast('操作失败'); }
}
async function toggleMaskSender() {
  var b = document.getElementById('maskSenderSw');
  var cur = b.className.indexOf('on') >= 0;
  try {
    var d = await (await fetch('/sms/masksender?on=' + (!cur))).json();
    setSw(b, d.maskSender);
    toast(d.maskSender ? '已开启来信号码脱敏' : '已关闭来信号码脱敏');
  } catch (e) { toast('操作失败'); }
}
async function sendSms() {
  var p = document.getElementById('sendPhone').value.trim();
  var t = document.getElementById('sendText').value.trim();
  if (!p || !t) { toast('请填写收件号码和内容'); return; }
  toast('正在发送…');
  try {
    var r = await (await fetch('/sms/send?phone=' + encodeURIComponent(p) + '&text=' + encodeURIComponent(t))).json();
    toast(r.msg || '已发送');
    if (r.ok) {
      document.getElementById('sendText').value = '';
      loadSms();
    }
  } catch (e) { toast('发送失败'); }
}

/* ---------- 声明 / 电源 ---------- */
function agreeNotice() {
  try { localStorage.setItem('ufi_notice_agreed', '1'); } catch (e) { }
  document.getElementById('noticeMask').style.display = 'none';
}
function checkNotice() {
  var ok = false;
  try { ok = localStorage.getItem('ufi_notice_agreed') === '1'; } catch (e) { }
  if (!ok) document.getElementById('noticeMask').style.display = 'flex';
}
async function powerAction(kind) {
  var msg = kind === 'reboot'
    ? '确认重启设备？网页会断开，约 1~2 分钟后恢复。'
    : '确认关机？关机后设备断电，需重新插电开机。';
  if (!window.confirm(msg)) return;
  try {
    var r = await (await fetch('/system/' + kind)).json();
    toast(r.msg || '命令已下发');
  } catch (e) { toast('命令已下发，网页即将断开'); }
}

/* ---------- 主题设置（主题色 / 深色模式 / 自定义背景图片） ---------- */
var THEME_KEY = 'sl_theme', THEME_BG_KEY = 'sl_theme_bg', THEME_DEF_P = '#5b6bfa';
var ACCENTS = [
  ['经典蓝紫', '#5b6bfa', '#7e8cff'],
  ['靛青', '#4f46e5', '#818cf8'],
  ['天空蓝', '#0ea5e9', '#38bdf8'],
  ['翡翠绿', '#10b981', '#34d399'],
  ['暖阳橙', '#f97316', '#fb923c'],
  ['玫瑰红', '#ec4899', '#f472b6'],
  ['珊瑚红', '#ef4444', '#f87171'],
  ['罗兰紫', '#8b5cf6', '#a78bfa']
];
function themeState() {
  var t = {};
  try { t = JSON.parse(localStorage.getItem(THEME_KEY) || '{}') || {}; } catch (e) { t = {}; }
  if (t.mask == null) t.mask = 45;
  return t;
}
function saveTheme(t) {
  try { localStorage.setItem(THEME_KEY, JSON.stringify(t)); } catch (e) { }
}
function hexRgb(h) {
  h = String(h || '').replace('#', '');
  if (h.length === 3) h = h[0] + h[0] + h[1] + h[1] + h[2] + h[2];
  if (!/^[0-9a-fA-F]{6}$/.test(h)) return '91,107,250';
  return parseInt(h.substr(0, 2), 16) + ',' + parseInt(h.substr(2, 2), 16) + ',' + parseInt(h.substr(4, 2), 16);
}
function mixHex(p, ratio) {
  var rgb = hexRgb(p).split(','), out = '#';
  for (var i = 0; i < 3; i++) {
    var v = Math.round(Number(rgb[i]) + (255 - Number(rgb[i])) * ratio);
    out += ('0' + Math.min(255, v).toString(16)).slice(-2);
  }
  return out;
}
function applyAccent(p, p2, dark) {
  var d = document.documentElement;
  p = p || THEME_DEF_P;
  p2 = p2 || mixHex(p, 0.28);
  var rgb = hexRgb(p);
  d.style.setProperty('--p', p);
  d.style.setProperty('--p2', p2);
  d.style.setProperty('--p-rgb', rgb);
  d.style.setProperty('--p-soft', 'rgba(' + rgb + ',' + (dark ? 0.24 : 0.08) + ')');
  d.style.setProperty('--p-soft2', 'rgba(' + rgb + ',' + (dark ? 0.36 : 0.16) + ')');
  d.style.setProperty('--p-line', 'rgba(' + rgb + ',' + (dark ? 0.5 : 0.36) + ')');
  d.style.setProperty('--p-glow', 'rgba(' + rgb + ',' + (dark ? 0.4 : 0.3) + ')');
}
function applyBgMask(mask, dark) {
  var base = dark ? '14,17,24' : '244,245,250';
  document.documentElement.style.setProperty('--bg-shade', 'rgba(' + base + ',' + (mask / 100) + ')');
  var mv = document.getElementById('bgMaskVal');
  if (mv) mv.textContent = mask + '%';
  var rng = document.getElementById('bgMask');
  if (rng && String(rng.value) !== String(mask)) rng.value = mask;
}
function hasThemeBg() {
  try { return !!localStorage.getItem(THEME_BG_KEY); } catch (e) { return false; }
}
function applyTheme() {
  var t = themeState();
  var dark = !!t.dark;
  var d = document.documentElement;
  if (dark) d.setAttribute('data-theme', 'dark'); else d.removeAttribute('data-theme');
  applyAccent(t.p, t.p2, dark);
  var bg = null;
  try { bg = localStorage.getItem(THEME_BG_KEY); } catch (e) { }
  if (bg) {
    d.style.setProperty('--user-bg', 'url("' + bg + '")');
    if (d.className.indexOf('bg-image') < 0) d.className = (d.className ? d.className + ' ' : '') + 'bg-image';
  } else {
    d.style.removeProperty('--user-bg');
    d.className = d.className.replace(/\s*\bbg-image\b/g, '');
  }
  applyBgMask(t.mask == null ? 45 : Number(t.mask), dark);
  renderThemePanel(t);
}
function renderThemePanel(t) {
  var box = document.getElementById('themeSwatches');
  if (box && !box._built) {
    var html = '';
    for (var i = 0; i < ACCENTS.length; i++) {
      html += '<button class="swatch" data-p="' + ACCENTS[i][1] + '" data-p2="' + ACCENTS[i][2]
        + '" title="' + ACCENTS[i][0] + '" style="background:linear-gradient(135deg,'
        + ACCENTS[i][1] + ',' + ACCENTS[i][2] + ')" onclick="pickAccent(this)"></button>';
    }
    html += '<label class="swatch custom" title="自定义颜色"><input type="color" id="accentPick"'
      + ' oninput="pickCustomAccent(this.value)"><span>＋</span></label>';
    box.innerHTML = html;
    box._built = 1;
  }
  if (!box) return;
  var cur = String(t.p || THEME_DEF_P).toLowerCase();
  var sws = box.querySelectorAll('.swatch[data-p]');
  for (var j = 0; j < sws.length; j++) {
    sws[j].className = 'swatch' + (sws[j].getAttribute('data-p').toLowerCase() === cur ? ' on' : '');
  }
  var customOn = !!t.p && cur !== String(THEME_DEF_P).toLowerCase();
  for (var k = 0; k < sws.length; k++) {
    if (sws[k].getAttribute('data-p').toLowerCase() === cur) { customOn = false; break; }
  }
  var cpBox = box.querySelector('.swatch.custom');
  if (cpBox) cpBox.className = 'swatch custom' + (customOn ? ' on' : '');
  var cp = document.getElementById('accentPick');
  if (cp && t.p) cp.value = t.p;
  setSw(document.getElementById('darkSw'), !!t.dark);
  var row = document.getElementById('bgMaskRow');
  if (row) row.style.display = hasThemeBg() ? '' : 'none';
}
function pickAccent(btn) {
  var t = themeState();
  t.p = btn.getAttribute('data-p');
  t.p2 = btn.getAttribute('data-p2');
  saveTheme(t);
  applyTheme();
  toast('已切换主题色');
}
function pickCustomAccent(v) {
  var t = themeState();
  t.p = v;
  t.p2 = mixHex(v, 0.28);
  saveTheme(t);
  applyTheme();
  toast('已应用自定义主题色');
}
function toggleDark() {
  var t = themeState();
  t.dark = !t.dark;
  saveTheme(t);
  applyTheme();
  toast(t.dark ? '已开启深色模式' : '已关闭深色模式');
}
function setBgMask(v) {
  var t = themeState();
  t.mask = Number(v);
  saveTheme(t);
  applyTheme();
}
function pickBg(ev) {
  var f = ev.target.files && ev.target.files[0];
  if (!f) return;
  if (!/^image\//.test(f.type)) { toast('请选择图片文件'); return; }
  var reader = new FileReader();
  reader.onload = function () {
    var img = new Image();
    img.onload = function () {
      var max = 1920, w = img.width, h = img.height;
      if (w > max || h > max) {
        var r = Math.min(max / w, max / h);
        w = Math.round(w * r); h = Math.round(h * r);
      }
      var cv = document.createElement('canvas');
      cv.width = w; cv.height = h;
      cv.getContext('2d').drawImage(img, 0, 0, w, h);
      var data = cv.toDataURL('image/jpeg', 0.82);
      try {
        localStorage.setItem(THEME_BG_KEY, data);
      } catch (e) { toast('图片过大，无法保存到浏览器'); return; }
      applyTheme();
      toast('背景图片已更新');
    };
    img.onerror = function () { toast('图片解析失败'); };
    img.src = reader.result;
  };
  reader.readAsDataURL(f);
  ev.target.value = '';
}
function clearBg() {
  try { localStorage.removeItem(THEME_BG_KEY); } catch (e) { }
  applyTheme();
  toast('已清除背景图片');
}
function resetTheme() {
  try {
    localStorage.removeItem(THEME_KEY);
    localStorage.removeItem(THEME_BG_KEY);
  } catch (e) { }
  applyTheme();
  toast('已恢复默认主题');
}
function toggleThemePanel(ev) {
  if (ev && ev.stopPropagation) ev.stopPropagation();
  var p = document.getElementById('themePanel'), m = document.getElementById('themeMask');
  if (!p) return;
  var open = p.className.indexOf('open') >= 0;
  p.className = 'theme-panel' + (open ? '' : ' open');
  if (m) m.className = 'theme-mask' + (open ? '' : ' open');
  if (!open) renderThemePanel(themeState());
}

/* ---------- 初始化 ---------- */
applyTheme();
setInterval(loadMetrics, 6000);
setInterval(function () { if (!document.hidden) loadDevice(); }, 15000);
checkNotice();
bindScreen();
loadDevice();
loadMetrics();
loadSmsConfig();
loadSms();
loadSimAuto();
loadAdb();
loadScreenConfig();
loadAutoWifi();
loadUsb();
loadNetMode();
loadCert();
loadUpdate();
