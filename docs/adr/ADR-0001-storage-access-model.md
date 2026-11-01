# ADR-0001：存储访问模型（三档降级，只有 WHOLE_VOLUME 是真正的 WizTree）

- 状态：已采纳
- 范围：`core/storage/permission/StorageAccessManager.kt`、`core/storage/scan/*`、`app/src/main/AndroidManifest.xml`

## 背景

产品要求「扫描安卓系统内的全部文件，并按大小排序」。Android 11（API 30）之后，作用域存储
（scoped storage）让一个普通应用看不到任意目录：`File.listFiles()` 在 `/Android/data` 等位置返回
`null`，MediaStore 只提供它已索引的媒体行，SAF 只提供用户手动挑选过的树。

因此「全盘」在这台设备上不是一个布尔值，而是三种互不相同的可见范围。把它们混为一谈会让 UI
说谎——比如用 MediaStore 的结果画一张标题为「全盘占用」的比例图。

## 决策

定义 `AccessMode`（`core/common/.../model/ScanModels.kt`），由 `StorageAccessManager.snapshot()` 每
次 `ON_RESUME` 重新解析，并把它当作**功能开关**而不是状态提示：

| 模式 | 触发条件 | 能做什么 | 不能做什么 |
| --- | --- | --- | --- |
| `WHOLE_VOLUME` | `MANAGE_EXTERNAL_STORAGE`（`Environment.isExternalStorageManager()`）；R 之前是 `WRITE_EXTERNAL_STORAGE` | `FileSystemScanEngine` 真实递归遍历、按路径移动文件到回收区、图片重编码 | 仍受 `MediaGuardianConfig.isReservedPath` 限制 |
| `MEDIA_STORE` | 仅 `READ_MEDIA_IMAGES/VIDEO/AUDIO`（33 之前为 `READ_EXTERNAL_STORAGE`） | `MediaStoreScanEngine` 生成**部分**索引，媒体功能全部可用 | 非媒体文件不可见，`path` 可能为空 |
| `SAF_TREE` | 用户挑选过目录 | 目录内的读写 | 本版本只做记录，不做遍历（见 ROADMAP） |
| `NONE` | 无任何授权 | 空态引导 | — |

配套规则：

1. **部分索引必须在 UI 上自证。** `ScanRunEntity.partial` 落库，`ExplorerScreen` 显示「部分索引」
   徽标，`ScanScreen` 的扫描卡片按模式说明可见范围。
2. **删除走同一套策略，不因模式而静默降级。** 见 ADR-0003 与 `DeletionPolicy`。
3. **`MANAGE_EXTERNAL_STORAGE` 只作为可选增强。** 清单里保留它（附 `tools:ignore="ScopedStorage"`
   注释），但所有媒体功能在无该权限时仍可运行，只丢失路径相关的便利（真转码、原地重编码）。

## 后果

- 正面：同一个 UI 在四种状态下都不撒谎；权限被拒也能交付媒体侧全部功能。
- 负面：`WHOLE_VOLUME` 在 Google Play 上需要文件管理器类豁免；面向公开分发时默认入口会是
  `MEDIA_STORE`，全盘视图要靠侧载或国内商店版本。
- 后续：`SAF_TREE` 需要 DocumentFile 递归遍历才能兑现「挑选一个目录就能看它的全部子树」。
