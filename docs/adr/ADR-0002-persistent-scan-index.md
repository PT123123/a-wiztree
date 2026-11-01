# ADR-0002：把扫描结果持久化成可查询索引，而不是内存树

- 状态：已采纳
- 范围：`core/data/db/Entities.kt`、`core/data/repository/FileIndexRepository.kt`、`core/storage/scan/FileSystemScanEngine.kt`

## 背景

WizTree 打开一个百万级文件的卷是瞬时的，因为它读的是已存在的索引（`$MFT`）。安卓上没有等价
物：一次全盘遍历要几分钟，而且**结果集大小不可控**。若像常见演示那样把遍历结果建成一棵内存
里的树，会遇到两件事：

1. 一次运行的峰值内存与文件数成正比，几百万条目会直接把进程打爆；
2. 每次重新进入 App 都要重扫，而用户其实只想知道「谁变大了」。

## 决策

**索引落在 Room，遍历时流式写入。**

- `scan_run` 是一次遍历的表头（root/mode/totalBytes/partial/时间），`file_node` 是节点表，
  主键 `(snapshotId, nodeId)`，并在 `(snapshotId, parentId)`、`(snapshotId, sizeBytes)`、
  `(snapshotId, path)` 上建索引——分别对应「进入某目录取子项」「取最大文件」「按路径定位」。
- 遍历引擎不返回集合，而是 `Flow<ScanEvent>`：`Entries`（每 `INDEX_BATCH_SIZE = 2000` 条一批）、
  `Progress`（每 `PROGRESS_EVERY_ENTRIES = 500` 条一条进度）、`Finished`/`Failed`。
  目录字节数在遍历过程中**就地 roll-up**，不做第二趟。
- 遍历用显式 `ArrayDeque` 前沿而不是递归；深度上限 `MAX_SCAN_DEPTH = 24`，超出即汇总不再展开。
- 只保留最近 `KEEP_SNAPSHOTS = 3` 次快照，新扫描完成后清理更旧的（`pruneSnapshots`）。
- 打开目录用 `childrenOf(snapshotId, parentId, DEFAULT_CHILD_LIMIT = 400)`，因此单目录再大也不会
  一次拉满；Treemap 只渲染这一页。

## 后果

- 正面：第二次进入直接查库，不重扫；内存与文件数解耦；`path` 索引让「删除后从索引里抹掉这一行」
  （`forgetEntry`）成为一次 DELETE。
- 负面：Room 写入本身有成本，`INSERT OR IGNORE` + 批量事务是必须的；旧快照与新快照并存时，UI 必须
  带上 `snapshotId` 才能读到正确的目录（`ExplorerArgs` 因此传 snapshotId + path）。
- 取舍：`file_node` 不存 mtime 之外的属性（无 owner/acl 概念），因为安卓上取不到。
- 后续：真要「增量重扫」需要按目录 mtime 跳过未变子树（ROADMAP）。
