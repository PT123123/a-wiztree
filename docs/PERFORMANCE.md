# PERFORMANCE

这里记录的是**已经在代码里做出的性能取舍**，以及已知瓶颈。数字都来自
`core/common/.../MediaGuardianConfig.kt` 与各模块常量，改常量请同步改这份文件。

## 全盘扫描

| 取舍 | 位置 | 原因 |
| --- | --- | --- |
| 显式 `ArrayDeque` 前沿，不递归 | `FileSystemScanEngine` | 深树会爆栈；栈深还受 `MAX_SCAN_DEPTH = 24` 限制 |
| 目录体积边扫边 roll-up | 同上 `rollUp()` | 第二趟汇总需要把整棵树常驻内存，百万条目负担不起 |
| 每 `2000` 条 flush 一批 | `MediaGuardianConfig.INDEX_BATCH_SIZE` | 一次 Room 事务，避免逐条插入也避免整卷一次性提交 |
| 每 `500` 条发一次进度 | `PROGRESS_EVERY_ENTRIES` | UI 要跟得上，但每条目都发会把自己刷死 |
| 目录实时流也按 `500` 个文件一跳（`ScanRequest.liveDirsEveryFiles`） | `FileSystemScanEngine` | 占比图的新鲜度是产品价值，Room 的 `2000` 批量是写入成本，两者分开 |
| 脏目录用 `LinkedHashSet` 收集，每 tick 清空 | 同上 `dirtyDirs` | 被几千个文件命中的热目录在一个 tick 里只占一格，而不是几千格 |
| `lost+found`、`/proc`、`/sys`、`/storage/self` 直接跳过（整段匹配，不误伤 `process` 这类同名前缀） | `MediaGuardianConfig.isReservedPath` | 既无意义又可能死循环 |
| 不可读文件按 `0` 计，不中断 | `child.canRead()` 分支 | 中途遇到权限边界是常态而不是异常 |

## 索引查询

- `file_node` 上三个复合索引分别服务三条热查询：`(snapshotId, parentId)` 取目录子项、
  `(snapshotId, sizeBytes)` 取最大文件、`(snapshotId, path)` 唯一定位（删除后 `forgetEntry` 也用它）。
- 子项默认上限 `FileIndexRepository.DEFAULT_CHILD_LIMIT = 400`，最大文件列表默认 200 条。
  因此单个目录有几万文件时，Treemap 也只排版 400 个块。
- 只保留最近 `MediaGuardianDatabase.KEEP_SNAPSHOTS = 3` 次快照，避免索引无限增长。

## Treemap 绘制

`feature/filemanager/.../explorer/TreemapView.kt` + `core/common/.../SquarifiedTreemap.kt`：

- 布局是纯函数（给定 items + 矩形 → cells），在 `BoxWithConstraints` 拿到像素宽度后计算一次，
  不放在 draw 里，因此每帧不重复排布。
- 命中测试 `cellAt()` 线性扫 cells；cells 数量被 400 的上限钉住，所以不必建树。
- 颜色按**字节排名**（`Palette.treemapColor(rank, total)`）而不是线性比例，否则一个超大目录会把
  其余全部压成同一种颜色。
- 文字标签用 `TextMeasurer.measure` 预算一次，放不下的块直接不画字，避免每帧测量。

## 实时占比图（扫描途中）

`core/data/repository/LiveTreeRepository.kt` + `feature/filemanager/live/`，决策见 ADR-0004。

- 只装**目录**：一个 `HashMap<path, FileEntry>` 加一份 `parentPath -> childPaths`。文件不进内存树，
  它们仍然只走 Room 的批量写。所以量级跟 `file_node` 的行数无关，只跟目录数有关，
  并被 `MAX_SCAN_DEPTH = 24` 与跳过保留路径钉住。
- 每个 tick 只带「自上次以来变过的目录」，合并是 O(tick 大小)；`childrenOf()` 走子表，
  因此重绘成本是**当前这一层**的目录数，不是整卷。
- 缺祖先时补 `0` 字节占位（媒体库只报 bucket，不报它上面的目录），高于扫描根的路径直接丢，
  占位不会把图撑出第二层顶部。
- 读写并发靠 `@Synchronized`：写方在 `ScanScope`（单线程），读方在 Main，tick 节奏 `500` 文件一次，
  最坏情况下 UI 一帧里读到的是一份一致的快照。
- 已知代价：`breadcrumbOf()` 是逐级 `HashMap` 查，深度上限 `64` 处截断；`stateIn` 每 tick 会重排一次
  当前层的 `children`，所以**在超大目录（几万子目录）里边扫边看会把排序成本压到主线程**，
  这种场景先用扫描结束后的 Explorer（它有 `DEFAULT_CHILD_LIMIT = 400`）。

## 真实目录浏览（`files/browser`）

- 列目录**只读一层**（`FileBrowserRepository.list`），一次 `File.list()` 加子项 stat，不递归。整个卷的
  遍历是扫描引擎的活，浏览页跟着做就会把「点开一个目录」变成一次无上限的 walk。
- 一层默认上限 `DEFAULT_CHILD_LIMIT = 400`，超出只画前 400 项并置 `truncated = true`（UI 说「另有 N 项
  未列出」）。上限制的是重组与 stat 的成本，不是能力。
- 目录的大小是**点出来的**：详情面板打开某个目录时才跑 `usage()`，预算 `DEFAULT_USAGE_BUDGET = 60_000`
  个条目，用 `ArrayDeque` 显式栈而非递归（深目录不会撑爆调用栈）。走完预算就 `complete = false`，
  UI 标「部分统计」而不是报一个看起来精确的错数。
- 排序/筛选都在 `BrowserUiState.entries` 这个纯派生属性里做，只对**当前这一层**（≤400 项）生效，
  因此不需要缓存；目录恒在顶部，靠 `sortedByDescending { isDirectory }` 的稳定二次排序实现。
- 缩略图走 Coil 的 `file://` URI（`AsyncImage` + `Uri.fromFile`），与媒体页的 `content://` 通道并列，
  同样只在可见行组合。
- 写操作（新建/重命名/移动/复制）都在 `IoDispatcher` 上，完成后整层重读一次：一层的成本远低于维护
  增量一致性，也避免了「UI 以为还在原处」的错位。复制/移动后统一交 `MediaRescan` 通知媒体库，
  否则相册会长期挂着已不存在的行——那是下一次用户投诉的来源。

## 媒体分析

- 唯一的解码入口是 `GrayPatchDecoder`：`inSampleSize` 先把超高分辨率降到安全尺寸，再缩到
  `64x64` 亮度图（`QUALITY_PATCH_WIDTH/HEIGHT`），下游算法只看 `IntArray`。
- 感知哈希把 64x64 再降采样到 `9x8` 网格（`ANALYSIS_GRID_COLUMNS/ROWS`），dHash 需要 9 列相邻比较。
- 画质指标（Laplacian 方差、高光/暗部截断比、亮度直方图桶数）全部在这 64x64 上算，因此单图成本与
  原始分辨率基本无关。
- 分析是**增量**的：`MediaRepository.analyzeImages()` 只处理 `dHash == null` 的行，按体积从大到小。
- 每次点按的限额：首页 `LIMIT_ON_DEMAND = 800` 张，废片页 `ANALYSIS_CHUNK = 1200` 张。
- 聚类结果落 `cluster_group`（成员 ID 存 CSV），因为分组要能跨进程复用而不重算哈希。

## 照片归类与定位补采

- 归类是**纯元数据**判定：路径、文件名、`is_screenshot`、长宽比、EXIF 头部标记，整库一次判定不解码像素，
  所以它可以跑在分析之前，也不需要 `GrayPatchDecoder`。
- `enrichProvenance()` 每张只开一次头部读（`ExifInterface(path)`，无路径时 `content://` 输入流），
  成本与图片体积有关而与像素数无关；`provenanceAtMillis` 落库，重复点按不会重读已补采的行。
- 地点分组靠一度网格 + 邻格索引，比较次数从 N² 降到「同格与邻格内」；经度窗口 `ceil(1/cos φ)` 上限 8 格，
  这是内存与比较次数的天花板，高纬度放宽窗口而不是放宽半径。
- 反查地名每**组**一次（不是每张一次），且只对有成员的质心调用；`Geocoder` 不可用时整条跳过。

## 视频转码

- 单张帧的代价是「一次全帧字节拷贝」：1080p NV12 一帧约 3.1 MB，4K 约 12.4 MB。`FrameWriter` 的
  批量直通路径只在尺寸不变且两端都是 NV12 时走，其余情况逐行按 `rowStride`/`pixelStride` 取样，
  所以缩放或 I420 源会多一遍行循环。
- 缩放用最近邻，不引 EGL：省掉一整层上下文与同步，代价是复杂画面偏软。真要提画质只换 `FrameWriter`
  这一环，管线其余部分不变。
- 音频直通（第二个 `MediaExtractor` 只搬运压缩样本），因此音频侧成本近似为 0，但**音频体积不会被压低**——
  原片若是 320 kbps AAC，转出仍是 320 kbps。
- 进度按 PTS 计算、250 ms 节流；超时粒度 10 ms，取消检查在每次取缓冲之前，所以「停止」在几十毫秒内落地，
  `finally` 里关掉四个部件并删掉半成品。
- 码率 = `min(像素 × 帧率 × bpp, 源片码率)`，下限 400 kbps；缩放后长边取偶数。估算与真转码读同一个
  `VideoBudget`，所以界面上的目标体积与实际产物是同一个预算的两次表达。
- **帧率档位的省的是编码那一段，不是解码那一段**：抽帧门（`VideoFrameGate`）在解码之后、编码之前
  丢弃帧，被丢掉的帧照样解码过。所以 60→30 省下的时间约等于「编码 + 写盘」占全程的比例，解码占大头的
  片子省不到一半。门的判定本身是每帧一次整数除法（`pts × fps ÷ 1e6`），无分配。
- **估算很便宜**：`probe()` 里为读帧率与分轨码率各开一次 `MediaExtractor`（一次 `setDataSource` 加
  `getTrackFormat`），代价比一次转码低两个数量级，所以压缩页可以给每个候选片段都算一遍估算。
- **编码器挑选每次转码重扫一遍** `MediaCodecList(REGULAR_CODECS)`：通常不到十个候选，代价可忽略，
  但不缓存——「吃得下这个尺寸与码率」是随目标尺寸变的，缓存了就会拿旧结论去配新目标。
- 副本落盘前一次 `usableSpace` stat 与一次 `exists()` 判断，用来编号与预检；两者都远比转码便宜。

## 照片压缩

- 一张照片的成本是「解码一次 + 编码一次」：`BitmapFactory` 先按 `inJustDecodeBounds` 读一次头，
  再按 `inSampleSize` 解一次（采样倍数让解码后的长边落在目标的两倍以内），然后缩放到目标尺寸。
  缩放用 `Bitmap.createScaledBitmap`（双线性），比视频那一侧的最近邻贵，但照片对柔化更敏感。
- **alpha 抽查是 4×4 的步长**，不是全扫：一张 4000×3000 的照片全扫要读 1200 万个像素，
  步长 4 抽查约 75 万个（十六分之一），而「角落有一小块透明」这种形状不会漏。
- **EXIF 抄写是一次读 + 一次写**：`ExifInterface` 打开原片读标签、打开副本写标签，
  `saveAttributes()` 会重写副本的文件（只动 APP1 段，不重编码像素）。体积比较放在抄写之后，
  因为副本得按它出厂的样子比大小。
- 照片这一侧**不做估算**：JPEG 的体积随画面内容在同质量下能差出三倍，估算只能给一个假数字。
  视频能给估算是因为码率是算出来的（`VideoBudget.plan`），照片没有这一层。
- 副本落盘前同样是一次 `usableSpace` stat 与一次 `exists()` 判断（`CopyPlan`），比解码便宜得多。

## 列表与状态

- 所有长列表用 `LazyColumn` + 稳定 key（`"img-${mediaId}"`、`"junk-${mediaId}"`）。
- ViewModel 一律 `combine(...).stateIn(WhileSubscribed(5_000))`，页面离开组合后不再持有计算流。
- 缩略图统一走 `MediaThumbnail`（Coil，`content://` URI），不自己管位图缓存。

## 已知瓶颈（性能视角）

1. **媒体列表没有分页。** `MediaInsightDao.observeByKind()` 会把某类型的**全部**行读进内存并推给 UI。
   几万张照片时这会先成为内存与重组的压力，而不是磁盘问题。已进 ROADMAP。
2. **压缩页的工作集是 300 张图片 + 60 个视频**（`CompressViewModel.WORKING_SET/VIDEO_LIMIT`），
   这是刻意的上限而不是能力全部；超出的图片要先靠「凑够 1 GB」这类批量选择覆盖。
3. **`VideoBudget.ASSUMED_FPS` 只在容器不声明帧率时才用**：`METADATA_KEY_VIDEO_FRAME_RATE` 在不同厂商上
   不可靠，所以 `probe()` 改从 `MediaExtractor` 的视频轨 `KEY_FRAME_RATE` 读帧率，读不到才落回固定 30 fps。
   帧率档位（ADR-0008）接进同一个公式后，估算与真转码用的是同一个帧率；两边仍然会不一致的只剩一种
   情况——轨道也没声明帧率，而实际解码出来的帧数与 30 fps 不同。
4. **回收站拷贝是双占用**：`StagedMove` 复制后再删除，所以 `DeletionPolicy` 会先看
   `filesDir.usableSpace - 512MB` 够不够，不够就退化成 `HardDelete` 并在 UI 说清楚。
5. **`usage()` 的上限是硬预算**：一个真的塞满几十万文件的目录，详情面板给的总数会停在 60 000 个条目
   处并标「部分统计」。这是为了不让一次轻点变成几分钟的不可取消遍历；要准数目前只能靠扫描引擎。
6. **扫描没有后台执行**：离开页面即随 `viewModelScope` 取消，大卷目前只能保持前台。
7. **转码同样没有后台执行，而且是本机最重的 CPU 动作**：一批视频跑在 `CompressViewModel` 的
   `viewModelScope` 上，离开页面即取消（半成品会被删掉），所以必须保持前台。整机发热与掉电在真机上
   还没有量化过，PLAN 第 17 条的验收里包含这一项。
