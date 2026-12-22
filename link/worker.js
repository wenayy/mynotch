// MyNotch permanent phone link.
// The Mac's address on a phone hotspot changes every time the hotspot restarts, so a Home Screen
// bookmark of http://<ip>:51515/... goes dead. This Worker only remembers the Mac's current local
// IP + port; the phone opens https://<worker>/m/<id>#<token>, the page looks the address up and
// jumps there. Files, messages and calls never pass through here, and every secret stays in the
// #fragment, which browsers don't send to servers.
//
//   POST /set     {key, ip, port}  Mac reports its address. id = first 32 hex of sha256(key), so
//                                  only the holder of the key can change that id's address.
//   GET  /a/<id>  {ip, port, t}    current address (t = last report, ms)
//   GET  /m/<id>                   launcher page
//   GET  /p/<id>                   pairing page for the Android app; #<page token or ->.<one-time code> never leaves the phone
//   GET  /mynotch.apk              the Android app (static file, built by scripts/android.sh)
import ICON from "./icon.js";
import { DurableObject } from "cloudflare:workers";

const ID = /^[0-9a-f]{32}$/;
// Lets Android open /p/ links straight in the app. Fingerprint of the key that signs the APK.
const APP = { package_name: "com.vinay.mynotch.phone", sha256_cert_fingerprints: ["38:98:91:FE:B5:F5:5F:62:DD:20:17:7E:3E:AC:B2:53:E1:EE:24:89:71:8A:01:25:57:1D:95:6C:1B:4D:44:B8"] };
const TTL = 60 * 60 * 24 * 60; // forget a Mac that hasn't reported in 60 days

// One Mac's address. A Durable Object, because reads are always current: KV kept serving the old
// address for up to a minute after a change, long enough to miss a phone call.
export class Address extends DurableObject {
  async set(a) {
    await this.ctx.storage.put("a", a);
    await this.ctx.storage.setAlarm(Date.now() + TTL * 1000);
  }
  async get() { return (await this.ctx.storage.get("a")) || null; }
  async alarm() { await this.ctx.storage.deleteAll(); }
}
const address = (env, id) => env.ADDRESS.get(env.ADDRESS.idFromName(id));

async function idFor(key) {
  const h = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(key));
  return [...new Uint8Array(h)].slice(0, 16).map(b => b.toString(16).padStart(2, "0")).join("");
}

// Only private LAN addresses: this must never become a redirector to arbitrary hosts.
function privateIPv4(ip) {
  const m = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(ip || "");
  if (!m) return false;
  const [a, b, c, d] = m.slice(1).map(Number);
  if ([a, b, c, d].some(n => n > 255)) return false;
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
}

// Only our own script may run, nobody may put these pages in a frame, and always over https.
const SAFE = { "x-content-type-options": "nosniff", "referrer-policy": "no-referrer", "strict-transport-security": "max-age=31536000" };
function page(html) {
  const nonce = btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(16))));
  return new Response(html.replace("<script>", `<script nonce="${nonce}">`), { headers: {
    ...SAFE, "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "x-frame-options": "DENY",
    "content-security-policy": `default-src 'none'; script-src 'nonce-${nonce}'; style-src 'unsafe-inline'; img-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`,
  } });
}

const json = (o, status = 200) => new Response(JSON.stringify(o), {
  status, headers: { ...SAFE, "content-type": "application/json", "cache-control": "no-store" },
});

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const p = url.pathname.split("/").filter(Boolean);
    if (url.protocol === "http:" && url.hostname.endsWith(".workers.dev")) return Response.redirect("https:" + url.href.slice(5), 301);

    if (req.method === "POST" && url.pathname === "/set") {
      if (!(await env.SETS.limit({ key: req.headers.get("cf-connecting-ip") || "?" })).success) return json({ error: "slow down" }, 429);
      let body;
      try { body = await req.json(); } catch { return json({ error: "bad json" }, 400); }
      const { key, ip, port } = body || {};
      if (typeof key !== "string" || key.length < 32 || key.length > 128) return json({ error: "bad key" }, 400);
      if (!privateIPv4(ip)) return json({ error: "bad ip" }, 400);
      if (!Number.isInteger(port) || port < 1024 || port > 65535) return json({ error: "bad port" }, 400);
      const id = await idFor(key);
      await address(env, id).set({ ip, port, t: Date.now() });
      return json({ id });
    }

    if (req.method === "GET" && p[0] === "a" && ID.test(p[1] || "")) {
      const v = await address(env, p[1]).get() || await env.LINKS.get(p[1], "json");      // KV: Macs that last reported before 1.2
      return v ? json(v) : json({ error: "unknown" }, 404);
    }

    if (req.method === "GET" && p[0] === "m" && ID.test(p[1] || "") && p.length === 2) {
      return page(PAGE);
    }

    if (req.method === "GET" && p[0] === "p" && ID.test(p[1] || "") && p.length === 2) {
      return page(PAIR);
    }

    if (req.method === "GET" && url.pathname === "/.well-known/assetlinks.json") {
      return json([{ relation: ["delegate_permission/common.handle_all_urls"], target: { namespace: "android_app", ...APP } }]);
    }

    if (req.method === "GET" && url.pathname === "/icon.png") {
      const bin = Uint8Array.from(atob(ICON), c => c.charCodeAt(0));
      return new Response(bin, { headers: { "content-type": "image/png", "cache-control": "public, max-age=604800" } });
    }

    return new Response("Not found", { status: 404 });
  },
};

const PAGE = `<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#000000"><meta name="apple-mobile-web-app-title" content="MyNotch">
<title>MyNotch</title><link rel="apple-touch-icon" href="/icon.png"><link rel="icon" type="image/png" href="/icon.png">
<style>
body{margin:0;background:#000;color:#f2f2f7;font:17px -apple-system,system-ui,sans-serif;display:flex;min-height:100vh;align-items:center;justify-content:center}
main{max-width:420px;padding:28px;text-align:center}
img{width:72px;height:72px;border-radius:16px}
h1{font-size:22px;margin:14px 0 6px}
p{color:#8e8e93;font-size:15px;line-height:1.4;margin:8px 0}
.card{background:#1c1c1e;border-radius:14px;padding:14px;margin:18px 0;color:#f2f2f7;font-size:15px;text-align:left}
a.btn{display:inline-block;background:#0a84ff;color:#fff;text-decoration:none;border-radius:12px;padding:12px 26px;font-weight:600;margin-top:8px}
</style></head><body><main>
<img src="/icon.png" alt=""><h1 id="h">Opening MyNotch…</h1><p id="msg"></p>
<div id="tip" class="card" style="display:none"><b>Save this page, not the next one.</b><br>
Add it to your Home Screen now (⋮ → Add to Home screen, or Share → Add to Home Screen). This link keeps working when your Mac's address changes. No more scanning.</div>
<a id="go" class="btn" style="display:none">Open MyNotch</a>
</main><script>
(async()=>{
  const id=location.pathname.split('/')[2], k='tok:'+id;
  const h=location.hash.slice(1);
  if(h)localStorage.setItem(k,h);
  const tok=h||localStorage.getItem(k);
  const $=s=>document.getElementById(s);
  const say=(t,m)=>{$('h').textContent=t;$('msg').textContent=m||''};
  if(!tok)return say("Scan the QR code once","Open the Phone tab in MyNotch on your Mac and scan the code there with this phone.");
  let a;
  try{const r=await fetch('/a/'+id,{cache:'no-store'});if(r.ok)a=await r.json()}catch(_){}
  if(!a)return say("Can't look up your Mac","This phone needs internet for a second to find your Mac. Check mobile data, then reopen.");
  const target='http://'+a.ip+':'+a.port+'/d/'+tok+'#via-link';
  const go=$('go');go.href=target;
  const first=!localStorage.getItem('seen:'+id);
  localStorage.setItem('seen:'+id,'1');
  const mins=Math.round((Date.now()-a.t)/60000);
  if(first){say("MyNotch","");$('tip').style.display='block';go.style.display='inline-block';return}
  if(mins>90){say("Your Mac hasn't checked in for "+(mins>120?Math.round(mins/60)+" h":mins+" min"),"Make sure MyNotch is running and the Mac is on your hotspot or the same Wi-Fi.");go.style.display='inline-block';return}
  location.replace(target);
})();
</script></body></html>`;

const PAIR = `<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#000000"><title>Connect to MyNotch</title><link rel="icon" type="image/png" href="/icon.png">
<style>
body{margin:0;background:#000;color:#f5f5f7;font:17px/1.45 system-ui,sans-serif}
main{max-width:440px;margin:0 auto;padding:48px 24px}
img{width:64px;height:64px;border-radius:15px}
h1{font-size:26px;line-height:1.2;margin:20px 0 8px}
p{color:#a1a1a6;margin:0 0 28px}
h2{font-size:18px;margin:0 0 4px}
section{margin:0 0 28px}section p{font-size:15px;margin:0 0 12px}
a{display:flex;align-items:center;justify-content:center;min-height:52px;border-radius:26px;text-decoration:none;font-weight:600}
a:focus-visible{outline:3px solid #f5f5f7;outline-offset:3px}
details{margin-top:14px;color:#a1a1a6;font-size:15px}summary{color:#f5f5f7;padding:8px 0}code{color:#f5f5f7}
.in{display:inline;color:#f5f5f7;text-decoration:underline;font-weight:400}.go{background:#d97757;color:#000}.get{background:#2c2c2e;color:#f5f5f7}
</style></head><body><main>
<img src="/icon.png" alt=""><h1 id="h">Your phone, in your Mac's notch</h1><p id="m">Calls, messages, files and text, both ways. Two steps, once.</p>
<div id="steps">
<section><h2>1. Install the app</h2><p>Open the download and allow installs from your browser if Android asks.</p><a class="get" href="/mynotch.apk">Download MyNotch for Android</a>
<details><summary>"App blocked to protect your device"?</summary><p>In some countries, India included, Google blocks every app that reads notifications when it comes from a browser. Install it from your Mac by USB cable instead: turn on USB debugging on the phone, then run <code>./scripts/android.sh install</code> in the MyNotch project. Leave Play Protect on.</p></details></section>
<section><h2>2. Connect</h2><p>Come back to this page after installing.</p><a class="go" id="go">Connect this phone</a></section>
<p id="nope">Only want files and text? <a class="in" id="web">Use the browser, no app</a></p>
</div></main><script>
(()=>{
  const id=location.pathname.split('/')[2], s=location.hash.slice(1), $=x=>document.getElementById(x);
  const stop=(h,m)=>{$('h').textContent=h;$('m').textContent=m;$('steps').remove()};
  if(!/^[A-Za-z0-9_-]+[.][A-Za-z0-9_-]+$/.test(s))return stop('Scan the code again','Open the Phone tab in MyNotch on your Mac and scan the code there.');
  // iPhones don't let apps read calls and notifications. Files and text work in the browser, if that's switched on.
  const tok=s.split('.')[0], web='/m/'+id+'#'+tok, android=/Android/i.test(navigator.userAgent);
  if(!android)return tok==='-'?stop('One switch first','The app is for Android. For files and text in this browser, click "Turn on" next to iPhone under the code on your Mac, then scan again.'):location.replace(web);
  if(tok==='-')$('nope').remove();else $('web').href=web;
  // Handed only to our app, by package name, so no other app can catch the key.
  $('go').href='intent://pair/'+id+'/'+s+'#Intent;scheme=mynotch;package=com.vinay.mynotch.phone;end';
})();
</script></body></html>`;
