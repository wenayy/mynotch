// MyNotch permanent phone link.
// The Mac's address on a phone hotspot changes every time the hotspot restarts, so a Home Screen
// bookmark of http://<ip>:51515/... goes dead. This Worker only remembers the Mac's current local
// IP + port; the phone opens https://<worker>/m/<id>#<token>, the page looks the address up and
// jumps there. Files never pass through here, and the page token stays in the #fragment, which
// browsers don't send to servers.
//
//   POST /set     {key, ip, port}  Mac reports its address. id = first 32 hex of sha256(key), so
//                                  only the holder of the key can change that id's address.
//   GET  /a/<id>  {ip, port, t}    current address (t = last report, ms)
//   GET  /m/<id>                   launcher page
import ICON from "./icon.js";

const ID = /^[0-9a-f]{32}$/;
const TTL = 60 * 60 * 24 * 60; // forget a Mac that hasn't reported in 60 days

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

const json = (o, status = 200) => new Response(JSON.stringify(o), {
  status, headers: { "content-type": "application/json", "cache-control": "no-store" },
});

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const p = url.pathname.split("/").filter(Boolean);

    if (req.method === "POST" && url.pathname === "/set") {
      let body;
      try { body = await req.json(); } catch { return json({ error: "bad json" }, 400); }
      const { key, ip, port } = body || {};
      if (typeof key !== "string" || key.length < 32 || key.length > 128) return json({ error: "bad key" }, 400);
      if (!privateIPv4(ip)) return json({ error: "bad ip" }, 400);
      if (!Number.isInteger(port) || port < 1024 || port > 65535) return json({ error: "bad port" }, 400);
      const id = await idFor(key);
      await env.LINKS.put(id, JSON.stringify({ ip, port, t: Date.now() }), { expirationTtl: TTL });
      return json({ id });
    }

    if (req.method === "GET" && p[0] === "a" && ID.test(p[1] || "")) {
      const v = await env.LINKS.get(p[1]);
      return v ? json(JSON.parse(v)) : json({ error: "unknown" }, 404);
    }

    if (req.method === "GET" && p[0] === "m" && ID.test(p[1] || "") && p.length === 2) {
      return new Response(PAGE, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" } });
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
  if(!tok)return say("Scan the QR code once","Open MyNotch on your Mac → Shelf → Send from your phone, and scan the code with this phone.");
  let a;
  try{const r=await fetch('/a/'+id,{cache:'no-store'});if(r.ok)a=await r.json()}catch(_){}
  if(!a)return say("Can't look up your Mac","This phone needs internet for a second to find your Mac. Check mobile data, then reopen.");
  const target='http://'+a.ip+':'+a.port+'/d/'+tok+'#via-link';
  const go=$('go');go.href=target;
  const first=!localStorage.getItem('seen:'+id);
  localStorage.setItem('seen:'+id,'1');
  const mins=Math.round((Date.now()-a.t)/60000);
  if(first){say("MyNotch","");$('tip').style.display='block';go.style.display='inline-block';return}
  if(mins>90){say("Your Mac hasn't checked in for "+(mins>120?Math.round(mins/60)+" h":mins+" min"),"Make sure MyNotch is running with Send from your phone turned on and the Mac is on your hotspot.");go.style.display='inline-block';return}
  location.replace(target);
})();
</script></body></html>`;
