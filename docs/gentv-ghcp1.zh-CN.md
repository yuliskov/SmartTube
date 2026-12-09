# SmartTube 的 GenTV GHCP 1 适配

这个分支把 SmartTube 作为普通、独立安装的 Android TV App 接入 GenTV 的 **Gen 插件 App 开发规范（GHCP 1）**。插件代码不会加载进 GenTV 进程，也不依赖 GenTV SDK、ADB 或官方服务。

## 提供的桌面内容

- 模板：宿主声明 `mediaGrid` 时使用 `media_grid`，最多 9 条“最近观看”；第 1 条为主卡，第 2–3 条为精选卡，第 4–9 条进入“更多视频 / 更早观看”列表卡。旧宿主自动回退 `media_row`（最多 6 条）。未播完条目保留播放进度，已播完条目也作为真实观看记录展示。
- 没有播放记录时显示一张不可点击的“暂无最近观看”文字卡，避免 GenTV 将空快照收起。
- 数据源：SmartTube 已保存在电视本地的播放状态，不在 GHCP 请求期间联网。
- 字段：视频标题、副标题、播放进度和同包播放动作。
- 点击卡片：GenTV 打开 SmartTube 的 `SplashActivity`，SmartTube 校验带 HMAC 的 `v:<id>:<signature>` 动作后继续播放。
- 图片：通过本包只读 `content://<包名>.gentv.images/cover/<videoId>` 提供。Provider 只接受 GenTV UID，只读取 SmartTube 已有的 Glide 磁盘缓存，600 ms 超时且单图不超过 2 MiB；不联网，缓存未命中时 GenTV 保留文字卡。
- 隐私：快照标记为 `personal`；展示许可由 GenTV 的“桌面内容 / Gen扩展”页面管理。

## GenTV 启用方式

1. 先安装 GenTV 和本分支构建的 SmartTube。
2. 在 GenTV 的“桌面内容 / Gen扩展”中允许 SmartTube。
3. 把 SmartTube 放到第一行；图标获焦后 GenTV 会按 GHCP 1 请求内容。

SmartTube 不增加第二个 GenTV 开关。Service 检查 Android 提供的 `Message.sendingUid` 及 UID 所属包名；私有卡片动作使用本机 HMAC 防伪。切换 SmartTube 账号/资料或 Service 销毁时会向当前 GHCP 会话发送 `INVALIDATE`，使宿主清除旧内容。

## 构建与检查

仓库要求 Android SDK 34，并使用项目自带的 Gradle Wrapper。本次本地单元测试与 APK 验证使用 JDK 11（旧版 Robolectric 在本机 JDK 17/21 下不兼容）。示例：

```sh
./gradlew :common:testStbetaDebugUnitTest :smarttubetv:assembleStbetaDebug
```

APK 输出在 `smarttubetv/build/outputs/apk/`。不同 flavor 的包名保持上游定义：beta 为 `org.smarttube.beta`，stable 为 `org.smarttube.stable`，F-Droid 为 `app.smarttube.fdroid`。

## GHCP 1 实现映射

| 协议要求 | 本分支实现 |
|---|---|
| 入口元数据 | `SplashActivity` 上声明 `PROTOCOL_MAJOR=1` 与 `CONTENT_SERVICE` |
| 发现 Service | exported、显式绑定的 `GentvHomeContentService`，action 为 `com.gentv.tv.home.BIND_CONTENT` |
| 请求/响应 | 后台 `HandlerThread` 处理 `what=1`，以相同 token 返回 `what=2` |
| 失效 | 授权或资料变化发送 `what=3`，随后清除回调 |
| 响应预算 | 只读取内存/本地偏好，不发起网络请求 |
| 内容上限 | `media_grid` 最多 9 项，回退 `media_row` 最多 6 项；标题、ID、副标题和分组均按 GHCP 1 上限清理和截断 |
| 动作边界 | 只接受同包 `SplashActivity` 和 HMAC 校验通过的 `v:<id>:<signature>`，不接收 Intent flags、任意 extras 或跨包目标 |
| 图片边界 | 只发送本包 `content://` URI；Provider 校验 GenTV UID，并只读取已有本地缓存 |

当前实现面向 Android 5.0/API 21 及以上的 GHCP 1 宿主。GenTV 自身在更旧 Android 上不会发现或绑定插件。
