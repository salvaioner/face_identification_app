# 端侧人脸实验 · FaceOsLab

Android Studio 原生 Java 工程。前摄画面在设备上依次经过 YuNet 人脸检测、MiniFASNetV2 活体检测和 SFace 身份匹配。应用安装后可离线运行。源工程已包含四个 ONNX 权重文件，SFace 有 FP32 与 INT8 两个版本。

## 在 Android Studio 运行

1. 解压工程 ZIP，在 Android Studio 选择 **File → Open**，打开含有 `settings.gradle` 的 **FaceOsLab** 目录。
2. 在 Gradle 设置中选择 **Embedded JDK** 或 JDK 17–21。工程使用 Gradle 8.13、Android Gradle Plugin 8.13.2、Android SDK Platform 36、CameraX 1.4.2 和 ONNX Runtime Android 1.22.0。首次同步需要访问 Google Maven 与 Maven Central。
3. 连接 Android 8.0（API 26）及以上、有前置摄像头的真机，打开 USB 调试。在 Android Studio 选择该设备，点击 **Run ▶**，首次启动时授予相机权限。
4. 也可在项目目录运行 `.\gradlew.bat :app:assembleDebug`，通过 `adb install -r app/build/outputs/apk/debug/app-debug.apk` 安装。随工程交付的调试 APK 可直接用于安装。

## 操作

- 首页底部选择 **识别**，查看前摄预览和识别结果。检测框附有五个关键点、置信度与检测耗时。请保持一人入镜。
- 选择 **注册人脸**，取得本人同意后填写名称并开始采集。应用用同意之后的一帧活体通过画面提取模板，可在采集期间取消。相同名称或已匹配人脸会提示重复。选择 **本机模板** 可删除。
- 当注册者再次面对摄像头时，应用显示匹配身份或未知身份。FP32 与 INT8 分别管理模板，切换模型后，请为该版本重新注册。数据保存在应用私有目录，关闭系统备份，应用只保存注册名称和特征向量。
- 底部选择 **系统**，在 **实验配置** 中切换单/双进程、ORT 线程数 1/2/4、在途上限 1/4/12 或 FP32/INT8。向下滚动可查阅分阶段耗时和诊断信息。双进程模式可点 **终止推理进程** 观察断开、重连与 PID 变化。预览和分析在查看状态页时继续运行。
- 先预热，再在 **实验记录** 点 **新建记录**。采样结束后点 **导出 CSV**。导出保留最近 12,000 条回调记录，包含应用丢帧、处理阶段和 PID/TID，省略照片、名称与人脸向量。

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
    I --> U["UI 绘制框和状态"]
    G -->|未通过| U
```

- `MainActivity.java` 管理相机权限、生命周期、旋转、显示、注册和调试界面。`FaceOverlay.java` 使用 CameraX 共享 ViewPort 的坐标变换绘制镜像预览上的检测结果。推理始终接收旋转校正后的未镜像图像。
- `Pipeline.java` 在 `face-camera` 尝试取得 Semaphore 许可，再把位图交给单个 `face-ai` 工作线程。许可覆盖排队与执行，转换异常、工作队列拒绝、推理超时和取消时均会释放。1 是忙时立即丢弃新帧，4 和 12 用于观察短、长队列的影响。CameraX 另有 KEEP_ONLY_LATEST 背压。普通 Java Semaphore 的作用域为主进程。
- `PadService.java` 在 Manifest 的 `:inference` 进程启动 `face-pad`。双进程每次传输 19,200 字节的 80×80 BGR 裁剪张量与请求编号，服务返回 PAD 分数、PID、TID 和时间戳。等待最多 3 秒，断连时结束等待并安排重连。单进程路径在 `face-ai` 调用同一个模型实现。
- `FaceModels.java` 实现张量预处理、YuNet 三尺度解码与 NMS、PAD 的 2.7 倍裁剪和五点相似变换。YuNet 检测阈值 0.65、IoU NMS 阈值 0.30。PAD 类别 1 为真人，稳定判断使用最多 5 帧且至少 3 帧，移动平均阈值 0.70、当前帧最低分 0.50。识别使用 128 维归一化向量和余弦相似度，初始匹配阈值 0.363。先过活体再识别可以省去被拒帧上不必要的识别运算，也是注册入口的约束。
- CPU 线程选项设置 ORT 的模型内并行数。应用队列负责提交顺序和帧流控，内核依据线程状态、CPU 和负载进行调度。可用 Perfetto 查看 `face-camera`、`face-ai`、`face-pad` 和主线程的运行、等待、唤醒以及 `FaceLab.*` 区段。硬件事件经驱动、HAL 和系统服务传到 CameraX，应用观测点从 CameraX 回调开始。

## 真机测量

固定手机型号、Android 版本、温度、设备方向、光照、距离、样本及操作顺序。每组配置预热后独立记录至少 3 轮。真人、打印照和另一屏幕显示的照片或视频使用获得同意的样本。登记每轮的真实标签、拒绝与误判情况。

| 对照 | 操作 | 记录 |
| --- | --- | --- |
| 基线 | FP32、双进程、2 线程、在途 1 | 三阶段、端到端均值/P50/P95、有效分析 FPS |
| 权重量化 | 同一配置分别选 FP32、INT8 | 模型体积、识别耗时、误接受与误拒绝，另检查活体结果 |
| 进程 | 固定其他参数比较单/双进程，双进程执行一次终止测试 | RTT、两侧 PSS、端到端延迟及重连日志 |
| 线程 | 其他参数一致，选 1 与 2 或 4 | CPU、窗口慢帧、端到端 P50/P95 |
| 背压 | 其他参数一致，选在途 1 与 12 | 排队、丢帧、内存和有效 FPS |
| I/O | 在 Android Studio Profiler 或 Perfetto 记录一次完整流水线 | 应用回调、入队、推理、UI 更新及可观测线程状态 |

`python tools/summarize_metrics.py run1.csv run2.csv run3.csv` 按文件与配置输出性能统计。CSV 中 `callback_ns` 到 `displayed_ns` 表示应用收到回调到提交 UI 更新的耗时。传感器时间戳单独保留，硬件时钟域取决于设备。应用丢帧率以收到的 CameraX 回调为分母。身份耗时仅统计实际进入识别阶段的样本。双进程记录服务处理时间与 IPC 往返，其中 `往返 − 服务处理` 包含 Binder 和调度等待。资源对照可从状态页截图，CPU 显示主进程平均百分比，以单核为 100%，双进程完整 CPU 对照可结合 Profiler。单目活体阈值和识别阈值需要按本机样本校准，模板方案定位于课程演示。

## 模型来源与复现

| App 权重 | 上游 | 输入 | 许可 |
| --- | --- | --- | --- |
| `yunet.onnx` | [OpenCV Zoo YuNet](https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/face_detection_yunet) | 1×3×640×640，BGR，0–255 | MIT |
| `sface-fp32.onnx`，`sface-int8.onnx` | [OpenCV Zoo SFace](https://github.com/opencv/opencv_zoo/tree/48b10fa505aeb51fbd127fc60a5c660040e823b7/models/face_recognition_sface) | 1×3×112×112，RGB，0–255 | Apache 2.0 |
| `minifasnetv2.onnx` | [MiniVision MiniFASNetV2](https://github.com/minivision-ai/Silent-Face-Anti-Spoofing/tree/b6d5f04ad78778917853b25c778acef6d5626d15) 的 2.7_80x80 checkpoint，经本项目转换为 ONNX opset 12 | 1×3×80×80，BGR，0–255 | Apache 2.0 |

模型许可文本位于 `app/src/main/assets/models`，并随 APK 打包。两套 SFace 权重分别为约 36.9 MiB 与 9.4 MiB。两者均使用 ONNX Runtime CPU 执行，量化的时延和精度变化按真机结果报告。

重建模型时可使用正式版 Python 3.12 环境：

```powershell
python -m pip install torch==2.7.1 onnx==1.18.0 onnxruntime==1.22.0
python tools/prepare_models.py
python tools/prepare_models.py --verify-only
```

脚本核对 OpenCV 权重及 MiniVision 上游源文件和 checkpoint 的 SHA-256，检查 PAD 导出的 ONNX 与 PyTorch 输出一致，并验证各模型的输入和输出张量。若已有固定版本的 MiniVision 源码 ZIP，可传入 `--pad-archive`。常规 Android 构建直接使用工程内的模型，无需安装 Python。
