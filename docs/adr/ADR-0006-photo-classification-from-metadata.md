# ADR-0006：照片归类只读元数据，定位靠 EXIF 补采，地点按半径成组

- 状态：已采纳
- 范围：`core/common/classify/PhotoCategory.kt`、`core/common/geo/GeoCluster.kt`、
  `core/common/cluster/ClusterPlanner.kt`、`core/storage/media/ExifProbe.kt`、
  `core/storage/media/PlaceNameResolver.kt`、`core/data/repository/MediaRepository.kt`、
  `core/data/db/*`、`feature/media/category/*`

## 背景

用户要的是「把我的照片分分类」，并点名要包含 GPS。但一个两万张的相册里，「内容分类」这条路要么引
ML Kit 图像标签（模型体积、离线可用性、每张都要解码），要么把用户等在一个看不到尽头的进度条上。
而这个 App 里已经躺着两样更便宜、也更可靠的东西：

- 文件是怎么到这台机器上的——目录（`DCIM/Camera`、`Download`、`Tencent/MicroMsg`）、AOSP 截图命名、
  `MediaStore` 自己的 `is_screenshot` 标记、修图软件留下的文件名后缀；
- 头部元数据——EXIF 里的机型、曝光、GPS。读它不需要解码像素。

同时，聚类页此前只有「相似照片 / 连拍 / 相册目录」三种维度，`ClusterBasis.LOCATION` 是个空枚举，
`MediaInsightEntity` 里连经纬度列都没有。

## 决策

**归类回答的是「这张从哪来」，不是「这张拍的是什么」；因此判定只允许读已有的便宜事实。**

1. `PhotoCategorizer.decide(PhotoEvidence)` 是一张**首中即止**的规则表，顺序本身是决策：
   格式事实（GIF）→ 系统/路径截图痕迹 → 投递这份文件的目录（社交另存 / 下载）→ 名字里的扫描与修图
   标记 → 最后才看 EXIF 机型。理由：一张从微信另存出来的照片仍然带着相机的 EXIF，而用户问的是它现在
   在哪台软件的目录里；把 EXIF 排在前面会把绝大多数聊天图片错分成「相机拍摄」。
   九类各自带一句 `reason`，UI 显示的是这句话，不是规则编号——判定必须能被用户复核。
2. **长截图靠长宽比，不靠像素内容**：`LONG_SCREENSHOT_MIN_RATIO = 2.6`，任何屏幕面板都撑不出这个比例。
3. **补采与解码分开两次跑。** `MediaRepository.enrichProvenance()` 只读头部（`ExifProbe` 走
   `File(path)`，没有 `path` 的行退到 `content://` URI——这是 ADR-0001 下无全盘权限时唯一的通道），
   因此 GPS、机型、拍摄信息可以在用户还没等过 `analyzeImages()` 的分钟级解码之前就把归类页填满。
   `provenanceAtMillis` 落库，用来区分「没 GPS」与「还没读过」，也用来让重复点击不重复干活。
4. **重新导入不许抹掉已经付过代价的证据。** `importLibrary()` 按 mediaId 把派生列（hash、画质信号、
   分类、定位）从上一行带过来；此前整行覆盖的表现是「分析完了，刷新一次又回到未分析」。
5. **地点分组用「一度网格 + 并查集 + 500 米单链接」，不用 DBSCAN。**
   `GeoCluster` 只在同格与邻格内比距离，两万张不会变成两万²次检查；`DEFAULT_RADIUS_METERS = 500`
   是「一个街区加它的停车场」，用户读起来就是「同一个地方」；`MIN_MEMBERS = 3` 让两个人各自路过一次
   的坐标不成组。经度窗口按 `ceil(1 / cos φ)` 张开（上限 8 格）：纬度越高，一格经度的实际距离越短，
   所以窗口必须变宽才不漏合并——**代价写在注释里：约 78° 以北可能拆开一组，但绝不会把两个相距超过
   半径的点并到一起。**
6. **地名是可选增强，不是前提。** `PlaceNameResolver` 封装平台 `Geocoder`（`isPresent()` 为假就整条
   降级），标签回落到 `ClusterPlanner.formatCoordinate()` 的三位小数坐标（约 100 米）。没装谷歌框架的
   国内机器仍然能看到「31.230N 121.470E · 3 张同地点照片」，而不是一个空标题。

## 后果

- 正面：整库归类是一次 header 读，秒级；地点维度不需要任何新依赖或模型下载；判定理由显示在界面上，
  用户能一眼看出规则表错在哪。
- 负面：规则表靠目录与文件名标记，改名或换文件管理器会退化成 `NO_SOURCE`——所以 `NO_SOURCE` 是一等
  分类而不是错误，UI 给它自己的 chip 和一句「既没有 EXIF 拍摄信息，也没有可辨认的来源目录」。
- 负面：离线反查地名在国内多数机器上不可用，界面上必须允许只显示坐标。
- 已知边界：只补采 `MediaKind.IMAGE`。视频的位置信息在容器里而不是 EXIF 头部，`ExifProbe` 读不到，
  因此不参与归类与聚类。
- Schema 代价：Room 从 v1 走到 v2（新增 `category`/`categoryReason`/`cameraMake`/`cameraModel`/
  `provenanceAtMillis` 与两个索引）。为此 `exportSchema` 从 `false` 改成 `true`，schema JSON 进版本
  控制，并由 `MigrationColumnDefaultsTest` 钉住「`@ColumnInfo(defaultValue)` 必须和 `ALTER` 里写的
  DEFAULT 一致」——不一致时 Room 打开库直接拒绝，而这只会发生在升级的老用户身上。
