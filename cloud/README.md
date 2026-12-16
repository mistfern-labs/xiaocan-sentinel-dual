# 云端监视接入记录 · 1.10.24 候选

基于正式版 2678386 和已核对 SHA-256 的交接 ZIP。尚未获准读取真实活动导出，未部署，未联通真实 FCM，未完成手机离线验收。测试库和云端运行库严格分离。离线补货演练采用模拟数据。另用原客户端匿名查询得到的 45 条美团活动在本机分组验证首次静默读取，未出现完全同名的跨平台门店。未向云端发送样本。

已注册正式包名。构建前运行 python cloud/fcm-android/import_config.py <本地客户端配置文件路径>，只生成被 Git 忽略的安卓客户端资源。服务端发送授权不包含在 APK 内。

## 数据源与部署

1. 先确认一个私有实例、一个授权区域、来源、展示和留存许可、允许频率、稳定活动 ID 和完整性定义。无授权时保留当前关闭状态。不能复用手机的私有接口、账户或定位。双返需两边都能明确提供美团活动。每个导出至多 500 条、128 KiB，超过限制须调整授权范围，不截取列表充当完整导出。
2. 按 [快照契约](server/README.md) 提供 HTTPS JSON。active=true 必须代表已开抢且明确有量，false 只能代表明确售罄。缺字段、未开始、未知用省略 active 表示。全量结果必须 complete=true，禁止把缺页当成空列表。有效期不得超过数据许可与活动时效。双返只用 platform=meituan 的精确完整同名证据，不保证同单可叠加。
3. 在私有 Cloudflare 账号分别为接收端 DB、采集端 SOURCE_STATE 准备独立 D1，备份后按文件名顺序各执行 0001 和 0002。接收端从 wrangler.example.toml 复制本地配置，私域启用带鉴权的读取入口，公网写入保持关闭。READ_TOKEN 和 INGEST_TOKEN 为两个独立 32–128 字符随机密钥。只有接收器和采集器持有 INGEST_TOKEN。首版读令牌能读本实例所有区域，严禁多租户共用。
4. 接收端按授权配置 RETENTION_HOURS（1–720 小时）和清理任务，核对清理周期造成的延迟。接收端 cron 执行过期事件清理，保存各区域各来源已清最大序号。定期核对无持续更新的旧快照及来源状态。采集端按 collector/wrangler.toml 显式绑定私有 IngestEntrypoint、D1 和密钥。在获得授权后才启用对应 XIAOCAN 或 WAIMAI 配置和 cron。导出密钥与接收写密钥必须不同。collector_state 记录尝试、成功、结果和退避。401/403 暂停，429 尊重 Retry-After。崩溃遗留的 leased=1 需检查上游冷却状态后人工恢复。
5. 读取 GET /v1/events?area=区域代码&source=pair（也可 xiaocan 或 waimai）。无 after 时同事务返回当前证据、来源时间和 cursor，作为静默基线。之后传 after=上次cursor，每页最多 50 条。以私有实例、订阅、区域、来源和 seq 识别事件。410 CURSOR_GONE 表示缺口，重建静默基线，410 SNAPSHOT_EXPIRED 表示观测过期。不要把后者当游标丢失。GET /v1/snapshot 的 ETag 协议保留。

## Android 与 FCM

- 首页恢复、15 分钟周期任务与 FCM 提醒均进入 CloudSync。周期由系统决定。设置 → 云端 → 配置私有服务与区域，指定自有 HTTPS origin、区域代码、订阅来源和只读令牌。令牌由 Android Keystore AES-GCM 加密。绑定当时的收餐范围，随后切换首页不会把云端历史串到新地址。切换订阅请重新配置。开关默认开，无配置不联网。关停或重配会清掉该订阅的本机游标及记录，下次先静默。
- 私有实例一次绑定一个区域和来源。本机保存最近 200 条云事件。点通知读对应云记录，双返可从记录按完整店名核对绑定地址下的本地档位。手机端不上传本地地址。双返使用原上架与补货开关，单源订阅接管同范围对应来源的上新补货。完成首次同步后只使用云端派发对应类别，云端故障时关闭云同步可恢复本地提醒。原后台监听可独立启停。静默时段、权限拒绝、失效事件仍记录，不补弹。
- 保留 dual/build.ps1 原生构建，不含 Firebase SDK。带 FCM 的候选构建先执行 dual/prepare.py 生成 WmTransport.java，再在仓库根目录执行 gradle -p cloud/fcm-android assembleRelease（本地使用 JDK 17、Gradle 9.6.1、SDK 36）。输出 unsigned APK，必须核对正式证书后在本地签名。两个构建使用同一业务源码和清单，FCM 版本附加消息服务和官方 SDK。
- 授权后在专用私有 Firebase 项目登记 com.xiaocan.sentinel.dual。在忽略目录 cloud/fcm-android/local-res/values/firebase.xml 放本地 Android 客户端资源 google_app_id、google_api_key、gcm_defaultSenderId、project_id。限制客户端 API 使用范围，禁止把服务账号或写入令牌放入 Android。重新构建后检查订阅状态。接收端使用独立最小权限服务账号，将其 JSON 作为 Worker secret FCM_SERVICE_ACCOUNT，开启 FCM_ENABLED。项目专用 topic sentinel_sync 仅传 sync=1，不含区域、门店、令牌或事件内容。订阅者可能获知唤醒时间。无 Firebase 资源时启动和后台补查仍可用。
- 投递语义为本地记录与游标一起持久化，发通知前先保留已处理标记，使用稳定通知标签。进程在标记落盘和系统接收通知之间被杀可能漏弹。系统接收不等于实际展示。单轮上限 20 页，更多记录在下次唤醒继续。

## 验证和回退

从仓库根目录用 Node 24 运行 `node --test cloud/server/test/*.test.mjs cloud/collector/*.test.mjs cloud/review/*.test.mjs`。CloudJournalTest 需用 -ea 执行。编译测试类后，在含 CloudJournal、CloudJournalTest 和 org.json 的类路径上运行 `node cloud/server/test/offline.mjs | java -ea -cp "$cp" com.xiaocan.sentinel.dual.CloudJournalTest --stream`，让 Android 代码读取实际 Worker 测试响应。本地 SQLite、测试凭据与固定事件只用于验证协议，不能证明已在云部署。

真实验收需授权后冻结版本并至少连续记录 3600 秒。记录实际请求数、漏轮、来源观测、入库、手机同步、系统提交通知及实际展示时间。手机先取得基线，离线期间等待真实上架或补货，核对云端事件序列。联网后验证只弹一次，再触发启动、后台任务和 FCM 确认没有重复。还需验证锁屏、重启、通知拒绝、渠道关闭、系统强停、切区和旧游标。未发生真实变化时标为未验收。

回退先停采集与写入，再停推送与计划任务。保留 D1 备份并按授权清理。手机关云同步恢复本地通知，保留用户已有设置。需要程序回退时使用同证书、更高版本号的关闭云功能构建，不卸载、不强制降级。

## 1.10.23 补查与回放

同步中到达的唤醒合并为一次后续读取。切换配置时独立重置，沿用原游标和事件去重规则。

本地验收可将两次已脱敏的美团观测组成 JSON 数组，通过标准输入交给 node cloud/server/test/replay.mjs，再直接管道传给带断言的 CloudJournalTest --replay。每轮包含 at（毫秒时间戳）和 rows，每行仅需 source（xiaocan 或 waimai）、稳定匿名 id、name 和可选布尔 active。只对比两轮共同且名称未变的记录，同名门店不跨批。输入输出均不得上传。测试有效期为本地回放窗口，不代表平台活动期限。wakes 统计服务端提交唤醒任务的次数，posts 统计安卓通知回调次数，均不能证明 FCM 或系统通知已送达。

## 1.10.24 离线恢复

收到 FCM 消息被丢弃的回调时也按本地游标补查。系统拒绝调度时尝试立即串行读取。采集和发送使用 Workers 支持的 manual 重定向模式，3xx 响应按失败处理。

回放脚本增加 --runtime 选项。使用本地 Wrangler 4.157.0 和配套 Miniflare（确保 Node 可解析两个包），运行本机 workerd 和 D1 迁移。测试入口等待每次写入的后台任务，用临时生成的密钥及本地拦截的 OAuth 和 FCM 响应检查消息数，不访问 Google。每批新增事件触发一次唤醒，重传相同批次不得再次唤醒。单独检查管道两端退出码。2026-12-16 两轮真实样本中共有 606 条可比记录，观察到两条小蚕可用状态恢复，安卓回放派发两次，未观察到跨平台同名变化。未完成云部署或真机推送验收。
