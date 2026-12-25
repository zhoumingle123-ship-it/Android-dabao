# 自嘲熊安卓桌宠（JokeBear Android Pet）

参考 `KuroCat-v5.2.7-android.apk` 的悬浮窗与前台保活机制实现的**纯原生 Kotlin 轻量级安卓桌面宠物**（不内嵌 WebView，内存更低、启动更快、更省电）。

## 功能特点

- **8 种自嘲熊 2D 帧动画（透明底 PNG）**：
  - 自动轮播池：`待机 (IDLE)`、`打字 (TYPE)`、`喝水 (SIP)`、`吃汉堡 (SNACK)`、`休息睡觉 (REST + 动态 zZ)`
  - 系统联动 / 交互状态：`冒汗 (SWEAT)`、`被拎起拖拽 (DRAG)`、`被戳害羞 (POKE)`
- **桌面手势互动**：
  - 单击戳一戳 → 害羞脸红反应，约 2.2 秒后恢复
  - 拖拽移动 → 切换“拎起”摇晃动画，松手自动贴边微吸附并记住坐标
  - 长按弹出快捷胶囊菜单 → 切换动作、开启穿透、关闭桌宠
- **系统状态联动**：
  - 充电中 → 自动切换为惬意休息状态
  - 电量 ≤ 20% 且未充电 → 自动切换为焦急冒汗状态
- **穿透锁与通知栏快捷控制**：
  - 开启“锁定点击穿透”后完全不遮挡其他 App 点击
  - 下拉通知栏一键 **解锁穿透 / 显示隐藏 / 关闭桌宠**
- **外观自定义**：大小（50%–180%）、透明度（30%–100%）、固定单个动作或自动轮播

## 目录结构

```text
自嘲熊安卓桌宠/
├── .github/workflows/build-apk.yml   # GitHub Actions 自动打包 Debug APK
├── preview/
│   ├── index.html                    # 电脑端透明底帧动画预览页
│   └── sprites/                      # 16 张透明底 256×256 PNG 帧
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/sprites/           # 安卓端加载的 16 张透明帧素材
│       ├── java/com/jokebear/pet/
│       │   ├── MainActivity.kt       # 设置页 + 实时预览 + 权限引导
│       │   ├── PetOverlayService.kt  # 前台保活服务 + WindowManager 悬浮窗 + 快捷菜单
│       │   ├── PetOverlayView.kt     # 原生 ImageView/Canvas 帧动画与呼吸/zZ 特效
│       │   ├── PetState.kt           # 8 种状态定义
│       │   ├── PetPreferences.kt     # 本地配置与坐标持久化
│       │   └── BatteryStateMonitor.kt# 电量/充电广播监听
│       └── res/                      # 布局、主题、图标、通知小图标
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

## 电脑端预览素材

直接用浏览器打开 `preview/index.html`，即可在棋盘格透明背景上查看全部 8 种动作、调节大小/透明度、点击戳一戳与拖拽体验。

## 打包为可安装 APK（两种方式）

### 方式一：GitHub Actions 云端打包（推荐，免装 Android Studio）
1. 在 GitHub 新建一个仓库，把本目录（`自嘲熊安卓桌宠/`）全部文件推送到 `main` 分支。
2. 打开仓库的 **Actions** 页面，等待 `Build JokeBear Android APK` 工作流跑完。
3. 在运行结果的 **Artifacts** 中下载 `JokeBearPet-debug-apk`，解压即可得到 `.apk` 安装包。

### 方式二：Android Studio 本地打包
1. 用 Android Studio 打开本目录。
2. 等待 Gradle Sync 完成（自动下载 Gradle 8.x 与 Android SDK 35）。
3. 点击菜单 **Build → Build Bundle(s) / APK(s) → Build APK(s)**。

## 替换素材说明

所有帧动画素材均为 `256×256` 透明底 PNG，保存在：
- 归档源文件：`D:\Antigravity\桌宠开发\image\自嘲熊\frames\`
- 安卓运行时：`app/src/main/assets/sprites/`
- 电脑预览页：`preview/sprites/`

如需替换为自己绘制或新生成的素材，保持同名覆盖并重新打包即可。
