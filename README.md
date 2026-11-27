# AgyRemoteAndroid (MVP)

解决手机端使用 Antigravity 远程连接 PWA 容易重载的问题，并内置 **Google Drive 静默直传 + 自动填入对话** 闭环的 Android 原生 App。

---

## 核心特性

1. **抗重载远程连接容器**
   - `MainActivity` 接管全部 `configChanges`（转屏、软键盘弹出、分屏、深色模式切换绝不重建 Activity）。
   - `WebView` 由 `MainViewModel` 持久化持有，禁用过度滚动回弹以防误触发下拉刷新。
   - 持久化 Cookie + DOM Storage，并在 `onPageFinished` / `onPause` 自动 `flush()`。
   - 清理默认 UA 中的 `; wv` 标记，降低 Google 登录页 `403 disallowed_useragent` 拦截概率。
   - 内置 **后台保活服务 (`KeepAliveService`)** 开关，切去微信/相册时保持进程活跃。
   - 支持 **多设备 URL 书签** 切换，并在 `AppPreferences` 中预留了 `AccountProfile` 多账号隔离扩展接口。

2. **Google Drive GMS 静默直传**
   - 基于 Google Play Services `AuthorizationClient` 仅申请 `drive.file` 最小权限，一次授权后续由系统账号静默续期。
   - 自动在 Drive 根目录查找或创建 `Antigravity-Inbox` 文件夹，文件自动加 `yyyyMMdd_HHmmss_` 时间戳防重名。
   - 支持 **拍照 / 相册多选 / 任意文件** 上传，也接入了 Android 系统 **「分享菜单」**（微信/相册直接分享给 `AgyRemote`）。

3. **自动交接闭环**
   - 上传拿到 `fileId` 与链接后，自动拼接提示词并尝试注入当前网页输入框（不自动发送，方便补充要求），同时自动复制到系统剪贴板兜底。

---

## 一、5 分钟配置 Google Cloud Console（必须步骤）

由于 App 直接调用 GMS 的 Google Drive 授权，Google 要求在 Google Cloud Console 中登记你的 App 包名和签名 SHA-1（**不需要**在代码中硬编码 Client Secret）：

1. 打开 [Google Cloud Console](https://console.cloud.google.com/)，创建一个新项目（或使用已有项目）。
2. 进入 **API 和服务 → 库**，搜索并启用 **Google Drive API**。
3. 进入 **API 和服务 → OAuth 同意屏幕**：
   - 选择 **External（外部）**，填写应用名称（如 `AgyRemote`）和你的邮箱。
   - 在 **测试用户 (Test users)** 中添加你手机上使用的 Google 账号邮箱。
4. 进入 **API 和服务 → 凭据 → 创建凭据 → OAuth 客户端 ID**：
   - 应用类型选择 **Android**。
   - 软件包名称填写：`com.agymac.agyremote`
   - **SHA-1 证书指纹**：
     - 如果你用本机或 GitHub Actions 打 Debug 包，运行以下命令查看本机默认 debug keystore 的 SHA-1：
       ```bash
       keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android | grep SHA1
       ```
     - *(注：如果使用 GitHub Actions 默认生成的 debug keystore，或者你想固定签名，建议在本地生成一次 `debug.keystore` 或上传后用 `apksigner verify --print-certs app-debug.apk` 读取 APK 的 SHA-1 填回 Console。)*

---

## 二、构建 APK 的两种方式

### 方式 1：GitHub Actions 云端自动构建（推荐，无需本地装 Android SDK）
1. 将 `AgyRemoteAndroid` 目录推送到你的 GitHub 仓库。
2. 在 GitHub 仓库页面点击 **Actions → Build Debug APK → Run workflow**。
3. 构建完成后在页面底部下载 `AgyRemote-debug-apk` 产物并安装到手机。

### 方式 2：本地构建（Android Studio 或命令行）
1. 用 **Android Studio** 打开 `/Users/x/Codes/AgyMac/AgyRemoteAndroid`，等待 Gradle 同步完成。
2. 连接手机（开启 USB 调试）直接点击 Run，或执行：
   ```bash
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

---

## 三、电脑端 Antigravity 配合配置

你的 2~3 台电脑无需安装 Google Drive 桌面端，只需在每台电脑的 Antigravity **Plugins Manager** 中登录 `gdrive` 插件对应的同一个 Google 账号即可。

手机端上传完成后，App 会自动填入类似内容：
```text
请通过 gdrive 插件读取我刚上传的文件：
- 文件名: 20261127_165012_screenshot.png
- 链接: https://drive.google.com/file/d/1abc.../view
```
直接点击发送，Antigravity 就会自动通过 `gdrive` 插件拉取该文件。
