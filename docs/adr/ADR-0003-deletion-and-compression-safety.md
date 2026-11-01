# ADR-0003：一切破坏性操作先入回收站，压缩的原图也算

- 状态：已采纳
- 范围：`core/storage/delete/*`、`core/storage/compress/*`、`core/data/repository/TrashRepository.kt`、`core/data/repository/CompressionRepository.kt`

## 背景

这个 App 的三类动作会移除字节：用户手动删除、聚类/废片批量清理、图片重编码后丢弃原图。第三类最
容易被做坏：压缩本身就是有损的，用户在看到结果之前不可能判断「原图能不能删」。如果压缩直接覆盖
原文件，一次误操作就是不可逆的照片损失。

同时，安卓上没有通用的「回收站」：MediaStore 自 R 起有系统回收站但必须用户确认；应用私有目录能自
己搬，但会二次占用空间；更多路径根本删不掉。

## 决策

**统一成一个三策略决策 + 一个确认队列，任何路径都不绕过它。**

1. `DeletionPolicy.decide()` 按优先级给出唯一结局：
   - 受保护路径 / 系统保留路径（`MediaGuardianConfig.isReservedPath`，按整段匹配，不会误伤
     `process` 这类同名前缀）/ 文件已不存在 → `Refused`（带原因，UI 直接显示）；
   - 是媒体行且 `Build.VERSION.SDK_INT >= R` → `SystemTrash`；
   - 父目录可写且回收区放得下（`usableSpace - 512MB`）→ `StagedMove`（拷进
     `filesDir/trash/<runId>/<扁平化路径>`，因此同名文件不会撞）；
   - 否则 → `HardDelete`，并在 UI 明说「不可还原」。
2. **Room 行先写字节再动。** `TrashRepository` 先 insert 回收记录，再由 `TrashCoordinator` 搬文件；
   搬失败留下的是诚实的记录，而不是找不到主人的副本。
3. **系统回收站要用户点头，因此「已记录」不等于「已删除」。** `ConfirmationQueue`
   （`core/storage/delete`，媒体侧共用）把 URI 按 100 个一批切给 `MediaStore.createTrashRequest`，
   一次弹一个对话框；用户关掉第一个就 `abandonPending()` 撤销当前批**和后面没弹到的批**。
   还原与彻底删除同理：`SYSTEM_TRASH` 行的还原走 `createTrashRequest(restore)`，彻底删除走
   `createDeleteRequest`。
4. **压缩不拥有删除策略，只复用回收站。** `CompressionRepository.compressImage()` 写出
   `同名.mg.jpg` 新文件，成功后（且 `keepOriginal == false`）调用 `TrashRepository.trash()` 处理原图，
   并把返回的 `NeedsConfirmation` 行/URI 原样带在 `ImageCompression` 里交给 UI。
   `keepOriginal == true` 时原图一动不动。
   视频侧（本轮接入，尚未发版）走同一条通道（`transcodeVideo()` / `transcodeVideos()` 产出 `同名.mg.mp4`，
   结果包在 `VideoCompression` 里，回收原因仍写「压缩后回收」），并且共用同一条「副本不比原件小就把
   副本丢掉、原件留在原地」的判定——管线细节见 **ADR-0007**。
5. 回收记录带 `originLabel`（「压缩后回收」「相似照片清理」「废片清理」），因此在回收站里能看出这条
   记录是哪次功能造成的，而不是只剩一个文件名。

## 后果

- 正面：用户在任何一屏点「删除」得到的承诺都一致；压缩永远可回退到 30 天窗口内。
- 负面：`StagedMove` 是拷贝后删除，瞬时占用翻倍——所以体积放不下时才降级为 `HardDelete`，并且
  `TrashScreen` 把「应用回收区」的实际占用单独列出。
- 负面：系统回收站没有能力查询，只能在启动 IntentSender 后才知道这台设备/这个卷支持不支持
  （见 `DeletionPolicy.systemTrashAvailable()` 的注释），因此确认失败必须能回退。
- 已知边界：`MEDIA_STORE` 模式下部分媒体行没有可读 `path`，这类行不参与删除，UI 报「N 项无文件路径
  已跳过」而不是静默忽略。
