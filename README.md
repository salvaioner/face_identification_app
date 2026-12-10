# 眸界智识 · FaceOsLab

Android Studio 原生 Java 工程（《操作系统》综合实验项目）。前置摄像头画面在手机端侧离线依次经过 **YuNet 人脸检测**、**MiniFASNetV2 活体检测** 与 **SFace 身份识别**，并将 Android 进程隔离（Binder IPC）、线程池与 CPU 调度、Semaphore 限流背压、I/O 事件链时间戳和系统 Trace 完整接入实际运行流程。

源工程已内置四个经过校验的 ONNX 权重文件（其中 SFace 同时包含 `FP32` 与 `INT8` 两个版本），安装后即可完全离线运行。

## 仓库目录结构

```text
face_identification_app/
├── FaceOsLab/                    # Android Studio 原生 Java 工程根目录（打开此目录运行）
│   ├── app/src/main/
│   │   ├── assets/models/        # 内置 YuNet / MiniFASNetV2 / SFace (FP32 & INT8) ONNX 模型及许可文本
│   │   ├── java/com/example/faceoslab/
│   │   │   ├── MainActivity.java # 欢迎确认页、右上角折叠菜单、采集定格确认弹窗、状态与实验面板
│   │   │   ├── Pipeline.java     # 摄像头帧回调、Semaphore 限流排队、AI 流水线调度与快照生成
│   │   │   ├── FaceModels.java   # ONNX Runtime 加载、YuNet 解码与 NMS、PAD 裁剪、五点相似对齐
│   │   │   ├── FaceOverlay.java  # CameraX 坐标变换绘制取景框、人脸框、五点关键点与胶囊标签
│   │   │   ├── PadService.java   # 独立 :inference 进程中的 Binder Messenger 活体推理服务
│   │   │   ├── PadClient.java    # 主进程 IPC 客户端、RTT/PID/TID/PSS 采集、断连超时与自动重连
│   │   │   ├── IdentityStore.java# 本地人脸模板存储、余弦相似度匹配、删除与一键清空
│   │   │   └── Metrics.java      # 近 5 秒滑动 FPS、P50/P95 延迟统计与 12,000 条 CSV 导出
│   │   └── res/                  # 应用名称「眸界智识」、深空主题样式与矢量图标
│   └── tools/
│       ├── prepare_models.py     # 模型下载、MiniFASNetV2 ONNX 导出与 SHA-256 一致性校验
│       └── summarize_metrics.py  # 汇总真机导出的多轮 CSV 实验指标
└── README.md
```

## 在 Android Studio 运行

1. 克隆或拉取仓库后，在 Android Studio 选择 **File → Open**，打开含有 `settings.gradle` 的 **`FaceOsLab`** 子目录（不是外层仓库根目录）。
2. 在 Gradle 设置中选择 **Embedded JDK** 或 **JDK 17–21**。工程使用 Gradle `8.13`、Android Gradle Plugin `8.13.2`、Android SDK Platform `36`、`minSdk 26`、CameraX `1.4.2` 和 ONNX Runtime Android `1.22.0`。首次同步需要访问 Google Maven 与 Maven Central。
3. 连接 Android 8.0（API 26）及以上、具备前置摄像头的真机并开启 **USB 调试**，在 Android Studio 选择设备后点击 **Run ▶**。
4. 也可在 `FaceOsLab` 目录运行命令行构建与安装：
   ```powershell
   .\gradlew.bat :app:assembleDebug
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```

## 操作指南

- **启动欢迎与合规确认**：打开应用首先进入「眸界智识」欢迎确认页，展示端侧离线隐私承诺与核心能力。点击 **「同意并进入人脸识别」** 后方才申请相机权限并开启前置识别；点击 **「暂不确认，退出软件」** 则直接退出应用。
- **实时人脸识别**：进入识别页后，大尺寸取景框实时展示前摄镜像预览、人脸检测框、五点关键点、置信度及检测耗时；底部卡片实时显示识别身份/提示、端到端耗时、活体分数与余弦相似度。请保持单人正对镜头。
- **右上角折叠功能菜单（`功能 ▾`）**：页面顶部右上角集成了全部核心功能：
  - **注册人脸**：填写名称（1–30 字符）并确认同意后开始采集；当捕获到单张人脸且活体通过的一帧时，**自动定格当前画面**（镜像预览展示）并弹出**二次确认弹窗**，显示检测置信度与活体分数，支持 **「确认使用并注册」**、**「重新采集」** 或 **「取消」**。
  - **本机模板管理**：查看当前精度（`FP32` / `INT8`）下已注册模板数量，支持点击单个删除或一键 **「清空全部」**。切换 `FP32`/`INT8` 后模板分开存储，需分别注册。
  - **系统状态与实验面板**：切换查看 OS 实验控制台与实时指标面板（切换期间相机预览与分析继续运行）。
  - **快捷实验配置**：不离开当前页直接切换单/双进程、模型线程数、在途上限与识别模型精度。
  - **返回欢迎确认页**：重新展示启动确认页，方便演示完整启动流程。
- **系统状态页与实验记录**：
  - 支持切换 **单/双进程**、**ORT 线程数（1/2/4）**、**在途上限（1/4/12）** 与 **识别模型（FP32/INT8）**。
  - 新增 **四阶段耗时占比可视化条**（检测 / 裁剪 / 活体 / 识别）与 **近 30 帧端到端延迟迷你折线图**，并明确标出主进程、`:inference` 进程 PID/TID、线程池配置、Binder IPC 往返耗时、Semaphore 可用许可、主进程 CPU/PSS 及窗口慢帧统计。
  - 双进程模式下可点击 **「终止推理进程（模拟异常重连）」**，卡片底部保留最近 5 条带时间戳的 IPC 断连与自动重连事件记录（含新旧 PID 对比），方便现场答辩展示。
  - 预热后在 **实验记录** 点击 **「新建记录」**，采样结束后点击 **「导出 CSV」**（保留最近 12,000 条回调记录，不含图像与人脸特征向量）。

## 系统设计

```mermaid
flowchart LR
    H["摄像头传感器与驱动"] --> S["Camera HAL / CameraService"]
    S --> X["CameraX 前摄"]
    X --> P["PreviewView 镜像预览"]
    X --> C["face-camera 回调"]
    C --> Q["Semaphore 限流与任务队列"]
    Q --> D["face-ai · YuNet 检测"]
    D --> A["单张脸 · 裁剪"]
    A --> L["单进程 · 本地 MiniFASNetV2"]
    A --> R["双进程 · Binder Messenger 到 :inference 的 face-pad"]
    L --> G["连续帧活体判断"]
    R --> G
    G -->|通过| I["五点对齐 · SFace · 余弦匹配"]
    I --> U["UI 绘制框、状态或定格确认"]
    G -->|未通过| U
```

- `MainActivity.java` 管理欢迎确认门槛、相机权限、生命周期、屏幕旋转、定格确认弹窗及折叠功能菜单与调试面板。`FaceOverlay.java` 使用 CameraX 共享 `ViewPort` 的 `CoordinateTransform` 绘制镜像预览上的检测框与五点关键点；模型推理始终接收旋转校正后的未镜像图像。
- `Pipeline.java` 在 `face-camera` 线程尝试获取 `Semaphore` 许可，再投递至单个 `face-ai` 工作线程。许可覆盖排队与推理全过程，转换异常、队列拒绝、超时及取消均确保释放许可。`1` 表示忙时立即丢帧，`4` 和 `12` 用于对照短/长队列排队效应；CameraX 另配置 `STRATEGY_KEEP_ONLY_LATEST` 背压。仅在采集待确认时按需生成单帧镜像预览快照并确保及时回收。
- `PadService.java` 在 Manifest 的 `:inference` 独立进程启动 `face-pad` 线程。双进程模式下每次 IPC 传递 `19,200` 字节的 `80×80` BGR 裁剪张量与请求编号，返回活体分数、服务端 PID/TID、PSS 与时间戳；客户端等待超时为 3 秒，断连后自动触发重连。
- `FaceModels.java` 实现图像预处理、YuNet 三尺度解码与 NMS（置信度阈值 `0.65`，NMS IoU `0.30`）、MiniFASNetV2 2.7 倍裁剪框、以及基于五点相似变换的 SFace 对齐推理。连续帧活体平滑采用最多 5 帧、至少 3 帧窗口（滑动均值 ≥ `0.70` 且当前帧 ≥ `0.50`）；识别使用 128 维 L2 归一化向量与余弦相似度（默认阈值 `0.363`）。
- 应用内打点与系统 `Trace` 区段（`FaceLab.*`）覆盖相机回调、入队、检测、活体、识别与 UI 更新，可配合 **Perfetto** / **Android Studio Profiler** 观测 `face-camera`、`face-ai`、`face-pad` 与主线程的运行、等待与调度状态。

## 真机测量

固定手机型号、Android 版本、机身温度、方向、光照、距离及样本序列，每组配置预热后独立记录至少 3 轮：

| 对照实验 | 操作设置 | 重点观测指标 |
| --- | --- | --- |
| **基线** | FP32、双进程、2 线程、在途 1 | 三阶段耗时、端到端均值 / P50 / P95、有效分析 FPS |
| **权重量化** | 同配置对比 SFace FP32 与 INT8 | 模型体积、识别耗时、误接受/误拒绝及活体表现 |
| **进程与 IPC** | 对比单/双进程；双进程执行一次终止测试 | IPC RTT、两侧 PSS、端到端延迟与断连重连恢复日志 |
| **线程调度** | 保持其余参数一致，对比 1 / 2 / 4 线程 | 主进程 CPU、窗口慢帧率、端到端 P50 / P95 |
| **信号量与背压** | 保持其余参数一致，对比在途 1 / 4 / 12 | 排队延迟、应用丢帧率、内存与有效 FPS |
| **I/O 事件链** | 使用 Android Studio Profiler / Perfetto 抓取单次完整链路 | 回调、入队、推理、UI 提交时间戳及可观测线程状态 |

使用仓库自带脚本统计多轮 CSV 导出结果：

```powershell
python FaceOsLab/tools/summarize_metrics.py run1.csv run2.csv run3.csv
```

## 模型来源与复现

| App 内置权重 | 上游来源 | 输入规范 | 开源许可 |
| --- | --- | --- | --- |
| `yunet.onnx` | [OpenCV Zoo YuNet](https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/face_detection_yunet) | `1×3×640×640`，BGR，`0–255` | MIT |
| `sface-fp32.onnx` / `sface-int8.onnx` | [OpenCV Zoo SFace](https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/face_recognition_sface) | `1×3×112×112`，RGB，`0–255` | Apache 2.0 |
| `minifasnetv2.onnx` | [MiniVision MiniFASNetV2](https://github.com/minivision-ai/Silent-Face-Anti-Spoofing/tree/b6d5f04ad78778917853b25c778acef6d5626d15)（`2.7_80x80` 权重导出 ONNX opset 12） | `1×3×80×80`，BGR，`0–255` | Apache 2.0 |

模型许可文本位于 `FaceOsLab/app/src/main/assets/models/` 并随 APK 打包。如需重新下载校验或导出模型，可在 Python 3.12 环境中运行：

```powershell
python -m pip install torch==2.7.1 onnx==1.18.0 onnxruntime==1.22.0
python FaceOsLab/tools/prepare_models.py --verify-only
```

### 模型选型说明

- **人脸检测（YuNet 替换 SCRFD-500M-KPS）**：OpenCV Zoo 官方 YuNet 模型仅约 227 KB，原生输出人脸边界框与 5 个面部关键点且采用 MIT 开源许可，部署体积小、手机端推理速度稳定，适合端侧实时门控。
- **人脸识别（SFace 替换 EdgeFace-XXS）**：OpenCV Zoo 官方 SFace 同时提供经过校准的 `FP32`（约 36.9 MiB）与 `INT8`（约 9.4 MiB）两套 ONNX 权重，采用 Apache 2.0 许可，能够直接且严谨地开展模型量化体积/耗时/精度对照实验。
- **活体检测（MiniFASNetV2）**：采用实验推荐的 Silent-Face-Anti-Spoofing `2.7_80x80` 模型，在主进程裁剪为 `80×80` BGR 张量（19,200 字节）后通过 Binder 传递至 `:inference` 进程推理，兼顾检测能力与低 IPC 载荷。

## 已知限制与注意事项

- **单目活体防伪局限**：当前仅依赖前置普通 RGB 摄像头与单模型（MiniFASNetV2）进行活体判定，在强逆光、暗光噪点较大、或使用高刷新率高清屏幕/高质量彩色照片近距离正对翻拍等场景下可能出现误判。
- **阈值与样本规模约束**：识别余弦阈值（默认 `0.363`）与活体平滑阈值（滑动均值 `0.70` / 单帧 `0.50`）为通用参考基线，不同机型前置镜头成像特性存在差异，正式评估需按本机真机测试集校准，且课程实验结论仅适用于所采集的教学测试样本。
- **量化与线程收益依赖设备硬件**：`SFace INT8` 可显著减小模型体积，但是否产生推理加速取决于具体手机 CPU 的 INT8 指令集支持与 ONNX Runtime 算子实现；多线程数（1/2/4）也受手机大小核调度影响，并非越多越快。
- **底层硬件中断观测边界**：普通 Android 应用无法直接编写摄像头硬件中断服务程序（ISR）或保证采集底层硬件 IRQ 轨迹；本工程以 `CameraX` 回调作为应用层 I/O 入口，结合 `Trace` 区段与 Perfetto 分析系统调用、线程唤醒及调度延迟。
