# 眸界智识 · FaceOsLab（Android 工程说明）

Android Studio 原生 Java 工程（《操作系统》综合实验项目）。前置摄像头与本地相册画面在手机端侧离线依次经过 **SCRFD-500M-KPS 人脸检测**、**MiniFASNetV2 活体检测**（前摄实时链路）与 **EdgeFace-XXS 身份识别**，并将 Android 双进程隔离（Binder `Messenger` IPC）、线程池与 CPU 调度、`Semaphore` 有界背压、I/O 事件链时间戳和系统 `Trace` 完整接入实际运行流程。

源工程已内置四个经过校验的 ONNX 权重文件（其中 `EdgeFace-XXS` 同时包含 `FP32` 与 `INT8` 两个版本）以及与离线校准实验同哈希的 **5,727 条 LFW FP32 实验身份模板**（`edgeface-fp32.bin`），安装后即可完全离线运行与测试。

## 工程模块结构

```text
FaceOsLab/
├── app/src/main/
│   ├── assets/models/        # scrfd-500m-kps.onnx / minifasnetv2.onnx / edgeface-fp32 & int8.onnx 及许可文本
│   ├── assets/gallery/       # 内置 LFW 5,727 人校准模板库 (edgeface-fp32.bin, SHA-256: a0bb1268...)
│   ├── java/com/example/faceoslab/
│   │   ├── MainActivity.java     # 三段式页面流(逐字打字欢迎页 -> 导览与主题切换页 -> 实时识别与实验面板)
│   │   ├── UiTheme.java          # 「天上星」与「水中月」双主题视觉配色与持久化引擎
│   │   ├── Pipeline.java         # 摄像头帧回调、Semaphore 限流排队、最大人脸锁定、AI 调度与镜像快照
│   │   ├── FaceModels.java       # ONNX Runtime 加载、SCRFD 解码与 NMS、PAD 2.7x 裁剪、五点相似对齐
│   │   ├── PhotoRecognition.java # 相册图片解码、EXIF 矫正、最大人脸匹配、多人脸主辅框预览及特征返回
│   │   ├── FaceOverlay.java      # 主题化激光扫描框、最大主脸平滑插值框与次要人脸虚线辅框绘制
│   │   ├── PadService.java       # 独立 :inference 进程中的 Binder Messenger 活体推理服务
│   │   ├── PadClient.java        # 主进程 IPC 客户端、RTT/PID/TID/PSS 采集、断连日志与自动重连
│   │   ├── IdentityStore.java    # 本地注册与 5,727 LFW 模板加载、双条件余弦匹配、重复校验与清空
│   │   └── Metrics.java          # 近 5 秒滑动 FPS、P50/P95、近 30 帧折线数据与 12,000 条 CSV 导出
│   └── res/
│       ├── drawable-nodpi/       # bg_sky_star.jpg（天上星）与 bg_water_moon.jpg（水中月）无缩放背景原图
│       ├── drawable/             # 「星月映眸」自适应图标前景/背景矢量层与兼容图标
│       └── mipmap-anydpi-v26/    # Android 8.0+ 自适应启动图标配置
├── test_samples/
│   ├── registered/               # 已录入测试样本照片（9 张）
│   └── unregistered/             # 未录入测试样本照片（10 张）
└── tools/
    ├── summarize_metrics.py      # 汇总真机导出的多轮 CSV 实验指标（兼容 recognizer_precision 与旧列）
    ├── build_face_gallery.py     # 早期对照建库工具
    ├── pack_gallery.py           # 早期 JSON 模板打包校验工具
    └── prepare_models.py         # 模型下载与 MiniFASNetV2 ONNX 导出脚本
```

## 编译与安装

```powershell
cd D:\face_identification_app\FaceOsLab
$env:ANDROID_HOME = 'D:\Android\Sdk'
$env:JAVA_HOME = 'D:\JDK'
.\gradlew.bat :app:assembleDebug --no-daemon
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

## 三段式页面流与双主题交互

1. **极简欢迎页**：全屏铺展当前主题画卷，无冗余图标与卡片；画面中央逐字打字浮现 **「欢迎使用眸界智识」** 并柔和定格，点击 **「点击进入」**（或轻触屏幕）进入导览页。
2. **功能导览与主题切换页**：
   - 可视化并排预览并实时切换 **「天上星」**（星轨苍穹 · 冰蓝星辉）与 **「水中月」**（烟波粉月 · 暖霞香槟）两套主题，所选主题自动持久化保存。
   - 精炼展示四大核心能力与端侧本地离线隐私说明，点击底部 **「直接使用」** 进入核心功能页并按需申请相机权限。
3. **核心功能页与实验状态面板**：
   - **多人脸自动锁定最大面积人脸**：实时前摄与相册识别在多人同框时自动选取检测框面积最大的人脸执行活体与身份匹配（主目标绘制发光平滑角标与五点关键点，其余人脸绘制轻量化虚线「辅框」）；仅在**注册采集模式**下要求单人入镜以保证录入对象唯一。
   - **便捷操作栏与顶栏功能菜单**：顶栏支持一键切换「✦ 天上星 / ☾ 水中月」或点击模式胶囊快速改配；底部玻璃状态卡内嵌 **「注册人脸」「相册识别」「实验面板」** 快捷入口，右上角 `功能 ▾` 菜单提供模板管理、LFW 5,727 库开关、返回导览页与重播欢迎页等完整选项。
   - **相册识别支持直接录入模板**：相册识别结果弹窗除展示主辅框预览图、相似度阈值进度条与前两名分差外，支持一键 **「录入本机模板」**（带重复人脸校验）。
   - **系统状态与实验面板**：实时展示四阶段耗时占比条、近 30 帧端到端延迟折线图、主进程与 `:inference` 进程 PID/TID、线程池配置、Binder IPC RTT 与最近 5 条断连重连事件、`Semaphore` 许可与丢帧统计，支持一键模拟终止推理进程与导出 `CSV`。

## 系统流水线设计

```mermaid
flowchart LR
    H["摄像头传感器与驱动"] --> S["Camera HAL / CameraService"]
    S --> X["CameraX 前摄"]
    X --> P["PreviewView 镜像预览"]
    X --> C["face-camera 回调"]
    C --> Q["Semaphore 限流与任务队列"]
    Q --> D["face-ai · SCRFD-500M-KPS 检测"]
    D --> A["最大面积人脸锁定 · 2.7x 裁剪"]
    A --> L["单进程 · 本地 MiniFASNetV2"]
    A --> R["双进程 · Binder Messenger 到 :inference 的 face-pad"]
    L --> G["连续帧活体平滑判断"]
    R --> G
    G -->|通过| I["五点对齐 · EdgeFace-XXS · 双条件匹配"]
    I --> U["主题化 UI 绘制主辅框、状态或快门定格确认"]
    G -->|未通过| U
```

## 模型资产与输入规范

| APK 资产 | 上游来源 | 端侧输入规范 |
| :--- | :--- | :--- |
| `scrfd-500m-kps.onnx` | [InsightFace `buffalo_sc` (`det_500m.onnx`)](https://github.com/deepinsight/insightface/releases/tag/model-zoo) | RGB `640×640`，`(x - 127.5) / 128` |
| `edgeface-fp32.onnx` | [EdgeFace-XXS](https://github.com/otroshi/edgeface)（`edgeface_xxs.pt` 导出 ONNX opset 17） | RGB `112×112`，`x / 127.5 - 1`，输出 512 维归一化向量 |
| `edgeface-int8.onnx` | 基于 `edgeface-fp32.onnx` 对 `MatMul`/`Gemm` 动态 QInt8 量化 | 同 FP32 |
| `minifasnetv2.onnx` | [Silent-Face-Anti-Spoofing MiniFASNetV2](https://github.com/minivision-ai/Silent-Face-Anti-Spoofing) | BGR `80×80`，`0–255` |

## 已知限制与注意事项

- **单目活体防伪边界**：仅依赖前置普通 RGB 摄像头与 `MiniFASNetV2`，在强逆光、暗光噪点或高清屏幕近距翻拍下可能产生误判；静态相册识别明确跳过活体检测。
- **拒识阈值适用范围**：FP32 内置库规则（`0.412 / 0.00`）基于 LFW 静态图校准并在独立集实测（`92.33%` 正确识别率、`1.00%` 误接受率）；仅匹配本机模板使用 `0.520 / 0.06`。
- **硬件相关性**：`EdgeFace-XXS INT8` 加速幅度与 `1/2/4` 线程收益取决于具体手机 SoC 的指令集与大小核调度策略，需以真机导出的多轮 CSV 统计为准。
