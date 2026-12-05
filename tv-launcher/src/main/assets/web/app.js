"use strict";
/* TV Hub phone remote. Served by the TV itself (works on iPhone + Android, add to home screen). */
const $ = (s, el = document) => el.querySelector(s);
const $$ = (s, el = document) => [...el.querySelectorAll(s)];
const TOKEN_KEY = "tvhub_token", PINS_KEY = "tvhub_pins";
let token = localStorage.getItem(TOKEN_KEY) || "";
let appsCache = [];
let nextAt = 0, clockSkew = 0;

function h(tag, props = {}, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (k === "class") e.className = v;
    else if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (v !== false && v != null) e.setAttribute(k, v === true ? "" : v);
  }
  kids.flat().forEach(c => e.append(c instanceof Node ? c : document.createTextNode(c ?? "")));
  return e;
}

let toastTimer;
function toast(msg, bad = false) {
  const t = $("#toast");
  t.textContent = msg; t.className = "toast" + (bad ? " bad" : "");
  clearTimeout(toastTimer); toastTimer = setTimeout(() => t.classList.add("hidden"), 3200);
}

async function api(path, body) {
  const r = await fetch("/api/" + path, {
    method: body !== undefined ? "POST" : "GET",
    headers: { "X-Token": token, "Content-Type": "application/json" },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (r.status === 401 && path !== "pair") { showPair(); throw new Error("غير مقترن"); }
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(j.error || "HTTP " + r.status);
  return j;
}
async function act(p, body, okMsg) {
  try { const j = await api(p, body ?? {}); if (okMsg) toast(okMsg); return j; }
  catch (e) { toast(e.message, true); return null; }
}
const buzz = () => navigator.vibrate && navigator.vibrate(8);

/* ---------------------------------------------------------------- pairing */
function showPair() {
  $("#main").classList.add("hidden"); $("#pair").classList.remove("hidden"); $("#pin").focus();
}
$("#pairBtn").onclick = async () => {
  $("#pairErr").textContent = "";
  try {
    const j = await api("pair", { pin: $("#pin").value.trim() });
    token = j.token; localStorage.setItem(TOKEN_KEY, token);
    $("#pin").value = ""; start();
  } catch (e) { $("#pairErr").textContent = e.message; }
};
$("#pin").addEventListener("keydown", e => { if (e.key === "Enter") $("#pairBtn").click(); });

/* ---------------------------------------------------------------- tabs */
$$("#tabs button").forEach(b => b.onclick = () => {
  $$("#tabs button").forEach(x => x.classList.toggle("on", x === b));
  $$(".tab").forEach(t => t.classList.toggle("hidden", t.id !== "tab-" + b.dataset.tab));
  const t = b.dataset.tab;
  if (t === "apps" && !appsCache.length) loadApps();
  if (t === "prayer") loadPrayer();
  if (t === "radio") loadRadio();
  window.scrollTo(0, 0);
});

/* ---------------------------------------------------------------- remote keys */
const repeatable = new Set(["up", "down", "left", "right", "vol_up", "vol_down", "rewind", "ff"]);
$$(".k[data-key]").forEach(b => {
  let t1, t2, fired = false;
  const key = b.dataset.key;
  const send = () => { buzz(); api("key", { key }).catch(e => toast(e.message, true)); };
  const stop = () => { clearTimeout(t1); clearInterval(t2); };
  b.addEventListener("pointerdown", e => {
    e.preventDefault(); fired = true; send();
    if (repeatable.has(key)) t1 = setTimeout(() => { t2 = setInterval(send, 130); }, 420);
  });
  ["pointerup", "pointercancel", "pointerleave"].forEach(ev => b.addEventListener(ev, stop));
  b.addEventListener("click", e => { if (!fired) send(); fired = false; });
});
$("#txtSend").onclick = async () => {
  const v = $("#txt").value; if (!v) return;
  if (await act("text", { text: v }, "تم الإرسال")) $("#txt").value = "";
};

/* ---------------------------------------------------------------- apps */
const pins = () => JSON.parse(localStorage.getItem(PINS_KEY) || "[]");
function togglePin(pkg) {
  const p = pins(); const i = p.indexOf(pkg);
  i >= 0 ? p.splice(i, 1) : p.push(pkg);
  localStorage.setItem(PINS_KEY, JSON.stringify(p)); renderApps(); toast(i >= 0 ? "أُزيل من المفضلة" : "أُضيف للمفضلة");
}
function appTile(a) {
  let timer, longed = false;
  const el = h("div", { class: "app" + (pins().includes(a.pkg) ? " pinned" : "") },
    h("img", { src: `/api/icon?pkg=${encodeURIComponent(a.pkg)}&t=${token}`, loading: "lazy", alt: "" }), h("span", {}, a.name));
  el.addEventListener("pointerdown", () => { longed = false; timer = setTimeout(() => { longed = true; buzz(); togglePin(a.pkg); }, 550); });
  ["pointerup", "pointerleave", "pointercancel"].forEach(ev => el.addEventListener(ev, () => clearTimeout(timer)));
  el.addEventListener("contextmenu", e => e.preventDefault());
  el.addEventListener("click", () => { if (!longed) { buzz(); act("launch", { pkg: a.pkg }, "فتح " + a.name); } });
  return el;
}
function renderApps() {
  const q = $("#appFilter").value.trim().toLowerCase();
  const list = $("#apps"); list.replaceChildren(...appsCache.filter(a => !q || a.name.toLowerCase().includes(q)).map(appTile));
  const p = pins();
  $("#favs").replaceChildren(...appsCache.filter(a => p.includes(a.pkg)).map(appTile));
}
async function loadApps() {
  try { appsCache = (await api("apps")).apps; renderApps(); } catch (e) { toast(e.message, true); }
}
$("#appFilter").oninput = renderApps;

/* ---------------------------------------------------------------- state polling */
const fmtCount = s => { s = Math.max(0, s | 0); return [s / 3600 | 0, (s % 3600) / 60 | 0, s % 60].map(x => String(x).padStart(2, "0")).join(":"); };
async function poll() {
  try {
    const s = await api("state");
    clockSkew = s.now - Date.now();
    if (s.next) { nextAt = s.next.at; $("#nextName").textContent = s.next.name; } else { nextAt = 0; $("#nextName").textContent = "--"; }
    $("#adhanBanner").classList.toggle("hidden", !s.adhan.playing);
    $("#adhanLabel").textContent = s.adhan.label;
    const np = $("#nowPlaying");
    np.classList.toggle("hidden", !s.radio.playing); np.textContent = "📻 " + s.radio.name;
  } catch (e) { /* offline: keep last state */ }
}
setInterval(() => { if (nextAt) $("#nextCount").textContent = fmtCount((nextAt - (Date.now() + clockSkew)) / 1000); }, 1000);
$("#adhanStop").onclick = () => act("adhan/stop");

/* ---------------------------------------------------------------- prayer + adhan */
const ORDER = ["fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha"];
function fileSelect(files, cur, onChange) {
  const sel = h("select", {}, h("option", { value: "" }, "الجرس الافتراضي"),
    ...files.map(f => h("option", { value: f.name }, f.name)));
  sel.value = cur || ""; sel.onchange = () => onChange(sel.value || null);
  return sel;
}
async function loadPrayer() {
  let d; try { d = await api("prayer"); } catch (e) { return toast(e.message, true); }
  $("#cityName").textContent = "مواقيت الصلاة — " + d.city;
  $("#noTimes").classList.toggle("hidden", d.hasTimes);
  const list = $("#prayerList"); list.replaceChildren();
  const all = fileSelect(d.files, null, () => {});
  list.append(h("div", { class: "prow" },
    h("div", { class: "top" }, h("span", { class: "pn grow" }, "نفس الأذان لكل الصلوات")),
    h("div", { class: "bot" }, all,
      h("button", { class: "mini", onclick: async () => { if (await act("prayer/settings", { key: "all", file: all.value || null }, "تم")) loadPrayer(); } }, "تطبيق"))));
  const hot = (d.next || "");
  ORDER.forEach(k => {
    const s = d.settings[k];
    const off = h("span", { class: "muted small off" }, (s.offset > 0 ? "+" : "") + s.offset + "د");
    const setOff = async n => { if (await act("prayer/settings", { key: k, offset: n })) { s.offset = n; off.textContent = (n > 0 ? "+" : "") + n + "د"; setTimeout(loadPrayer, 500); } };
    const top = h("div", { class: "top" }, h("span", { class: "pn" }, s.name), h("span", { class: "pt" }, d.times[k] || "--:--"), h("span", { class: "grow" }),
      h("button", { class: "mini", onclick: () => setOff(s.offset - 1) }, "−"), off, h("button", { class: "mini", onclick: () => setOff(s.offset + 1) }, "+"));
    const row = h("div", { class: "prow" }, top);
    if (k !== "sunrise") {
      const sw = h("button", { class: "switch" + (s.enabled ? " on" : ""), "aria-label": "تفعيل الأذان" });
      sw.onclick = async () => { s.enabled = !s.enabled; sw.classList.toggle("on", s.enabled); await act("prayer/settings", { key: k, enabled: s.enabled }); };
      top.append(sw);
      row.append(h("div", { class: "bot" },
        fileSelect(d.files, s.file, f => act("prayer/settings", { key: k, file: f }, "تم الحفظ")),
        h("button", { class: "mini", title: "تجربة", onclick: () => act("adhan/test", { file: s.file || "" }) }, "▶ تجربة")));
    }
    list.append(row);
  });
  renderFiles(d.files);
}
function renderFiles(files) {
  const box = $("#adhanFiles"); box.replaceChildren();
  if (!files.length) box.append(h("p", { class: "muted small" }, "ما فيه ملفات أذان بعد. ارفع ملف أو حمّل من الرابط أو ابحث."));
  files.forEach(f => box.append(h("div", { class: "frow" }, h("span", { class: "grow" }, f.name),
    h("span", { class: "muted small" }, (f.size / 1048576).toFixed(1) + "MB"),
    h("button", { class: "mini", onclick: () => act("adhan/test", { file: f.name }) }, "▶"),
    h("button", { class: "mini", onclick: async () => { if (confirm("حذف " + f.name + "؟") && await act("adhan/delete", { file: f.name }, "تم الحذف")) loadPrayer(); } }, "🗑"))));
}
$("#refreshTimes").onclick = async () => { await act("prayer/refresh", {}, "جاري التحديث…"); setTimeout(loadPrayer, 2500); };
$("#upload").onchange = async e => {
  const f = e.target.files[0]; if (!f) return;
  if (f.size > 40 * 1048576) return toast("الحد الأقصى 40 ميجا", true);
  toast("جاري الرفع…");
  try {
    const r = await fetch("/api/adhan/upload?name=" + encodeURIComponent(f.name), { method: "POST", headers: { "X-Token": token }, body: f });
    const j = await r.json(); if (!r.ok) throw new Error(j.error);
    toast("تم رفع " + j.name); loadPrayer();
  } catch (err) { toast(err.message, true); }
  e.target.value = "";
};
$("#adhanUrlGo").onclick = async () => {
  const url = $("#adhanUrl").value.trim(); if (!url) return;
  toast("جاري التحميل على الشاشة…");
  if (await act("adhan/url", { url }, "تم التحميل")) { $("#adhanUrl").value = ""; loadPrayer(); }
};
$("#adhanSearch").onclick = async () => {
  const q = $("#adhanQ").value.trim() || "adhan"; const box = $("#adhanResults");
  box.replaceChildren(h("p", { class: "muted small" }, "جاري البحث…"));
  try {
    const r = (await api("adhan/search?q=" + encodeURIComponent(q))).results;
    box.replaceChildren(...(r.length ? r : [{ id: "", title: "ما فيه نتائج" }]).map(x => h("div", { class: "res" },
      h("span", { class: "grow", dir: "auto" }, x.title),
      x.id && h("button", { class: "mini", onclick: async () => { toast("جاري التحميل…"); if (await act("adhan/archive", { id: x.id }, "تم التحميل")) loadPrayer(); } }, "تحميل"))));
  } catch (e) { box.replaceChildren(h("p", { class: "err small" }, e.message)); }
};

/* ---------------------------------------------------------------- radio */
async function loadRadio() {
  let d; try { d = await api("radio"); } catch (e) { return toast(e.message, true); }
  $("#stations").replaceChildren(...d.stations.map((s, i) => h("div", { class: "prow" + (d.playing && d.name === s.name ? " hot" : "") },
    h("span", { class: "grow" }, s.name),
    h("button", { class: "mini", onclick: async () => { await act("radio/play", s, "تشغيل " + s.name); setTimeout(loadRadio, 800); } }, "▶"),
    h("button", { class: "mini", onclick: async () => { if (confirm("حذف المحطة؟") && await act("radio/remove", { index: i })) loadRadio(); } }, "🗑"))));
  if (d.error) toast(d.error, true);
}
$("#radioStop").onclick = async () => { await act("radio/stop"); loadRadio(); };
$("#stAdd").onclick = async () => {
  const name = $("#stName").value.trim() || "محطة", url = $("#stUrl").value.trim(); if (!url) return;
  if (await act("radio/add", { name, url }, "تمت الإضافة")) { $("#stName").value = $("#stUrl").value = ""; loadRadio(); }
};

/* ---------------------------------------------------------------- more */
let instTimer;
function watchInstall() {
  clearInterval(instTimer);
  instTimer = setInterval(async () => {
    try {
      const s = (await api("install/status")).status;
      $("#apkStatus").textContent = ({ idle: "", downloading: "جاري التنزيل…", installing: "جاري التثبيت…", done: "✔ تم التثبيت", "opened-installer": "افتح نافذة التثبيت على الشاشة" })[s] || s;
      if (s === "done" || s.startsWith("error") || s === "opened-installer") { clearInterval(instTimer); if (s === "done") loadApps(); }
    } catch (e) { clearInterval(instTimer); }
  }, 1200);
}
async function installUrl(url) {
  if (await act("install", { url }, "بدأ التنزيل على الشاشة")) watchInstall();
}
$("#apkGo").onclick = () => { const u = $("#apkUrl").value.trim(); if (u) installUrl(u); };
$("#updCheck").onclick = async () => {
  const out = $("#updOut"); out.textContent = "جاري الفحص…";
  try {
    const j = await api("update/check");
    out.replaceChildren(h("div", {}, "آخر إصدار: " + j.tag + " (الحالي " + j.current + ")"),
      ...j.assets.filter(a => a.name.endsWith(".apk")).map(a => h("div", { class: "res" }, h("span", { class: "grow", dir: "ltr" }, a.name),
        h("button", { class: "mini", onclick: () => installUrl(a.url) }, "تثبيت"))));
  } catch (e) { out.textContent = "تعذّر الفحص: " + e.message + " (المستودع الخاص يحتاج رابط مباشر)"; }
};
$("#openAirscreen").onclick = () => act("open", { url: "market://details?id=com.ionitech.airscreen" }, "فتح المتجر على الشاشة");
$("#openGo").onclick = () => { const u = $("#openUrl").value.trim(); if (u) act("open", { url: u }, "تم الإرسال للشاشة"); };
$("#unpair").onclick = () => { localStorage.removeItem(TOKEN_KEY); token = ""; showPair(); };
$("#newPin").onclick = async () => { if (confirm("هذا يفصل كل الأجهزة ويغيّر الرمز. متأكد؟") && await act("pair/new")) { localStorage.removeItem(TOKEN_KEY); token = ""; showPair(); } };

/* ---------------------------------------------------------------- Termux bridge (only inside the Android app) */
if (window.Android && window.Android.changeTv) {
  $("#tab-more").prepend(h("div", { class: "card" }, h("h3", {}, "تغيير الشاشة"),
    h("button", { onclick: () => window.Android.changeTv() }, "ربط شاشة ثانية")));
}
if (window.Android && window.Android.hasTermux && window.Android.hasTermux()) {
  $("#termuxCard").classList.remove("hidden");
  const host = location.hostname;
  [["تحديث الحزم", "pkg update -y && pkg upgrade -y"],
   ["تثبيت الأدوات", "pkg install -y android-tools nmap curl git python"],
   ["اتصال ADB بالشاشة", `adb connect ${host}:5555`],
   ["قائمة أجهزة ADB", "adb devices"],
   ["فحص الشبكة", `nmap -sn ${host.split(".").slice(0, 3).join(".")}.0/24`]]
    .forEach(([n, c]) => $("#termuxPresets").append(h("button", { onclick: () => { $("#termuxCmd").value = c; } }, n)));
  let seq = 0;
  window.onTermuxResult = (id, json) => {
    const r = typeof json === "string" ? JSON.parse(json) : json;
    $("#termuxOut").textContent = r.error ? "خطأ: " + r.error : `exit ${r.exitCode}\n${r.stdout || ""}${r.stderr ? "\n" + r.stderr : ""}`;
  };
  $("#termuxRun").onclick = () => {
    const cmd = $("#termuxCmd").value.trim(); if (!cmd) return;
    $("#termuxOut").textContent = "بانتظار موافقتك على الموبايل…";
    window.Android.termuxRun(String(++seq), cmd);
  };
  $("#termuxSetup").onclick = () => {
    window.Android.copyText('mkdir -p ~/.termux && echo "allow-external-apps=true" >> ~/.termux/termux.properties');
    toast("اننسخ الأمر. الصقه في Termux ثم أعد تشغيل Termux");
  };
}

/* ---------------------------------------------------------------- boot */
function start() {
  $("#pair").classList.add("hidden"); $("#main").classList.remove("hidden");
  loadApps(); poll(); setInterval(poll, 2500);
}
if (token) { api("state").then(start).catch(() => { if (!token) showPair(); }); } else showPair();
