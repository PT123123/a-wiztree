# PLAN：模块划分与竖切进度

产品要求两条能力线（媒体处理 / 类 WizTree 文件管理）以**竖切**方式落地：每条竖切从权限、存储、
Room、仓储一直到可点击的 Compose 界面，不出现「只有接口没有实现」的半成品。若某一步确实做不了，
就在代码里失败并说明原因（例：`PhotoCategorizer` 对没有 EXIF 也没有来源目录的照片返回 `NO_SOURCE`
并写明「既没有 EXIF 拍摄信息，也没有可辨认的来源目录」，而不是猜一个「相机拍摄」），而不是假装完成。

## 模块依赖

```
:app ──┬─► :feature:media ──┬─► :core:data ──┬─► :core:storage ──► :core:common
       └─► :feature:filemanager ─┘            │                     ▲
                                              └─► :core:designsystem ┘（UI 主题与通用组件）
```

- `:core:common`：纯 JVM 领域模型与算法（treemap 布局、感知哈希、聚类、画质指标、来源分类
  `PhotoCategorizer`、地理分组 `GeoCluster`、视频体积预算 `VideoBudget`、副本规则 `CopyPlan`、
  照片压缩计划 `ImageCompressPlan` 与 `ImageOrientation`、字节格式化）。
  不依赖 Android，可直接单元测试。
- `:core:storage`：设备侧。权限档位（ADR-0001）、卷枚举、两种扫描引擎、MediaStore 读取、灰度解码、
  EXIF、压缩/转码、删除策略与确认队列（ADR-0003）。扩展名→MIME 走 `PathMimeType` 注入点，
  这样遍历引擎能在纯 JVM 里被测试（`MimeTypeMap` 不是 mockable 的）。
- `:core:data`：Room（`scan_run` / `file_node` / `trash_item` / `media_insight` / `cluster_group`）
  与仓储：`ScanRepository`、`FileIndexRepository`、`LiveTreeRepository`（扫描途中的内存目录树，
  ADR-0004）、`TrashRepository`、`MediaRepository`、`CompressionRepository`。
- `:core:designsystem`：唯一的暗色渐变主题（`MediaGuardianTheme` 内含 `GradientBackground`，
  顶部 `#0B1020` → 底部 `#0A2442`）与 `SectionCard`/`MetricRow`/`ShareBar`/`BusyBar`/`StatusChip`/
  `EmptyState`/`ConfirmAction`。`GradientBackground` 同时 provide `LocalContentColor`：每页的 `Scaffold`
  都是透明的（为了让渐变透出来），透明容器推不出 `onSurface`，于是任何没显式着色的 `Text` 会回落到
  Compose 自己的默认前景色——黑色，在暗底上直接看不见。这个坑只在这一处填，别去逐个 `Text` 补颜色。
- `:feature:filemanager`：`scan/`（扫描页 + 权限引导）、`explorer/`（Treemap + 列表 + 类型筛选/排序 +
  多选删除 + 文件详情面板）、`browser/`（真实磁盘浏览 + 增删改移动 + `FilePreview` 图片/视频全屏预览，
  视频进度条是自绘的常显控件）、`live/`（实时占比图）、`trash/`（回收站）。路由贡献 `fileManagerGraph`。
- `:feature:media`：`hub/`（媒体库与两步分析）、`cluster/`（相似/连拍/相册/拍摄地点分组）、
  `category/`（按来源归类 + EXIF 补采入口）、`detect/`（截图与废片）、`compress/`（图片重编码 +
  视频真转码，ADR-0007；两边的档位、副本保护与逐文件交代见 ADR-0008 / ADR-0009）。
  `common/MediaSweeper` 是三屏共用的删除通道。
  路由贡献 `mediaGraph`。
- `:core:storage` 的 `files/`：真实文件系统读写（`FileBrowserRepository` 一层列目录 + `usage` 按需递归、
  `FileOperationRepository` 新建/重命名/移动/复制、`MediaRescan` 注入点）。它与 `scan/` 的索引链路互不
  引用，决策见 ADR-0005。
- `:app`：只有 `MediaGuardianApplication`、`MainActivity`、`navigation/MediaGuardianNavHost`
  （三个 tab：媒体管家 / 占用分析 / 文件管理）。功能模块互不知情；tab 只声明路由和图标，
  页面内部怎么跳由各自模块的 graph 决定。

## 竖切状态

| # | 竖切 | 交付 | 状态 |
| --- | --- | --- | --- |
| 1 | Gradle 骨架 | 版本目录 `gradle/libs.versions.toml`、type-safe project accessors、7 模块 | 完成 |
| 2 | 领域与算法 | `AccessMode`/`FileEntry`/`MediaRef`/`TrashEntry`/`QualitySignals`、`SquarifiedTreemap`、`PerceptualHash`、`ClusterPlanner`、`ImageQualityMetrics`、`ScreenshotHeuristics` | 完成 |
| 3 | 权限与扫描 | `StorageAccessManager`、`VolumeProvider`、`FileSystemScanEngine`、`MediaStoreScanEngine` | 完成 |
| 4 | 索引与回收站 | Room 5 表、`DeletionPolicy`、`TrashCoordinator`、`ConfirmationQueue`、`TrashIntentFactory`、`TrashRepository` | 完成 |
| 5 | 主题 | 暗色渐变 + 通用组件 | 完成 |
| 6 | 文件管理 UI | 扫描页、Treemap 浏览器（点击进入/长按多选/删除）、回收站页（还原/彻底删除/清空） | 完成 |
| 7 | 媒体 UI | 首页、聚类页、识别页、压缩页 | 完成（视频真转码在 17 号竖切补上） |
| 8 | App 壳 | Hilt Application、MainActivity、双 tab 导航、清单与资源 | 完成 |
| 9 | 校验与文档 | `:app:assembleDebug` 通过、本目录文档 | 完成 |
| 10 | 测试 | 14 个纯 JVM 套件 97 个用例：treemap 面积守恒、dHash/aHash 与并查集、聚类择优与分组 id 稳定、画质指标与废片判定、截图启发式计分、字节/时长格式化、路径工具与保留路径、`MediaRef`→回收站桥接、`DeletionPolicy` 规则表、`FileKind` 分类、`TimeFormat` 相对年份格式化、`LiveTreeRepository` 内存树、`FileSystemScanEngine` 的 `LiveDirs` 时序 | 完成（首批 + 实时树） |
| 11 | 浏览页界面增强 | 详情底部面板（精确字节/占比/类型/时间/来源/路径复制）、类型 FilterChip 筛选、大小/名称/时间排序（大小可换向）、行内类型+修改时间、treemap 色阶图例、目录统计汇总行 | 完成 |
| 12 | 实时占比图页 | `ScanEvent.LiveDirs` 目录实时流 + `LiveTreeRepository`（按 path 定身份的内存树）、独立页面 `files/live`（边扫边长、轻点钻取、面包屑跳转、停止扫描、完成后跳 Explorer）、`PathMimeType` 注入点、16 个新 JVM 用例 | 完成 |
| 13 | 真实文件资源管理器 | `files/browser` 路由 + `FileBrowserRepository`（一层真实列目录，`ListingAccess` 区分缺失/非目录/无权限；目录 0 字节不臆造；`usage` 按需递归）+ `FileOperationRepository`（新建/重命名/移动/复制，无 delete；名称校验、同名编号、跨卷 copy+delete 回落且删不掉原件时报 Duplicated）+ `MediaRescan` 注入点；扫描页/实时页/索引 Explorer 三向互跳；30 个新 JVM 用例 | 完成 |
| 14 | 第三个 tab 与应用内预览 | `files/browser` 提为底部独立 tab（`AppTab` 带 `destinationPattern` 才能点亮）、扫描页卡片退场；`FilePreview` 全屏预览图片(Coil)与视频(平台 `VideoView`)，浏览器行尾与索引 Explorer 详情两处入口，非媒体类型不给入口 | 完成 |
| 15 | 真机反馈的三处界面缺陷 | 主题层补 `LocalContentColor`（透明 `Scaffold` 让未显式着色的 `Text` 回落到黑色，暗底上等于隐身）；索引 Explorer 改为整页单一 `LazyColumn`（汇总/筛选/排序/treemap 作为首个 item 随列表滚走，文件列表拿到整屏高度）；视频预览弃用 `MediaController`，自绘常显进度条（拖动 seek、播放/暂停按钮、两侧时间码，点画面本身切换播放） | 完成 |
| 16 | 照片归类与地点聚类 | `PhotoCategorizer` 九类首中即止规则表（GIF/长截图/截图/社交另存/下载/文档扫描/修图导出/相机拍摄/来源不明，每类带一句可复核的理由）+ `ExifProbe` 补采 GPS·机型·拍摄时间（`enrichProvenance()` 与像素解码分开跑，无 `path` 的行走 `content://`）+ `GeoCluster`（一度网格 + 并查集 + 500 米单链接，经度窗口按 `ceil(1/cos φ)` 张开）+ `ClusterPlanner.byLocation()` 出组、`PlaceNameResolver` 反查地名并允许回落到三位小数坐标；Room v1→v2（5 列 + 2 索引）、`exportSchema` 打开、schema 进版本控制；新页面 `media/category` + 首页卡片 + 聚类页「拍摄地点」维度；25 个新 JVM 用例（`PhotoCategorizerTest` 7、`GeoClusterTest` 9、`ClusterPlannerTest` 新增 4 条地点断言、`MigrationColumnDefaultsTest` 5）。决策见 ADR-0006 | 完成（待真机补采验收） |
| 17 | 视频真转码 | `VideoTranscodePipeline`（MediaExtractor → 解码 → `FrameWriter` 按 stride/pixelStride 归一化 NV12/I420 并缩放 → 编码 AVC → MediaMuxer，音频直通、`KEY_ROTATION` 保留、`finally` 关件并删半成品、`ensureActive` + 10 ms 超时使「停止」立刻生效）；`VideoBudget` 把码率与体积公式收成一处，估算与真转码同源（11 个纯 JVM 用例，带 control 变异验证）；`CompressionRepository.transcodeVideo/transcodeVideos` 复用 ADR-0003 的回收站通道；压缩页拆成图片/视频两套设置、逐文件进度条、底栏「停止」、`MediaProgress.fraction`；首页卡片徽标从「视频转码尚未接入」改成「N 个视频可转码」。决策与已知边界见 ADR-0007 | 代码完成；0.1.8 投过 lanpub（vcode 8），0.1.9 已投 lanpub（vcode 9）并装到平板（2026-11-02 冷启动无崩溃），真机验收未跑（见 ROADMAP P0） |
| 18 | 视频转码的档位与逐文件交代 | 帧率档位「跟源/30/24」三 chip，只压不抬（`VideoBudget.effectiveFps` 取 min）；抽帧按 PTS 分桶而非计数（`VideoFrameGate`：同一目标格只留一帧，留下的重排到目标栅格，50→30 也是 30 帧而不是 25）；估算与实际同源（`VideoBudget.plan`：码率上限取视频轨自己的码率，帧率取轨道声明值，音频按源片音轨真实码率计入，产物体积不超过源片）；副本不覆盖（`CopyPlan.outputName` → `同名.mg.mp4` / `.mg(2).mp4`）与写前空间预检（`CopyPlan.blocker`）；硬编优先（`VideoEncoderChoice`：先问尺寸与码率吃不吃得下，再在吃得下的里挑硬件）；每段自己的 `CompressStage` 状态与「本轮转码结果」清单；`VideoCompressSettings.maxFps` 一路通到编码器。决策见 ADR-0008 | 代码完成；纯 JVM 用例 25+9+4，四个 control 变异实跑会红；0.1.9 已装机（2026-11-02 冷启动无崩溃），真机验收项未跑（见 ROADMAP P0「视频真转码的真机验收」） |
| 19 | 照片压缩的档位与逐文件交代 | 方向按 EXIF 转正（`ImageOrientation`：四个转角 + 四个镜像方向，先转后镜像）；格式按像素定（`ImageCompressPlan.outputFormat`：还有透明像素的写 PNG，其余写 JPEG——PNG 无损，写成 PNG 只会更大）；副本把原片的 GPS·机型·拍摄时间抄过去（`CARRIED_TAGS`，`Orientation` 不抄）；副本不覆盖（`CopyPlan.outputName`，与视频共用）与写前空间预检（`CopyPlan.blocker`，与视频共用）；删掉原地覆盖那条路（`replaceOriginal`）；画质从数字滑杆改成四档取舍（更清晰/标准/更省空间/最小）；照片不给字节估算，只承诺目标尺寸与质量，每张自己的 `CompressStage` 状态与「本轮压缩结果」清单。决策见 ADR-0009 | 代码完成；纯 JVM 用例 9+6+4，五个 control 变异实跑会红；0.1.9 已装机（2026-11-02 冷启动无崩溃），真机验收项未跑（见 ROADMAP P0「照片压缩的真机验收」） |

## 构建与校验

```bash
./gradlew :app:assembleDebug                                   # 端到端校验（产出 app-debug.apk）
./gradlew :core:common:testDebugUnitTest :core:storage:testDebugUnitTest :core:data:testDebugUnitTest   # 纯 JVM 单测
./gradlew :app:installDebug                                    # 真机：需要 MANAGE_EXTERNAL_STORAGE 才有全盘视图
```

单测结果看 `core/*/build/reports/tests/testDebugUnitTest/index.html`。两条已知的环境限制写在
ROADMAP P3「单元测试」条目里（`ConfirmationQueue` 与 Room 层未覆盖；「父目录不可写」用例在非 Android
主机上会 `Assume` 跳过，报告里显示为 skipped 而不是通过）。

真机验收清单（编译无法覆盖的部分）：

1. 首次进入无权限 → 首页与扫描页显示引导，不崩、不空白。
2. 授予「所有文件访问」→ 扫描进度实时刷新，停止扫描不留脏快照。
3. Treemap：轻点目录进入、轻点文件选中、长按多选、删除后弹系统确认；拒绝确认后文件仍在。
4. 回收站：应用回收区条目可还原；系统回收站条目的还原/彻底删除都要再确认。
5. 媒体首页：刷新媒体库 → 分析；分析中断后再次进入不重复解码已完成行。
6. 聚类页：四种维度可切换（相似/连拍/相册/拍摄地点），展开分组才读成员，「选中其余」不含 keeper；
   地点维度在有 GPS 的机器上要有组，且组名要么是可读地名、要么是三位小数坐标，不能是空白。
7. 压缩页（图片）：凑够 1 GB 选择 → 压缩 → 相册出现 `.mg.jpg`，原图进回收站；关掉了确认时原图仍在。
8. 浏览页增强：轻点文件弹详情面板且信息与实际文件相符；筛选图片后顶部总量不变；按名称排序目录
   仍在列；详情面板复制路径可用、面板内删除会先弹回收确认。
9. 实时占比图：从扫描页点「实时占比」进入，图应随遍历逐块长出；扫描途中轻点目录能钻进去且面包屑
   可回跳；此时页面不提供删除；「停止」后已有图形保留不闪空；扫完后顶栏出现「在完整索引中打开」，
   跳过去的目录与实时页看到的是同一层。
10. 真实文件资源管理器：进入无权限目录时说的是「没有读取权限」而不是「这里没有文件」；新建/重命名的
    非法名字（空、`..`、带斜杠）被拒绝且原文件不动；剪切一个文件夹粘到它自己的下级里被拒绝；同名粘贴
    得到 `x (2)` 而不是覆盖；图片/视频行有真缩略图；目录详情里的「内容大小」与系统文件管理器对同一
    目录显示的量级一致（超大目录会标「部分统计」）；删除仍会弹系统确认，取消后文件在原地。
11. 三向互跳：扫描页卷按钮 → 真实浏览器该卷根；实时页顶栏第一个图标 → 当前钻取路径的真实目录，第二个
    图标 → 已索引视图；索引 Explorer 顶栏 → 同一目录的真实视图，路径三段保持一致。
12. 第三个 tab 与预览：底部三格（媒体管家 / 占用分析 / 文件管理），切走再切回文件管理应停在自己
    最后打开的那个目录；图片行点播放按钮全屏显示、再点一下关闭；MP4 能出声、底部进度条可拖动改变
    播放位置、播放/暂停按钮有效，播不了的文件要说「无法播放」而不是黑屏；非媒体文件（apk/txt）行尾
    不该出现播放按钮。
13. 暗底文字与滚动：占用分析进入某个目录后，文件列表的名字与字节数在暗背景上清晰可读（这一条覆盖
    全部页面，凡是没显式着色的文字都应显示为前景色而不是黑色）；同一页面往下滑时，汇总行、类型筛选、
    排序按钮、色块图会跟着滚出屏幕，文件列表因此能用到整屏高度；视频预览里进度条不再自动隐藏。
14. 照片归类：首页「补采 N 张的定位与机型」跑完后徽标清零，重进页面不重复读；九类 chip 的计数之和
    等于图片总数（`NO_SOURCE` 也要有自己的 chip，不能静默少掉一批）；每张卡片显示的理由要能对着文件
    路径复核；地点维度在无 GPS 的照片上不报错，只说凑不出组。
15. 视频真转码：选一个 30 秒以上的 1080p 片段 → 转码 → 相册出现 `同名.mg.mp4` 且系统播放器能播（声音
    在、方向没歪、时长对得上）；副本不比原片小时要说「转码后反而更大」并把副本删掉、原片仍在；中途点
    「停止」后盘上不留下半成品；原片进回收站且系统确认被拒时原片与副本都还在。
16. 视频转码的档位与逐文件交代：同一段片子在「跟源」档下转码，输出帧率应等于源片帧率；切到「24 帧」
    后转同一个文件，产物的时长应与源片**基本相同**（允许几十毫秒），音画仍同步（听感上没有变声或
    拖尾），播放器报出的帧率是 24 而不是源片的 60；对同一个文件转两次，第二次应得到 `同名.mg(2).mp4`
    而不是覆盖第一个副本；压缩页每一行显示自己的状态（转码中的片段显示自己的百分比、完成的显示省了
    多少与产物参数），批次结束后「本轮转码结果」里能逐条看到每个片段省了多少、哪个被跳过、为什么；
    中途点「停止」后，仍在排队的片段应显示「已跳过：已停止，这个片段没有转完」而不是一直「转码中」；
    把目标目录塞满到装不下一份副本时，转码应当场拒绝并说清「剩多少空间、原片多大」。
17. 照片压缩的档位与逐文件交代：拿一张横着拍的照片压一次，副本在相册里应当是**正着**的
    （EXIF 里的转角被应用到了像素上，副本不再带 `Orientation`）；拿一张带透明通道的 PNG 压一次，
    透明区域不能变黑，且副本仍是 PNG；拿一张普通照片压一次，副本应是 JPEG 且比原图小；
    副本在相册里应仍带原来的拍摄地点与机型（EXIF 被抄了过去），地点分组里能看到它；
    对同一个文件压两次，第二次应得到 `同名.mg(2).jpg` 而不是覆盖第一个副本；压完不比原图小的照片
    应被丢弃并说清「重编码后没有变小」；压缩页每一行显示自己的状态与目标（长边与质量），
    批次结束后「本轮压缩结果」里能逐条看到每张照片省了多少、产物多大、什么格式、哪个被跳过、为什么；
    目录塞满到装不下一份副本时，压缩应当场拒绝并说清「剩多少空间、原片多大」。
