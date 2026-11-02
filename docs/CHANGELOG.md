# Changelog

遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)；版本号用 `MAJOR.MINOR.PATCH`。

## [0.1.9] - 2026-11-02

视频转码这一轮做细：给用户第三个旋钮（帧率），让界面上的估算与真正写出来的文件对得上，
并且不再覆盖用户自己的文件。决策记成 **ADR-0008**。

照片这一半同时做细：压出来的照片是正的、透明的还在、还带着自己的地点与机型。
决策记成 **ADR-0009**。

包已投进局域网仓库（`versionCode` 9）并原地升到平板——2026-11-02 冷启动不崩、启动后进程常驻，
但这只是「装上了」；下面的验收项都要在界面上真压一张、真转一段才算过。

### Added
- **照片压缩的档位与逐文件交代**：画质从数字滑杆改成四档取舍（更清晰 / 标准 / 更省空间 / 最小），
  每张照片显示自己的目标（长边与质量）与自己的状态（排队中 / 重编码中 / 已完成 / 已跳过 / 失败），
  批次结束后多一张「本轮压缩结果」清单，逐条写省了多少、产物多大、什么格式、哪个被跳过、为什么。
  被中断的照片标成「已跳过：已停止，这张照片没有压完」，不会永远挂在「重编码中」。
- **副本把原片说过的话也带上**（GPS、机型、拍摄时间）：编码器不写 EXIF，不抄的话副本就丢了这些——
  恰好是本应用的地点聚类与归类页要读的东西（`ExifProbe`）。
- **帧率档位**（跟源 / 30 帧 / 24 帧）：档位**只能压低不能抬高**——把 24 fps 提到 30 fps 意味着复制
  源片没有的帧。档位从 `VideoCompressSettings.maxFps` 一路通到编码器的 `KEY_FRAME_RATE`。
- **抽帧门**（`VideoFrameGate`）：按 PTS 分桶选帧而不是「每 N 帧留一帧」——后者在 50→30 时步长算成 1，
  等于没抽，且依赖解码器的出帧顺序。同一格只留一帧，留下的帧重排到目标栅格，所以 60→30 出来是均匀的
  30 帧而不是忽快忽慢；音轨保持自己的时间戳，音画仍对齐。
- **副本不覆盖**：旁边已经有 `同名.mg.mp4` 时，新副本另存为 `同名.mg(2).mp4`、`同名.mg(3).mp4`——
  上一个副本可能是用户正在对比的文件。
- **写前空间预检**：最坏情况是源片大小（不比原片小的副本会被删），装不下就当场拒绝并说清
  「剩多少 MB、要多少 MB」；空间读不到（部分卷返回 0）时不拒绝，因为那是「不知道」而不是「装不下」。
- **硬编优先**（`VideoEncoderChoice`）：先问编码器吃不吃得下这个尺寸与码率，再在吃得下的里挑硬件；
  一个都不声称能吃下时仍用第一个去试——厂商普遍低报自己的能力，直接拒绝会让本机能转的片子转不了。
- **逐文件状态与批次清单**：每个片段有自己的「排队中 / 转码中 N% / 已完成 / 已跳过 / 失败」，
  完成的显示省了多少与产物参数；批次结束后多一张「本轮转码结果」清单，逐条写省了多少、哪个被跳过、
  为什么。被中断的片段标成「已跳过：已停止，这个片段没有转完」，不会永远挂在「转码中」。
- 纯 JVM 用例新增 37 个（视频侧：`VideoBudgetTest` 11→25、`CopyPlanTest` 9、`VideoEncoderChoiceTest` 4；
  照片侧：`ImageCompressPlanTest` 6、`ImageOrientationTest` 4）；压缩这一块合计 48 个用例，
  其中 9 个是两边共用的 `CopyPlanTest`。九处门各做过一次故意变异验证（照片：副本不编号、空间预检去掉、
  一律 JPEG、方向不转、镜像不翻；视频：副本不编号、估算漏掉音轨、抽帧改成「每 N 帧留一帧」、
  硬编优先去掉），都会变红而不是静默通过；全仓现为 28 个套件 212 个用例（5 个因本机环境限制 skipped）。

### Changed
- **照片按 EXIF 转正**（`ImageOrientation` + `Matrix`）：横着拍的照片压完是正的。转在前、镜像在后，
  因为 EXIF 的 5 是「转 90° 再水平翻转」，反过来做出来的是另一张照片。
- **照片按像素决定格式**（`ImageCompressPlan.outputFormat`）：还有透明像素的照片写成 PNG（否则透明区域
  变黑），其余一律 JPEG——PNG 无损，把照片重编码成 PNG 只会更大，那样的副本每次都被判「没变小」而删掉。
- **照片不再原地覆盖**（删掉 `replaceOriginal`）：写到一半崩了，原图就是半张。原片仍旧只进回收站
  （ADR-0003）。
- **照片不给字节估算**：JPEG 的体积随画面内容在同质量下能差出三倍，编一个数字出来就是撒谎。
  照片这一侧只承诺目标尺寸与质量，实际省了多少在压完之后的清单里逐张写清。
- **估算与实际的口径对齐**（`VideoBudget.plan`）：码率上限取**视频轨自己的码率**而不是容器总码率
  （容器总码率含声音，用它当上限等于允许把声音的预算花在画面上）；帧率取轨道声明值，读不到才用
  `ASSUMED_FPS`；音频按**源片音轨的真实码率**计入体积——音轨是直通的，估算出 64 kbps 而实际搬了
  320 kbps 就是骗人；估算体积不超过源片体积（不比原片小的副本会被删）。
- 压缩页视频行多一行「预计 1280×720 · 1200 kbps · 30 帧 · 45 MB」，转码时这一行换成该片段自己的状态；
  图片行同样多一行自己的目标与状态。
- `app` 版本落到 `0.1.9`（`versionCode = 9`）。

### Known issues
- 帧率档位、编码器挑选与空间预检都还没有真机验收（PLAN 第 18 条）。
- 照片的方向、透明判定与 EXIF 抄写也没有真机验收（PLAN 第 19 条）。
- 音频仍然直通，音轨体积不降；抽帧只保证输出帧率对，运动流畅度不如源片。
- PNG 副本是 PNG，画质档位对它不生效（PNG 无损）；透明 PNG 的副本常常不比原图小，这时副本被删并说明原因。
- EXIF 只抄了本应用自己会读的十来个标签，缩略图、版权、用户注释等仍然丢失。

## [0.1.8] - 2026-11-01

两条能力：照片按来源归类（含 GPS 与地点分组），视频真转码接进压缩页。包已投进局域网仓库，
可从平板自装升级（`versionCode` 7→8 会第一次跑真迁移），但**两处真机验收仍欠着**（清单见 PLAN 16/17 条）。

### Added
- **照片归类页**（`feature/media/category/`，路由 `media/category`，首页新增入口卡片）：九类
  「动图 / 长截图 / 截图 / 社交另存 / 下载 / 文档扫描 / 修图导出 / 相机拍摄 / 来源不明」，
  规则表在 `PhotoCategorizer` 里首中即止，每张卡片显示的是**判定理由**而不是规则编号——用户能对着文件
  路径复核。判定只读已有事实（目录、文件名、`is_screenshot`、长宽比、EXIF 头部），所以整库分类不解码
  一个像素。为什么 EXIF 排在目录之后、为什么只做到这个粒度，记成 **ADR-0006**。
- **EXIF 补采**（`enrichProvenance()` + `provenanceAtMillis` 列）：GPS、机型、拍摄时间靠读头部补齐，
  与像素解码分成两步，所以归类页不必等一次分钟级的分析。没有 `path` 的行改走 `content://`，
  这是无全盘权限时唯一的通道（ADR-0001）。首页卡片徽标随待补采张数翻转。
- **地点聚类**（`GeoCluster` + `ClusterPlanner.byLocation()`）：500 米半径、一度网格加邻格索引、
  并查集单链接、至少 3 张成组；聚类页由此多出第四个维度「拍摄地点」。地名交给平台 `Geocoder`，
  `isPresent()` 为假就整条降级成三位小数坐标（约 100 米），没装谷歌框架的机器仍然看得到组。
- **视频真转码**（`VideoTranscodePipeline`）：MediaExtractor → 解码 → 字节缓冲按 stride/pixelStride
  归一化 NV12/I420 并缩放 → 编码 H.264 → MediaMuxer 写 `同名.mg.mp4`，音频直通不重编、`KEY_ROTATION`
  原样带走。产物不比原片小就把副本删掉并说明原因，原片永远只进回收站（ADR-0003 §4 现在覆盖视频）；
  取消与异常都在 `finally` 里删半成品。不引 EGL、不引 media3 的理由与代价记成 **ADR-0007**。
- 压缩页视频侧的完整入口：独立设置（长边档 + 画质取向 + 保留原片）、「估算 / 标记值得转码 / 转码视频」
  三个动作、逐文件的真实进度条、底栏「停止」。视频行可点选，无 `path` 的行直接标出转不了。
- 纯 JVM 用例 36 个：`PhotoCategorizerTest` 7、`GeoClusterTest` 9、`ClusterPlannerTest` 新增地点断言 4、
  `MigrationColumnDefaultsTest` 5、`VideoBudgetTest` 11。三处门各做过一次故意变异验证（把经度窗口写死
  成 1、把 `ALTER` 的 `DEFAULT` 改掉、去掉码率的源片上限），都会变红而不是静默通过。
  四模块合计 175 个用例、5 个因本机环境限制 skipped。

### Changed
- Room 从 v1 走到 v2：`media_insight` 加 5 列（分类、理由、机型厂商、型号、补采时间）与 2 个索引，
  `exportSchema` 打开、schema JSON 进版本控制。这是第一次真迁移，因此 `@ColumnInfo(defaultValue)` 与
  `ALTER` 里的 `DEFAULT` 必须一致——不一致时 Room 拒绝打开库，而受害者是升级上来的老用户，
  由 `MigrationColumnDefaultsTest` 直接读回导出的 schema 比对，不靠手抄期望值。
- 码率与目标体积的公式收进 `core:common` 的 `VideoBudget`，估算与转码读同一支：此前压缩页显示的
  「预计可省」描述的是一个管线根本不会产出的文件。
- `MediaProgress` 增加 `fraction`：一个 4K 片段要跑几分钟，只有批次计数的界面看起来就是卡死。
- `CompressViewModel` 改设置会让旧估算失效（数字是照着旧目标量的，留着会误导选择）；图片与视频的选中
  集合分开存，因为 MediaStore 的图片 id 和视频 id 是两条独立序列，混用会串。
- 首页压缩卡片的徽标从「视频转码尚未接入」改成「N 个视频可转码」；压缩页里那句「真转码尚未实现」删除。
- 长时任务可由用户中断：`CompressViewModel.cancelWork()` 取消协程，转码循环在 `ensureActive()` 处退出。
- `app` 版本落到 `0.1.8`（`versionCode = 8`）。

### Known issues
- 真机转码验收未跑（PLAN 第 17 条），系统相册能否直接播放转出的 MP4 还没实拍确认过。
- 缩放用最近邻，复杂画面会软；提画质是换 `FrameWriter` 那一环，不需要换整条管线。
- 只处理有文件系统路径的视频；音频不参与归类；反查地名在无谷歌框架的机器上只剩坐标。

## [0.1.7] - 2026-09-27

真机装好后用户报的三处界面缺陷，一次修完。

### Fixed
- **暗背景上的黑色文字**（文件管理列表、占用分析进入目录后的下半屏）。根因不在那几十处 `Text`：
  每页的 `Scaffold` 都是 `containerColor = Color.Transparent`（为了让渐变背景透出来），而透明容器
  推不出 `onSurface`，于是任何没显式着色的 `Text` 回落到 Compose 自己的默认前景色——黑色。
  修在唯一该修的地方：`GradientBackground` 现在 `CompositionLocalProvider(LocalContentColor provides
  Palette.OnSurface)`，全应用一次性生效，不去逐行补 `color =`。
- **占用分析进入目录后文件列表被挤成一小条**：上方汇总行/类型筛选/排序/色块图原本是固定的，
  只有底下剩下的空间留给列表。现在整页是一个 `LazyColumn`，头部那些块作为第一个 item 随列表一起
  滚走（`ExplorerScreen` 外层那个不滚动的 `Column` 删掉），往下滑就能把屏幕全部让给文件列表。
- **视频预览没有可拖的进度条**：`MediaController` 是平台控件，会按计时自动隐藏，用户找不到它。
  换成自绘常显控制条：`Slider` 绑定 `VideoView.currentPosition` / `duration`，拖动结束才 `seekTo`，
  外加播放/暂停按钮与两侧时间码。播放中每 200ms 轮播一次位置，手指按住期间停止轮播，
  否则进度点会被解码器的读数从指下拉走。`VideoView` 仍是平台解码面，不引 media3。
- 预览对话框的手势随之后退一步：原先整个全屏区域轻点即关闭，这对图片合理，对视频会和
  「点画面播放/暂停」抢同一个手势——现在图片仍是点哪都关，视频的画面区不再承担关闭，
  关闭走右上角的 ✕ 或系统返回。

### Changed
- `app` 版本落到 `0.1.7`（`versionCode = 7`）。

## [0.1.6] - 2026-09-27

### Added
- **文件资源管理器升为独立的第三个 tab**：底部现在是「媒体管家 / 占用分析 / 文件管理」。前一版它挂在
  文件管理页的卡片里，要先点开一个页面才够得着；而它和占用分析读的不是同一份真相（一个读盘、一个读
  上次扫描的索引，ADR-0005），所以两者是并列关系而不是父子。为此 `FileManagerRoutes` 导出
  `BROWSER_PATTERN`——tab 要点亮必须比较**注册时的路由模板**，而不是导航用的 URI。
- **应用内预览图片与视频**（`browser/FilePreview.kt`）：全屏幕对话框，`file://` 直读，和列表缩略图走
  同一条通道，因此不需要 FileProvider 授权。图片用 Coil 的 `SubcomposeAsyncImage`（加载中给进度、
  解码失败明说）；视频用平台自带的 `VideoView` + `MediaController`，不为此引 media3。
  `previewKindOf` 只放行 IMAGE / VIDEO——其余类型连入口都不给，而不是点开一个黑屏。
- 入口两处：文件管理的每行图片/视频尾部一个播放按钮（点行仍是选中，重命名/剪切/删除都在详情里，
  所以预览必须有自己的命中区）；索引 Explorer 的详情面板加「预览这个文件」——用户报的那个
  「最大的文件是个 MP4 却看不了」正是从这里发起的。

### Changed
- 扫描页的「文件资源管理器」卡片删掉：tab 已经承担这个入口，页内再放一份只是把同一个动作说两遍。
- `AppTab` 从两个字段变成 `label / startRoute / destinationPattern / icon`，图标各自绑定到 tab 上，
  不再靠 `if (tab == MEDIA)` 分支。
- `app` 版本落到 `0.1.6`（`versionCode = 6`）。

## [0.1.5] - 2026-09-27

### Added
- **真实文件资源管理器**（`feature/filemanager/browser/`，路由 `files/browser?path=`）：像桌面文件管理器
  那样直接读写磁盘当前内容——浏览任意可访问目录、可点击面包屑地址栏、新建文件夹、重命名、剪切/复制
  后粘贴到当前目录、多选删除（仍走 ADR-0003 通道）、单个条目的详情面板。它与既有的索引浏览器是两件
  不同的东西：索引页回答「上次扫描记录到什么」，本页回答「现在盘上有什么」。
  这条边界单独记成 **ADR-0005**（真实浏览与索引浏览是两个页面）。
- `FileBrowserRepository`（`core:storage`）：一层真实列目录。`ListingAccess` 把 *读不到* 拆成
  MISSING / NOT_A_DIRECTORY / DENIED 三种说法（`File.list()` 返回 null 就是没权限，不能当成空目录）；
  目录行 `sizeBytes` 恒为 0——不走完子树就不知道大小，编一个数字会在占比图里长出假格子；保留路径在
  这里就被过滤掉。`usage()` 按需递归求和，带条目预算，走完不了就 `complete = false` 而不是报错误总数。
- `FileOperationRepository`（`core:storage`）：写侧的 `createFolder/rename/move/copy`。刻意**没有** delete。
  名称先校验（空、`.`、`..`、含分隔符一律拒绝，绝不用它拼路径）；同名不覆盖，改成 `x (2).ext`
  （`CollisionPolicy.Fail` 供不愿猜的调用方）；跨卷 `renameTo` 失败才回落 copy+delete，且回落时若原件
  删不掉就保留两份并如实报告 `Duplicated`——回滚副本会把它变成真的数据丢失；移动目录禁止移进自身或
  其子树（否则会删掉正在遍历的树）；应用自身数据目录与保留路径拒绝。
- `MediaRescan`（`core:storage`）：把 `MediaScannerConnection.scanFile` 抽成注入点，纯 JVM 测试可驱动，
  写完文件后调用，免得相册与系统文件管理器继续显示已消失的行。
- 三处入口 + 双向跳转：扫描页新增「文件资源管理器」卡片（按卷直达 + 选择位置）；实时页顶栏新增真实
  目录图标（原「在已索引视图中打开」降为第二个图标），占比图卡片给「真实目录打开 / 索引视图」两个按钮，
  详情卡跳转改成真实目录；索引 Explorer 顶栏加「在文件管理器中打开当前目录」。实时页那句
  「扫描结束、这里没字节」的提示从此有了可直接兑现的落点。
- 新纯 JVM 用例 30 个：`FileBrowserRepositoryTest` 10（三种读取失败各有说法、目录置顶且 0 字节、
  截断标志、递归用量与 partial、`entryAt`）、`FileOperationRepositoryTest` 14（名称校验、同名不改写、
  移入自身/子树拒绝、冲突编号、Fail 策略两侧都不动、复制保留原件、批量遇拒继续、受保护目录拒绝）、
  `BrowserUiStateTest` 6（目录在任何排序下都在顶部、大小写无关名称序、类型/搜索筛选、目录不计入总量、
  不可写位置禁写、选中字节合计）。两条权限用例在非 Android 主机上 `Assume` 跳过（报告里是 skipped）。

### Changed
- 实时页的跳转不再依赖「有已完成索引」：真实目录入口永远可点，索引入口才是需要快照的那一个。
- `app` 版本落到 `0.1.5`（`versionCode = 5`）。

## [0.1.4] - 2026-09-27

### Added
- **实时占比图空态会说清楚「为什么是空的」**：`TreemapView` 新增 `emptyMessage` 参数，由调用方
  供给文案。实时页 `liveTreemapEmptyMessage` 区分四种情形——扫描还在走（「扫描还没走到这里，
  正在等待字节落地」）、从未扫描、**部分视图（MediaStore）扫完也不误称「目录为空」**（只说
  「没被覆盖到」，真机反馈的非空目录被称空即此修复动因）、全盘遍历走完且无字节；占位目录
  全部为 0 字节时按「还在加载」呈现，与 `SquarifiedTreemap` 只画 `>0` 字节的规则对齐。「本级
  明细」区复用同一文案。Explorer 侧区分「目录为空」与「筛选后为空」。
- **实时页跳文件管理器（删除只存在于那里）**：顶栏常驻图标 + 占比图卡片右上「资源管理器打开」
  按钮 + 详情卡跳转按钮，三处都带着当前钻取路径跳 Explorer。本轮扫描已索引时用其 `snapshotId`；扫描进行中则回退到**包含该路径的最近一次已完成扫描**
  （`FileIndexRepository.latestFinishedRunForPath` + `ScanRunDao.finishedNewestFirst`，Kotlin 侧做
  根前缀匹配，避免 `%`/`_` 进 LIKE、也避免 `/sdcard` 误配 `/sdcard2`），回退快照沿用其记录时的
  `AccessMode`。无可跳转索引时给 Snackbar 说明原因。详情卡（钉住文件）也加了同款跳转按钮。
- 「扫描并展开」重新开始会重置钻取位置，避免旧运行的深层路径让新扫根目录看起来像空的。
- 新纯 JVM 用例 9 个（`:feature:filemanager` 6 + `:core:data` 3）：空态四分支（含部分视图不得
  称空）、快照优先级回退、祖先匹配与前缀误配拒绝。

### Changed
- `app` 版本落到 `0.1.4`（`versionCode = 4`）。

## [0.1.3] - 2026-09-27

### Added
- **实时占比图页**（`feature/filemanager/live/`，路由 `files/live`）：扫描进行到一半就能看到占比图，
  色块随遍历逐块长出；轻点目录就地钻取、面包屑任一段可回跳、轻点文件钉住其字节与路径；
  顶部是实时计数（已扫字节/文件/目录 + 当前路径）与「停止」。本页不提供删除，扫描完成后
  顶栏出现「在完整索引中打开」，跳到 Explorer 走 ADR-0003 的确认通道。
- `ScanEvent.LiveDirs`：引擎在遍历途中按 `ScanRequest.liveDirsEveryFiles`（全盘模式取
  `PROGRESS_EVERY_ENTRIES = 500`）发出「自上次以来变过的目录」及其此刻下级合计。
  这是 ADR-0002 那个「目录行要等子树扫完才入库」顺序的直接对冲，见新增 **ADR-0004**。
- `LiveTreeRepository`（`@Singleton`，`core:data`）：把这路事件合并成按 path 定身份的内存树，
  缺的祖先补 `0` 字节占位、高于扫描根的路径丢弃；`ScanRepository` 在同一个 job 里喂它，
  所以实时视图与 Room 索引来自**同一次遍历**，不存在两处各扫一遍。
- 入口：扫描页每个卷加「实时占比」按钮（启动扫描并跳过去），扫描进行中也加「看实时占比图」。
- `PathMimeType`（`core:storage`）：扩展名→MIME 的注入点，把 `MimeTypeMap` 挡在引擎外，
  于是遍历引擎第一次可以在纯 JVM 里被驱动。
- 新纯 JVM 用例 16 个（`:core:data` 11 + `:core:storage` 5）：`LiveTreeRepository` 的可达性/占位/
  重跑替换/节奏，以及 `FileSystemScanEngine` 的 `LiveDirs` 时序（必须先于 `Completed`）、
  尾批冲刷与父子链。总数 97 用例 / 14 套件。

### Changed
- `app` 版本落到 `0.1.3`（`versionCode = 3`），与 CHANGELOG 对齐（此前 gradle 里仍写着 `0.1.1`）。

### Known limitations
- 两个体积相关用例（`last tick reports the full roll-up`、`a slow cadence still flushes...`）在
  Windows 主机上 `Assume` 跳过并计入 skipped：引擎靠 `/` 分隔的路径父链做 roll-up，
  Windows 的 `File.absolutePath` 给反斜杠，父查不到 ⇒ 合计停在 0。这是环境限制，Linux/真机上执行。
- 实时页的字节是「已扫到的部分」，扫描途中必然偏小，因此页面上一直挂着「实时扫描中」徽标。
- 真机验收（PLAN 第 9 条）尚未执行：本次只验证了 `:app:assembleDebug` 与上述 JVM 用例。

## [0.1.2] - 2026-09-26

### Added
- 浏览页详情面板：轻点文件从底部弹出，展示精确字节数、占父目录百分比、`扩展名 · 类型`、完整
  修改时间、来源（媒体库/文件索引）、完整路径（一键复制）与回收提示徽标，删除入口直接可用。
- 浏览页类型筛选与排序：按存在的类型（图片/视频/音频/压缩包/应用/文档/代码）生成 FilterChip
  （目录不参与筛选，恒可见）；大小/名称/时间三档排序，大小可切换升降序。
- 列表行信息密度：每行第二行显示类型徽标、相对修改时间（`MM-dd HH:mm`，跨年退化为日期）、
  占父目录百分比，媒体库行加「媒体库」徽标；文件图标按类型着色；长按多选加勾选标记。
- 汇总与图例：目录总量下方显示「N 个文件夹 · M 个文件」与媒体占比；treemap 下方加
  「色块=字节 多→少」色阶图例；筛选生效时明确标注「总计仍按全目录计」。
- `core:common` 新工具：`FileKind`（mimeType 优先、扩展名兜底的类型分类）与 `TimeFormat`
  （完整/紧凑两档时间），配套 9 个 JVM 用例。

### Fixed
- `ExplorerUiState.folderBytes` 此前按可见列表求和；加入筛选后占比会随筛掉的行失真，
  现改为始终按全量子节点（`allChildren`）计算，`children` 仅是排序/筛选后的视图。
- `TimeFormat` 对未来时间戳（文件系统时钟偏差）误用长格式；紧凑判定改为「距今不超过一年」。

## [0.1.1] - 2026-09-26

### Added
- 首批单元测试：10 个纯 JVM 套件、72 个用例（`./gradlew :core:common:testDebugUnitTest
  :core:storage:testDebugUnitTest`）。覆盖 treemap 面积守恒与长宽比、dHash/aHash 与并查集单链接、
  聚类 keeper 择优与分组 id 稳定、画质指标与废片判定、截图启发式计分、字节/时长格式化、
  路径工具与保留路径判定、`MediaRef`→回收站条目桥接、`DeletionPolicy` 规则表（「父目录不可写」一支在
  Windows 上构造不出只读目录，用 `Assume` 跳过，见 ROADMAP P3）。

### Fixed
- 废片判定的一个真实逻辑缺陷：`JunkThresholds.screenshotMaxUniqueBuckets` 原为 40，而
  `uniqueLumaBuckets` 的上限是 32，于是每张图都被当作「平铺 UI 截图」，`BLURRY` 与
  `UNDER_OR_OVER_EXPOSED` 永远不可能出现。阈值改为 12，并在模型里写明这个上限约束；
  `ImageQualityMetricsTest` 里留了一条反证用例，防止再被调回去。
- 删除 `PathUtils.commonRoot`：无人调用，且当两条路径分属不同顶级目录时会停在第一个目录而非 `/`。
- `core:common` 去掉三个未使用的依赖（coroutines-android、core-ktx、exifinterface），该模块的
  main 源码不 import 任何 Android/androidx 符号，这正是它能跑纯 JVM 单测的前提。
- 「系统保留路径」改为整段匹配（`MediaGuardianConfig.isReservedPath`，取代裸子串 `SKIP_PATH_FRAGMENTS`
  判断，常量随之内收）。旧写法会把 `/storage/emulated/0/Download/process/…` 当成 `/proc`：扫描时不入库，
  回收站则以「系统保留路径」拒绝删除。

## [0.1.0] - 2026-09-26

首个可编译可安装的版本（`./gradlew :app:assembleDebug` 通过）。Kotlin 2.0.21 + Jetpack Compose，
7 模块多模块工程，无遗留代码。

### Added

**文件管理（类 WizTree）**
- 全盘扫描：`FileSystemScanEngine` 非递归遍历 + 目录体积就地 roll-up，流式写入 Room
  （`ADR-0002`）；无「所有文件访问」权限时降级为 `MediaStoreScanEngine` 的部分索引，并在 UI 上
  明确标注「部分索引」（`ADR-0001`）。
- 可视化：`SquarifiedTreemap`（Bruls 算法，纯 JVM）+ `TreemapView`（Canvas 绘制、按字节排名上色、
  轻点进入/长按多选、标签按测量结果决定是否绘制）。
- 扫描页：卷列表、包含 `Android/data` 开关、实时进度与停止、上次扫描入口、最大 25 个文件列表。
- 回收站：三策略（`SYSTEM_TRASH` / `APP_LOCAL_MOVE` / `DIRECT_DELETE`）、30 天保留、还原、彻底删除、
  清空；所有系统级操作走 `ConfirmationQueue` 的分批 URI 确认，拒绝即回滚未确认行（`ADR-0003`）。

**媒体处理**
- 媒体库：`MediaRepository.importLibrary()` 先只读元数据，`analyzeImages()` 再增量解码
  （只处理 `dHash == null` 的行），两者分开以便首屏即时可用。
- 图片聚类：dHash 近似重复（`ClusterPlanner.nearDuplicates`）、连拍时间窗、相册目录三种维度；
  keeper 由清晰度/像素择优，界面只提供「选中其余」而不是自动删。
- 截图与废片识别：Laplacian 方差、曝光截断比、低分辨率、平铺色直方图 + 路径/文件名/系统标记，
  阈值集中在 `JunkThresholds`；识别结果带原因徽标与置信度。
- 图片压缩：长边预设 + JPEG 质量滑杆 + 保留原图开关；产物写为 `同名.mg.jpg`，原图按
  `ADR-0003` 入回收站，重编码未变小的文件直接丢弃并给出原因。
- 视频：`MediaMetadataRetriever` 探测 + 720p 目标体积估算，列表显示「≈省 X」/「收益有限」。

**工程**
- `:app` 双 tab 导航壳（媒体管家 / 文件管理），deep screen 隐藏 tab 栏以免与页内删除栏挤压。
- `core:designsystem` 暗色垂直渐变主题（`#0B1020 → #0A2442`）与 7 个通用组件。
- `docs/`：ADR-0001/0002/0003、ROADMAP、PLAN、PERFORMANCE、本文件。

### Deferred（有意未做，代码会明确失败或标注）
- 视频真转码（`TranscodeUnavailable`）、压缩结果写回 MediaStore、SAF 全树遍历、音频入库、
  索引搜索 UI、地点聚类、截图 OCR、后台/增量扫描、`ConfirmationQueue` 与 Room 层单测、
  `exportSchema`。详见 `docs/ROADMAP.md`。

### Known issues
- 媒体列表查询无分页：整表类型会被读进内存（`PERFORMANCE.md` 瓶颈 1）。
- 系统回收站能力无法预先查询，个别卷会在启动 IntentSender 后才失败（`ROADMAP` P0 第 3 项）。
- 扫描随页面销毁而取消。
