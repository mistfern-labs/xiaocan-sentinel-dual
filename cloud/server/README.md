# 私有活动快照接收器

本组件只接收**明确授权**的全量快照，不访问小蚕或歪麦接口，不登录任何平台，不包含模拟活动。部署与真实联调均未执行。

## HTTP 契约

- GET /v1/snapshot?area=<id>&source=xiaocan|waimai：头部 Authorization: Bearer <READ_TOKEN>。
- POST /v1/snapshots：头部 Authorization: Bearer <INGEST_TOKEN>，Content-Type: application/json。默认公网入口关闭；从名为 IngestEntrypoint 的 Worker Service Binding 请求该路径同样必须提供写令牌。
- GET /health：204 仅代表进程路由可达。不检查 D1、数据源、实时数据或授权状态。

POST 只接受以下 6 个字段，拒绝其他字段。GET 成功时另返回服务端生成的 version：

| 字段 | 类型与语义 |
|---|---|
| area | 1–64 字符的区域标识，正则 [a-z0-9][a-z0-9_-]{0,63}；使用授权导出定义的标识，不放家庭地址/精确坐标。 |
| source | xiaocan 或 waimai。它是范围标记，不是第三方官方签名；不要将同一写令牌直接交给多个不互信的发布者。 |
| observedAt | 授权数据源确认的完整快照观测时间，Unix 毫秒；不是上传时间。时钟最多超前 2 分钟。 |
| expiresAt | Unix 毫秒，严格晚于 observedAt，最长相差 24 小时，写入时必须有效。用平台确认的时效，不人为延长活动。 |
| complete | 布尔值。只有授权发布者能够确认该来源和区域的快照完整时才可为 true；分页缺失、超时、载入错误和不可知等都不得写 true。 |
| cards | 有序数组，最多 500 项；每项只能有必填 id（1–128 位 ASCII 标识，允许字母数字和 . _ : -）与 name（1–120 UTF-16 单元），以及可选 detail（1–320 UTF-16 单元）、布尔 active 和 platform（meituan 或 other）。id 不得重复；名称/说明不得带首尾空白、控制字符或换行。请求体不超过 128 KiB。 |
| version | GET 返回、POST 成功响应也返回。不作为 POST 输入；64 位小写十六进制内容哈希，**不可用于时间排序**。按 observedAt 比较新旧。 |

不保存任何原始导出响应、订单号、用户标识、凭据、收餐地址、支付记录等。上游只投影到已获准的非个人活动字段；detail 建议不上报，除非明确允许且可审查。不增加权限、不推断两边同一分店或可叠返。后端校验结构、时效与发布者权限，无法仅凭数据判断平台是否真实完整。

- GET 200 回传当前完整快照及 ETag；If-None-Match 匹配仍有效时返回 304。客户端自行维护私有缓存；服务端不会对共享缓存开放数据。缺记录 404 SNAPSHOT_NOT_FOUND、已知过期 410 SNAPSHOT_EXPIRED、存储不可用 503 STORE_UNAVAILABLE。均不可解释成暂无活动。可以显示本机最后一份已经过期的缓存，但不能标成实时。
- POST 201 接受新版本；200 表示同快照重试。同范围较早观测 409 STALE_SNAPSHOT；同时间但内容不同 409 OBSERVATION_CONFLICT。上游修订必须有新的真实观测，不能篡改时间字段规避比较。
- POST 422：INCOMPLETE_SNAPSHOT、INVALID_TIMESTAMPS 或 INGEST_SNAPSHOT_EXPIRED。部分数据不清空/覆盖上次数据。真实、完整且经授权的空结果才可以保存空数组。
- 用户端和发布端收到 401 检查其对应令牌。503 AUTH_UNAVAILABLE 表示服务端密钥缺失、无效或复用。其他客户端错误返回 400、413、415 或 405，响应体形如 {"error":"INVALID_SNAPSHOT"}。
- D1 留最新完整快照，用同一个写事务判断重放和时间冲突。已过期数据不再对外提供；不要随意清掉状态行，否则丢失防旧数据覆盖新数据的时间记录。需要过期物理清理时，先单独设计最小化时间水位记录并获得明确保存期限授权。

## 私有托管

1. 获得有权批准使用现有数据源和接收字段的持有人许可，以及 Cloudflare 托管权限。验证对方是真实、可证明有权提供该区域数据的发布者。取得部署批准后才设置生产绑定。
2. wrangler.example.toml 是未填 D1 ID 的模板。先为授权项目创建或选定 D1，应用 migrations/0001_snapshots.sql，再填 DB 绑定和有权限的读取入口。不要启用无授权预览入口或 workers.dev。
3. 用 Cloudflare Secrets 配置两个**不同**的随机 URL-safe 令牌，各 32–128 字符（建议 32 字节随机数，以 Base64url 表示）。写令牌仅留给信任的生产发布者或采集器，严禁打包进 APK。读令牌也不要写进 APK 源码、提交记录或聊天。令牌只通过事先批准的秘密存储交付；撤销时轮换。
4. 在已获准的采集 Worker 上配置 Cloudflare Service Binding，service 为 sentinel-snapshot-receiver、entrypoint 为 IngestEntrypoint、绑定名可为 INGEST_WORKER。通过该绑定发送 POST 请求，而不是构造公网域名。没有数据源支持时保持禁用。
5. 若由外部授权供应商直接推送，且确实无法走内部绑定，拥有者可明确开启 ENABLE_HTTP_INGEST=true，另加经批准的私有网络/边界访问控制及独立密钥轮换机制；仅用平台原生签名但无法加写令牌的来源，需要另建经过授权的验证适配器，并非直接接入。

## 无数据验证

需要 Node 24+，不安装依赖。执行：

    node --check worker.mjs
    node --check cloudflare.mjs
    node --test

覆盖拒绝路径、未配置、鉴权、SQLite 事务和游标回放。测试记录仅写入内存数据库，不连接真实上游或部署环境。真实验收须在获得授权之后，用真实快照核对范围、数量、过期、重试和手机读取效果。

官方资料：[Service Bindings](https://developers.cloudflare.com/workers/runtime-apis/bindings/service-bindings/rpc/) · [D1 事务](https://developers.cloudflare.com/d1/worker-api/d1-database/) · [Worker Secrets](https://developers.cloudflare.com/workers/configuration/secrets/).
