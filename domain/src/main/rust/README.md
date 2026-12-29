# jm_core · Android

从根目录运行 `gradlew :app:assembleRelease`。Gradle 的 `:domain:compileNativeCore` 使用 NDK 28.2.13676358，按 [Cargo.lock](Cargo.lock) 只为 arm64-v8a 编译 `libjm_core.so`。中间产物位于 `domain/build/nativeCore/`。

## 数据源依赖

[Cargo.toml](Cargo.toml) 直接引用 [JMComic-API-Rust v0.2.0](https://github.com/li1679/JMComic-API-Rust/tree/v0.2.0) 的 `jm-source`。Android 关闭默认的 `files` 功能，使用自己的 Bitmap 解码和下载队列。首次构建时 Cargo 从 GitHub 获取源码，无需另行克隆或配置本地路径。

升级时在独立库发布新标签，再修改这里的 `tag`，在本目录运行 `cargo fetch` 并核对 `Cargo.lock` 中的来源、版本和提交。将两个文件一起提交。Gradle 使用 `--locked`，不会自动跟随上游主分支。

## 一次请求如何到达界面

- [bridge.rs](src/bridge.rs) 处理异步 JNI 生命周期。Kotlin 通过 NativeCore.submit 发送带操作名的请求，两个 Tokio 工作线程共享运行时。取消只撤销这次调用，不重放已经提交的写入。SQLite 在独立阻塞线程执行。
- [engine.rs](src/engine.rs) 先分派本地命令和 GitHub 更新，再通过 [jm-source](https://github.com/li1679/JMComic-API-Rust/blob/v0.2.0/src/lib.rs) 请求漫画数据。[model.rs](src/model.rs) 把站点字段转换为应用模型，图片传原始压缩字节，不用 Base64。
- [account.rs](src/engine/account.rs) 串行处理登录、恢复、重新选线和签到提交。切换成功后替换实例，同一账号的当日签到回执跨线路保留；不确定的提交不会自动再发。Android 提供设备日期和下个本地午夜，用 Keystore 保护会话。
- [home.rs](src/engine/home.rs) 先把本地推荐快照与栏目表合并，账号恢复且首页可见后按选中栏目加载，最多三组并发。90 秒内重复选择复用成功结果；主动刷新合并到在途请求。离屏暂停，返回时继续，关闭时释放会话。
- [search.rs](src/search.rs) 统一解析编号、分享链接与排除条件。列表按已有元数据过滤；只有带排除条件的单条跳转需额外核对目标。历史沿用原加密格式。
- [catalog.rs](src/engine/catalog.rs) 处理五类列表的跨页去重。不同分页实例各有游标，最近一页可重放。连续三次没有新增条目且未遇到新排除项时停止探测。分类、周刊和热词缓存分别为 30、5、10 分钟，切换数据源时失效。
- [interactions.rs](src/engine/interactions.rs) 优先使用服务端回执，字段不够时只读复核。签到提交意图和确认结果写入 jm-core.db 的 checkin 表。
- [library.rs](src/library.rs) 为当前账号保留至多四个文件夹与排序组合。每份索引只保留一组当前筛选结果的位置，追加页只扫描新增行。批量操作按实际回执更新，修改收藏夹后处理列表短暂的同步延迟。

## 阅读、离线和更新

| 入口 | Rust 负责 | Android 负责 |
| --- | --- | --- |
| [reader.rs](src/reader.rs)、[图片数据源](https://github.com/li1679/JMComic-API-Rust/blob/v0.2.0/src/images.rs) | 合并取回章节和作品，决定淘汰、预加载、抢占和启动顺序；取消中的解码器仍占用预算，已排队的共用图片可提升为前台优先级 | 按需创建界面状态，执行协程和 Bitmap 解码，通知解码器释放 |
| [store.rs](src/store.rs) | jm-core.db 保存阅读位置、已读章节和首页快照；按作品查询进度，打开章节选择器时才查已读列表 | 合并同一章节连续的位置事件，读取前提交未完成写入 |
| [下载队列](src/downloads/queue.rs)、[进度](src/downloads/progress.rs) | 在原 app_database 的 download_comics 表上认领任务、处理重试、恢复和批次回执；临时计数表随事务增量更新 | 唯一任务名对接 WorkManager、协调文件锁、速度采样与系统通知 |
| [阅读缓存](src/cache/pages.rs) | 冷读只查目标页，首次提交时补全索引。按 512 MiB 上限淘汰最久未使用项，清理后拒收旧写入 | 显示后把在线原始压缩字节写入临时文件，Rust 核对版本后在同目录发布。静态 .raw 命中后按条带还原，旧 .webp 已还原，GIF 保留原始格式 |
| [备份](src/backup.rs) | 从数据库生成清单，解析 v1/v2、核对实际内容、生成按选择恢复的计划 | Android 系统文档选择器和 JCE 加解密，保留本机应用锁 |
| [目录](src/downloads/files.rs)、[离线文件](src/offline.rs)、[缓存](src/cache.rs) | 校验下载根目录、识别失效与缺失页、旧目录排序、归档文件名检查、在整组结束时生成 config.json、统计空间和清理文件 | 提供挂载目录，校验 Bitmap 尺寸、原子发布图片、读取旧 ZIP、授权目录与 PdfDocument 绘制。PDF 每卷最多 120 页 |
| [update.rs](src/update.rs) | 独立访问 GitHub、限流回退、比较版本、匹配设备 ABI、流式写入与文件长度及 ZIP 结束记录检查 | 用户暂停和取消、文件发布、系统通知、检查已缓存包身份、启动系统安装器 |

## JNI 数据约定

普通操作使用带 `op` 的 JSON。异步回调 `NativeReply.finish(byte[], String, int)` 最后一项为恢复码：成功 0，重试 1，重新加载本章 2，登录 3，切换线路 4。消息用于显示，不作为控制逻辑。高频操作使用小端二进制，首字节区分用途：

- `0x01`：章节 ID、作品 ID、进度，各 4 字节；返回 4 字节的整本进度。界面按章节 ID 应用增量。
- `0x02`：前后台标志、章节 ID 和页码；附带条带数和 UTF-8 文件名时核对页面身份。响应仍是原始图片字节。
- `0x03`：每条位置记录 24 字节，依次为作品 ID、章节 ID、页码、总页数和毫秒时间。整批在同一事务内提交。

阅读窗口使用独立的 `nativeWindow`。返回数组首项为释放数量，其后是待释放页码，再后是要启动的页码，预加载页码用按位取反表示。等待后台名额的图片一旦进入可见区，直接改用前台通道，不重发请求。离开章节调用 `nativeCloseReader` 注销窗口。缓存令牌只在单次解码期间有效。

## 维护约束

- 修改 JNI 包名或签名时，同时检查 Kotlin 声明、Rust 导出和 consumer-rules.pro。NativeStrips.nativeRestore 仅原地重排尚未发布、独占、行紧密排列的可变 ARGB_8888 软件图；不符合条件则回退 nativeCopy 或 Canvas。不要改写或回收已发布的 Bitmap。
- 章节图片和 strips 必须一一对应，0 表示无需重排。四个传输槽里至多三个给后台任务和缩略图。页面身份忽略链接签名，保留文件名与条带数。
- 下载表沿用 [v1 结构快照](tests/fixtures/room-v1.json)，作者及标签为 JSON 数组文本。补入缺章时，通过独立的 jm_chapter_order 表维护阅读顺序，不改写任务创建时间。删除或重建前将目标章节改为可恢复的暂停状态。WorkManager 自身使用的 Room 运行时仍保持 2.8.4。更新表结构时要同时处理已有数据库，不能靠删除旧表重建。离线文件不在临时缓存清理范围。
- 首次在本目录执行 `cargo fetch --locked` 缓存依赖后，可用 `cargo test --locked --offline --lib` 运行本机离线用例，无需登录。构建 Android 版本仍从项目根目录运行 Gradle。
