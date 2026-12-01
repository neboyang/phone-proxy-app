# 在美国服务器上以 ubuntu 执行（selftest.sh 经标准输入送达，前面拼接 ADMIN_PASS、FRPS_TOKEN）。
# 用独立测试 frps（127.0.0.1:7200）+ 模拟设备验证 pp-hub 全链路；不碰生产 frps-phone、不占 21080。
set -u
H=https://pp.129-153-116-60.sslip.io
GW=127.0.0.1:21090
T=/tmp/pptest; rm -rf $T; mkdir -p $T; cd $T
FRP=~/frp-phone-dl/frp_0.72.0_linux_arm64
PASS_N=0; FAIL_N=0
ok()   { echo "  ✓ $*"; PASS_N=$((PASS_N+1)); }
bad()  { echo "  ✗ $*"; FAIL_N=$((FAIL_N+1)); }
check(){ if [ "$1" = "$2" ]; then ok "$3（得到 $1）"; else bad "$3（期望 $2，得到 $1）"; fi; }
J='-s -c cj -b cj -H Content-Type:application/json'
cleanup(){ pkill -f "$T/frps" 2>/dev/null; pkill -f "$T/frpc" 2>/dev/null; pkill -f "$T/simdev" 2>/dev/null; }
trap cleanup EXIT

echo "== 0. 测试 frps（插件模式，回环绑定）"
cat > frps.toml <<EOF
bindAddr = "127.0.0.1"
bindPort = 7200
auth.method = "token"
auth.token = "$FRPS_TOKEN"
transport.tls.force = true
proxyBindAddr = "127.0.0.1"
allowPorts = [ { start = 31000, end = 31999 } ]
log.to = "$T/frps.log"
[[httpPlugins]]
name = "pp-hub"
addr = "127.0.0.1:8095"
path = "/frps-plugin"
ops = ["Login", "NewProxy", "CloseProxy"]
EOF
cp $FRP/frps $FRP/frpc $T/; cp /tmp/simdev $T/simdev; chmod +x $T/*
$T/frps -c frps.toml >/dev/null 2>&1 &
sleep 1

echo "== 1. 管理后台"
check "$(curl -s -o /dev/null -w %{http_code} $H/api/admin/state)" 401 "未登录访问 state"
check "$(curl $J -o /dev/null -w %{http_code} -X POST $H/api/admin/login -d '{"password":"wrong-password"}')" 401 "错误管理员密码"
CSRF=$(curl $J -X POST $H/api/admin/login -d "{\"password\":\"$ADMIN_PASS\"}" | python3 -c 'import sys,json;print(json.load(sys.stdin)["csrf"])')
[ -n "$CSRF" ] && ok "管理员登录" || bad "管理员登录"
X="-H X-CSRF-Token:$CSRF"
check "$(curl $J -o /dev/null -w %{http_code} -X POST $H/api/admin/account -d '{"name":"x1","devices":["*"]}')" 403 "缺 CSRF 头的写操作"
STATE=$(curl $J $H/api/admin/state)
CODE=$(echo "$STATE" | python3 -c 'import sys,json,base64;l=json.load(sys.stdin)["join"]["link"].split("d=")[1];print(json.loads(base64.urlsafe_b64decode(l+"="*(-len(l)%4)))["code"])')
[ -n "$CODE" ] && ok "取得加入码" || bad "取得加入码"
check "$(curl -s -o /dev/null -w %{http_code} -X POST $H/api/device/enroll -H Content-Type:application/json -d '{"code":"bad","installId":"zzzzzzzzzz"}')" 403 "错误加入码"

echo "== 2. 模拟设备加入 + frpc 登录 + 心跳"
$T/simdev -hub http://127.0.0.1:8095 -code "$CODE" -install selftest-install-A -frps 127.0.0.1:7200 -socks 127.0.0.1:1091 -out $T/A > simA.log 2>&1 &
sleep 2
DEV=$(python3 -c 'import json;d=json.load(open("'$T'/A/device.json"));print(d["deviceId"],d["slug"],d["remotePort"],d["proxyName"])')
read DID SLUG RPORT PNAME <<<"$DEV"
echo "  设备 $DID 代号 $SLUG 端口 $RPORT"
$T/frpc -c $T/A/frpc.toml > frpcA.log 2>&1 &
for i in $(seq 1 20); do ss -tln | grep -q "127.0.0.1:$RPORT " && break; sleep 1; done
ss -tln | grep -q "127.0.0.1:$RPORT " && ok "隧道注册，frps 只在回环监听 $RPORT" || bad "隧道未注册（见 frpcA.log）"
ss -tln | grep -q "0.0.0.0:$RPORT " && bad "隧道端口暴露在公网" || ok "隧道端口未暴露公网"

echo "== 3. 账号"
curl $J $X -o /dev/null -X POST $H/api/admin/account -d '{"name":"selftest","password":"selftest-pass-123","devices":["*"]}'
curl $J $X -o /dev/null -X POST $H/api/admin/account -d '{"name":"noaccess","password":"noaccess-pass-123","devices":[]}'
CONN=$(curl $J $H/api/admin/account/selftest/connections | python3 -c 'import sys,json;l=json.load(sys.stdin);print(len(l),l[0]["user"] if l else "")')
check "$CONN" "1 selftest-$SLUG" "账号连接信息列出该手机"

echo "== 4. 网关正向（经模拟设备出站）"
sleep 1
R=$(curl -s -m 25 -x socks5h://selftest-$SLUG:selftest-pass-123@$GW https://api.ipify.org); check "$R" "129.153.116.60" "SOCKS5 经设备出站"
R=$(curl -s -m 25 -x http://selftest-$SLUG:selftest-pass-123@$GW https://api.ipify.org); check "$R" "129.153.116.60" "HTTP CONNECT 经设备出站"
R=$(curl -s -m 25 -o /dev/null -w %{http_code} -x http://selftest-$SLUG:selftest-pass-123@$GW http://api.ipify.org/); check "$R" 200 "HTTP 普通请求经设备出站"

echo "== 5. 网关负向"
curl -s -m 15 -o /dev/null -x socks5h://selftest-$SLUG:wrong@$GW https://api.ipify.org; check "$?" 97 "SOCKS5 错误密码被拒"
check "$(curl -s -m 15 -o /dev/null -w %{http_code} -x http://selftest-$SLUG:wrong@$GW http://api.ipify.org/)" 407 "HTTP 错误密码 407"
check "$(curl -s -m 15 -o /dev/null -w %{http_code} -x http://$GW http://api.ipify.org/)" 407 "HTTP 无凭据 407"
check "$(curl -s -m 15 -o /dev/null -w %{http_code} -x http://noaccess-$SLUG:noaccess-pass-123@$GW http://api.ipify.org/)" 403 "无权限账号 403"
curl -s -m 15 -o /dev/null -x socks5h://noaccess-$SLUG:noaccess-pass-123@$GW https://api.ipify.org; check "$?" 97 "无权限账号 SOCKS5 被拒"
check "$(curl -s -m 15 -o /dev/null -w %{http_code} -x http://selftest-zz99:selftest-pass-123@$GW http://api.ipify.org/)" 403 "不存在的手机代号 403"

echo "== 6. frps 准入负向"
$T/simdev -hub http://127.0.0.1:8095 -code "$CODE" -install selftest-install-B -frps 127.0.0.1:7200 -socks 127.0.0.1:1092 -out $T/B -badkey wrongkey -nohb > simB.log 2>&1 &
sleep 2; timeout 15 $T/frpc -c $T/B/frpc.toml > frpcB.log 2>&1
grep -q "invalid device credentials" frpcB.log && ok "错误 device_key 登录被拒" || { bad "错误 device_key 未被拒"; tail -3 frpcB.log; }
pkill -f "$T/simdev .*install-B"
$T/simdev -hub http://127.0.0.1:8095 -code "$CODE" -install selftest-install-C -frps 127.0.0.1:7200 -socks 127.0.0.1:1093 -out $T/C -badproxy "$PNAME:$RPORT" -nohb > simC.log 2>&1 &
sleep 2; timeout 15 $T/frpc -c $T/C/frpc.toml > frpcC.log 2>&1
grep -q "proxy not allowed" frpcC.log && ok "冒用他人代理名/端口被拒" || { bad "冒用未被拒"; tail -3 frpcC.log; }
pkill -f "$T/simdev .*install-C"

echo "== 7. 停用与离线"
curl $J $X -o /dev/null -X PATCH $H/api/admin/device/$DID -d '{"enabled":false}'
check "$(curl -s -m 15 -o /dev/null -w %{http_code} -x http://selftest-$SLUG:selftest-pass-123@$GW http://api.ipify.org/)" 503 "停用后网关拒绝"
curl $J $X -o /dev/null -X PATCH $H/api/admin/device/$DID -d '{"enabled":true}'
check "$(curl -s -m 25 -o /dev/null -w %{http_code} -x http://selftest-$SLUG:selftest-pass-123@$GW http://api.ipify.org/)" 200 "重新启用后恢复"
pkill -f "$T/frpc -c $T/A"; sleep 5
check "$(curl -s -m 15 -o /dev/null -w %{http_code} -x http://selftest-$SLUG:selftest-pass-123@$GW http://api.ipify.org/)" 503 "隧道断开（离线）网关 503"

echo "== 8. 下发命令"
curl $J $X -o /dev/null -X POST $H/api/admin/device/$DID/command -d '{"type":"restart"}'
sleep 17; grep -q '"type":"restart"' simA.log && ok "心跳收到下发的命令" || bad "心跳未收到命令"

echo "== 9. 清理测试数据"
for d in $(curl $J $H/api/admin/state | python3 -c 'import sys,json;print(" ".join(x["id"] for x in json.load(sys.stdin)["devices"] if x["model"]=="SimDevice"))'); do curl $J $X -o /dev/null -X DELETE $H/api/admin/device/$d; done
curl $J $X -o /dev/null -X DELETE $H/api/admin/account/selftest; curl $J $X -o /dev/null -X DELETE $H/api/admin/account/noaccess
check "$(curl $J $H/api/admin/state | python3 -c 'import sys,json;s=json.load(sys.stdin);print(len(s["devices"]),len(s["accounts"]))')" "0 0" "测试数据已清空"
echo "结果：通过 $PASS_N 项，失败 $FAIL_N 项"
