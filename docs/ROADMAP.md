# ROADMAP

当前版本（0.1.0）交付了可用的骨架与四条主链路，下面这些是**已知缺口**，按「先修诚实性、再补能力」
排序。条目名与代码注释里的引用一一对应，改代码时请直接引用这里的标题。

## P0：把「已实现」与「未实现」的边界守住

### 视频真转码的真机验收（0.1.9 已投 lanpub 并装到平板，验收项待跑）
- 现状：`VideoTranscodePipeline` 已把 MediaExtractor → 解码 → 字节缓冲归一化(NV12/I420) → 编码(AVC) →
  MediaMuxer 这条链跑通，音频直通、`KEY_ROTATION` 保留、取消与异常都删半成品；压缩页有独立设置、
  「标记值得转码」、逐文件进度与「停止」（ADR-0007）。**帧率档位、估算口径、副本保护与逐文件结果清单**
  也已接上（ADR-0008）：三档帧率只压不抬、抽帧按 PTS 分桶、估算按源片音轨的真实码率计账、同名副本
  另存编号文件、写前预检空间、硬编优先、每段自己的状态与批次清单。`VideoBudget` 与两个新套件共 38 个
  纯 JVM 用例钉住了这些口径（四个故意改坏的 control 实跑会红），但**编译与离线用例都看不见一个真的
  MP4**。ADR-0007 那条链的包（0.1.8）已经投过局域网仓库；ADR-0008 的这些细节在 0.1.9 的包里，已随 0.1.9 装到平板（2026-11-02 冷启动无崩溃）。
- 缺的是：装机跑一次 ROADMAP 原来写的验收——30 秒 1080p 在中端机上转出 720p、`CompressReport.isWin`
  为真、原片进系统回收站且确认后释放体积；顺带看三件事：转出文件在系统相册里能不能播（时间戳与
  旋转标记最容易在这里出问题）、分钟级转码期间界面是否仍响应「停止」、发热与掉电是否可接受。
- 新增待验：帧率档位压到 24 帧的片段，时长与音画同步是否还在（抽帧门重排了时间戳）；「跟源」档在
  60 fps 源片上是否真的不抽帧；第二次转码同一个文件是否拿到 `.mg(2).mp4` 而不是覆盖；空间不够时
  拒绝的理由是否说清了；这台机器挑到的硬编是否真的比软编快。
- 之后再谈：缩放换成 GL 路线（画质）、按场景自适应码率、HEVC 编码档位、音频重编（AAC）——
  最后一项能让音轨体积也降下来，但要开第二条 MediaCodec 链路。

### 照片压缩的真机验收（0.1.9 已投 lanpub 并装到平板，验收项待跑）
- 现状：`ImageCompressor` 这轮做细（ADR-0009）：按 EXIF 把副本转正（转在前、镜像在后）、
  按像素决定格式（还有透明像素的照片写 PNG，其余写 JPEG）、副本把原片的 GPS·机型·拍摄时间抄过去、
  副本同名就编号（`同名.mg.jpg` / `.mg(2).jpg`）、写前预检空间、原地覆盖那条路删掉、
  画质从数字滑杆改成四档取舍、每张照片有自己的状态与「本轮压缩结果」清单。
  三组新套件共 19 个纯 JVM 用例钉住规则（五个故意改坏的 control 实跑会红），
  但**编译与离线用例都看不见一张真的照片**。
- 缺的是：装机跑一次验收——横着拍的照片压完是正的、带透明通道的截图压完透明区域不是黑的、
  副本在相册里仍能显示原来的地点与机型、压完不比原图小的照片要被丢弃并说清原因、
  对同一个文件压两次拿到 `.mg(2).jpg` 而不是覆盖、目录塞满时当场拒绝并说清「剩多少、要多少」。
- 之后再谈：压缩结果写回 MediaStore（见上一条）、HEIC/WebP 源、带 EXIF 缩略图的副本。

### 压缩结果写回 MediaStore
- 现状：`ImageCompressor` 只处理文件系统路径，产物写成 `同名.mg.jpg`（或 `.mg(2).jpg`）新文件并触发
  `MediaScannerHost.scan()`；原图走回收站。
- 缺的是：对没有 `path` 的 MediaStore 行用 `content://` URI 写入（`openOutputStream` /
  `MediaStore.createWriteRequest`），避免相册里出现「一份原图 + 一份 .mg.jpg」的重复观感。

### 回收站的失败回退
- 现状：`DeletionPolicy.systemTrashAvailable()` 只能按 API 级别判断（R 以上认为可用）。系统回收站没有
  能力查询，真机上某些卷会拒绝。
- 缺的是：IntentSender 返回异常/取消时自动降级到 `StagedMove` 重试一次，而不是只提示不可用。

## P1：补齐用户可见的能力

### SAF 全树遍历
- 现状：`MediaStoreScanEngine` 明确只索引媒体，SAF 授权只记录不遍历（见其文件尾注释）。
- 目标：`AccessMode.SAF_TREE` 下用 `DocumentFile` 递归产出同一套 `ScanEvent`，让没拿到「所有文件访问」
  的用户也能为挑选过的目录画出真实比例图（仍然是部分索引）。

### 索引搜索接进 UI
- 现状：`FileIndexRepository.search()`（按文件名 LIKE，体积倒序）已实现，`FileNodeDao` 有对应查询，
  但没有任何界面调用它。
- 目标：Explorer 顶部一个搜索框，结果点击进入所在目录并选中该文件。

### 音频入库
- 现状：`MediaStoreReader.load(MediaKind.AUDIO)` 可用，但 `MediaRepository.importLibrary()` 只
  `loadImages() + loadVideos()`，所以音频既不在库也不在体积统计里。
- 目标：导入音频并至少进入「按目录/体积」的文件管理视图；媒体侧不参与聚类。

### 媒体列表投影与分页
- 现状：`MediaInsightDao.observeByKind()` 把整类型全部行读进内存并推给 UI（见 PERFORMANCE 瓶颈 1）。
- 目标：列表页只取需要的投影（id/名称/体积/uri）并分页；分析统计走 `COUNT` 而不是把行拉回来数。

### 实时占比图的可用面
- 现状：`files/live` 已能在扫描途中画实时占比并钻取（ADR-0004），但它**不提供删除**——字节还在增长时
  给回收确认会让「占比」和「要删的东西」不是同一个数；删除出口是 0.1.5 的真实文件资源管理器
  （`files/browser`），它读盘上当前内容，因此不受「本轮扫到哪」的影响。媒体库模式下 `LiveDirs` 只有 bucket 一层，
  上面的目录由 `LiveTreeRepository` 合成，所以那一层的占比会偏小（与 ADR-0001 一致）。
- 目标：扫描结束后在本页直接接上 ADR-0003 的确认通道（此时数字已冻结，可以给真值），
  并让 SAF 遍历（上一条）落地后本页自动获得真实的深层目录。

### 真实文件资源管理器还差的能力
- 现状：`files/browser` 已能做真实的一层浏览与新建/重命名/移动/复制/删除（0.1.5）。它还缺：跨目录的
  移动目标选择器（只能粘到当前打开的目录）、大目录的分页（超过 `DEFAULT_CHILD_LIMIT = 400` 只提示
  「已截断」）、拖拽多选与手势排序，以及写操作完成后的**原地**增量刷新（现在是整目录重读）。
- 目标：先补移动目标选择器与分页，因为这两项决定它能不能当日常文件管理器用；再考虑批量进度条
  （复制十几 GB 时现在只有一个忙碌态）。预览侧缺的是音频与文档（现在只放开图片/视频），以及图片的
  缩放/翻页——`VideoView` 也撑不起倍速和音轨，真要做得换 media3。

### 增量重扫
- 现状：每次扫描都是全量遍历 + 新快照，`KEEP_SNAPSHOTS = 3` 之后旧快照被清理。
- 目标：按目录 `lastModified` 跳过未变子树，只重读变化部分，让「昨天扫过，今天只看差异」在秒级完成。

## P2：识别能力

### 截图 OCR
- 现状：截图判定来自路径/文件名/`is_screenshot` 标记 + 平铺色直方图（`ScreenshotHeuristics`、
  `ImageQualityMetrics`），没有文字级证据。
- 目标：ML Kit 文字识别，只在已判定为截图的集合上跑，用于「含验证码/聊天记录」这类二次筛选。

### 地点聚类与照片归类（已接入，剩覆盖度）
- 现状：`PhotoCategorizer` 用九类首中即止的规则表把相册按**来源**分开（ADR-0006），`enrichProvenance()`
  只读 EXIF 头部就把 GPS/机型补进库，`GeoCluster` 用一度网格 + 并查集按 500 米成组，聚类页因此多出
  「拍摄地点」一维；归类页逐行显示坐标与机型。地名由平台 `Geocoder` 提供，读不到就退回三位小数坐标。
  Room 为此从 v1 走到 v2，`exportSchema` 打开且 schema 进版本控制。
- 还缺的：
  - 视频不参与归类与聚类——位置在容器里而不是 EXIF 头部，`ExifProbe` 读不到；要做是另一条读取路径。
  - 国内无谷歌框架的机器反查不到地名，界面只有坐标；要做离线地名要么引 SDK，要么自带库。
  - 规则表依赖目录与文件名标记，被文件管理器改名后落进 `NO_SOURCE`；要做内容级分类得先决定引入
    哪种模型，并接受每张都要解码。
  - `ClusterPlanner` 在约 78° 以北可能把同一地点拆开（经度窗口有上限），真实相册极少涉及，暂不处理。

### 画质择优规则可解释
- 现状：`ClusterPlanner` 用画质信号挑 keeper，`JunkThresholds` 集中管理阈值。
- 目标：在分组卡片上说明为什么某张被保留（分辨率/清晰度/曝光哪一项胜出）。

## P3：工程化

- `exportSchema` 已打开（v1→v2 迁移落地时），`core/data/schemas/<类名>/2.json` 进版本控制，并由
  `MigrationColumnDefaultsTest` 钉住三件会炸老用户安装的事：每个 `NOT NULL` 的 `ADD COLUMN` 都带
  `DEFAULT`、`@ColumnInfo(defaultValue)` 与 `ALTER` 里写的值一致、导出的 schema 里确实有这些列和两个
  索引。仍然缺的是**跑一遍真迁移**：`MigrationTestHelper` 没有引入，现在验证的是 SQL 与 schema 的
  一致性，不是「v1 库升上去打不打得开」。
- 纯 JVM 单测已覆盖核心算法与规则表（`SquarifiedTreemap`、`PerceptualHash`、`ClusterPlanner`、
  `ImageQualityMetrics`、`ScreenshotHeuristics`、`ByteFormat`、`PathUtils`、`MediaGuardianConfig`、
  `MediaRef` 桥接、`DeletionPolicy`），以及扫描链上两块新代码：`LiveTreeRepository`（内存树的
  可达性/占位/替换/节奏）与 `FileSystemScanEngine` 的 `LiveDirs` 时序（靠 `PathMimeType` 注入点
  才能脱离 Android 运行）；照片归类那轮加四组：`PhotoCategorizerTest` 7（九类规则表的先后次序，含「微信另存
  的照片仍带 EXIF」这类抢判）、`GeoClusterTest` 9（距离、邻格窗口、高纬度拆分）、
  `VideoBudgetTest` 11（码率与目标体积公式——估算与真转码共用它）、`MigrationColumnDefaultsTest` 5
  （读回导出的 schema JSON 比对迁移 SQL）；视频转码细节这轮再加三组：`VideoBudgetTest` 扩到 25
  （帧率档位只能压低、PTS 分桶抽帧 60→30 与 50→30、重排时间戳、估算按音轨真实码率计账、
  产物体积不超过源片）、`CopyPlanTest` 9（副本同名时的编号、空间预检的理由文案；图片与视频共用
  这一支）、`VideoEncoderChoiceTest` 4（硬编优先、吃不下时退到软编、都不声称时仍试第一个）；
  照片压缩细节这轮再加两组：`CopyPlanTest`（同上，与视频共用）与 `ImageCompressPlanTest` 6
  （长边上限与不变形、透明判定决定格式）、`ImageOrientationTest` 4（EXIF 四个转角与四个镜像方向）。
  视频那轮的四个 control 变异（副本不编号、估算漏掉音轨、抽帧改成「每 N 帧留一帧」、硬编优先去掉）
  与照片这轮的五个（副本不编号、空间预检去掉、一律 JPEG、方向不转、镜像不翻）实跑都会红，
  恢复后全绿；全仓现为 28 个套件 212 个用例（5 个因本机环境限制 skipped）。跑法见 PLAN「构建与校验」。
  仍未覆盖的部分：
  `VideoTranscodePipeline` 的缓冲循环与 `FrameWriter` 的 stride 处理（要 MediaCodec 才能跑，属于仪器
  测试）、`ExifProbe` 与 `GeocoderPlaceNameResolver`（要真文件与真框架）、
  `ConfirmationQueue` 的分批/回滚（要 `Uri.parse` 与 `IntentSenderRequest`，需要 Robolectric）、
  Room DAO 与仓储（需要 `androidx.room:room-testing` + 仪器测试或 Robolectric）、
  `DeletionPolicy` 中「父目录不可写」那一支（Windows 的 JDK 无法把目录设成只读：
  `File.setWritable(false, false)` 返回 false 且 `canWrite()` 仍为 true，所以该用例在非 Android 主机上
  会 `Assume` 跳过，真机或 Linux CI 上才会执行）。
- 同一类环境限制还有 `FileSystemScanEngineLiveTest` 的两个体积断言：roll-up 走 `/` 分隔的父链，
  而 Windows 的 `File.absolutePath` 给反斜杠、父查不到，所以它们在本机显示为 skipped 而不是通过。
- 后台扫描：扫描现在跑在 `ScanViewModel` 的 `viewModelScope`，离开页面即取消；需要前台服务
  （`dataSync`）或 WorkManager 才能撑住大卷。
- 崩溃与 ANR 上报、Release 混淆规则（`isMinifyEnabled = false` 仍是开发期设置）。
