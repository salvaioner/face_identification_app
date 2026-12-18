# 眸界智识 · FaceOsLab（端侧人脸识别与拒识实验）

`FaceOsLab`（应用名：**眸界智识**）是《操作系统》综合实验项目，包含一个原生 Java 开发的 Android 端侧人脸分析应用，以及一套完整可复现的建库、拒识阈值校准和独立测试实验流水线：

- **Android 端侧应用**：完整融合前置摄像头实时采集、`SCRFD-500M-KPS` 人脸检测（多人同框自动锁定面积最大人脸 + 次要人脸辅框提示）、`MiniFASNetV2` 独立 `:inference` 进程 Binder IPC 活体防伪、`EdgeFace-XXS`（`FP32` / `INT8`）512 维身份识别、`Semaphore` 有界并发背压、多线程调度与系统 `Trace` 观测。
- **东方意境双主题交互**：内置 **「天上星」**（星轨苍穹 · 冰蓝星辉）与 **「水中月」**（烟波粉月 · 暖霞香槟）两套全局视觉主题及 **「星月映眸」** 自适应图标；采用 **极简逐字打字欢迎页 → 功能导览与主题切换页 → 核心识别与实验面板** 三段式交互流程。
- **离线识别与拒识对照实验**：固定 `SCRFD-500M-KPS` 检测器、`EdgeFace-XXS FP32` 识别模型和 `5,727` 人 LFW 模板库（内置于 APK 的 `edgeface-fp32.bin` 与离线建库产物 SHA-256 完全一致），在校准集与独立测试集上系统评估拒识规则。

---

## 快速开始

### 1. 构建和安装 Android 应用

在 Android Studio 中选择 **File → Open**，打开含有 `settings.gradle` 的 [`FaceOsLab`](FaceOsLab/) 子目录（工程使用 Gradle `8.13`、AGP `8.13.2`、compileSdk `36`、minSdk `26`）。

也可在 Windows PowerShell 中直接命令行编译并安装调试版 APK：

```powershell
cd D:\face_identification_app\FaceOsLab
$env:ANDROID_HOME = 'D:\Android\Sdk'
$env:JAVA_HOME = 'D:\JDK'
.\gradlew.bat :app:assembleDebug --no-daemon
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

生成的 APK 位于 `FaceOsLab/app/build/outputs/apk/debug/app-debug.apk`。详细 Android 模块架构与操作说明见 [`FaceOsLab/README.md`](FaceOsLab/README.md)。

### 2. 复现离线建库、阈值校准与独立测试

在项目根目录（`run_experiments.sh` 所在目录）下运行：

```bash
export FACEOSLAB_PYTHON="$(command -v python3)"
"$FACEOSLAB_PYTHON" -m pip install numpy Pillow onnxruntime matplotlib

bash ./run_experiments.sh score .
bash ./run_experiments.sh calibrate .
bash ./run_experiments.sh test .
```

1. `score`：按 `enrollment-recipe.csv` 核对原图哈希并重建 5,727 人 EdgeFace 512 维模板库，再对旧评估集打分，保存候选身份、最高相似度与前两名分差。
2. `calibrate`：在校准集（119 注册 + 120 未注册）上网格搜索最高分阈值与最小分差，输出 `selected_rule.json`、`rule_comparison.csv` 及 3 张校准热力图。
3. `test`：固定选出的阈值规则，在全新独立测试集（300 注册 + 300 未注册）上推理并对比校准前后表现。

---

## 仓库目录与实验清单

| 路径 | 内容与用途 |
| :--- | :--- |
| [`FaceOsLab/`](FaceOsLab/) | Android Studio 原生 Java 工程根目录（内置 4 个 ONNX 模型与校准一致的 5,727 人 `edgeface-fp32.bin`）。 |
| [`run_experiments.sh`](run_experiments.sh) | 离线实验统一入口（支持 `score`、`calibrate`、`test` 三阶段）。 |
| [`build_edgeface_gallery.py`](build_edgeface_gallery.py) | 核对建库原图 SHA-256，提取 512 维归一化 EdgeFace 特征并输出 `edgeface-fp32.bin` 与建库报告。 |
| [`edge_reproduction.py`](edge_reproduction.py) | 共享 Python 推理模块（ONNX 加载、最大面积人脸选择、五点相似对齐、特征提取与二进制模板库读写）。 |
| [`select_edgeface_rejection.py`](select_edgeface_rejection.py) | 剔除重复图、分层划分校准/留出集并网格搜索最优拒识阈值。 |
| [`evaluate_fixed_rejection.py`](evaluate_fixed_rejection.py) | 校验模型、模板库与测试集哈希，在独立 300+300 测试集上对比固定规则。 |
| [`plot_rejection_heatmaps.py`](plot_rejection_heatmaps.py) | 从逐图分数生成正确识别率、误接受率与综合分热力图。 |
| [`enrollment-recipe.csv`](enrollment-recipe.csv) | 5,749 计划身份建库清单（实际成功入库 5,727 人，含 14 张同身份备选图与 22 项无有效检测框跳过记录）。 |
| [`evaluation_manifest.csv`](evaluation_manifest.csv) | 旧 600 张校准/留出照片清单（路径、身份、分组、来源与 SHA-256）。 |
| [`independent_test_manifest.csv`](independent_test_manifest.csv) | 新 600 张独立测试照片清单（300 张 LFW 另一张注册者照 + 300 张公开肖像未注册照）。 |
| [`reproduction-results/`](reproduction-results/) | 已保存的完整建库报告（`edgeface-build/`）、校准结果与热力图（`edgeface-product-results/`）及独立测试结果（`edgeface-independent-results/`）。 |

*(注：`enrollment_photos/`、`registered/`、`unregistered/`、`registered_test/`、`unregistered_test/` 等原始照片目录保留在本地工作区供复现脚本读取，已加入 `.gitignore` 以保持 Git 仓库轻量；真机相册快速测试样张位于 `FaceOsLab/test_samples/`。)*

---

## 离线独立测试结果摘要

校准集选出规则 **`0.412 / 0.00`**（最高余弦相似度 ≥ `0.412`，最小分差 `0.00`），在校准集上注册者正确识别 `119/119`，未注册者误接受 `1/120`；在留出集上正确识别 `168/179`，误接受 `1/180`。固定阈值后在全新 `300 + 300` 独立测试集上的表现如下：

| 规则 | 注册者正确识别 | 注册者错认 | 注册者拒识 | 未注册者误接受 (FPIR) | 综合分 `correct_rate × (1 − FPIR)` |
| :--- | ---: | ---: | ---: | ---: | ---: |
| **`calibration_selected`（0.412 / 0.00）** | **277 / 300（92.33%）** | 4 | 19 | 3 / 300（1.00%） | **91.41%** |
| `app_default`（0.520 / 0.06） | 238 / 300（79.33%） | 2 | 60 | 1 / 300（0.33%） | 79.07% |

Android 应用在启用 **FP32 内置 5,727 人实验库** 时默认采用本次校准规则 `0.412 / 0.00`（内置 `assets/gallery/edgeface-fp32.bin` 的 SHA-256 为 `a0bb1268...`，与上述实验完全一致）；仅匹配本机自行录入的模板时采用更严格的 `0.520 / 0.06`。
