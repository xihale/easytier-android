# EasyTier Android — DESIGN.md

> Design direction: **Calm Instrument** — Things 3 的清爽呼吸感与克制层级 + Linear / Flighty 的精细化遥测与等宽数据表达。
>
> 适用范围：Jetpack Compose (Material 3) 客户端，同时兼顾浅色 / 深色 / 跟随系统三套主题，以及中英文混排场景。

---

## 1. Visual Theme & Philosophy

EasyTier Android 是一款面向技术用户的 **Mesh VPN / P2P 异地组网工具**，它同时承载两类截然不同的心智：

1. **安静的管理界面**（网络列表、设置、编辑器）— 借鉴 **Things 3**：大留白、单一蓝色强调、清晰分组标题、标志性圆形勾选交互，把视觉噪音降到最低。
2. **精准的监控界面**（状态页、节点延迟、P2P/Relay 路由、流量速率）— 借鉴 **Linear / Flighty**：`0.5dp` 细分割线、严格三态语义色（绿 / 琥珀 / 红）、等宽等宽距数字（`tabular-nums` / `tnum`），一眼可读状态。

### 本次重构明确移除的旧问题
- ❌ **移除营销感渐变 Hero 横幅**：不再使用固定深蓝渐变 + 磨砂盾牌 + 背景连线装饰的 `ServiceHeroCard`。
- ❌ **移除“卡片汤”与过度分割线**：不再给每个条目单独套描边卡片，**也不再在每一行之间堆砌水平分割线**；改用**留白、行高节奏与轻表面明度差**建立层次（仅在必须区分的强语义边界保留极克制的分割线）。
- ❌ **移除彩色方块底图标**：不再给 `SettingRow` / `NetworkCard` 的每个图标垫 `36dp/42dp` 的半透明彩色圆角方块；改为干净的 `20dp` 线性图标。
- ❌ **移除简陋的导入/导出弹窗**：TOML 导入与导出提升为**独立全屏子页面**（含「导入 / 导出」切换、完整代码视图、实时校验与文件/分享操作）。
- ❌ **修复中文排版松散**：正文字距归零（`0.sp`），仅对大写英文字标保留微弱字距。
- ❌ **修复层级扁平**：建立明确的页面大标题（`28sp`）、分组标题（`13sp` Medium）、列表主标题（`16sp`）与等宽数据（`13–15sp` Mono）梯队。

---

## 2. Color Palette & Roles

### Accent（单一品牌强调色 — 克制使用）
主强调色只用于：**主开关激活态、选中网络勾选框、底栏当前项、FAB / 主操作按钮、链接、下行速率主线**。

| Token | Light（Things 3 灵感） | Dark（Linear 灵感） | 用途 |
| --- | --- | --- | --- |
| `primary` | `#2E7CF6` | `#5B9BFF` | 主强调色、选中勾选框、主按钮 |
| `primaryPressed` | `#1F68DB` | `#4385EB` | 按压态 |
| `primaryTint` | `rgba(46,124,246,0.10)` | `rgba(91,155,255,0.14)` | 极浅选中/激活底色 |
| `tertiary` (Uplink) | `#0D9488` | `#2DD4BF` | **仅用于**上行速率（tx）曲线与数值 |

### Canvas & Surfaces
浅色以纯净纸面感为主，深色为低眩光冷灰黑（非死黑 `#000`），仅用两到三层微差表面与细线分层。

| Token | Light | Dark | 用途 |
| --- | --- | --- | --- |
| `background` / `canvas` | `#F5F6F8` | `#0C0D10` | 页面底色（分组容器浮在其上） |
| `surface` | `#FFFFFF` | `#15171C` | 分组列表容器、顶部状态面板、弹窗 |
| `surfaceElevated` | `#FAFAFC` | `#1C1F26` | 搜索框、输入槽、按压反馈、标签底色 |
| `divider` / `outlineVariant` | `#E8EAF0` | `#232730` | `0.5dp` 组内细分割线、轻量描边 |
| `outline` | `#C7CBD4` | `#3A404D` | 未选中圆形勾选框边框、输入框聚焦外框 |

### Text
| Token | Light | Dark | 用途 |
| --- | --- | --- | --- |
| `onSurface` | `#181A1F` | `#F3F4F6` | 页面标题、网络名、节点名、主数值 |
| `onSurfaceVariant` | `#666B77` | `#8E95A2` | 副标题、说明、分组标题、协议次要信息 |
| `textTertiary` | `#9CA3AF` | `#5A606D` | 占位符、禁用项、极弱提示 |

### Semantic Status（严格语义，不作装饰）
| 语义 | Light 前景 / 底色 | Dark 前景 / 底色 | 用途 |
| --- | --- | --- | --- |
| **Online / P2P / Good** | `#16A34A` / `#DCFCE7` | `#34D399` / `#0D2F22` | 服务已连接、P2P 直连、延迟 `< 80ms` |
| **Connecting / Relay / Fair** | `#D97706` / `#FEF3C7` | `#FBBF24` / `#33250B` | 连接中、离线警告、中继节点、延迟 `80–199ms` |
| **Error / Bad / Destructive** | `#DC2626` / `#FEE2E2` | `#F87171` / `#331414` | 错误、超时、删除确认、延迟 `≥ 200ms` |

---

## 3. Typography & Numerics

- **UI 字体**：系统无衬线（中文跟随系统 Noto Sans SC / 苹方，英文可选 Inter / Roboto），字重集中在 `400` / `500` / `600` / `700`。
- **数据字体**：`Monospace` + `fontFeatureSettings = "tnum"`，**强制用于**：虚拟 IPv4/IPv6、端口、延迟 `ms`、丢包率 `%`、上/下行速率、累计流量、节点 ID、TOML 片段。
- **中文可读性**：正文 `letterSpacing` 一律 `0.sp`；最小字号 `11sp`（仅极少标签/底部导航），常规辅文 `12–13sp`。

| Role | Size / LineHeight | Weight | LetterSpacing | 用途 |
| --- | --- | --- | --- | --- |
| `pageTitle` | `28sp / 34sp` | Bold (700) | `-0.3.sp` | 顶层页标题（网络 / 状态 / 设置） |
| `heroMetric` | `24sp / 30sp` | SemiBold (600) | `-0.2.sp` (Mono/tnum) | 顶部状态面板虚拟 IP 或核心指标 |
| `sectionTitle` | `13sp / 18sp` | Medium (500) | `0.2.sp` | 分组标题（`onSurfaceVariant`） |
| `rowTitle` | `16sp / 22sp` | Medium (500) | `0.sp` | 网络名、节点名、设置项标题 |
| `body` | `14sp / 20sp` | Normal (400) | `0.sp` | 说明文案、对话框正文 |
| `subtitle` | `13sp / 18sp` | Normal (400) | `0.sp` | 网络状态副文案、设置项副标题 |
| `monoData` | `13sp / 18sp` | Medium (500) | `0.sp` (Mono/tnum) | IP、延迟、速率、路由代价 |
| `badge` | `11sp / 14sp` | Medium (500) | `0.2.sp` | P2P / Relay / 延迟胶囊 |
| `navLabel` | `11sp / 14sp` | Medium (500) | `0.sp` | 底部导航标签 |

---

## 4. Layout, Spacing & Shapes

- **栅格**：`4dp` 基础步进；页面水平外边距 `16dp`。
- **分组间距**：分组块之间 `20dp`（大留白建立呼吸感，而非靠厚边框）。
- **分组容器**：`RoundedCornerShape(16.dp)`，`surface` 底色，无阴影，可选极轻 `0.5dp` 外描边（浅色甚至可省略描边，靠 `#F5F6F8` 与 `#FFFFFF` 的明度差自然区分）。
- **极致去分割线原则（全应用通用，含 Bottom Sheet 与弹窗）**：
  - 所有页面、分组列表、Key-Value 详情列表、**Bottom Sheet 与对话框**默认**不绘制行间水平分割线或竖线**。
  - 优先靠 **充足留白**（`12–16dp` 垂直内边距、组间距 `20–24dp`）、**极轻表面明度差**（`#F5F6F8` 画布 / `#FFFFFF` 分组块 / `#F8F9FB` 内嵌指标槽）与**排版对齐**建立清晰秩序。
  - 仅在必须交代滚动边界或导航栏层次时允许极淡的 `0.5dp` 边线（如非必须，连边线也可省略）。
- **DNS 服务器行极简原则**：左侧保留清晰的拖拽排序手柄（支持上下调换顺序），中间展示等宽 DNS 地址，右侧轻量编辑/删除入口；**不展示** `UDP` / `DoH` / `DoT` 等冗余协议胶囊标签。
- **Bottom Sheet 表面纯净原则**：底部弹窗内**不套多层灰色底块**（避免灰框套白底发闷显脏），Key-Value 详情与指标区直接落在纯净 `surface`（浅色 `#FFFFFF` / 深色 `#15171C`）上，靠字号字重对比、等宽对齐与充足留白分层。
- **圆角体系**（全应用统一，不再混用 12/13/20/28）：
  - 分组容器 / 状态面板 / 弹窗：`16dp`
  - 按钮 / 输入框 / 内嵌小块：`12dp`
  - 状态胶囊 / 徽章 / FAB / 勾选框：`Full` (`CircleShape`)
- **无阴影原则**：除悬浮 FAB 与 Modal Sheet 外，所有列表、卡片、导航栏均 `elevation = 0.dp`。

---

## 5. Signature Components

### 5.1 Service Status Panel（取代原渐变 `ServiceHeroCard`）
- 扁平 `surface` 圆角面板（`16dp`），无渐变、无背景装饰线。
- 顶行：左侧 `8dp` 状态圆点（运行中在线绿、连接中/离线琥珀、未运行灰）+ 简洁状态文案（如「运行中 · 2/2 网络」/「未运行」）+ 右侧标准简洁 `Switch`。
- 运行态展开内容（`AnimatedVisibility`）：
  - 主行：等宽 `24sp` 虚拟 IPv4（如 `10.144.144.2`），点击复制。
  - 底行：3 列等宽轻量指标（节点数 / 上行累计 / 下行累计），以 `1dp` 竖线分隔，无多余图标背景。

### 5.2 Grouped Network List（取代散装 `NetworkCard`）
- 所有已保存网络放进**同一个** `surface` 分组容器，**不绘制行间水平分割线**，靠充足的行高（`64dp`）与左右对齐的留白建立秩序。
- 单行结构：
  - 前置：标志性 **`22dp` 圆形勾选框**（Things 3 风格，未选 `1.5dp` 描边，选中填充 `primary` + 弹性白勾），`48dp` 触控热区。
  - 中部：网络名称（`16sp` Medium，单行省略）+ 状态/IP/模式副文案（`13sp`，等宽显示 IP，在线绿色/错误红色/未运行灰色）。
  - 后置：简洁 chevron `›`（点击进入编辑；保留右滑编辑/左滑删除语义）。

### 5.3 Telemetry Peer List（Status 页）
- 本机节点信息与实时流量曲线各占一个 `16dp` 圆角 `surface` 面板。
- **流量面板**：极简双线面积图（下行 `primary`、上行 `tertiary`），无网格杂线，仅在下方并列两列 `Mono/tnum` 实时速率 + 累计流量。
- **对等节点分组列表**：所有 Peer 收纳进一个分组容器，**无行间分割线**，靠 `14dp` 垂直内边距与视觉对齐呼吸；每行：
  - 左：`7dp` 状态圆点（P2P 绿 / 公网蓝 / Relay 琥珀）+ 主机名 + 第二行等宽 IP 与路由类型（`P2P · udp` / `Relay (2)`）。
  - 右：紧凑延迟胶囊（如 `18 ms`、`142 ms`、`连接中`），颜色严格对应三态语义。

### 5.4 Grouped Settings List（Settings 页）
- 同一主题分组（网络 / 后台与休眠 / 外观 / 关于）共用一个 `surface` 容器，**无行间分割线**，用 `14–16dp` 垂直留白与清晰的组间距（`24dp`）分层。
- 移除 `36dp` 彩色底图标框，改为 `20dp` 单色线性图标（`onSurfaceVariant`），让标题、副标题和右侧值/开关成为焦点。

### 5.5 Bottom Navigation Bar & FAB
- 极简底部导航栏（3 项：网络 / 状态 / 设置），`surface` 底色 + 顶部 `0.5dp` `divider`，选中项 `primary` 图标+文字（浅色/深色均无沉重胶囊或仅极淡 `primaryTint`）。
- 网络页右下角：`56dp` 圆形或轻巧胶囊 `primary` FAB（`+`），带柔和主色微阴影，作为全应用唯一的悬浮元素。

### 5.6 TOML Import / Export Subpage（独立全屏子页面，取代旧弹窗）
- **无底栏全屏子页**：顶栏左侧返回箭头 + 标题「配置导入与导出」，右侧主操作按钮（导入态为「导入」，导出态为「分享」）。
- **分段切换**：轻量分段控制器切换 **`导入`** / **`导出`**。
- **导出视图**：
  - 顶部网络选择芯片/行（可切换导出指定网络或全部配置）+ 等宽文件名 `office-mesh.toml`。
  - 主体为占满剩余高度的柔和代码面板（`#F8F9FB` / 深色 `#1C1F26`，`16dp` 圆角，无多余外框），语法高亮 + 等宽字体。
  - 底部固定操作条：「复制文本」与「保存到文件」。
- **导入视图**：
  - 顶部快捷操作：「从文件选择 .toml」与「从剪贴板粘贴」。
  - 主体为全高可编辑等宽输入区，实时语法着色与行号（可选）。
  - 底部内联校验状态栏（绿点「格式有效 · 检测到 N 个网络」或红点具体行错误）+ 全宽主色「确认导入」按钮。

---

## 6. Motion & Haptics

- **原则**：克制、跟手、不拖沓。高频状态切换和列表滚动不做花哨装饰动画。
- **圆形勾选框**：填充色 `150ms` tween + 对勾缩放弹性 spring（`dampingRatio = 0.65f, stiffness = 500f`），触发轻震反馈。
- **服务面板展开**：`220ms` `FastOutSlowInEasing` 纵向展开 + 淡入。
- **数值更新**：速率、延迟、IP 使用 `tabular-nums`，数字变化时**宽度不抖动**。

---

## 7. Stitch Prompt Reference Summary

使用 Stitch 生成设计稿时，遵循以下核心描述：
- Mobile app (Android, 390×844 / 412×915), Chinese UI copy (`网络`, `状态`, `设置`, `运行中`, `对等节点`).
- Calm, serene, minimalist **Things 3** whitespace & grouped white rounded cards (`16px` radius) on `#F5F6F8` light canvas (and `#15171C` on `#0C0D10` dark canvas).
- Single disciplined blue accent `#2E7CF6` (no purple gradients, no glassmorphism, no heavy shadows, no dark-blue marketing banners).
- Clean `0.5px` hairline dividers inside grouped lists, circular checkboxes for networks, monoline icons without colored square backgrounds.
- Monospace tabular figures (`tnum`) for IPs (`10.144.144.2`), latency badges (`18 ms`), uplink/downlink speeds (`1.4 MB/s`, `420 KB/s`).
