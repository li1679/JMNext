# JMNext

适用于 Android 8.0 及以上 ARM64 手机的原生漫画阅读器。JMNext 使用 [JMComic-API-Rust](https://github.com/li1679/JMComic-API-Rust) 获取内容和账号数据，由本地 Rust 核心管理阅读与下载，界面采用 Jetpack Compose 和 Material 3。

## 使用

- 首页优先显示本机推荐快照，账号恢复后按当前栏目加载。离开首页暂停栏目请求，回来后续接未完成的手动刷新。搜索支持作者、编号、分享链接和排除标签；当整页结果都被排除时会按服务器页码继续查找。
- 从作品进入章节阅读。卷轴、翻页和点击模式共用阅读进度；双击缩放到触点，拖动进度条松手后跳页。预加载可选 0～6 张，实际张数还受可用内存限制。章节页序变化时，点击「重新加载本章」获取新目录。
- 登录后可按收藏时间或更新时间浏览、按作者和标签筛选、追更、查看通知、签到及查询往期记录。切换线路时，同一账号已收到的当日签到回执仍有效。若提交时断网且结果不明，先刷新日历，再决定是否手动重试。
- 下载中心支持按作品或章节暂停、恢复和重试。恢复时优先提交有断点的任务，已暂停的章节不会自动启动。离线阅读不用等待联网。离线阅读和 PDF 导出共用章节清单，缺页时会提示重新下载。PDF 可合并或分开导出，超过 120 页会分卷。
- 应用锁、图标伪装、剪贴板检测、自动签到、深浅主题、动态色、自定义四色与网格列数均在设置中调整。备份包含所选设置和下载目录信息，不包含漫画图片。恢复时跳过已在本机下载列表中的章节，只提交新增任务。
- 检查更新时优先选与手机架构匹配的 Release APK，没有匹配分包时选通用包。下载完成后由用户确认安装。

## 构建

数据源固定为 [jm-source v0.2.0](https://github.com/li1679/JMComic-API-Rust/tree/v0.2.0)。首次构建需要联网，Cargo 会按[锁文件](domain/src/main/rust/Cargo.lock)从 GitHub 获取指定提交，无需手动下载数据源或初始化子模块。依赖缓存齐全后，Gradle 可加 `--offline` 离线构建。

需要 JDK 21、Android SDK 36、NDK 28.2.13676358、Rust stable 和 cargo-ndk。在 Windows PowerShell 中：

```powershell
cargo install cargo-ndk --version 4.1.2 --locked
rustup target add aarch64-linux-android
.\gradlew.bat :app:assembleRelease
```

Gradle 和 cargo-ndk 共用 `gradle.properties` 中的 `jm.phoneAbi=arm64-v8a`，只构建这一种架构。输出位于 `app/build/outputs/apk/release/`，文件名为 `jmnext_v2.4.1_release_arm64-v8a.apk`，并同步到工程根目录的 `../../JMNext-APK/`。包名为 com.jmnext.reader，覆盖安装要求签名一致。本地 Release 沿用项目的本机调试签名配置。

## 工程入口

| 路径 | 职责 |
| --- | --- |
| [独立 Rust 数据源](https://github.com/li1679/JMComic-API-Rust/tree/v0.2.0) | 线路、会话、站点接口、章节元数据与图片传输 |
| [JMNext Rust 核心](domain/src/main/rust/README.md) | 数据源接入与版本升级、搜索和收藏索引、阅读窗口、下载数据库、断点清单、缓存与更新包 |
| [Android 仓库](data/repository/src/main/java/com/par9uet/jm/data/) | 可取消的异步 JNI、类型映射、队列变更通知、加密会话保存 |
| [Android 服务](domain/src/main/java/com/par9uet/jm/domain/) | Bitmap、Coil、WorkManager、系统通知、文件授权、PDF 绘制、安装器与备份保护 |
| [设计系统](core/designsystem/src/main/java/com/par9uet/jm/core/designsystem/) | 配色、玻璃材质、动效策略、通用选择器 |
| [页面](app/src/main/java/com/par9uet/jm/ui/feature/) | 导航与用户操作，使用 StateFlow 和 Paging 3 |

从同签名的 2.0～2.4.0 升级时直接覆盖安装。下载队列继续使用 `databases/app_database` 中原有的下载表和文件路径，不要先卸载应用。阅读器可以直接使用旧版已还原的 WebP 缓存；新在线静态页缓存原始压缩数据，读取时按原尺寸还原。清理离线漫画时，如果原下载位置不可用，请先恢复存储设备。WorkManager 仍负责 Android 系统调度。

## 来源与许可

客户端基于 [jm-mobile](https://github.com/Dedicatus546/jm-mobile) 修改；[Rust 数据源](https://github.com/li1679/JMComic-API-Rust) 参考 [JMComic-Api-Java](https://github.com/jukomu/JMComic-Api-Java) 和 [JMComic-Crawler-Python](https://github.com/hect0x7/JMComic-Crawler-Python)。见 [许可](LICENSE) 与 [第三方声明](domain/src/main/rust/THIRD_PARTY_LICENSES)。玻璃材质的设计参考 [Liquid Glass Design Spec](https://github.com/Duoasa/Liquid-Glass-Design-Spec)，在 Compose 中独立实现。

客户端不提供漫画内容资源。请遵守所在地区法律法规。
