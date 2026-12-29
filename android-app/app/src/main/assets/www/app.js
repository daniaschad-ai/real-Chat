const STORE_CHATS = "realchat_chats_v1";
const STORE_SET = "realchat_set_v1";
let chats = [], curId = null, appInfo = { models: [], loaded: false };
let streaming = false, activeReq = "", trMode = false;
let activeAiEl = null, activeAcc = "", activeThought = "", activePhase = "";
let cfg = { theme: "crayon", level: "1", online: false, gemKey: "", gemModel: "gemini-2.5-flash" };

const $ = id => document.getElementById(id);

function loadState() {
  try { chats = JSON.parse(localStorage.getItem(STORE_CHATS) || "[]"); } catch (e) { chats = []; }
  try { cfg = Object.assign(cfg, JSON.parse(localStorage.getItem(STORE_SET) || "{}")); } catch (e) {}
  document.body.setAttribute("data-theme", cfg.theme || "crayon");
  $("levelSelect").value = cfg.level || "1";
  $("geminiKeyInp").value = cfg.gemKey || "";
  $("geminiModelInp").value = cfg.gemModel || "gemini-2.5-flash";
  $("onlineToggleBtn").textContent = "Use Online: " + (cfg.online ? "ON" : "OFF");
}
function saveChats() { try { localStorage.setItem(STORE_CHATS, JSON.stringify(chats.slice(0, 40))); } catch (e) {} }
function saveCfg() { try { localStorage.setItem(STORE_SET, JSON.stringify(cfg)); } catch (e) {} }

function esc(s) {
  return String(s || "").replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&quot;");
}
function inlineMd(s) {
  let out = s;
  let parts = out.split("**");
  if (parts.length >= 3) {
    out = "";
    for (let i = 0; i < parts.length; i++) {
      out += (i % 2 === 1 && i < parts.length - 1) ? "<strong>" + parts[i] + "</strong>" : parts[i];
    }
  }
  let cp = out.split("`");
  if (cp.length >= 3) {
    out = "";
    for (let i = 0; i < cp.length; i++) {
      out += (i % 2 === 1 && i < cp.length - 1) ? "<code>" + cp[i] + "</code>" : cp[i];
    }
  }
  return out;
}
function md(raw) {
  const lines = esc(raw).split("\n");
  let out = [], inC = false, inUl = false;
  for (const ln of lines) {
    if (ln.trim().startsWith("```")) {
      if (inUl) { out.push("</ul>"); inUl = false; }
      out.push(inC ? "</code></pre>" : "<pre><code>");
      inC = !inC;
      continue;
    }
    if (inC) { out.push(ln + "\n"); continue; }
    const t = ln.trim();
    if (t.startsWith("- ") || t.startsWith("* ")) {
      if (!inUl) { out.push("<ul>"); inUl = true; }
      out.push("<li>" + inlineMd(t.slice(2)) + "</li>");
      continue;
    }
    if (inUl) { out.push("</ul>"); inUl = false; }
    if (t.startsWith("### ")) { out.push('<h3 class="md-h">' + inlineMd(t.slice(4)) + "</h3>"); continue; }
    if (t.startsWith("## ") || t.startsWith("# ")) {
      out.push('<h3 class="md-h">' + inlineMd(t.slice(t.indexOf(" ") + 1)) + "</h3>");
      continue;
    }
    if (!t) { out.push('<div style="height:6px"></div>'); continue; }
    out.push("<div>" + inlineMd(ln) + "</div>");
  }
  if (inUl) out.push("</ul>");
  if (inC) out.push("</code></pre>");
  return out.join("");
}

let toastT = null;
function toast(m) {
  const el = $("toast");
  el.textContent = m;
  el.classList.add("show");
  clearTimeout(toastT);
  toastT = setTimeout(() => el.classList.remove("show"), 2600);
}
function b64Json(b) {
  const bin = atob(b), u = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i);
  return JSON.parse(new TextDecoder("utf-8").decode(u));
}

function getCur() {
  let c = chats.find(x => x.id === curId);
  if (!c) {
    c = { id: "c" + Date.now(), title: "New Chat", ts: Date.now(), msgs: [] };
    chats.unshift(c);
    curId = c.id;
  }
  return c;
}

function renderRecent() {
  const el = $("recentList");
  el.innerHTML = "";
  if (!chats.length) { el.innerHTML = '<div class="muted" style="padding:8px">No chats yet.</div>'; return; }
  chats.forEach(c => {
    const d = document.createElement("div");
    d.className = "rc-item" + (c.id === curId ? " cur" : "");
    const m = document.createElement("div");
    m.className = "rc-main";
    m.innerHTML = "<b>" + esc(c.title) + "</b><small>" + c.msgs.length + " msgs - " + new Date(c.ts).toLocaleDateString() + "</small>";
    m.onclick = () => { curId = c.id; renderChat(); closeDrawer(); };
    const del = document.createElement("button");
    del.className = "mini red";
    del.textContent = "X";
    del.onclick = e => {
      e.stopPropagation();
      chats = chats.filter(x => x.id !== c.id);
      if (curId === c.id) curId = chats.length ? chats[0].id : null;
      saveChats(); renderRecent(); renderChat();
    };
    d.appendChild(m); d.appendChild(del); el.appendChild(d);
  });
}

function renderChat() {
  const box = $("chatBox"), c = chats.find(x => x.id === curId);
  box.innerHTML = "";
  if (!c || !c.msgs.length) {
    const w = document.createElement("div");
    w.className = "welcome"; w.id = "welcomeBox";
    w.innerHTML = '<img src="icon.jpg" class="w-icon" alt="RC"/><h1>Hey Daniel, ask anything.</h1>'
      + '<p>Offline Qwen2.5-1.5B with 3 thinking levels, word-by-word streaming, and RapidOCR ONNX camera scanning.</p>'
      + '<div class="chips">'
      + '<button class="chip" data-act="cam"><b>Camera Scan</b><small>Analyze text only (OCR)</small></button>'
      + '<button class="chip" data-act="tr"><b>Translate Mode</b><small>Amharic, Oromo, Tigrigna...</small></button>'
      + '<button class="chip" data-act="models"><b>Download Models</b><small>Qwen2.5 &amp; RapidOCR ONNX</small></button>'
      + '</div>';
    box.appendChild(w);
    box.querySelectorAll(".chip").forEach(b => b.onclick = () => {
      const a = b.getAttribute("data-act");
      if (a === "cam") doCam();
      else if (a === "tr") toggleTr(true);
      else openSettings();
    });
    return;
  }
  c.msgs.forEach(m => appendMsgEl(m, false));
  box.scrollTop = box.scrollHeight;
}

function appendMsgEl(m, live) {
  const box = $("chatBox"), w = $("welcomeBox");
  if (w) w.remove();
  const d = document.createElement("div");
  d.className = "msg " + m.role;
  if (m.role === "user") {
    d.textContent = m.text;
  } else {
    const h = document.createElement("div");
    h.className = "ai-head";
    h.innerHTML = '<img src="icon.jpg" alt="RC"/><span>RealChat</span><span class="meta-txt" data-phase></span>';
    d.appendChild(h);
    const tb = document.createElement("details");
    tb.className = "thought-box";
    tb.style.display = m.thought ? "block" : "none";
    tb.innerHTML = '<summary>Thinking Steps</summary><div class="thought-body">' + esc(m.thought || "") + "</div>";
    d.appendChild(tb);
    const body = document.createElement("div");
    body.className = "ai-body";
    body.innerHTML = md(m.text) + (live ? '<span class="cursor"></span>' : "");
    d.appendChild(body);
    const acts = document.createElement("div");
    acts.className = "msg-actions";
    if (!live) fillActs(acts, m.text, m.meta);
    d.appendChild(acts);
  }
  box.appendChild(d);
  box.scrollTop = box.scrollHeight;
  return d;
}

function fillActs(el, txt, meta) {
  el.innerHTML = "";
  const cp = document.createElement("button");
  cp.className = "mini";
  cp.textContent = "Copy";
  cp.onclick = () => { navigator.clipboard && navigator.clipboard.writeText(txt); toast("Copied!"); };
  el.appendChild(cp);
  if (meta) {
    const sp = document.createElement("span");
    sp.className = "meta-txt";
    sp.textContent = meta;
    el.appendChild(sp);
  }
}

function setBusy(b) {
  streaming = b;
  const sb = $("sendBtn");
  sb.textContent = b ? "Stop" : "Send";
  sb.classList.toggle("stop", b);
}

function sendMsg(overrideText) {
  if (streaming) {
    if (window.Native) Native.stopGeneration();
    setBusy(false);
    return;
  }
  const inp = $("msgInput");
  const txt = (overrideText !== undefined ? overrideText : inp.value).trim();
  if (!txt) return;
  if (overrideText === undefined) { inp.value = ""; inp.style.height = "auto"; }

  const c = getCur();
  if (!c.msgs.length) c.title = txt.slice(0, 36);
  c.ts = Date.now();
  c.msgs.push({ role: "user", text: txt });
  appendMsgEl({ role: "user", text: txt }, false);
  saveChats(); renderRecent();

  activeReq = "r" + Date.now();
  activeAcc = ""; activeThought = ""; activePhase = "Starting...";
  activeAiEl = appendMsgEl({ role: "ai", text: "", thought: "" }, true);
  setBusy(true);

  const lvl = parseInt($("levelSelect").value || "1", 10);
  if (cfg.online && cfg.gemKey) { callGeminiOnline(lvl, txt); return; }
  if (window.Native) {
    Native.generateChat(activeReq, JSON.stringify(c.msgs), lvl, trMode, $("trSrc").value, $("trDst").value);
  } else {
    finishAi("Android native bridge unavailable.", "Preview");
  }
}

async function callGeminiOnline(lvl, q) {
  try {
    const prompt = (trMode
      ? "Translate from " + $("trSrc").value + " to " + $("trDst").value + ". Output ONLY translation:\n"
      : "You are RealChat by Daniel Shadow. Thinking level " + lvl + "/3. Answer clearly:\n") + q;
    const url = "https://generativelanguage.googleapis.com/v1beta/models/"
              + encodeURIComponent(cfg.gemModel || "gemini-2.5-flash")
              + ":generateContent?key=" + encodeURIComponent(cfg.gemKey);
    const r = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ contents: [{ parts: [{ text: prompt }] }] })
    });
    const d = await r.json();
    const out = (d.candidates && d.candidates[0] && d.candidates[0].content && d.candidates[0].content.parts)
      ? d.candidates[0].content.parts.map(p => p.text || "").join("")
      : (d.error ? d.error.message : "Empty");
    const words = out.split(" ");
    for (let i = 0; i < words.length; i++) {
      if (!streaming) break;
      activeAcc += words[i] + (i < words.length - 1 ? " " : "");
      paintLive();
      await new Promise(z => setTimeout(z, 18));
    }
    finishAi(null, "Online Gemini");
  } catch (e) {
    finishAi(e.message, "Online Error");
  }
}

function paintLive() {
  if (!activeAiEl) return;
  const tb = activeAiEl.querySelector(".thought-box");
  if (activeThought) {
    tb.style.display = "block";
    tb.querySelector(".thought-body").textContent = activeThought;
  }
  const pl = activeAiEl.querySelector("[data-phase]");
  if (pl) pl.textContent = activePhase ? "- " + activePhase : "";
  activeAiEl.querySelector(".ai-body").innerHTML = md(activeAcc) + '<span class="cursor"></span>';
  $("chatBox").scrollTop = $("chatBox").scrollHeight;
}

function finishAi(err, meta) {
  if (err) activeAcc = activeAcc || ("**Note:** " + err);
  const c = getCur();
  c.msgs.push({ role: "ai", text: activeAcc, thought: activeThought, meta: meta || "" });
  saveChats(); renderRecent();
  if (activeAiEl) {
    const pl = activeAiEl.querySelector("[data-phase]");
    if (pl) pl.textContent = "";
    activeAiEl.querySelector(".ai-body").innerHTML = md(activeAcc);
    fillActs(activeAiEl.querySelector(".msg-actions"), activeAcc, meta || "");
  }
  activeAiEl = null;
  setBusy(false);
}

function renderModels() {
  const info = appInfo, sub = $("modelSubtitle");
  if (cfg.online && cfg.gemKey) sub.textContent = "Online Gemini Mode";
  else if (info.loaded) {
    const m = (info.models || []).find(x => x.active);
    sub.textContent = (m ? m.title.split(" (")[0] : "Custom GGUF") + " - Ready";
  } else sub.textContent = "Offline - Tap Menu -> Settings";

  $("sysInfo").textContent = "Free Disk: " + (info.freeDiskMb || 0) + " MB | RAM: "
    + (info.availRamMb || 0) + "/" + (info.totalRamMb || 0) + " MB | RapidOCR ONNX: "
    + (info.hasRapidOcr ? "READY" : "MLKit fallback");

  const mc = $("modelsContainer");
  mc.innerHTML = "";
  (info.models || []).forEach(m => {
    const c = document.createElement("div");
    c.className = "card"; c.id = "mc_" + m.key;
    const st = m.active ? "ACTIVE" : m.downloading ? "DOWNLOADING" : m.ready ? "READY" : m.sizeLabel;
    c.innerHTML = '<div style="display:flex;justify-content:space-between;gap:6px"><b>' + esc(m.title)
      + '</b><span class="mini">' + esc(st) + '</span></div>'
      + '<div class="muted" style="margin-top:4px">' + esc(m.desc) + '</div>'
      + '<div class="dl-bar" id="bw_' + m.key + '" style="display:' + (m.downloading ? "block" : "none") + '"><div id="bf_' + m.key + '"></div></div>'
      + '<div class="muted" id="bt_' + m.key + '" style="margin-top:4px"></div>'
      + '<div style="display:flex;gap:6px;flex-wrap:wrap;margin-top:8px"></div>';
    const row = c.lastChild;
    if (m.downloading) {
      const pb = document.createElement("button"); pb.className = "mini red"; pb.textContent = "Pause";
      pb.onclick = () => Native.cancelDownload(m.key); row.appendChild(pb);
    } else if (!m.ready) {
      const db = document.createElement("button"); db.className = "mini primary"; db.textContent = "Download " + m.sizeLabel;
      db.onclick = () => Native.downloadModel(m.key); row.appendChild(db);
    } else {
      if (m.isLlm && !m.active) {
        const lb = document.createElement("button"); lb.className = "mini green"; lb.textContent = "Load";
        lb.onclick = () => Native.loadModel(m.key); row.appendChild(lb);
      }
      const del = document.createElement("button"); del.className = "mini red"; del.textContent = "Delete";
      del.onclick = () => Native.deleteModel(m.key); row.appendChild(del);
    }
    mc.appendChild(c);
  });
}

window.__nativeEvent = function (type, b64) {
  let d = {};
  try { d = b64Json(b64); } catch (e) {}
  if (type === "info") { appInfo = d; renderModels(); }
  else if (type === "dl_progress") {
    const bw = $("bw_" + d.key), bf = $("bf_" + d.key), bt = $("bt_" + d.key);
    if (bw) bw.style.display = "block";
    if (bf) bf.style.width = d.pct + "%";
    if (bt) bt.textContent = d.pct + "% - " + d.dlMb.toFixed(1) + "/" + d.totMb.toFixed(1) + " MB (" + Math.round(d.kbps) + " KB/s)";
  } else if (type === "dl_done") {
    toast("Downloaded! " + d.key);
    if (d.key.startsWith("qwen") && !appInfo.loaded) Native.loadModel(d.key);
  } else if (type === "dl_err") { toast(d.err || "Download stopped"); }
  else if (type === "toast") { toast(d.msg); }
  else if (type === "ai_phase" && d.reqId === activeReq) { activePhase = d.phase; paintLive(); }
  else if (type === "ai_thought" && d.reqId === activeReq) { activeThought += d.text; paintLive(); }
  else if (type === "ai_token" && d.reqId === activeReq) { activeAcc += d.text; paintLive(); }
  else if (type === "ai_done" && d.reqId === activeReq) { finishAi(d.error || null, d.meta || ""); }
  else if (type === "ocr_result") {
    const tx = (d.text || "").trim();
    if (!tx) { toast("No text detected. Try brighter light."); return; }
    toast("Extracted " + tx.length + " chars (" + d.engine + ")");
    sendMsg("Analyze only the text below (" + d.engine + "):\n" + tx);
  } else if (type === "back_press") {
    if ($("settingsModal").classList.contains("open")) closeSettings();
    else if ($("plusMenu").classList.contains("open")) $("plusMenu").classList.remove("open");
    else if ($("drawer").classList.contains("open")) closeDrawer();
    else if (window.Native) Native.exitApp();
  }
};

function openDrawer() { $("drawer").classList.add("open"); $("drawerBg").classList.add("open"); }
function closeDrawer() { $("drawer").classList.remove("open"); $("drawerBg").classList.remove("open"); }
function openSettings() { closeDrawer(); $("settingsModal").classList.add("open"); if (window.Native) Native.requestInfo(); }
function closeSettings() { $("settingsModal").classList.remove("open"); }
function newChat() { curId = null; renderRecent(); renderChat(); closeDrawer(); }
function toggleTr(on) {
  trMode = (on !== undefined ? on : !trMode);
  $("trBar").style.display = trMode ? "flex" : "none";
  $("trToggleState").textContent = trMode ? "ON" : "OFF";
  $("plusMenu").classList.remove("open");
}
function doCam() {
  $("plusMenu").classList.remove("open");
  if (window.Native) Native.openCameraScan();
  else toast("Camera works inside APK");
}

$("menuBtn").onclick = openDrawer;
$("drawerClose").onclick = closeDrawer;
$("drawerBg").onclick = closeDrawer;
$("newBtn").onclick = newChat;
$("drawerNewBtn").onclick = newChat;
$("openSettingsBtn").onclick = openSettings;
$("closeSettingsBtn").onclick = closeSettings;
$("plusBtn").onclick = e => { e.stopPropagation(); $("plusMenu").classList.toggle("open"); };
document.addEventListener("click", e => { if (!e.target.closest(".composer-wrap")) $("plusMenu").classList.remove("open"); });
$("camBtn").onclick = doCam;
$("galBtn").onclick = () => { $("plusMenu").classList.remove("open"); window.Native && Native.openGalleryScan(); };
$("trToggleBtn").onclick = () => toggleTr();
$("trCloseBtn").onclick = () => toggleTr(false);
$("sendBtn").onclick = () => sendMsg();
$("levelSelect").onchange = e => { cfg.level = e.target.value; saveCfg(); };
$("msgInput").addEventListener("input", e => {
  e.target.style.height = "auto";
  e.target.style.height = Math.min(110, e.target.scrollHeight) + "px";
});
$("msgInput").addEventListener("keydown", e => {
  if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); sendMsg(); }
});
$("importGgufBtn").onclick = () => window.Native && Native.pickLocalGguf();
$("saveGemBtn").onclick = () => {
  cfg.gemKey = $("geminiKeyInp").value.trim();
  cfg.gemModel = $("geminiModelInp").value.trim() || "gemini-2.5-flash";
  saveCfg(); toast("Saved"); renderModels();
};
$("onlineToggleBtn").onclick = () => {
  cfg.online = !cfg.online; saveCfg();
  $("onlineToggleBtn").textContent = "Use Online: " + (cfg.online ? "ON" : "OFF");
  renderModels();
};
document.querySelectorAll("[data-th]").forEach(b => b.onclick = () => {
  cfg.theme = b.getAttribute("data-th");
  document.body.setAttribute("data-theme", cfg.theme);
  saveCfg();
});

loadState();
if (chats.length) curId = chats[0].id;
renderRecent();
renderChat();
renderModels();
if (window.Native) Native.requestInfo();
