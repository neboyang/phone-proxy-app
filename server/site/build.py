"""Phone Proxy 静态站点生成器。

输出 dist/：
  index.html          公开下载页
  config/index.html   配置二维码页（含密钥，由 Caddy basicauth 保护）
  phoneproxy.apk      指定 --apk 时复制

密钥全部从 ../../local.secrets 读取，本文件不含任何真实值。dist/ 已加入 .git/info/exclude。

用法：
  uv run --index-url https://mirrors.aliyun.com/pypi/simple --with qrcode python -I build.py [--apk PATH] [--version X.Y.Z]
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import html
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path
from urllib.parse import quote

import qrcode

HERE = Path(__file__).resolve().parent
SECRETS = HERE.parent.parent / "local.secrets"
DIST = HERE / "dist"
SITE_URL = "https://pp.134-185-82-182.sslip.io"
AAPT2 = Path("D:/android-sdk/build-tools/35.0.0/aapt2.exe")


def load_secrets() -> dict[str, str]:
    out = {}
    for line in SECRETS.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def qr_svg(data: str, label: str) -> str:
    """二维码 → 内联 SVG（一条 path，按模块画方块），始终深色码点 + 白底，便于各种相机识别。"""
    q = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_M, border=2)
    q.add_data(data)
    q.make(fit=True)
    m = q.get_matrix()
    n = len(m)
    parts = []
    for y, row in enumerate(m):
        x = 0
        while x < n:
            if row[x]:
                start = x
                while x < n and row[x]:
                    x += 1
                parts.append(f"M{start} {y}h{x - start}v1h-{x - start}z")
            else:
                x += 1
    return (
        f'<svg class="qr" viewBox="0 0 {n} {n}" role="img" aria-label="{html.escape(label)}" '
        f'shape-rendering="crispEdges" xmlns="http://www.w3.org/2000/svg">'
        f'<rect width="{n}" height="{n}" fill="#fff"/><path fill="#0f1726" d="{"".join(parts)}"/></svg>'
    )


def config_link(d: dict) -> str:
    raw = json.dumps(d, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return "pproxy://config?d=" + base64.urlsafe_b64encode(raw).decode().rstrip("=")


def apk_info(apk: Path, version: str | None) -> dict:
    data = apk.read_bytes()
    info = {"size": f"{len(data) / 1024 / 1024:.1f} MB", "sha256": hashlib.sha256(data).hexdigest(), "version": version}
    if not version and AAPT2.exists():
        try:
            out = subprocess.run([str(AAPT2), "dump", "badging", str(apk)], capture_output=True, text=True, timeout=60).stdout
            mm = re.search(r"versionName='([^']+)'", out)
            if mm:
                info["version"] = mm.group(1)
        except Exception:
            pass
    info["version"] = info["version"] or "?"
    return info


E = html.escape

LOGO = (
    '<svg viewBox="0 0 48 48" aria-hidden="true"><rect width="48" height="48" rx="14" fill="var(--brand)"/>'
    '<path d="M24 31.5v-9" stroke="#fff" stroke-width="3" stroke-linecap="round"/>'
    '<circle cx="24" cy="19.5" r="3.2" fill="#fff"/>'
    '<path d="M17.2 13.6a10 10 0 0 0 0 11.8M30.8 13.6a10 10 0 0 1 0 11.8" stroke="#fff" stroke-width="2.6" fill="none" stroke-linecap="round" opacity=".9"/>'
    '<path d="M12.6 9.6a16 16 0 0 0 0 19.8M35.4 9.6a16 16 0 0 1 0 19.8" stroke="#BED4FF" stroke-width="2.4" fill="none" stroke-linecap="round" opacity=".8"/>'
    '<path d="M18 37.5h12" stroke="#fff" stroke-width="3" stroke-linecap="round"/></svg>'
)

CSS = r"""
:root{
  --brand:#1E5AA8;--primary:#004287;--on-primary:#fff;--pc:#1E5AA8;--on-pc:#BED4FF;
  --bg:#F9F9FF;--surface:#F9F9FF;--on-surface:#191C21;--muted:#424751;--card:#F3F3FA;--card2:#EDEDF5;
  --line:#C2C6D3;--code:#E7E8EF;--warn-bg:#FFDBC8;--on-warn:#321300;--ok:#006D43;
  --radius:20px;--radius-s:12px;
  --font:-apple-system,BlinkMacSystemFont,"PingFang SC","HarmonyOS Sans SC","MiSans","Noto Sans SC","Source Han Sans SC","Microsoft YaHei",system-ui,sans-serif;
  --mono:ui-monospace,"SF Mono","JetBrains Mono",Menlo,Consolas,"Liberation Mono",monospace;
  color-scheme:light;
}
@media (prefers-color-scheme:dark){:root:not([data-theme="light"]){
  --primary:#AAC7FF;--on-primary:#002F64;--bg:#111318;--surface:#111318;--on-surface:#E1E2E9;--muted:#C2C6D3;
  --card:#191C21;--card2:#1D2025;--line:#424751;--code:#0C0E13;--warn-bg:#743400;--on-warn:#FFDBC8;--ok:#76DAA1;color-scheme:dark}}
:root[data-theme="dark"]{--primary:#AAC7FF;--on-primary:#002F64;--bg:#111318;--surface:#111318;--on-surface:#E1E2E9;--muted:#C2C6D3;
  --card:#191C21;--card2:#1D2025;--line:#424751;--code:#0C0E13;--warn-bg:#743400;--on-warn:#FFDBC8;--ok:#76DAA1;color-scheme:dark}
*{box-sizing:border-box}
html{-webkit-text-size-adjust:100%}
body{margin:0;background:var(--bg);color:var(--on-surface);font:15px/1.65 var(--font);letter-spacing:.01em}
a{color:var(--primary)}
.wrap{max-width:880px;margin:0 auto;padding:0 16px}
header.top{display:flex;align-items:center;gap:12px;padding:18px 0}
header.top svg{width:36px;height:36px;flex:none}
header.top b{font-size:17px;font-weight:650}
header.top nav{margin-left:auto;display:flex;gap:4px}
header.top nav a{color:var(--muted);text-decoration:none;font-size:14px;padding:8px 10px;border-radius:10px}
header.top nav a:hover{background:var(--card)}
.hero{background:var(--pc);color:var(--on-pc);border-radius:28px;padding:28px 24px;display:grid;gap:24px;
  grid-template-columns:1fr;position:relative;overflow:hidden}
.hero::after{content:"";position:absolute;right:-80px;top:-80px;width:260px;height:260px;border-radius:50%;
  border:28px solid rgba(190,212,255,.10);pointer-events:none}
.hero h1{margin:0;font-size:30px;line-height:1.2;color:#fff;font-weight:700;letter-spacing:-.01em}
.hero p.lead{margin:10px 0 0;font-size:16px;color:var(--on-pc)}
.meta{display:flex;flex-wrap:wrap;gap:8px;margin-top:18px}
.chip{font-size:12.5px;padding:4px 10px;border-radius:999px;background:rgba(255,255,255,.12);color:#fff;font-variant-numeric:tabular-nums}
.btn{display:inline-flex;align-items:center;justify-content:center;gap:8px;min-height:48px;padding:0 22px;border-radius:999px;
  font:600 15px var(--font);text-decoration:none;border:0;cursor:pointer}
.btn-hero{background:#fff;color:var(--brand);margin-top:22px}
.btn-hero[aria-disabled="true"]{opacity:.6;pointer-events:none}
.btn svg{width:18px;height:18px}
.qrbox{background:#fff;border-radius:18px;padding:12px;width:176px;justify-self:start}
.qrbox svg.qr{display:block;width:100%;height:auto}
.qrbox small{display:block;text-align:center;color:#424751;font-size:12px;margin-top:6px}
.sha{font:12px/1.5 var(--mono);color:var(--on-pc);opacity:.9;word-break:break-all;margin-top:14px}
@media (min-width:720px){.hero{grid-template-columns:1fr auto;padding:36px}.hero h1{font-size:36px}.qrbox{align-self:center}}
section{padding:36px 0 4px}
h2{font-size:21px;line-height:1.3;margin:0 0 6px;font-weight:650}
.sub{color:var(--muted);margin:0 0 18px}
.steps{list-style:none;margin:0;padding:0;display:grid;gap:10px}
.steps li{background:var(--card);border-radius:var(--radius-s);padding:14px 16px 14px 56px;position:relative}
.steps li::before{counter-increment:s;content:counter(s);position:absolute;left:16px;top:14px;width:26px;height:26px;border-radius:50%;
  background:var(--primary);color:var(--on-primary);font:600 13px/26px var(--font);text-align:center}
.steps{counter-reset:s}
.steps b{display:block;font-weight:600}
.steps span{color:var(--muted);font-size:14px}
.grid{display:grid;gap:12px;grid-template-columns:1fr}
@media (min-width:720px){.grid.two{grid-template-columns:1fr 1fr}}
.card{background:var(--card);border-radius:var(--radius);padding:20px}
.card h3{margin:0 0 4px;font-size:16px;font-weight:650}
.card p{margin:0 0 12px;color:var(--muted);font-size:14px}
.kv{display:grid;grid-template-columns:auto 1fr;gap:6px 14px;font-size:14px;margin:0}
.kv dt{color:var(--muted)}
.kv dd{margin:0;font-family:var(--mono);font-variant-numeric:tabular-nums;word-break:break-all}
.code{position:relative;margin:10px 0 0}
.code pre{margin:0;background:var(--code);border-radius:var(--radius-s);padding:14px 16px;padding-right:64px;overflow-x:auto;
  font:12.5px/1.6 var(--mono);white-space:pre}
.copy{position:absolute;top:8px;right:8px;min-height:32px;padding:0 12px;border-radius:999px;border:1px solid var(--line);
  background:var(--surface);color:var(--on-surface);font:500 12.5px var(--font);cursor:pointer}
.copy.done{color:var(--ok);border-color:var(--ok)}
.tabs{display:flex;gap:6px;flex-wrap:wrap;margin-bottom:4px}
details.platform{background:var(--card);border-radius:var(--radius-s);margin-top:10px}
details.platform summary{cursor:pointer;list-style:none;padding:14px 16px;font-weight:600;display:flex;align-items:center;gap:10px}
details.platform summary::-webkit-details-marker{display:none}
details.platform summary::after{content:"";margin-left:auto;width:8px;height:8px;border-right:2px solid var(--muted);border-bottom:2px solid var(--muted);transform:rotate(45deg);transition:transform .2s}
details.platform[open] summary::after{transform:rotate(-135deg)}
details.platform .body{padding:0 16px 16px;color:var(--muted);font-size:14px}
details.platform .body ol{margin:0;padding-left:20px}
.tag{font:600 11px var(--font);padding:2px 8px;border-radius:999px;background:var(--card2);color:var(--muted)}
.note{background:var(--warn-bg);color:var(--on-warn);border-radius:var(--radius-s);padding:12px 16px;font-size:14px;margin:0 0 16px}
footer{color:var(--muted);font-size:13px;padding:40px 0 48px;border-top:1px solid var(--line);margin-top:40px}
/* config page */
.cfg{display:grid;gap:16px}
.cfg .card{padding:0;overflow:hidden}
.cfg .head{background:var(--pc);color:#fff;padding:18px 20px;display:flex;align-items:baseline;gap:10px}
.cfg .head b{font-size:18px}
.cfg .head span{color:var(--on-pc);font-variant-numeric:tabular-nums}
.cfg .pane{display:grid;gap:18px;padding:20px;grid-template-columns:1fr}
@media (min-width:720px){.cfg .pane{grid-template-columns:200px 1fr}}
.cfg .qrbox{width:200px;justify-self:center}
/* grid 子项默认 min-width:auto，会被长链接（pre）撑破屏幕；归零后由 pre 自己横向滚动 */
.hero>*,.grid>*,.cfg>*,.cfg .pane>*{min-width:0}
.cfg .divider{height:1px;background:var(--line);margin:0 20px;opacity:.6}
.cfg h4{margin:0 0 4px;font-size:15px}
.cfg .desc{color:var(--muted);font-size:13.5px;margin:0 0 8px}
"""

COPY_JS = r"""
document.querySelectorAll('.copy').forEach(function(b){b.addEventListener('click',function(){
  var t=document.getElementById(b.dataset.target);var s=t?t.innerText:'';
  var done=function(){b.classList.add('done');var o=b.textContent;b.textContent='已复制';setTimeout(function(){b.classList.remove('done');b.textContent=o},1600)};
  if(navigator.clipboard&&window.isSecureContext){navigator.clipboard.writeText(s).then(done,function(){fallback(s);done()})}else{fallback(s);done()}
})});
function fallback(s){var a=document.createElement('textarea');a.value=s;a.style.position='fixed';a.style.opacity='0';document.body.appendChild(a);a.select();try{document.execCommand('copy')}catch(e){}document.body.removeChild(a)}
"""

_ids = [0]


def code(text: str) -> str:
    _ids[0] += 1
    i = f"c{_ids[0]}"
    return f'<div class="code"><pre id="{i}">{E(text)}</pre><button class="copy" data-target="{i}" type="button">复制</button></div>'


def page(title: str, body: str, noindex: bool = False) -> str:
    robots = '<meta name="robots" content="noindex,nofollow">' if noindex else ""
    return f"""<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#1E5AA8">{robots}
<title>{E(title)}</title>
<link rel="icon" href="data:image/svg+xml,{quote(LOGO.replace('var(--brand)', '#1E5AA8'))}">
<style>{CSS}</style></head>
<body><div class="wrap">{body}</div><script>{COPY_JS}</script></body></html>
"""


DL_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4v11m0 0 4.5-4.5M12 15l-4.5-4.5M5 19.5h14"/></svg>'


def build_index(apk: dict | None, host: str) -> str:
    apk_url = f"{SITE_URL}/phoneproxy.apk"
    if apk:
        meta = (f'<span class="chip">版本 {E(apk["version"])}</span><span class="chip">{E(apk["size"])}</span>'
                f'<span class="chip">Android 8.0+ · arm64</span>')
        btn = f'<a class="btn btn-hero" href="/phoneproxy.apk" download>{DL_ICON}下载 APK</a>'
        sha = f'<div class="sha">SHA-256 {E(apk["sha256"])}</div>'
    else:
        meta = '<span class="chip">Android 8.0+ · arm64</span>'
        btn = f'<a class="btn btn-hero" aria-disabled="true">{DL_ICON}即将提供</a>'
        sha = ""

    clash = f"""proxies:
  - name: phone-proxy
    type: socks5
    server: {host}
    port: 21080          # 海外手机用 21081
    username: <用户名>
    password: <密码>
    udp: false"""

    body = f"""
<header class="top">{LOGO}<b>Phone Proxy</b>
<nav><a href="#install">安装</a><a href="#client">客户端</a><a href="#activate">换 IP</a></nav></header>

<div class="hero">
  <div>
    <h1>把手机的 4G/5G 变成你的专属出口</h1>
    <p class="lead">手机蜂窝网络做成 SOCKS5 代理，经加密隧道映射到服务器。你的设备连上服务器，出口就是这台手机的运营商 IP。</p>
    <div class="meta">{meta}</div>
    {btn}
    {sha}
  </div>
  <div class="qrbox">{qr_svg(apk_url, "下载地址二维码")}<small>手机扫码下载</small></div>
</div>

<section id="install">
  <h2>安装与配置</h2>
  <p class="sub">四步完成，大约两分钟。</p>
  <ol class="steps">
    <li><b>下载并安装 APK</b><span>首次安装时系统会提示“允许安装未知来源应用”，按提示允许浏览器安装即可。</span></li>
    <li><b>打开 App，允许通知</b><span>代理以前台服务运行，状态显示在通知栏；按提示把 App 加入电池优化白名单、允许自启动。</span></li>
    <li><b>扫码导入配置</b><span>在 App 的「设置 → 扫码配置」扫描管理员提供的配置二维码，服务器、密钥和端口会自动填好。</span></li>
    <li><b>打开总开关</b><span>主页显示“运行中”、隧道已连接后，就可以在你的设备上使用了。</span></li>
  </ol>
</section>

<section id="client">
  <h2>客户端如何使用代理</h2>
  <p class="sub">在需要走手机出口的设备或软件里，添加一个 SOCKS5 代理。</p>
  <div class="card">
    <dl class="kv">
      <dt>类型</dt><dd>SOCKS5</dd>
      <dt>地址</dt><dd>{E(host)}</dd>
      <dt>端口</dt><dd>21080（国内手机） / 21081（海外手机）</dd>
      <dt>账号</dt><dd>用户名 + 密码（向管理员获取，或在 App「接入」页查看）</dd>
    </dl>
  </div>

  <details class="platform" open><summary>命令行 curl <span class="tag">验证</span></summary><div class="body">
    返回的 IP 应是手机的运营商 IP，而不是服务器或你本机的 IP。
    {code(f"curl --socks5-hostname <用户名>:<密码>@{host}:21080 https://myip.ipip.net")}
  </div></details>

  <details class="platform"><summary>浏览器 · SwitchyOmega</summary><div class="body"><ol>
    <li>新建情景模式，类型选「代理服务器」。</li>
    <li>协议选 <b>SOCKS5</b>，服务器填 <code>{E(host)}</code>，端口填 21080 或 21081。</li>
    <li>点右侧锁形图标填写用户名和密码，保存并切换到该情景模式。</li>
  </ol><p>Chrome 原生不支持带认证的 SOCKS5，SwitchyOmega 需配合支持认证的版本（如 ZeroOmega）。</p></div></details>

  <details class="platform"><summary>Clash / Mihomo</summary><div class="body">
    在配置文件的 <code>proxies</code> 中加入：{code(clash)}
  </div></details>

  <details class="platform"><summary>iPhone / Mac · 系统 Wi‑Fi 代理（免装 App）</summary><div class="body"><ol>
    <li>设置 → 无线局域网 → 点当前 Wi‑Fi 右侧 ⓘ → <b>配置代理 → 手动</b>（Mac：系统设置 → 网络 → 详细信息 → 代理 → 网页代理/安全网页代理）。</li>
    <li>服务器填连接地址，端口填对应端口（同一端口同时支持 HTTP 与 SOCKS5），打开「鉴定」并填写用户名和密码。</li>
    <li>系统代理只对这个 Wi‑Fi 生效；若家里路由器本身开着代理软件，请为该地址设置直连，否则可能连不上。</li>
  </ol></div></details>

  <details class="platform"><summary>iPhone · Shadowrocket</summary><div class="body"><ol>
    <li>打开 Shadowrocket，点右上角「+」，类型选 <b>Socks5</b>。</li>
    <li>填写地址、端口、用户名、密码后保存，或直接扫描 App「接入」页的连接二维码。</li>
    <li>选中该节点并打开连接开关。</li>
  </ol></div></details>

  <details class="platform"><summary>Android</summary><div class="body"><ol>
    <li>安装支持 SOCKS5 的客户端（如 Clash Meta for Android、NekoBox、v2rayNG）。</li>
    <li>新建 SOCKS 节点，填写地址、端口、用户名和密码；或扫描 App「接入」页的连接二维码导入。</li>
  </ol></div></details>
</section>

<section id="activate">
  <h2>开启应用内一键换 IP</h2>
  <p class="sub">切换飞行模式需要系统级权限。已 root 的手机，App 会自动激活；其他手机用电脑执行一条命令即可。</p>
  <ol class="steps">
    <li><b>在电脑上安装 adb</b><span>从 Android 官方下载 <a href="https://developer.android.com/tools/releases/platform-tools" rel="noopener">SDK Platform-Tools</a> 并解压。</span></li>
    <li><b>手机开启 USB 调试并连接电脑</b><span>设置 → 关于手机 → 连续点击版本号开启开发者选项，再打开「USB 调试」；连接后在手机上点“允许”。</span></li>
    <li><b>执行激活命令</b><span>在 platform-tools 目录打开终端，运行下面的命令。看到 App 中授权状态变为“已激活”即可拔线。</span></li>
  </ol>
  {code("adb shell sh /sdcard/Android/data/com.nebo.phoneproxy/files/start.sh")}
  <p class="sub" style="margin-top:12px">手机重启后需要重新执行一次。激活只授予 App 内置助手切换飞行模式等少数固定操作的权限。</p>
</section>

<footer>Phone Proxy · 内置 frp（Apache-2.0）· 本页不收集任何信息</footer>
"""
    return page("Phone Proxy · 下载", body)


def build_config(s: dict) -> str:
    # 服务器 x 手机：美国（推荐，晚高峰比新加坡稳）在前，新加坡备用
    servers = []
    if s.get("US_FRPS_TOKEN"):
        servers.append(("美国 · 推荐", s.get("US_FRPS_HOST", "129.153.116.60"), int(s.get("US_FRPS_PORT", "7100")), "tcp", s["US_FRPS_TOKEN"]))
    servers.append(("新加坡 · 备用", s["FRPS_HOST"], int(s.get("FRPS_PORT", "443")), s.get("FRPS_PROTOCOL", "wss"), s["FRPS_TOKEN"]))
    phones = [
        ("国内手机", 21080, s["SOCKS_USER"], s["SOCKS_PASS"]),
        ("海外手机", 21081, s["SOCKS2_USER"], s["SOCKS2_PASS"]),
    ]
    cards = []
    for slabel, host, sport, proto, token in servers:
      for pname, port, user, pw in phones:
        name = f"{slabel.split(' ')[0]}·{pname}"
        link = config_link({
            "v": 1, "name": name, "server": host, "port": sport,
            "proto": proto, "token": token,
            "remotePort": port, "socksUser": user, "socksPass": pw,
        })
        client = f"socks5://{quote(user, safe='')}:{quote(pw, safe='')}@{host}:{port}"
        cards.append(f"""
<div class="card">
  <div class="head"><b>{E(slabel)} · {E(pname)}</b><span>远程端口 {port}</span></div>
  <div class="pane">
    <div class="qrbox">{qr_svg(link, name + " App 配置二维码")}<small>App 扫码导入</small></div>
    <div>
      <h4>手机 App 配置</h4>
      <p class="desc">在要做代理的手机上打开 App →「设置 → 扫码配置」扫描本卡片的二维码；也可复制下面的链接，在 App 中选择「粘贴配置链接」。</p>
      {code(link)}
    </div>
  </div>
  <div class="divider"></div>
  <div class="pane">
    <div class="qrbox">{qr_svg(client, name + " 客户端连接二维码")}<small>客户端扫码</small></div>
    <div>
      <h4>客户端连接信息</h4>
      <p class="desc">给使用代理的设备：Shadowrocket 等客户端可直接扫码；其他软件按下列信息手动填写。</p>
      <dl class="kv">
        <dt>类型</dt><dd>SOCKS5 或 HTTP（同一端口）</dd><dt>地址</dt><dd>{E(host)}</dd><dt>端口</dt><dd>{port}</dd>
        <dt>用户名</dt><dd>{E(user)}</dd><dt>密码</dt><dd>{E(pw)}</dd>
      </dl>
      {code(client)}
    </div>
  </div>
</div>""")
    body = f"""
<header class="top">{LOGO}<b>Phone Proxy · 配置</b><nav><a href="/">下载页</a></nav></header>
<p class="note"><b>此页包含密钥，勿外传。</b> 二维码里有隧道 token 和代理密码，任何拿到的人都能使用你的手机出口。不要截图发到群里或公开场合。</p>
<div class="cfg">{''.join(cards)}</div>
<footer>同一台手机同一时间只连一台服务器（扫哪张就切到哪台）；两台手机可同时连接同一台服务器，各用各的远程端口。修改密钥后需重新生成本页并在 App 中重新扫码。</footer>
"""
    return page("Phone Proxy · 配置二维码", body, noindex=True)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", type=Path)
    ap.add_argument("--version")
    a = ap.parse_args()
    s = load_secrets()
    for k in ("FRPS_HOST", "FRPS_TOKEN", "SOCKS_USER", "SOCKS_PASS", "SOCKS2_USER", "SOCKS2_PASS"):
        if not s.get(k):
            print(f"local.secrets 缺少 {k}", file=sys.stderr)
            return 2
    if DIST.exists():
        shutil.rmtree(DIST)
    (DIST / "config").mkdir(parents=True)
    apk = None
    if a.apk:
        apk = apk_info(a.apk, a.version)
        shutil.copyfile(a.apk, DIST / "phoneproxy.apk")
    (DIST / "index.html").write_text(build_index(apk, s["FRPS_HOST"]), encoding="utf-8")
    (DIST / "config" / "index.html").write_text(build_config(s), encoding="utf-8")
    print("built", DIST, "apk:", apk["version"] if apk else "none")
    return 0


if __name__ == "__main__":
    sys.exit(main())
