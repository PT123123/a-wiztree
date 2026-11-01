# ADR-0004：扫描途中的占比图走内存 roll-up 流，不查 Room

- 状态：已采纳
- 范围：`core/storage/scan/ScanEngine.kt`、`core/storage/scan/FileSystemScanEngine.kt`、`core/data/repository/LiveTreeRepository.kt`、`core/data/repository/ScanRepository.kt`、`feature/filemanager/live/*`

## 背景

ADR-0002 决定了「索引落 Room」，但它顺带带来一个用户立刻能感知的空窗：**扫描期间占比图是空的**。
原因是引擎的写入顺序，而不是速度：

1. 文件行随遍历流式写入（每 `INDEX_BATCH_SIZE = 2000` 条一批）；
2. 目录行要等到**整个子树都 roll-up 完**才有最终体积，所以它们在遍历结束后才成批写入
   （`FileSystemScanEngine` 尾部那段 `records.values.sortedByDescending { depth }`）。

WizTree 之所以「点开就有图」是因为它读的是已经存在的 `$MFT`。安卓上第一次遍历要几分钟，
如果只能查 Room，用户面对的就是一个进度条加一片空白，而这恰恰是这个产品最该展示的画面。

## 决策

**在同一条遍历流上再开一路目录事件，UI 画这路，Room 继续按原样收。**

- `ScanEvent` 新增 `LiveDirs(dirs: List<FileEntry>)`：携带**自上次 tick 以来被改动过的目录**，
  体积是「截至此刻的下级合计」。引擎里用一个 `LinkedHashSet<DirRecord>` 收集脏目录，
  `rollUp()` 顺手 `dirty += record`，因此一个被几千个文件命中的热目录在每个 tick 里只占一格。
- tick 节奏由 `ScanRequest.liveDirsEveryFiles` 决定，全盘遍历按 `PROGRESS_EVERY_ENTRIES = 500`
  而不是 `INDEX_BATCH_SIZE`：占比图的新鲜度是产品价值，Room 的批量大小是写入成本，两者不该绑死。
  媒体库模式沿用 `MediaStoreScanEngine` 自己的批量节奏（bucket 数量本就几十个，不构成长空窗）。
- `LiveTreeRepository`（`@Singleton`）把 tick 合并成一棵内存树，按 **path** 而不是 id 定身份：
  只有 path 在两种引擎下都唯一，而 UI 本来就是按 path 钻取的。缺失的祖先补 `0` 字节占位，
  高于扫描根的路径一律丢弃——否则一次媒体库扫描就能把 `/storage/emulated` 变成第二个顶层。
- `ScanRepository` 仍然只负责 Room 侧；它把 `LiveDirs` 喂给 `LiveTreeRepository`，
  所以**并排跑的是同一次遍历**，不是第二次扫描，也不存在两个页面各扫一遍的竞争。
- 页面 `feature/filemanager/live/LiveScanScreen.kt` 复用 `TreemapView` 与 `SquarifiedTreemap`：
  轻点色块 = 就地钻取（`folderPath` 一变，下一个 tick 就是这个目录的新内容），
  面包屑任一段可点，顶部保留实时计数与「停止」。
- 删除**不在这一页**：字节还在增长时给回收确认会让「占比」和「即将删掉的东西」不是同一个数。
  扫描结束后页顶出现「在完整索引中打开」，跳到 Explorer 走 ADR-0003 的通道。

## 后果

- 正面：第一次扫描就能看见图形逐块长出来；钻取即时响应，不需要等遍历结束；Room 的写入语义、
  快照模型、回收站约束一条都没动。
- 负面：多占一份内存。上限是**目录数**而不是文件数（受 `MAX_SCAN_DEPTH = 24` 约束），
  且每条只存 path/name/bytes，量级分析见 PERFORMANCE「实时占比图」。
- 负面：这一页的体积是「已扫到的部分」，同一目录在扫描中会**只增不减**但**偏小**，
  所以 UI 必须挂着「实时扫描中」，并且不给删除入口。媒体库模式下 `LiveDirs` 只有 bucket 一层，
  它的上层由 `LiveTreeRepository` 合成，占比天然偏小（ADR-0001 的既有结论）。
- 取舍：`LiveTreeRepository` 只在进程内存活。扫描完成、用户想看可删除的视图时走 Explorer，
  因此没有「恢复上次实时视图」这条路径，也不需要。
- 后续：若 ROADMAP P3「后台扫描」落地，`LiveTreeRepository` 就是这个前台服务唯一的对外视图来源，
  现在的设计已经按「写入方在 `ScanScope`、读取方在 Main」准备（全部 `@Synchronized`）。
