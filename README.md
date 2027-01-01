# BSBForPiliPlus

为 [PiliPlus](https://github.com/bggRGjQaUbCoE/PiliPlus) 的 Android 客户端提供 **BilibiliSponsorBlock** 片段自动跳过能力的 Xposed / LSPosed 模块。

- 模块名：`BSBForPiliPlus`
- 包名：`io.github.haperwu.bsbforpiliplus`
- 作用域：`com.example.piliplus`（PiliPlus 的 applicationId）
- 下载：[Releases · 最新版](https://github.com/HaperWu/BSBForPiliPlus/releases/latest)（`BSBForPiliPlus-<版本>.apk`，8.8 MB）
- 产物：`dist/BSBForPiliPlus-2.2.1.apk`（Gradle 构建；旧命令行脚本产物在 `build/BSBForPiliPlus.apk`）
- 除了自动跳过，还能在 **进度条上把赞助/恰饭片段标成绿色**（直接画进 PiliPlus 的 DecorView，不需要无障碍，见 §6.1）

---

## 1. 为什么是这个方案

PiliPlus 是 Flutter 应用，播放器（`media_kit` / libmpv）、网络（`dio`）以及它自带的 SponsorBlock 逻辑全部在 **Dart AOT** 里执行，Java 层 hook 不到，也没有可供 hook 的播放器对象。

PiliPlus 唯一暴露到 Java 层、且携带「当前视频 + 播放位置」的通道是 **`audio_service` 的媒体会话**。

### 1.1 关键坑：shipped APK 里 support 库类名被 R8 改掉了

`AudioService.java` 源码里用的是 `android.support.v4.media.session.MediaSessionCompat`，但 PiliPlus 的 release APK
做了 R8 混淆，**这个类在 dex 里根本不存在**：

```bash
$ dexdump -l plain classes.dex | grep 'Class descriptor' | grep support/v4/media/session
Landroid/support/v4/media/session/MediaControllerCompat$MediaControllerImplApi21$ExtraBinderRequestResultReceiver
Landroid/support/v4/media/session/MediaSessionCompat$QueueItem
Landroid/support/v4/media/session/MediaSessionCompat$ResultReceiverWrapper
Landroid/support/v4/media/session/MediaSessionCompat$Token
Landroid/support/v4/media/session/ParcelableVolumeInfo
Landroid/support/v4/media/session/PlaybackStateCompat$CustomAction
Landroid/support/v4/media/session/PlaybackStateCompat
Landroid/support/v4/media/session/a      # <- MediaSessionCompat 本体被改名
Landroid/support/v4/media/session/b
Landroid/support/v4/media/session/c
Landroid/support/v4/media/session/d
```

（`$Token` / `$QueueItem` / `$ResultReceiverWrapper` 因 Parcelable 命名规则被保留，本体成了 `a/b/c/d`。）
按名字 hook `MediaSessionCompat` 会**静默失败**：第一版模块在真机上 `findClassIfExists` 返回 null，日志只有
`MediaSessionCompat not resolvable yet ...`，一行 hook 都装不上。

### 1.2 方案：hook 平台类，而不是 support 库

API 21+ 上 compat 只是一层壳，所有调用最终都落到平台的 `android.media.session.MediaSession`。平台类在
bootclasspath 里，不可能被混淆，所以模块直接 hook 平台 API：

| hook 点 | 拿到什么 | 证据 |
| --- | --- | --- |
| `android.media.session.MediaSession#setMetadata(MediaMetadata)` | `METADATA_KEY_MEDIA_ID`（= `"$cid$herotag"`）、TITLE、ARTIST、DURATION | `MediaMetadataCompat.getMediaMetadata()` 把 compat bundle 的全部 key 按 `METADATA_KEYS_TYPE` 复制进 framework `MediaMetadata`；写入点在 `AudioService.java:132` |
| `android.media.session.MediaSession#setPlaybackState(PlaybackState)` | state / position / speed，以及 session 对象本身 | `AudioService.java:556-580`（compat → framework） |
| `android.media.session.MediaController(Context, SessionToken).getTransportControls().seekTo(ms)` | 真正驱动播放器 | 会话回调 `onSeekTo` → `listener.onSeekTo` → Dart `seek` → `PlPlayerController.seekToIfExists` |

媒体 ID 到 cid 的解析：Dart 侧 `late final id = '$cid$herotag'`，`herotag = Utils.makeHeroTag(cid) = cid + Random().nextInt(9999)`
（`lib/utils/utils.dart:44`），因此 mediaId 形如 `cid + cid + 1~4 位随机数`，`MediaIds.parseCid()` 用「最长双重前缀」还原。

播放位置不是周期性上报的（`PlPlayerController` 只在 播放/暂停/缓冲/seek 时调用 `_updatePlaybackState`），所以引擎用
`PlaybackState.getPosition() + getPlaybackSpeed()` 从**事件发生的那一刻**外推，每 300ms 检查一次。
注意 `audio_service` 传给 compat 的 `updateTime` 是 Dart 的 epoch 毫秒，`getLastPositionUpdateTime()` 因此不可信，
引擎一律以收到事件的时刻作为基准。

> ⚠️ PiliPlus 的 `setMediaItem` / `onUpdateState` 在 `enableBackgroundPlay == false` 时直接 return
> （`lib/services/audio_handler.dart`），媒体会话就不会更新。**需要保持 PiliPlus 的「后台播放」开启**（默认开启）。

## 2. cid → bvid

SponsorBlock 的服务端接口只接受 `bvid`，而媒体会话只有 `cid`；B 站没有公开的 cid→bvid 反查接口
（`x/web-interface/view?cid=`、`x/player/pagelist?cid=`、`x/player/v2?cid=` 全部返回 `-400`）。因此解析是启发式的：

1. **手动绑定**（设置页 `cid=bvid` 每行一条，优先级最高）；
2. **磁盘缓存** `<cacheDir>/bsb/bvid.tsv`；
3. **标题搜索 + cid 校验**：用视频标题调
   `https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=...`（只需 UA/Referer），
   按「标题相似度 + UP 主 + 时长」打分，然后对前 6 个候选请求
   `x/player/pagelist?bvid=`，**只有当候选的分 P 里真的含有当前 cid 才算命中**。
   这一步能排除同名/搬运带来的误判。

解析失败时 logcat（tag `BSBForPiliPlus`）会打印候选与失败原因，此时用手动绑定即可。

## 3. SponsorBlock 接口

模块支持两种形状（按服务器顺序回退）：

```
GET {server}/api/skipSegments/{sha256(bvid)[0:4]}   -> [{videoID, segments:[...]}]
GET {server}/api/skipSegments?videoID={bvid}&cid={cid} -> [{...segment...}]
```

- 片段 `segment` 是**秒**，模块内部统一转毫秒；
- `actionType`：`skip`（跳过）、`poi`（忽略）、`full`（`[0,0]`，整片标记，不处理）、`mute`（默认忽略，可选「当作跳过」）；
- hash 端点会因前缀碰撞返回多个 `videoID` 的片段，必须按 `videoID` 精确过滤（模块已处理）；
- 默认服务器（设置页可改，逗号/换行分隔）：

```
https://bsb.prts.cc,https://bsb.mugendaimewtype.com,https://www.bsbsb.top
```

> 官方站点 `bsbsb.top` 的 `/api/*` 在多数网络下已 404（`ota/servers.json` 的节点表也被清空），所以默认值优先使用社区镜像。

## 4. 代码结构

```
app/src/main/java/io/github/haperwu/bsbforpiliplus/
├── MainHook.java            Xposed 入口：hook 平台 MediaSession#setMetadata / #setPlaybackState
│                            + 在宿主进程内动态注册「手动跳过」广播接收器
├── SkipEngine.java          跳过引擎：位置外推、按分类策略判定、seekTo、冷却去重、
│                            提示/通知、统计与当前视频广播
├── Notifier.java            Toast 提示 + 「手动跳过」通知（含跳过的 Action）
├── MediaIds.java            从 mediaId 解析 cid（纯函数，见 tools/MediaIdsTest.java）
├── BvidResolver.java        手动绑定 → 磁盘缓存 → 标题搜索 + pagelist cid 校验
├── SegmentRepository.java   片段拉取、JSON 解析、10 分钟内存缓存、多服务器回退
├── Prefs.java               XSharedPreferences 读取（模块与目标进程共享配置）
├── Http.java / XLog.java    HttpURLConnection 客户端 / logcat+Xposed 日志
├── Segment.java             片段模型：skip|mute|full|poi + 分类中文名
├── StatsReceiver.kt         统计 / 当前视频 / 前台状态 / 跳转 / 设置的接收与转发
├── DecorOverlay.kt          往宿主 Activity 的 DecorView 里加一条色带（进度条标记）
└── ui/                      Compose + Miuix 前端
    ├── MainActivity.kt      Scaffold + 底部 4 个 Tab
    ├── Components.kt        MiuixPage / Section / InfoCard / InfoLine
    ├── data/Settings.kt     SharedPreferences 读写、分类策略、导入导出、广播常量
    └── pages/               SkipPage(跳过) / CategoriesPage(分类) / RulesPage(UP 主规则) / SettingsPage(设置)
app/src/main/assets/xposed_init      -> io.github.haperwu.bsbforpiliplus.MainHook
app/src/main/res/values/arrays.xml   -> xposed 作用域 com.example.piliplus
```

引擎是纯 Java（无第三方依赖，只依赖框架类和 Xposed API），UI 是 Kotlin + Compose + Miuix。
两边通过 `SharedPreferences("config")` 与三条广播通信（`STATS` / `CURRENT` / `SKIP_NOW`），
所以 UI 与引擎可以独立演进。

## 5. 构建

需要 JDK 21、Android SDK（`platforms;android-37.2`、`build-tools;37.0.0`）与 Gradle 9.9.2。
Miuix `0.9.5-rc01` 的 AAR 声明 `minCompileSdk=37` + `minCompileMinorSdk=2`，所以 `compileSdk` 必须是 37.2。

```bash
export JAVA_HOME=/path/to/jdk21
export GRADLE_USER_HOME=/path/to/gradle-home
./gradlew :app:assembleRelease        # 或 /path/to/gradle-9.9.2/bin/gradle :app:assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

`app/build.gradle.kts` 要点：`namespace = "io.github.haperwu.bsbforpiliplus"`、`minSdk 24`、
`targetSdk 37`、`buildFeatures { compose = true }`，依赖 `androidx.activity:activity-compose`、
`top.yukonga.miuix.kmp:{miuix-ui,miuix-preference,miuix-icons}-android:0.9.5-rc01`，
Xposed API 用 `compileOnly(files("libs/xposed-api-82.jar"))`（离线，不依赖 `api.xposed.info`）。
签名直接复用 `build/bsb-release.jks`（alias `bsb`，口令 `bsbforpiliplus`），这样覆盖安装不会签名冲突。

> AGP 9 起 Kotlin 支持内置，**不要**再 apply `org.jetbrains.kotlin.android`，否则报
> `The 'org.jetbrains.kotlin.android' plugin is no longer required for Kotlin support since AGP 9.0.`。
> 只需要 `org.jetbrains.kotlin.plugin.compose`。

### 5.2 用 GitHub Actions 自动发版

`.github/workflows/release.yml` 在**推送 `v*` tag**（或手动 `workflow_dispatch`）时自动构建并上传 APK：

1. 起 `temurin 21` + `setup-android`，装 `platforms;android-37.2` 与 `build-tools;37.0.0`；
2. 用 `gradle/actions/setup-gradle` 取 Gradle 9.9.2（仓库里没有 wrapper，避免提交二进制）；
3. 准备签名密钥：配置了 `KEYSTORE_BASE64` secret 就用它，否则现场生成一次性密钥；
4. `gradle :app:assembleRelease` → 传 artifact，并在 tag 上创建/更新 Release 附件。

建议在仓库 Settings → Secrets 里配置（否则 CI 产物用一次性密钥签名，**装过本地版本的机器无法覆盖安装**）：

| Secret | 含义 |
| --- | --- |
| `KEYSTORE_BASE64` | `base64 -w0 build/bsb-release.jks` 的输出 |
| `STORE_PASSWORD` / `KEY_PASSWORD` | keystore / key 口令（默认 `bsbforpiliplus`） |
| `KEY_ALIAS` | 别名（默认 `bsb`） |

本地构建不受影响：`app/build.gradle.kts` 里签名配置读 `BSB_KEYSTORE` / `BSB_STORE_PASSWORD` / `BSB_KEY_ALIAS` / `BSB_KEY_PASSWORD` 四个环境变量，未设置时回退到 `build/bsb-release.jks`。

本仓库已配好上述 secrets，`v2.2.1` 就是 CI 构建并发版的，证书 SHA-256 与本地一致
（`67715950f0626143e0cedf9033583226abac28c2d5d77d3fefaeb337028f1f20`），所以 CI 产物可以直接覆盖安装。

### 5.1 遗留：纯 Java 命令行构建

1.x 时的 `tools/build-apk.sh`（aapt2 + javac + d8 + zipalign + apksigner，无需 Gradle）仍然保留，
但它不认识 Kotlin/Compose，只能用来构建最早期那版纯 Java 界面，正常请走 Gradle。

单元测试（媒体 id 解析，纯 JVM 可跑）：

```bash
javac -d /tmp/mid app/src/main/java/io/github/haperwu/bsbforpiliplus/MediaIds.java tools/MediaIdsTest.java
java -cp /tmp/mid MediaIdsTest
```

## 6. 安装与使用

1. 安装 APK，在 **LSPosed** 中启用「BSBForPiliPlus」模块，作用域只勾选 **PiliPlus**；
2. 强制停止并重新打开 PiliPlus（模块更新后必须重启目标进程才生效）；
3. 在 PiliPlus 设置里保持「后台播放」开启（默认开启）——媒体会话是唯一的 hook 入口；
4. 打开模块，四个页面：

| 页面 | 能做什么 |
| --- | --- |
| 跳过 | 总开关、默认行为（自动/手动/关闭）、最短片段时长、观看计数、提示开关与停留时长、提前提示、提示样式、提示音、静音/整片策略、当前播放详情 |
| 分类 | 13 个分类各自 4 种处理方式：关闭 / 只提示 / 手动确认 / 自动跳过 |
| UP 主规则 | 按 UP 主名跳过开头 N 秒；白名单（命中后完全不处理） |
| 设置 | 服务器列表与连通性测试、统计与清零、配置导入导出（剪贴板/JSON）、隐藏桌面图标、详细日志、投稿 userID、手动 cid=bvid 绑定 |

5. 首次播放会在 logcat（tag `BSBForPiliPlus`）里打印 `cid -> bvid` 的解析过程；
   若某视频解析不到 bvid，在「设置 → 高级 → 手动绑定」里写 `cid=bvid` 即可。

> **隐藏桌面图标**（设置 → 高级）会禁用启动入口别名 `LauncherAlias`，桌面图标随即消失（应用本体、hook 与设置不受影响）。
> `MainActivity` 始终声明 `ACTION_MAIN` + `de.robv.android.xposed.category.MODULE_SETTINGS`，所以隐藏图标后仍能直接从 LSPosed 模块列表启动本模块。
> 隐藏后重新打开设置页：`adb shell am start -n io.github.haperwu.bsbforpiliplus/.ui.MainActivity`；
> 也可在系统设置里清除本应用数据恢复默认图标。回到设置页把开关关掉即恢复桌面图标。

### 6.1 进度条标绿（片段可视化）

PiliPlus 的播放器是 Flutter 渲染的，外部没法往它的进度条里塞东西。但模块**本来就运行在 PiliPlus 进程里**，
所以可以直接改它的视图树：在 `Activity#onResume` 拿到 `getWindow().getDecorView()`（一个 `FrameLayout`），
往里 `addView` 一条高 4dp 的自绘 View，`onPause` 时再移除。

这条色带不需要无障碍服务、也不需要 `SYSTEM_ALERT_WINDOW`：

1. 「设置 → 进度条标记」里确认「启用进度条标记」开着（默认开），按需调 `标记高度` / `不透明度`；
2. 播放视频：赞助推广=绿色、自我推广=琥珀、付费内容=紫色、片头片尾=蓝灰、`full` 整片标记=描边、
   白色细条是播放头；
3. 色带是 PiliPlus 窗口的子 View，所以切到别的 App 天然不会跟着显示，退出播放页跟着 Activity 一起销毁。

#### 6.1.1 对齐进度条（校准模式）

进度条本身是 Flutter 画的，Java 侧没有它的 View 边界可以量。Flutter 确实会把滑块发布成语义节点
（`uiautomator dump` 能看到 `class="android.widget.SeekBar" content-desc="…, 进度条"`），但**只在有真实
无障碍客户端连接时**才构建语义树——试过伪造 `AccessibilityManager.isEnabled()`、并直接通知 Flutter 的
无障碍监听器，树依旧是空的，所以这条路线不可靠。

因此位置由用户校准一次，用音量键而不是触摸（色带贴在窗口上，触摸会抢走播放器手势）：

1. 「设置 → 进度条标记 → 校准模式（音量键移动色带）」打开；
2. 回到 PiliPlus 播放页，按**音量上/下键**，每次 2 dp、即时生效，Toast 会显示当前值；
3. 压到进度条上之后，关掉校准模式即可。改动会立刻回写给模块保存，`距底部距离` 下拉框里会显示这个值。

色带高度默认 4 dp（进度条本身只有 8 px），所以它对上去的效果是"骑"在进度条上而不是替换它；
不同机型/布局（半屏详情页 vs 全屏播放）需要的高度不一样，换布局时重调一次即可。

数据不落盘也不走广播：`DecorOverlay` 与 `SkipEngine` 同进程，每 300ms 直接读引擎内存里的片段列表和当前
位置，所以色带是实时的。距底部距离会自动加上导航栏 inset，手势导航机型也不会被压住。

> 2.2 及更早的版本用的是 `TYPE_ACCESSIBILITY_OVERLAY`（需要用户去系统设置里启用一个无障碍服务）。
> 2.3 起换成了 DecorView 方案，无障碍服务已经整个删掉，之前启用过的可以在系统设置里关掉。

「跳过」页的当前播放卡片里，片段是可点的：点一下跳到该片段起点（用于核对片段是否准确）。


### 6.1.2 位置档位：播放页 / 全屏各存一套偏移

PiliPlus 的「全屏」不是新窗口，而是同一个 Activity 里换了一套布局：竖屏下 `decor` 尺寸
不变，只有视频区和进度条的位置换了。Java 层看不到 Flutter 内部控件（`uiautomator dump`
能看到 `android.widget.SeekBar`，但进程内读不到 Flutter 的语义树，见 §9），所以：

- **自动识别**（默认）：全屏时 PiliPlus 会隐藏状态栏，模块用
  `WindowInsets.isVisible(statusBars)` 判断当前是不是沉浸布局；横屏一律按全屏处理。
  识别不准时可以在「设置 → 进度条标记 → 位置档位」里强制成某一档。
- **每档一套偏移**：校准模式写入的值会按 `档位|宽x高` 存进 `overlay_profiles`，
  例如 `full|1080x2376:150;page|1080x2376:220`。切到哪一档就用哪一套，互不干扰。
- **始终置底**：把色带钉在窗口最下沿（不再减导航栏高度，也不参考任何缓存位置），
  适合就想在底部看一条进度眼的场景。这一档固定贴底：不读校准值、不读 `overlay_profiles`
  里可能残留的 `bottom|<宽>x<高>` 存档，校准模式下音量键也不会再移动它（音量键恢复成调音量）。
  设置页里这一档的「距底部距离」显示为 **0 dp** 并锁定，校准开关也一并锁定；切换进这一档时会自动关掉校准。
  要微调请切到「播放页 / 全屏」档位做校准。
- **设置同步**：模块 UI 改完设置后广播给宿主（`SETTINGS` → `SETTINGS_NATIVE`，即时生效）；
  宿主启动/挂上 DecorView 时还会发 `SETTINGS_REQUEST` 请模块回一份最新配置。
  宿主进程同时把最后一次收到的配置缓存在自己的私有存储（`bsbforpiliplus_host_cache`），
  所以即使模块进程被系统回收、或被 ColorOS 拦住无法由广播拉起，重启 PiliPlus 后仍能恢复
  用户配置（例如「始终置底」）。`XSharedPreferences` 因为 SELinux 读不到模块私有目录；
  ContentProvider 在 Android 11+ 会被包可见性过滤（PiliPlus 未声明 `<queries>`），
  两者都只作为兜底。

### 6.2 设置是怎么传给 hook 的

`XSharedPreferences` 只在目标进程能读到模块的 `shared_prefs/config.xml` 时才有效，而现代 Android 的
SELinux 策略禁止一个 app 读另一个 app 的私有目录（`untrusted_app` 域），所以**光靠文件是不可靠的**：
文件里写着「手动确认」，宿主进程仍可能读成默认值「自动跳过」。

因此 2.2 起改成：模块 UI 每次写入设置（以及每次进入界面）都把整份配置序列化成 `key=value` 行，
通过广播送到宿主进程：

```
UI (put{} → Settings.push())
  → sendBroadcast(…SETTINGS)            # 发给自己，StatsReceiver 收
  → StatsReceiver.forwardSettings()      # 转发
  → sendBroadcast(…SETTINGS_NATIVE, pkg=com.example.piliplus)
  → SkipEngine 里动态注册的接收器 → Prefs.applyKv()   # 覆盖值优先于文件
```

效果是**改完立即生效**（不用重启 PiliPlus），也绕开了 SELinux。文件读取仍然保留作为兜底
（某些设备/老系统上能读到）。

补充（2.6.4）：

- 宿主找不到模块 ContentProvider（包可见性 / Android 11+）时只记一条日志并停止重复查询。
- 宿主把广播来的配置持久化到自身私有 prefs，重启后先恢复缓存，再向模块要最新值。
- 模块被 force-stop 后，ColorOS 的 `OplusAppStartupManager` 会拦截来自宿主的
  `SETTINGS_REQUEST` 广播；模块进程在后台或被 `am kill` 时广播可正常送达。
- 所以清空应用数据 / 模块未启动过时，先在模块 UI 里改一次设置或打开一次模块即可；
  之后 PiliPlus 重启会使用缓存。

## 7. 真机验证

已验证环境：OnePlus PKR110 / Android 16 (SDK 36) / KernelSU + ZygiskNext / LSPosed 2.2.2 (7954, API 102) /
PiliPlus 2.2.1-217fb54f5。

测试视频 `BV1AECxzTEbv`（cid `44359355767`，时长 111s），服务端有两段 sponsor 片段 `[5.0, 8.0]`、
`[98.663, 110.618]`。完整日志（`adb logcat -s BSBForPiliPlus`）：

```
hooks installed in com.example.piliplus (com.example.piliplus)
new media cid=44359355767 title=《猫咪代码解析》 durationMs=111000
cid 44359355767 -> BV1AECxzTEbv (verified, score 155)      # 标题搜索 + pagelist cid 校验命中
cid 44359355767 has 2 skippable segment(s)
  sponsor/skip [5.0 -> 8.0]
  sponsor/skip [98.663 -> 110.618]
skipped sponsor/skip [5.0 -> 8.0] (3063ms)
seekTo 8200ms
state=6 pos=8199 speed=1.0 playing=false cid=44359355767 segments=2   # BUFFERING，位置已被拖动
state=3 pos=8199 speed=1.0 playing=true  cid=44359355767 segments=2   # 继续播放
...
skipped sponsor/skip [98.663 -> 110.618] (12038ms)
seekTo 110818ms
state=6 pos=110619 speed=1.0 playing=false
state=2 pos=110563 speed=1.0 playing=false                            # 约 110.6s 处接近片尾，正常停下
```

`state` 行里 `pos` 从 ~5s 直接变成 8199ms，说明 seek 真的作用到了播放器；第二段同样从 98.6s 跳到 110.6s。

### 7.1 2.0.0（Miuix UI + 全功能引擎）复测

同一台机器，PiliPlus 2.2.1，模块 2.0.0（`versionCode 2`）：

```
I BSBForPiliPlus: manual skip receiver registered
I BSBForPiliPlus: new media cid=44359355767 title=《猫咪代码解析》 durationMs=111000
I BSBForPiliPlus: cid 44359355767 -> BV1AECxzTEbv (cache)
I BSBForPiliPlus: cid 44359355767 has 2 segment(s)
I BSBForPiliPlus: skipped sponsor/skip [5.0 -> 8.0] (2765ms)
I BSBForPiliPlus: seekTo 8200ms
I BSBForPiliPlus: state=6 pos=8199 speed=1.0 playing=false cid=44359355767 segments=2
```

- 通知动作链路：`am broadcast -a <pkg>.SKIP_NOW` → `StatsReceiver` → 转发 `<pkg>.SKIP_NOW_NATIVE`
  → 宿主进程内接收器 → `manual skip requested from notification`（真机日志已确认）。
- UI：四个 Tab 全部渲染正常，服务器连通性测试在真机上返回
  `bsb.mugendaimewtype.com → 200 (2979 字节)` / `www.bsbsb.top → 404`，
  「跳过」页的当前播放卡片能显示标题、UP 主、`cid / bvid`、片段列表与进度。
- 统计链路：跳过一次后 `shared_prefs/config.xml` 里 `stat_skip` 递增、`stat_saved_ms` 累加；
  `cur_cid/cur_title/cur_bvid/cur_segments` 由引擎每 5 个 tick 广播一次。

### 7.2 2.1.0（进度条标记 + 片段跳转）复测

```
D WindowManager: Add to mViews: io.github.haperwu.bsbforpiliplus.OverlayService$MarkerView …   # 2.2 及更早
I BSBForPiliPlus: overlay strip added to MainActivity decorView                            # 2.3+
```

- 真机截图确认：`BV1AECxzTEbv`（111s）的两段 sponsor 在色带上分别落在 ~4–7% 与 ~89–99% 区间，
  与 `[5,8]` / `[98.6,110.6]` 一致；白色播放头随播放前进。
- 切到模块界面后色带消失（前台门控），回到 PiliPlus 自动恢复。

### 7.3 2.2.0（下拉面板崩溃 + 设置下发）修复验证

问题一：点开任何 Miuix 下拉（`OverlayDropdownPreference`）直接闪退：

```
java.lang.IllegalStateException: No NavigationEventDispatcher was provided via LocalNavigationEventDispatcherOwner
  at androidx.navigationevent.compose.NavigationEventHandlerKt.NavigationBackHandler(NavigationEventHandler.kt:148)
  at top.yukonga.miuix.kmp.utils.MiuixPopupUtils$Companion.PopupEntry(MiuixPopupUtils.kt:534)
```

原因：Miuix 的弹层用 `NavigationBackHandler` 支持返回键收起，这要求 composition 里存在
`NavigationEventDispatcherOwner`；纯 `ComponentActivity` + Compose 不会提供（只有 NavHost 会）。
修法：`MainActivity` 里 `rememberNavigationEventDispatcherOwner(parent = null)`（显式声明为根
dispatcher）再 `CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides …)`。
验证：下拉正常弹出、勾选态正确、选择后写回 prefs（`skip_mode=manual`）。

问题二：设置写进文件后宿主读不到（见 §6.2）。修复后日志：

```
I BSBForPiliPlus: settings pushed from module ui (20 keys)
I BSBForPiliPlus: manual notice for sponsor/skip [98.663 -> 110.618]   # 手动确认模式生效
```

> 注意：`pm clear` 或重新安装后应用处于 stopped 状态，此时引擎广播不会被投递，
> 需要在模块界面里手动打开一次应用（或播放前先打开模块），之后统计/当前播放才会更新。

## 8. 与 PiliPlus 内置 SponsorBlock 的关系

PiliPlus 本身就内置了一份 Dart 实现的 SponsorBlock（`lib/http/sponsor_block.dart` 等）。两者差别：

| | PiliPlus 内置 | 本模块 |
| --- | --- | --- |
| 视频标识 | 直接持有 bvid/cid，精确 | 只能拿到 cid，需要标题搜索反推 bvid |
| 服务器 | 单一 `Pref.blockServer` | 多服务器回退 + 自定义 |
| 分类/静音策略/手动绑定 | 应用内设置 | 模块设置页（含 `cid=bvid` 手动绑定） |
| 可控性 | 随应用版本 | 独立 APK，可单独开关与调试 |

**建议二选一**：使用本模块时把 PiliPlus 内置的 SponsorBlock 关掉，避免双方各自发请求、各自 seek
（重复 seek 不会出错，但会多一次 Toast 与网络请求）。

## 9. 已知限制

- **必须在 LSPosed 作用域内**，并且 PiliPlus 进程要重启（模块入口在进程启动时执行）；
- 目前只 hook 了平台 `MediaSession`；若 PiliPlus 以后改用非 audio_service 的播放/会话实现，需要重新确认锚点；
- 依赖「后台播放」开启，否则没有媒体会话状态可用；
- `cid → bvid` 依赖标题搜索：**标题为空的场景**（例如直播、部分音频/稍后再看入口）无法解析，直播本身也没有 SponsorBlock 数据；
- 标题被大幅改写（如仅显示分 P 名）时可能搜不到，用手动绑定兜底；
- 只能跳过、不能提交/投票片段（写操作需要 SponsorBlock 用户 ID，模块没做）；
- 片段位置依赖外推，暂停后恢复、拖动进度会以最近一次状态更新为基准，误差在 1 次 tick（300ms）内。

2.0 UI 仍然无法改动 PiliPlus 的播放器内部：没有「跳过按钮」，提示是 Toast、手动跳过是通知，
   位置来源是 MediaSession 的 `PlaybackState`（`position + speed × 经过时间` 外推），
   因此暂停/缓冲瞬间的判定可能有 300ms 级误差（远小于片段长度，不影响可用性）。
2.0 的「静音片段」按「跳过」执行，因为 Java 层拿不到 media_kit 的音量。
2.0 的 UP 主规则/白名单按**名字包含**匹配，不是 uid；重名 UP 主会一起命中。
2.1+ 的进度条标记是**叠在 PiliPlus 窗口上的一条色带**，不是它自己进度条的一部分：位置需要按设备调
（本机校准到 220dp，另加导航栏 inset），全屏/半屏布局不同，调一次即可；它是 DecorView 的子 View，
所以不会出现在别的 App 上，也不需要任何额外权限。

## 10. 参考

- `BilibiliSponsorBlock/plugin`（浏览器扩展，已 fork 到 `HaperWu/plugin`）：hash 端点与 `actionType`/`category` 语义
- `bggRGjQaUbCoE/PiliPlus`：`audio_service` 集成、mediaId 构造、`seek` 桥接
- `bggRGjQaUbCoE/audio_service`（`dev` 分支）：`AudioService.java` 的会话与回调实现

## 11. 与浏览器插件的功能对照

对照对象：`BilibiliSponsorBlock/plugin`（master）的 `src/config.ts`、`src/types.ts`、`config.json.example`。

| 插件能力 | 本模块 | 说明 |
| --- | --- | --- |
| 每分类 4 态策略（`categorySelections`） | ✅ | 「分类」页 13 个分类，映射 `Disabled/ShowOverlay/ManualSkip/AutoSkip` |
| 跳过 / 静音 / 整片 / poi 四种 actionType | ✅ | 静音片段按跳过处理（Java 层拿不到播放器音量，已在 UI 注明） |
| `fullVideoSegments` + `manualSkipOnFullVideo` | ✅ | 整片标记给提示，点通知跳片尾 |
| `minDuration` | ✅ | 「最短片段时长」 |
| 提示样式/停留时长/提前提示/`dontShowNotice` | ⚠️ | 停留时长、提前提示、开关已实现；9 种 `NoticeVisibilityMode` 简化为「完整/迷你」两档 |
| `audioNotificationOnSkip` | ✅ | 跳过提示音（ToneGenerator，可调音量档） |
| `uploaderSkipRules` | ✅ | 「UP 主规则」页，按 UP 主名匹配（hook 只能拿到名字，拿不到 uid） |
| `whitelistedChannels` | ✅ | 白名单，同样按名字包含匹配 |
| `serverAddress` / `mirrorServerAddresses` | ✅ | 「设置 → 服务器」，逗号/换行分隔，按序回退 |
| `trackViewCount` / 统计 | ✅ | 跳过段数、节省时间、静音段数；`viewedVideoSponsorTime` 未回传（见下） |
| 配置导入导出 | ✅ | 导出/导入 JSON（剪贴板或文本框） |
| 章节化（`renderSegmentsAsChapters`） | ⚠️ | 无法改 Flutter 的进度条，改为「设置 → 进度条标记」的悬浮色带（§6.1） |
| 倍速跳过（`enableSpeedUp`） | ❌ | 只能 seek，无法修改 media_kit 播放速率 |
| 弹幕跳过（`enableDanmakuSkip` 等） | ❌ | 弹幕在 Dart/Flutter 层渲染，Java 无接口 |
| 预览条 / 投稿按钮 / 章节投票 UI | ❌ | 内嵌播放器 UI（`src/content/playerUi.ts`），无法注入 Flutter 画布；条目列表已改为「点一下跳转」 |
| 快捷键（`hotkeys`） | ❌ | 浏览器键盘事件；Android 侧等价能力是通知动作 |
| 页面净化（`pagePurify`） | ❌ | 针对 B 站网页 DOM，PiliPlus 无对应结构 |
| 预览片段（`previewIncludeOtherSegments`） | ❌ | 依赖播放器 UI |
| WebDAV 备份（`webdavBackup`） | ❌ | 未实现，用 JSON 导入导出替代 |
| 投稿（`sponsorTimesContributed`） | ⚠️ | 仅保留 userID 与配置项，未实现提交流程 |

「❌」项的共同原因：本模块工作在 **Java 层的 MediaSession**，能力边界是「拿到当前播放的 cid/标题/位置」
和「发 seek」。任何需要改动 Flutter 渲染树、播放器 UI 或 Dart 逻辑的功能都超出该边界，不是遗漏。

## 12. 许可

GPL-3.0（与 SponsorBlock 生态保持一致），见 `LICENSE`。
