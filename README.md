# 实时聊天室 · 跨端即时通讯系统

一套 Java 服务端，同时服务桌面 Swing 客户端和手机自适应网页。网页端支持浅色和深色模板、五子棋、你画我猜和斗地主。

[手机界面、游戏规则与测试说明](docs/手机版与游戏中心.md)

![实时聊天室桌面端单聊示例](docs/desktop.png)

**已有数据库无需重新建库。`sql/schema.sql` 包含删表语句，仅用于全新安装。**

## 环境

| 项 | 版本 |
| --- | --- |
| JDK | 26 |
| MySQL | 8.0.44 |
| 依赖 | `lib/` 下三个 jar，不需要 Maven |

## 1. 建库

```bash
mysql -u root -p < sql/schema.sql
```

脚本会创建 `chatroom` 库和 10 张表。建完可自查：

```sql
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'chatroom';
```

预期结果：`10`。

## 2. 填配置

把 `config.properties.example` 复制为 `config.properties`，填入本机 MySQL 密码。`config.properties` 已加入 `.gitignore`，不会被提交。

## 3. 编译

```bash
scripts\build.bat
```

成功时输出 `[BUILD] 编译成功，输出目录 out`。

## 4. 启动

```bash
scripts\start-server.bat
scripts\start-client.bat
```

浏览器直接打开 `http://localhost:8080` 就是手机/网页端，同一套账号通用。

服务端占用三个端口：

- `8080`：HTTP + SSE，静态页、RPC、媒体上传下载、事件推送
- `9000`：TCP，桌面客户端
- `9001`：UDP，语音通话中继

### 公网访问（可选）

本机已安装 `cloudflared` 时，另开一个窗口运行：

```bash
scripts\start-tunnel.bat
```

终端会输出一个 `https://xxx.trycloudflare.com` 地址，手机流量或校外网络直接打开即可。临时隧道每次重启都会换域名；如果 Cloudflare 缓冲了 SSE，网页会在 6 秒内自动切到 4 秒轮询，顶部状态显示「轮询模式」，聊天仍可正常收发。

## 5. 功能一览

| 模块 | 能力 |
| --- | --- |
| 认证 | 注册、登录、登出、PBKDF2 密码、账号/IP 分层限流 |
| 好友 | 搜索、申请、同意、删除、在线状态 |
| 单聊 | 发送、历史分页、已读游标、离线补发、撤回（2 分钟内）、转发（服务端校验原消息与目标） |
| 群聊 | 建群、邀请、群资料、退群、解散、群主转让 |
| 会话 | 会话列表、最后一条消息预览、未读角标 |
| 匿名 | 群内匿名开关、「火锅·07」式身份、换一个（每场一次） |
| 媒体 | 图片、手绘板、表情、语音消息，10MB 上限，内容签名与归属校验 |
| 网页端 | 登录、会话、聊天、SSE 实时推送、图片/手绘/表情/录音、复制与转发、五子棋、手机断点 |
| 资料 | 昵称、签名、头像；好友列表与消息旁显示头像，无头像用首字彩色圆 |
| 五子棋 | 桌面端与网页端均可邀请、接受、落子、五连判胜、认输、超时流局 |
| 你画我猜 | 网页好友或群聊，2–6 人轮流作画、限时猜词、自动计分 |
| 斗地主 | 网页普通群聊，3 人真人叫分、出牌、判胜 |
| 语音通话 | 桌面端呼叫/接听/挂断/静音，UDP 9001 中继 |
| 稳定性 | 30 秒心跳、断线自动重连、同账号互踢、媒体临时文件清理 |

已知限制：

- 你画我猜和斗地主使用内存房间，重启服务端会结束对局。参加者须使用浏览器，匿名群需先关闭匿名。

- 语音通话只在桌面端（方案书设计如此，网页端不支持 UDP）。
- 网页端五子棋在 SSE 被隧道缓冲时依靠 2 秒一次的 `GAME_STATE` 轮询补齐棋盘与终局，落子会有短暂延迟，但不会丢步；邀请通过 `GAME_PENDING` 轮询发现。
- 匿名消息的媒体路径使用 `anon/{消息 ID}` 别名，群成员可读、非成员 404，不暴露上传者用户 ID。
- 头像保存为独立的 `avatar-*.png` 文件（最长边 256），原消息媒体不会因为被设为头像而公开。
- SSE 与图片 URL 的 token 走查询参数，这是 `EventSource` 与 `<img>` 无法自定义请求头带来的取舍。

## 6. 验证

健康检查：

```bash
curl http://localhost:8080/health
```

数据库可用时返回 `{"code":0,"db":"up"}`，MySQL 停止时返回 `{"code":0,"db":"down"}`，两种情况的 HTTP 状态码都是 200。

以下联测会写入账号和消息，请使用独立测试库及测试服务。测试服务需配置 `http.port=18081`、`tcp.port=19000`、`udp.port=19001`，并保持 `upload.dir=uploads`。重连测试需要在提示后重启测试服务。

在项目根目录的 PowerShell 中编译测试程序。

```powershell
$tests = Get-ChildItem tests/integration/*.java | Select-Object -ExpandProperty FullName
javac -encoding UTF-8 -cp "out;lib/*" -d .tmp/test-classes $tests
```

按需运行以下用例。

```bash
java -cp "out;lib/*;.tmp/test-classes" M2Test     # 单聊
java -cp "out;lib/*;.tmp/test-classes" M3Test     # 群聊 + 匿名
java -cp "out;lib/*;.tmp/test-classes" M4Test     # 媒体
java -cp "out;lib/*;.tmp/test-classes" M5Test     # 网页端 + SSE
java -cp "out;lib/*;.tmp/test-classes" M6Test     # 五子棋
java -cp "out;lib/*;.tmp/test-classes" M7Test     # 语音中继
java -cp "out;lib/*;.tmp/test-classes" M9Test     # 群资料/撤回/删好友/资料/未读
java -cp "out;lib/*;.tmp/test-classes" M11Test    # 转发、匿名媒体和棋局快照
java -cp "out;lib/*;.tmp/test-classes" ReconnectTest  # 断线重连（需中途重启服务端）
java -cp "out;lib/*;.tmp/test-classes" KickTest   # 同账号重复登录互踢
```

### 认证接口

注册：

```bash
curl -X POST http://localhost:8080/api/register ^
  -H "Content-Type: application/json" ^
  -d "{\"username\":\"alice\",\"password\":\"<请替换为独立的随机密码>\",\"nickname\":\"Alice\"}"
```

登录：

```bash
curl -X POST http://localhost:8080/api/login ^
  -H "Content-Type: application/json" ^
  -d "{\"username\":\"alice\",\"password\":\"<请替换为独立的随机密码>\"}"
```

登出：

```bash
curl -X POST http://localhost:8080/api/logout ^
  -H "Authorization: Bearer <token>"
```

RPC：`POST /api/rpc`，Body 为 `{"type":"CHAT_SEND","data":{...}}`，`Authorization: Bearer <token>`。
SSE：`GET /api/events?token=<token>`。
媒体：`POST /api/media?name=&mime=`（原始字节上传）、`GET /api/media?path=&token=`（下载）。

错误码：`1001` 账号或密码错误，`1002` 用户名已存在，`1003` 参数不合法，`1004` 未登录，`1006` 无权限，`1009` 文件超限或类型不支持，`1012` 登录失败过多被限流。

## 目录

```
src/com/chat/common/    帧、信封、模型、语音包
src/com/chat/server/    TCP、HTTP、SSE、业务服务、DAO、媒体、游戏、语音中继
src/com/chat/client/    Swing 客户端、手绘板、五子棋、通话
web/                    网页端 index.html / app.js / party.js / style.css
sql/schema.sql          10 张表
scripts/                编译与启动脚本
lib/                    三个依赖 jar
tests/                  Java 回归测试和浏览器联测
docs/项目方案书.md        初始设计文档
```
