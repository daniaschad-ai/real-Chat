const STORE_CHATS = "realchat_chats_v1";
const STORE_SET = "realchat_set_v1";
const STORE_MEM = "realchat_mem_v1";
let chats = [], curId = null, appInfo = { models: [], loaded: false };
let streaming = false, trStreaming = false, activeReq = "", trReq = "", trMode = false;
let activeAiEl = null, activeAcc = "", activeThought = "", activePhase = "", trAcc = "";
let cfg = { theme: "crayon", level: "1", online: false, gemKey: "", gemModel: "gemini-2.5-flash" };
let mem = { about: "", style: "" };
const $ = id => document.getElementById(id);

function loadState() {
  try { chats = JSON.parse(localStorage.getItem(STORE_CHATS) || "[]"); } catch (e) { chats = []; }
  try { cfg = Object.assign(cfg, JSON.parse(localStorage.getItem(STORE_SET) || "{}")); } catch (e) {}
  try { mem = Object.assign(mem, JSON.parse(localStorage.getItem(STORE_MEM) || "{}")); } catch (e) {}
  document.body.setAttribute("data-theme", cfg.theme || "crayon");
  $("levelSelect").value = cfg.level || "1";
  $("geminiKeyInp").value = cfg.gemKey || "";
  $("geminiModelInp").value = cfg.gemModel || "gemini-2.5-flash";
  $("onlineToggleBtn").textContent = "Use Online: " + (cfg.online ? "ON" : "OFF");
  updateMemUi();
}
function saveChats() { try { localStorage.setItem(STORE_CHATS, JSON.stringify(chats.slice(0, 40))); } catch (e) {} }
function saveCfg() { try { localStorage.setItem(STORE_SET, JSON.stringify(cfg)); } catch (e) {} }
function saveMemLocal() { try { localStorage.setItem(STORE_MEM, JSON.stringify(mem)); } catch (e) {} }
function updateMemUi() {
  const has = !!(mem.about.trim() || mem.style.trim());
  $("memBadge").textContent = has ? "ON" : "OFF";
  $("memAboutInp").value = mem.about || ""; $("memStyleInp").value = mem.style || "";
  $("settingsMemPreview").textContent = has ? "Active memory saved on device." : "No memory saved yet.";
}
function esc(s) { return String(s || "").replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&quot;"); }
function doCopy(text, label) {
  if (!text) return;
  if (window.Native && Native.copyText) Native.copyText(text);
  else if (navigator.clipboard) navigator.clipboard.writeText(text).catch(() => {});
  toast(label || "Copied!");
}
function inlineMd(s) {
  const toks = [];
  let out = s.replace(/`([^`]+)`/g, (_, c) => { toks.push("<code>" + c + "</code>"); return "\u0000C" + (toks.length - 1) + "\u0000"; });
  out = out.replace(/\*\*([^*]+)\*\*/g, '<strong class="md-bold">$1</strong>');
  out = out.replace(/\*([^*\n]+)\*/g, "<em>$1</em>");
  return out.replace(/\u0000C(\d+)\u0000/g, (_, i) => toks[Number(i)]);
}
function secClass(title) {
  const low = title.toLowerCase();
  if (/conclu|summar|takeaway|final|recap|wrap/.test(low)) return "sec-concl";
  if (/title|overview|intro|topic/.test(low)) return "sec-title";
  if (/explan|internal|detail|step|main|point|analys|reason|example|how /.test(low)) return "sec-body";
  return "sec-default";
}
function md(raw) {
  const lines = esc(raw).split("\n"); let out = [], inC = false, cb = [];
  for (const ln of lines) {
    const t = ln.trim();
    if (t.startsWith("```")) { if (inC) { out.push("<pre><code>" + cb.join("\n") + "</code></pre>"); cb = []; inC = false; } else inC = true; continue; }
    if (inC) { cb.push(ln); continue; }
    if (!t) { out.push('<div style="height:6px"></div>'); continue; }
    if (/^#{1,4}\s+/.test(t)) { const h = t.replace(/^#{1,4}\s+/, ""); out.push('<div class="sec-h ' + secClass(h) + '">' + inlineMd(h) + "</div>"); continue; }
    if (t.startsWith("&gt; ")) { out.push('<div class="md-quote">' + inlineMd(t.slice(5)) + "</div>"); continue; }
    if (t.startsWith("- ") || t.startsWith("* ")) { out.push('<div class="md-li"><span class="md-dot">&#9679;</span><div>' + inlineMd(t.slice(2)) + "</div></div>"); continue; }
    const nm = t.match(/^(\d+)\.\s+(.+)$/); if (nm) { out.push('<div class="md-li"><span class="md-num">' + nm[1] + '.</span><div>' + inlineMd(nm[2]) + "</div></div>"); continue; }
    out.push('<p class="md-p">' + inlineMd(ln) + "</p>");
  }
  if (inC) out.push("<pre><code>" + cb.join("\n") + "</code></pre>");
  return out.join("");
}
let toastT = null;
function toast(m) { const el = $("toast"); el.textContent = m; el.classList.add("show"); clearTimeout(toastT); toastT = setTimeout(() => el.classList.remove("show"), 2700); }
function b64Json(b) { const bin = atob(b), u = new Uint8Array(bin.length); for (let i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i); return JSON.parse(new TextDecoder("utf-8").decode(u)); }
function getCur() { let c = chats.find(x => x.id === curId); if (!c) { c = { id: "c" + Date.now(), title: "New Chat", ts: Date.now(), msgs: [] }; chats.unshift(c); curId = c.id; } return c; }
function activeLabel() { return appInfo.activeKey === "hakim3" ? "Hakim 3" : appInfo.activeKey === "hymt3" ? "Hy-MT3" : "Hakim 2.5"; }
function renderRecent() {
  const el = $("recentList"); el.innerHTML = "";
  if (!chats.length) { el.innerHTML = '<div class="muted" style="padding:8px">No chats yet.</div>'; return; }
  chats.forEach(c => {
    const d = document.createElement("div"); d.className = "rc-item" + (c.id === curId ? " cur" : "");
    const m = document.createElement("div"); m.className = "rc-main";
    m.innerHTML = "<b>" + esc(c.title) + "</b><small>" + c.msgs.length + " msgs - " + new Date(c.ts).toLocaleDateString() + "</small>";
    m.onclick = () => { curId = c.id; renderChat(); closeDrawer(); };
    const del = document.createElement("button"); del.className = "mini red"; del.textContent = "X";
    del.onclick = e => { e.stopPropagation(); chats = chats.filter(x => x.id !== c.id); if (curId === c.id) curId = chats.length ? chats[0].id : null; saveChats(); renderRecent(); renderChat(); };
    d.appendChild(m); d.appendChild(del); el.appendChild(d);
  });
}
function renderChat() {
  const box = $("chatBox"), c = chats.find(x => x.id === curId); box.innerHTML = "";
  if (!c || !c.msgs.length) {
    const w = document.createElement("div"); w.className = "welcome"; w.id = "welcomeBox";
    w.innerHTML = '<img src="icon.jpg" class="w-icon" alt="RC"/><h1>Hey Daniel, I\'m Hakim.</h1>'
      + '<p>Hakim 3 (Qwen3-1.7B Q4_K_M) with native thinking, Hy-MT3 (768 MB) translator, memory &amp; RapidOCR scan.</p>'
      + '<div class="chips">'
      + '<button class="chip" data-act="models"><b>Download Hakim 3 (1.11 GB)</b><small>Upgraded Q4_K_M brain + native thinking</small></button>'
      + '<button class="chip" data-act="tr"><b>Hy-MT3 Translator</b><small>Offline Amharic, Somali, Arabic &amp; more</small></button>'
      + '<button class="chip" data-act="cam"><b>Camera Scan</b><small>Analyze text only (OCR)</small></button>'
      + '<button class="chip" data-act="mem"><b>Set Hakim Memory</b><small>Tell Hakim about yourself</small></button></div>';
    box.appendChild(w);
    box.querySelectorAll(".chip").forEach(b => b.onclick = () => {
      const a = b.getAttribute("data-act");
      if (a === "cam") doCam(); else if (a === "tr") openTrModal(""); else if (a === "mem") openMemModal(); else openSettings();
    });
    return;
  }
  c.msgs.forEach(m => appendMsgEl(m, false)); box.scrollTop = box.scrollHeight;
}
function appendMsgEl(m, live) {
  const box = $("chatBox"), w = $("welcomeBox"); if (w) w.remove();
  const d = document.createElement("div"); d.className = "msg " + m.role;
  if (m.role === "user") d.textContent = m.text;
  else {
    const h = document.createElement("div"); h.className = "ai-head"; h.innerHTML = '<img src="icon.jpg" alt="RC"/><span>' + esc(trMode && live ? "Hy-MT3" : activeLabel()) + '</span><span class="meta-txt" data-phase></span>'; d.appendChild(h);
    const tb = document.createElement("details"); tb.className = "thought-box"; tb.style.display = m.thought ? "block" : "none"; tb.innerHTML = '<summary>Thinking Steps</summary><div class="thought-body">' + esc(m.thought || "") + "</div>"; d.appendChild(tb);
    const body = document.createElement("div"); body.className = "ai-body"; body.innerHTML = md(m.text) + (live ? '<span class="cursor"></span>' : ""); d.appendChild(body);
    const acts = document.createElement("div"); acts.className = "msg-actions"; if (!live) fillActs(acts, m.text, m.meta); d.appendChild(acts);
  }
  box.appendChild(d); box.scrollTop = box.scrollHeight; return d;
}
function fillActs(el, txt, meta) {
  el.innerHTML = "";
  const cp = document.createElement("button"); cp.className = "mini"; cp.textContent = "Copy"; cp.onclick = () => doCopy(txt, "Copied reply!"); el.appendChild(cp);
  const tr = document.createElement("button"); tr.className = "mini purple"; tr.textContent = "Translate"; tr.onclick = () => openTrModal(txt); el.appendChild(tr);
  if (meta) { const sp = document.createElement("span"); sp.className = "meta-txt"; sp.textContent = meta; el.appendChild(sp); }
}
function setBusy(b) { streaming = b; const sb = $("sendBtn"); sb.textContent = b ? "Stop" : "Send"; sb.classList.toggle("stop", b); }
function sendMsg(ov) {
  if (streaming) { if (window.Native) Native.stopGeneration(); setBusy(false); return; }
  const inp = $("msgInput"), txt = (ov !== undefined ? ov : inp.value).trim(); if (!txt) return;
  if (ov === undefined) { inp.value = ""; inp.style.height = "auto"; }
  const c = getCur(); if (!c.msgs.length) c.title = txt.slice(0, 36);
  c.ts = Date.now(); c.msgs.push({ role: "user", text: txt });
  appendMsgEl({ role: "user", text: txt }, false); saveChats(); renderRecent();
  activeReq = "r" + Date.now(); activeAcc = ""; activeThought = ""; activePhase = "Starting...";
  activeAiEl = appendMsgEl({ role: "ai", text: "", thought: "" }, true); setBusy(true);
  const lvl = parseInt($("levelSelect").value || "1", 10);
  if (cfg.online && cfg.gemKey) { callGeminiOnline(lvl, txt, false, $("trSrc").value, $("trDst").value); return; }
  if (window.Native) Native.generateChat(activeReq, JSON.stringify(c.msgs), lvl, trMode, $("trSrc").value, $("trDst").value);
  else finishAi("Android native bridge unavailable.", "Preview");
}
function stripLang(s) { const i = String(s || "").indexOf(" ("); return i > 0 ? s.slice(0, i) : s; }
async function callGeminiOnline(lvl, q, isTr, sL, dL) {
  try {
    let sys = "Your name is Hakim (Hakim 3), created by Daniel Shadow.\nStructure with:\n### Title\n### Main Explanation (bullets '- ' and **bold:** terms)\n### Conclusion\n";
    if (mem.about.trim()) sys += "\nUSER PROFILE:\n" + mem.about.trim() + "\n";
    if (mem.style.trim()) sys += "\nHOW TO THINK:\n" + mem.style.trim() + "\n";
    const prompt = (isTr || trMode) ? ("Translate from " + stripLang(sL) + " to " + stripLang(dL) + ". Output ONLY translation:\n" + q) : (sys + "\nLevel: " + lvl + "/3\nQ: " + q);
    const r = await fetch("https://generativelanguage.googleapis.com/v1beta/models/" + encodeURIComponent(cfg.gemModel || "gemini-2.5-flash") + ":generateContent?key=" + encodeURIComponent(cfg.gemKey), { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ contents: [{ parts: [{ text: prompt }] }] }) });
    const d = await r.json();
    const out = (d.candidates && d.candidates[0] && d.candidates[0].content && d.candidates[0].content.parts) ? d.candidates[0].content.parts.map(p => p.text || "").join("") : (d.error ? d.error.message : "Empty");
    if (isTr) { trAcc = out; $("trModOut").textContent = out; setTrBusy(false); return; }
    const words = out.split(" "); for (let i = 0; i < words.length; i++) { if (!streaming) break; activeAcc += words[i] + (i < words.length - 1 ? " " : ""); paintLive(); await new Promise(z => setTimeout(z, 18)); }
    finishAi(null, "Online Gemini");
  } catch (e) { if (isTr) { $("trModOut").textContent = "Error: " + e.message; setTrBusy(false); } else finishAi(e.message, "Online Error"); }
}
function paintLive() {
  if (!activeAiEl) return;
  const tb = activeAiEl.querySelector(".thought-box"); if (activeThought) { tb.style.display = "block"; tb.querySelector(".thought-body").textContent = activeThought; }
  const pl = activeAiEl.querySelector("[data-phase]"); if (pl) pl.textContent = activePhase ? "- " + activePhase : "";
  activeAiEl.querySelector(".ai-body").innerHTML = md(activeAcc) + '<span class="cursor"></span>'; $("chatBox").scrollTop = $("chatBox").scrollHeight;
}
function finishAi(err, meta) {
  if (err) activeAcc = activeAcc || ("### Note\n" + err);
  const c = getCur(); c.msgs.push({ role: "ai", text: activeAcc, thought: activeThought, meta: meta || "" }); saveChats(); renderRecent();
  if (activeAiEl) { const pl = activeAiEl.querySelector("[data-phase]"); if (pl) pl.textContent = ""; activeAiEl.querySelector(".ai-body").innerHTML = md(activeAcc); fillActs(activeAiEl.querySelector(".msg-actions"), activeAcc, meta || ""); }
  activeAiEl = null; setBusy(false);
}
function setTrBusy(b) { trStreaming = b; const btn = $("trGoBtn"); btn.textContent = b ? "Stop" : "Translate Now"; btn.classList.toggle("red", b); btn.classList.toggle("primary", !b); }
function runModalTranslate() {
  if (trStreaming) { if (window.Native) Native.stopGeneration(); setTrBusy(false); return; }
  const txt = $("trModIn").value.trim(); if (!txt) { toast("Paste or type text first."); return; }
  const sL = $("trModSrc").value, dL = $("trModDst").value; trAcc = ""; $("trModOut").textContent = "Translating..."; setTrBusy(true);
  if (cfg.online && cfg.gemKey) { callGeminiOnline(1, txt, true, sL, dL); return; }
  if (!window.Native) { $("trModOut").textContent = "Native bridge unavailable."; setTrBusy(false); return; }
  trReq = "t" + Date.now(); Native.translateText(trReq, txt, sL, dL);
}
function renderModels() {
  const info = appInfo, sub = $("modelSubtitle");
  if (cfg.online && cfg.gemKey) sub.textContent = "Hakim Online (Gemini)";
  else if (info.loaded) { const m = (info.models || []).find(x => x.active); sub.textContent = (m ? m.title.split(" - ")[0] : "Hakim Custom") + " - Ready"; }
  else sub.textContent = "Hakim 3 - Tap Menu -> Settings";
  $("trBadge").textContent = info.hasHyMt3 ? "READY" : "GET";
  $("cleanOldNllbBtn").style.display = info.hasOldNllb ? "inline-block" : "none";
  $("trEngineNote").textContent = (cfg.online && cfg.gemKey) ? "Using Online Gemini." : info.hasHyMt3 ? "Hy-MT3 1.8B Translator READY (auto-swaps RAM with Hakim)." : "Download Hy-MT3 Translator (768 MB) in Menu -> Settings first.";
  $("sysInfo").textContent = "Free Disk: " + (info.freeDiskMb || 0) + " MB | RAM: " + (info.availRamMb || 0) + "/" + (info.totalRamMb || 0) + " MB | OCR: " + (info.hasRapidOcr ? "RapidOCR" : "MLKit");
  const mc = $("modelsContainer"); mc.innerHTML = "";
  (info.models || []).forEach(m => {
    const c = document.createElement("div"); c.className = "card";
    const st = m.active ? "ACTIVE" : m.downloading ? "DOWNLOADING" : m.ready ? "READY" : m.sizeLabel;
    c.innerHTML = '<div style="display:flex;justify-content:space-between;gap:6px"><b>' + esc(m.title) + '</b><span class="mini">' + esc(st) + '</span></div>'
      + '<div class="muted" style="margin-top:4px">' + esc(m.desc) + '</div>'
      + '<div class="dl-bar" id="bw_' + m.key + '" style="display:' + (m.downloading ? "block" : "none") + '"><div id="bf_' + m.key + '"></div></div>'
      + '<div class="muted" id="bt_' + m.key + '" style="margin-top:4px"></div><div style="display:flex;gap:6px;flex-wrap:wrap;margin-top:8px"></div>';
    const row = c.lastChild;
    if (m.downloading) { const b = document.createElement("button"); b.className = "mini red"; b.textContent = "Pause"; b.onclick = () => Native.cancelDownload(m.key); row.appendChild(b); }
    else if (!m.ready) { const b = document.createElement("button"); b.className = "mini primary"; b.textContent = "Download " + m.sizeLabel; b.onclick = () => Native.downloadModel(m.key); row.appendChild(b); }
    else {
      if (m.isGguf && !m.active) { const b = document.createElement("button"); b.className = "mini green"; b.textContent = "Load"; b.onclick = () => Native.loadModel(m.key); row.appendChild(b); }
      if (m.isGguf) { const b = document.createElement("button"); b.className = "mini"; b.textContent = "Save Copy to Downloads"; b.onclick = () => Native.backupModel(m.key); row.appendChild(b); }
      const dl = document.createElement("button"); dl.className = "mini red"; dl.textContent = "Delete"; dl.onclick = () => Native.deleteModel(m.key); row.appendChild(dl);
    }
    mc.appendChild(c);
  });
}
window.__nativeEvent = function (type, b64) {
  let d = {}; try { d = b64Json(b64); } catch (e) {}
  if (type === "info") {
    appInfo = d;
    if ((d.memoryAbout || d.memoryStyle) && !mem.about && !mem.style) { mem.about = d.memoryAbout || ""; mem.style = d.memoryStyle || ""; saveMemLocal(); updateMemUi(); }
    else if (window.Native && (mem.about || mem.style) && !d.memoryAbout && !d.memoryStyle) Native.saveMemory(mem.about, mem.style);
    renderModels();
  } else if (type === "dl_progress") {
    const bw = $("bw_" + d.key), bf = $("bf_" + d.key), bt = $("bt_" + d.key);
    if (bw) bw.style.display = "block"; if (bf) bf.style.width = d.pct + "%";
    if (bt) bt.textContent = d.pct + "% - " + d.dlMb.toFixed(1) + "/" + d.totMb.toFixed(1) + " MB (" + Math.round(d.kbps) + " KB/s)";
  } else if (type === "dl_done") {
    toast("Downloaded! " + d.key);
    if (d.key === "hakim3") Native.loadModel("hakim3");
    else if (d.key === "qwen15b" && !appInfo.loaded) Native.loadModel("qwen15b");
  } else if (type === "dl_err") toast(d.err || "Download stopped");
  else if (type === "toast") toast(d.msg);
  else if (type === "ai_phase" && d.reqId === activeReq) { activePhase = d.phase; paintLive(); }
  else if (type === "ai_thought" && d.reqId === activeReq) { activeThought += d.text; paintLive(); }
  else if (type === "ai_token" && d.reqId === activeReq) { activeAcc += d.text; paintLive(); }
  else if (type === "ai_done" && d.reqId === activeReq) finishAi(d.error || null, d.meta || "");
  else if (type === "tr_token" && d.reqId === trReq) { trAcc += d.text; $("trModOut").textContent = trAcc; $("trModOut").scrollTop = $("trModOut").scrollHeight; }
  else if (type === "tr_done" && d.reqId === trReq) { if (d.error) $("trModOut").textContent = d.error; setTrBusy(false); }
  else if (type === "ocr_result") {
    const tx = (d.text || "").trim(); if (!tx) { toast("No text detected."); return; }
    toast("Extracted " + tx.length + " chars (" + d.engine + ")"); sendMsg("Analyze only the text below (" + d.engine + "):\n" + tx);
  } else if (type === "back_press") {
    if ($("trModal").classList.contains("open")) $("trModal").classList.remove("open");
    else if ($("memModal").classList.contains("open")) $("memModal").classList.remove("open");
    else if ($("settingsModal").classList.contains("open")) closeSettings();
    else if ($("plusMenu").classList.contains("open")) $("plusMenu").classList.remove("open");
    else if ($("drawer").classList.contains("open")) closeDrawer();
    else if (window.Native) Native.exitApp();
  }
};
function openDrawer() { $("drawer").classList.add("open"); $("drawerBg").classList.add("open"); }
function closeDrawer() { $("drawer").classList.remove("open"); $("drawerBg").classList.remove("open"); }
function openSettings() { closeDrawer(); $("settingsModal").classList.add("open"); if (window.Native) Native.requestInfo(); }
function closeSettings() { $("settingsModal").classList.remove("open"); }
function openTrModal(p) { closeDrawer(); $("trModal").classList.add("open"); if (typeof p === "string" && p.length) $("trModIn").value = p; if (window.Native) Native.requestInfo(); }
function openMemModal() { closeDrawer(); closeSettings(); updateMemUi(); $("memModal").classList.add("open"); }
function newChat() { curId = null; renderRecent(); renderChat(); closeDrawer(); }
function toggleTr(on) { trMode = (on !== undefined ? on : !trMode); $("trBar").style.display = trMode ? "flex" : "none"; $("trToggleState").textContent = trMode ? "ON" : "OFF"; $("plusMenu").classList.remove("open"); }
function doCam() { $("plusMenu").classList.remove("open"); if (window.Native) Native.openCameraScan(); else toast("Camera works inside APK"); }

$("menuBtn").onclick = openDrawer; $("drawerClose").onclick = closeDrawer; $("drawerBg").onclick = closeDrawer;
$("newBtn").onclick = newChat; $("drawerNewBtn").onclick = newChat;
$("drawerTranslateBtn").onclick = () => openTrModal(); $("drawerMemoryBtn").onclick = openMemModal; $("openMemFromSetBtn").onclick = openMemModal;
$("openSettingsBtn").onclick = openSettings; $("closeSettingsBtn").onclick = closeSettings;
$("closeTrModalBtn").onclick = () => $("trModal").classList.remove("open"); $("closeMemModalBtn").onclick = () => $("memModal").classList.remove("open");
$("cleanOldNllbBtn").onclick = () => window.Native && Native.deleteOldNllb();
$("trSwapBtn").onclick = () => { const s = $("trModSrc").value; $("trModSrc").value = $("trModDst").value; $("trModDst").value = s; };
$("trPasteBtn").onclick = () => {
  if (window.Native && Native.getClipboardText) { const t = Native.getClipboardText(); if (t) { $("trModIn").value = t; toast("Pasted!"); } else toast("Clipboard empty"); }
  else if (navigator.clipboard && navigator.clipboard.readText) navigator.clipboard.readText().then(t => { $("trModIn").value = t; }).catch(() => toast("Long-press to paste"));
};
$("trClearBtn").onclick = () => { $("trModIn").value = ""; $("trModOut").textContent = ""; trAcc = ""; };
$("trGoBtn").onclick = runModalTranslate; $("trCopyBtn").onclick = () => doCopy($("trModOut").textContent.trim(), "Translation copied!");
$("trToChatBtn").onclick = () => { const o = $("trModOut").textContent.trim(); if (!o) return; $("trModal").classList.remove("open"); sendMsg(o); };
$("memSaveBtn").onclick = () => { mem.about = $("memAboutInp").value.trim(); mem.style = $("memStyleInp").value.trim(); saveMemLocal(); updateMemUi(); if (window.Native && Native.saveMemory) Native.saveMemory(mem.about, mem.style); $("memModal").classList.remove("open"); };
$("memClearBtn").onclick = () => { mem.about = ""; mem.style = ""; saveMemLocal(); updateMemUi(); if (window.Native && Native.saveMemory) Native.saveMemory("", ""); toast("Memory cleared"); };
$("plusBtn").onclick = e => { e.stopPropagation(); $("plusMenu").classList.toggle("open"); };
document.addEventListener("click", e => { if (!e.target.closest(".composer-wrap")) $("plusMenu").classList.remove("open"); });
$("camBtn").onclick = doCam; $("galBtn").onclick = () => { $("plusMenu").classList.remove("open"); window.Native && Native.openGalleryScan(); };
$("trToggleBtn").onclick = () => toggleTr(); $("trCloseBtn").onclick = () => toggleTr(false);
$("sendBtn").onclick = () => sendMsg(); $("levelSelect").onchange = e => { cfg.level = e.target.value; saveCfg(); };
$("msgInput").addEventListener("input", e => { e.target.style.height = "auto"; e.target.style.height = Math.min(110, e.target.scrollHeight) + "px"; });
$("msgInput").addEventListener("keydown", e => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); sendMsg(); } });
$("importGgufBtn").onclick = () => window.Native && Native.pickLocalGguf();
$("saveGemBtn").onclick = () => { cfg.gemKey = $("geminiKeyInp").value.trim(); cfg.gemModel = $("geminiModelInp").value.trim() || "gemini-2.5-flash"; saveCfg(); toast("Saved"); renderModels(); };
$("onlineToggleBtn").onclick = () => { cfg.online = !cfg.online; saveCfg(); $("onlineToggleBtn").textContent = "Use Online: " + (cfg.online ? "ON" : "OFF"); renderModels(); };
document.querySelectorAll("[data-th]").forEach(b => b.onclick = () => { cfg.theme = b.getAttribute("data-th"); document.body.setAttribute("data-theme", cfg.theme); saveCfg(); });
loadState(); if (chats.length) curId = chats[0].id; renderRecent(); renderChat(); renderModels(); if (window.Native) Native.requestInfo();
