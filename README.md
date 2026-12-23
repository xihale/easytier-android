# EasyTier Android (Native)

EasyTier 的原生 Android 客户端。纯 Kotlin + Jetpack Compose 实现 UI 与设备管理，通过 JNI 调用预编译的
EasyTier 核心引擎（`libeasytier_android_jni.so`），不依赖 Tauri / WebView。

## 功能

- 多网络配置管理：创建、编辑、启停，支持 TOML 导入 / 导出
- 系统级 VPN（TUN）接入，可与 SOCKS5 代理模式独立开关；SOCKS5 可一键生成 Clash
  路由片段（虚拟网段 + Magic DNS 后缀）
- Magic DNS：默认开启，浏览器直接用「主机名.网络名」访问组网设备（如 `xtop.xlan`），
  可在网络编辑器的高级设置里修改后缀或关闭；上游 DNS 独立页面配置（默认阿里 DoT，
  支持 DoT / DoH），按顺序故障转移
- 对等节点状态、速率与流量实时展示
- 开机自启、深浅色主题跟随系统
- 界面文案随系统语言切换（中文 / 英文）；Android 13+ 可在系统「应用语言」里单独指定

## 构建

要求 JDK 17+ 与 Android SDK（API 36）。仓库不含 `libeasytier_android_jni.so`：

- **CI / Release workflow**：按 `.github/actions/fetch-jni/jni-lock.json` 固定的 `jni-*` Release tag 与 SHA-256 摘要下载并校验预编译 `.so`，无需本地准备
- **本地构建**：先按下面「JNI 库版本管理」上传一次，或手动把 `.so` 放到
  `app/src/main/jniLibs/arm64-v8a/`（该目录不入库）

```bash
./gradlew :app:assembleDebug    # 调试包
./gradlew :app:assembleRelease  # 发布包（默认 debug 签名，见下）
./gradlew :app:testDebugUnitTest
```

仅包含 `arm64-v8a`。

## JNI 库版本管理

`.so` 构建后上传到本仓库的 Release（tag 以 `jni-` 开头，不会触发 APK 发布），CI 按 `.github/actions/fetch-jni/jni-lock.json` 中固定的 tag 和 SHA-256 校验后使用。
构建时 `patches/*.patch` 会自动应用到上游源码（如 `0001-magic-dns-dns-forward-servers.patch`：
Magic DNS 可配置上游转发服务器，支持 DoT/DoH）；上游改动后 patch 失效需同步更新。

**更新方式（二选一）：**

- **推荐**：GitHub Actions 页面手动运行 **JNI Build** 工作流，可在 `version` 输入框填上游核心版本或
  commit 作为标注；它会自动构建并上传为新的 `jni-*` Release，并在日志与 Release 说明中输出新的 `.github/actions/fetch-jni/jni-lock.json` 内容供提交更新
- **本地手动**：在本机能直连 `uploads.github.com` 时（必要时挂代理）：

```bash
# 1. 构建（在上游 EasyTier 克隆内）
cd easytier-contrib/easytier-android-jni && ../build.sh

# 2. 按约定命名资产并上传（版本号建议标注上游核心版本或提交）
SO=target/android/arm64-v8a/libeasytier_android_jni.so
cp "$SO" /tmp/libeasytier_android_jni-arm64-v8a.so
gh release create jni-<版本> --repo xihale/easytier-android \
  --title "JNI <版本>" --notes "EasyTier 核心 <版本/commit>，arm64-v8a"
gh release upload jni-<版本> /tmp/libeasytier_android_jni-arm64-v8a.so \
  --repo xihale/easytier-android --clobber
```

## 发布签名

CI 在 tag（`v*`）推送时自动构建并发布 Release APK。签名 Secrets 配置在 GitHub
Actions 的 `release` 环境（Environment）中：

| Secret | 说明 |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | keystore 文件的 Base64 |
| `SIGNING_KEYSTORE_PASSWORD` | keystore 密码 |
| `SIGNING_KEY_ALIAS` | key 别名 |
| `SIGNING_KEY_PASSWORD` | key 密码 |

**四个 Secrets 缺一不可**：缺失时 workflow 在解码步骤直接失败，Gradle 侧
`assembleRelease`/`bundleRelease` 也会报错，不会回退 debug 签名。

本地构建 release 包时通过环境变量提供同样的四项（`SIGNING_KEYSTORE_FILE` 为 keystore
路径，本地无需 Base64），例如：

```bash
export SIGNING_KEYSTORE_FILE="$HOME/.ssh/android/easytier-release.jks"
export SIGNING_KEYSTORE_PASSWORD=...
export SIGNING_KEY_ALIAS=easytier
export SIGNING_KEY_PASSWORD=...
./gradlew :app:assembleRelease
```

日常调试用 `assembleDebug` 即可，不受影响。

本机已用 direnv 自动加载：`.envrc` 会在进入仓库时 `source` 仓库外的
`~/.config/easytier/android-release.env`（首次需 `direnv allow`），所以 `assembleRelease`
无需手动 export；变量文件变更也会触发重新加载。Android Studio 等不经 shell 的启动方式
需在 IDE 的 Run Configuration 或系统环境中提供同样四个变量。

发布 APK Release 时，notes 请保留一句许可声明（LGPLv3 §4a 要求随副本附显著声明，应用内
「设置 → 关于 → 开源许可」已内置全文）：

> 核心引擎为 [EasyTier](https://github.com/EasyTier/EasyTier)（LGPL-3.0），以预编译
> `libeasytier_android_jni.so` 动态链接，对应源码见上游仓库（版本/commit 以 `jni-*` Release 标注为准）。

### 产物来源校验

Release 发布的 APK 与 `jni-*` Release 发布的 `libeasytier_android_jni-arm64-v8a.so` 除随附 `.sha256` 校验和外，均会在 GitHub Actions 构建时生成签名的 SLSA Build Provenance（GitHub Artifact Attestations）。下载产物后可使用 [GitHub CLI](https://cli.github.com/) 验证其确实由本仓库工作流构建：

```bash
# 校验 Release APK
gh attestation verify EasyTierAndroid-<version>-arm64-v8a.apk --repo xihale/easytier-android

# 校验 JNI 预编译库
gh attestation verify libeasytier_android_jni-arm64-v8a.so --repo xihale/easytier-android
```

## 致谢

- [EasyTier](https://github.com/EasyTier/EasyTier)：去中心化组网核心，遵循 LGPL-3.0。
  本应用通过其 `easytier-contrib/easytier-android-jni` 提供的 JNI 绑定调用引擎
  （预编译 `.so` 经本仓库 `jni-*` Release 分发）。
