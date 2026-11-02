# ADR-0007：视频转码走 MediaCodec 字节缓冲管线，不引 GL、不引 media3

- 状态：已采纳（真机验收尚未完成，见 ROADMAP「视频真转码」）
- 范围：`core/storage/compress/VideoTranscodePipeline.kt`、`core/storage/compress/VideoTranscoder.kt`、
  `core/common/compress/VideoBudget.kt`、`core/data/repository/CompressionRepository.kt`、
  `feature/media/compress/*`

## 背景

`MediaCodecVideoTranscoder` 从前只做真事的一半：`probe()` 和 `estimatedOutputBytes()` 读的是真的时长、
码率、分辨率，而 `transcode()` 直接返回 `TranscodeUnavailable`。压缩页因此只显示估算，并写着「真转码
尚未实现」。要把这句话删掉，得决定用哪条路把像素搬过去：

- **Surface/EGL 路线**（`createInputSurface` + 缩放滤镜）：缩放质量好，但要引入 EGL 上下文、着色器和
  纹理同步，管线复杂度和出错面都翻倍；
- **media3 / FFmpeg**：功能最全，代价是一个新的运行时与包体，且与本仓库既有的
  `androidx.media3.*` 依赖零重叠；
- **字节缓冲路线**：`Image` 拿解码帧，自己按 stride/pixelStride 归一化成 NV12 或 I420，喂给编码器。
  minSdk 26 起这些 API 都在，不需要新依赖。

## 决策

**用字节缓冲管线，并且只在此范围内做：缩放用最近邻，不追求滤镜级画质。**

1. 一条循环，四个部件：`MediaExtractor` → 解码 `MediaCodec` → `FrameWriter`（平面归一化 + 缩放）→
   编码 `MediaCodec`(H.264/AVC) → `MediaMuxer`。解码器与编码器的 `INFO_OUTPUT_FORMAT_CHANGED` 各自
   处理一次；muxer 只在**两端格式都齐了**之后 `start()`，之前写入的样本一律不带 track id。
2. **音频直通，不重编。** 第二个 `MediaExtractor` 只读音轨，按视频已经写出的最大 PTS 决定何时搬运样本
   (`AudioCopier.pumpUpTo`)，最后 `drainRemaining`。重编音频需要另一条 `MediaCodec` 链路，收益远小于
   体积；直通同时避开了「音视频时间戳漂移」这一类最难查的缺陷。
3. **一个 `BufferInfo` 不能跨段复用。** 解码→编码→封装三段共用一个进程里的 codec，PTS 必须在取出
   解码帧时立刻捕获，否则下一次 `dequeueOutputBuffer` 会把它覆掉。代码里这条写在采样点上方的注释里。
4. **目标尺寸与码率来自 `VideoBudget`（`core:common`），估算与真转码读同一个公式。**
   `bitsPerPixel × 像素 × 帧率` 是唯一在两个分辨率之间含义相同的预算，并且**不允许超过源片自己的码率**；
   下限 `MIN_BITRATE_BPS = 400_000`，因为低于它 H.264 就不再像视频。缩放后长边取偶数——编码器拒绝奇数
   尺寸。此前估算函数与转码各自算各的，界面说的「预计可省」描述的是一个管线根本不会产出的文件。
5. **`KEY_ROTATION` 原样带到输出格式**；长边取的是**存储方向**的长边，所以竖屏片不会因为旋转标记
   而被按显示宽高压成一版。
6. **产物永远写在源片旁边，叫 `同名.mg.mp4`；不比源片小就把副本删掉。** 这条与图片侧同一条规矩
   （ADR-0003 §4）：编码器输出 ≥ 源体积时返回 `skippedReason`，原片留在原地；只有 `isWin` 才把原片送去
   回收站，且默认走系统回收站而不是删除。
7. **任何中断路径都要留下干净的面。** `run()` 在 `finally` 里关掉四个部件并删除半成品；协程取消从
   缓冲循环的 `ensureActive()` 抛出，`TIMEOUT_MICROS = 10_000`（10 ms）保证「停止」按钮在几十毫秒内
   真的停下来。压缩页因此可以放一个「停止」，而不用担心盘上留一个能播放一半的文件。
8. **进度按 PTS/时长算，并按 250 ms 节流。** 一个 4K 片段要跑几分钟，只有批次计数（`第 2/5 个`）的
   界面看起来就像卡死了；所以 `MediaProgress` 新增 `fraction`，底栏那条进度条显示的是**当前这个文件**
   的完成比例。
9. 编码器选择扫 `MediaCodecList(REGULAR_CODECS)`，接受 AVC 且声明 `COLOR_FormatYUV420SemiPlanar`
   （NV12）者优先，退回 `COLOR_FormatYUV420Planar`（I420）。这两个常量在 API 上已标弃用，但硬件编码器
   仍然只公布它们——`@Suppress("DEPRECATION")` 旁边写的就是这个原因。

## 后果

- 正面：零新依赖、零 EGL，转码链的每一环都是本仓库已有的平台 API；取消与失败都不会留脏文件；
  界面上的估算和实际产物由同一支公式约束，`VideoBudget` 因此能在纯 JVM 上被 25 个用例钉住。
- 负面：最近邻缩放会丢高频细节，复杂画面上比 GL 路线软；真要提画质是换缩放那一环，而不是换整条管线。
- 负面：音频直通意味着源片音频码率再高也不减。估算现在按源片音轨的**真实码率**计这笔账
  （ADR-0008 §3），所以「预计可省」不会把音轨的体积算成不存在的节省。
- 负面：字节路径在主线程之外仍然吃 CPU，整机发热明显；所以入口是一次一个批次的显式动作 + 停止按钮，
  而不是自动后台跑。
- 已知边界：只处理有文件系统路径的视频（`MANAGE_EXTERNAL_STORAGE`，ADR-0001）；`MEDIA_STORE` 模式下
  没有 `path` 的行在界面上直接标「无文件路径，需要所有文件访问权限」，不进入转码批次。
- 未验：真机验收项（30 秒 1080p 转出 720p 且 `isWin` 为真）尚未在装机上跑过，见 ROADMAP。
- 后续：帧率档位、估算口径、副本保护与逐文件进度见 ADR-0008。
