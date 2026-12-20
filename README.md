# HyperPods HyperOS 4 适配修改说明

当前独立发行版：`4.0.0-AAP-W-HyperOS4`，`versionCode = 34`，应用包名 **`io.github.mo_setian.hyperpods`**，显示名称 **HyperPods HyperOS 4**。

本版改用独立应用包名及正式签名，用于二改版的独立分发。首次安装不能覆盖旧 `moe.chenxy.hyperpods`，应用设置需重新配置；先在 LSPosed 关闭旧模块，再启用新模块，勾选系统蓝牙、小米蓝牙扩展和系统界面，打开新应用配置设置后重启手机。不要同时启用两个版本。后续新包沿用同一签名并递增版本号，可覆盖升级。完整步骤见 [LSPosed 发布与迁移说明](docs/LSPosed发布说明.md)。

### 参考项目与致谢

- [Art-Chen/HyperPods](https://github.com/Art-Chen/HyperPods/tree/os3-dev)：本项目直接 Fork 自原作者的 `os3-dev` 分支，保留原作者版权与 GPL 许可。
- [LibrePods](https://github.com/librepods-org/librepods)：耳机协议、型号与能力表、部分图片、头部手势及姿态计算的实现或参考来源；具体版本、改编范围与署名见源码和下文记录。
- [Miuix](https://github.com/compose-miuix-ui/miuix)：Compose 设置界面控件。

### AirPods Max 2 适配（开发分支）

- 新增 AirPods Max 2（型号 `A3454`）机型与头戴单机形态；听音模式、对话感知、自适应音频、自适应音量与头部手势按 H2 能力开放，不显示单耳降噪、滑动调音和充电盒提醒。
- 头部追踪参考 PodTide 的 BuddySensorCodec：从 `0x0017` 的 `FIELD_DESCRIPTOR` 动态发现 `devmotion6` 服务；AirPods 5、Max 2、AirPods Pro 3 等新固件在发现前发送 `AllDescriptorsRequest` 探测，失败时有限重试。支持 32 字节以上的新姿态块、RemoteHID 输入报告与旧版固定偏移包。开放“允许关闭聆听模式”设置；头戴固件不回报 `ALLOW_OFF_OPTION` 时默认允许 Off，明确回报关闭时仍从集合移除 Off。
- 头部手势支持来电接听/拒接；可单独开启媒体控制，3 秒内连续两次点头或摇头触发播放/暂停、上一首/下一首或音量加减，动作可配置。开启后会持续读取头部运动，略增耗电；还可开启“屏幕关闭时暂停媒体手势”作为省电选项，亮屏后自动恢复。
- 头部追踪解析改为原地扫描并复用解析器，手势检测使用原始类型环形缓冲，减少每包分配和 GC；通知文件 URI 按进程缓存；应用进入后台时暂停设置页广播接收，诊断事件合并后批量写入。
- 单头戴的佩戴与对话感知按整机（任一杯传感器）判断，避免两路杯传感器不同步时误判摘机。协议按单电池处理：`04 00 04 00 04 00 01` 后接组件 `0x01` 的 12 字节电量包会镜像为左右两路，界面、通知和超级岛再折叠回一个整机电量；充电状态直接取自耳机电量回报。
- 通知、超级岛和低电量提醒统一使用“耳机 / Headphones”标签，不显示充电盒；超级岛大区只填左模块，避免伪造第二个电量。
- 电源与型号参考 [LibrePods PR #767](https://github.com/librepods-org/librepods/pull/767) 与 [PodTide](https://github.com/Stormlyd/PodTide) 的 A3454 配置；头部追踪协议改编自 PodTide 的 BuddySensorCodec（GPL-3.0）；AirPods Max 2 图片来自 LibrePods PR（GPL-3.0）。代码支持尚未在 Max 2 实机验证，首次使用请重点确认单电池、降噪/自适应切换、头部追踪与佩戴检测。

当前设置界面继续使用原生 Compose / Miuix，浅色纯白背景、蓝色强调，并支持深色模式与系统字体。首页通过连续滑块在通透、自适应和降噪之间调节，自适应范围内控制耳机原生强度；左右耳独立显示电量，耳机仓在线且电量有效时显示，图片使用各型号已有资源。均衡器和更多设置统一列表样式，设备信息与连接诊断位于关于页，状态同步重试位于模块状态下方；各页独立保留滚动位置，支持可中断的页面过渡与系统减少动画设置。最新设置逻辑修复及实机验收边界见 [LibrePods 功能对照与修复记录](docs/LibrePods功能对照审查.md)。

自适应降噪调节参考 [LibrePods 的设置更新方式](https://github.com/librepods-org/librepods/blob/89356c08cea3db0b6b54792d9329d09a87cc85fa/android/app/src/main/java/me/kavishdevar/librepods/presentation/viewmodel/AirPodsViewModel.kt#L370)：成功发送后保留滑杆新值，不再因 3 秒内没有对应回报而误报失败；诊断仍标记“已发送但未收到回报”，后续真实回报校正本地值。发送失败保留原值并明确提示，实际听音模式切换仍需耳机确认。

开发分支补齐 [连接稳定性与诊断修复](docs/连接稳定性与诊断修复.md)：隔离媒体路由回调及定时任务异常，防止通话期间自动续播，提示原生 Hook 失败，并补查空 UUID。首次功能配置补齐后使用轻量补请求，必要控制状态缺失时可手动重建控制通道，并保留同一音频连接的路由超时和重试任务；诊断区分读取、处理和写入故障，并记录 A2DP 状态变化。以上属于代码层面的修复，不代表已确认所有实机断连的原因。

开发分支新增 [耳机原生三段均衡器](docs/原生三段均衡器.md)：在“更多控制 → 音频 → 均衡器”通过下拉菜单选择推荐或自定义，仅自定义模式显示低、中、高三段滑杆及重置。协议参考 LibrePods；需要兼容耳机型号与固件，不使用手机端音效处理。

此前构建 `versionCode = 26` 整合 [PR #3](https://github.com/Mo-SeTian/HyperPods/pull/3) 的 AirPods 5 无线充电盒款单耳降噪兼容：仅在开关开启、原本处于降噪且从双耳佩戴变为单耳时，重申单耳权限并请求保持降噪；1 秒关联窗口内最多额外重试一次，不持续强制降噪。合并审查补齐“自动恢复等待确认时可主动切换模式”和“不覆盖对话感知”的边界；如收到耳机长按回报，也取消自动恢复。已发送但未回报的辅助设置保留本地值，详细状态放入诊断页，不在开关下长期显示等待提示；实际发送失败和降噪确认超时仍明确报告。PR 作者报告其单耳降噪实机测试通过，本次整合不扩大该结论至其他设备、固件或首次初始化场景，详见 [Issue #1/#2 修复记录](docs/Issue-1-2修复记录.md)。

此前构建 `versionCode = 25` 继续调整焦点通知和超级岛展开卡片：移除中间分隔线及其占位，名称和断开按钮区域的顶部间距最多缩减 8dp；按钮内部按文字实际高度测量，不缩小字体、不平移点击区域。底部系统手势短条保持不变，其他应用的通知样式不受影响。默认、1.3 倍和 1.6 倍字体的原生布局测量测试通过，小米实机最终效果仍需复测。

此前构建 `versionCode = 24` 对照 LibrePods `89356c0` 修复 Issue #1/#2：

- 替换错误的 AirPods 4 / AirPods 5 无线充电盒款图片，首页与超级岛不再复用 Pro 硅胶耳塞素材。
- 麦克风、长按模式缺少首次回报时，允许在控制连接在线的情况下手动选择；不虚构当前选项。提示音、滑动音量、单耳降噪等沿用 LibrePods 的发送后本地更新策略，明确标记尚未回报，保留实际写入失败提示。
- 对支持 `STEM_CONFIG` 的型号补发原生按压初始化，每次控制连接只成功发送一次。不擅自开启滑动、单耳降噪或其他用户设置。
- 滑动时长改为 LibrePods 的 `1/2/3` 协议值，修复默认档错误发送 `0`、最长档回报 `3` 被拒绝的问题；按压速度与长按时长仍为 `0/1/2`。
- 仅对 HyperPods 的手机超级岛共存布局消除可安全移除的多余左区；空间不足时保留系统布局，避免裁字。断开按钮启用完整字体行框，不调整其他应用通知。

来源、修复边界与真机复测清单见 [Issue #1/#2 修复记录](docs/Issue-1-2修复记录.md)。新耳机首次使用无需 iPhone 初始化、滑动与单耳降噪是否真正生效，以及小米系统插件运行时布局，仍需真机验证。

此前构建 `versionCode = 23` 包含以下审查修复：

- 单耳使用时，不再因另一只仓内耳机回报“待刷新”而关闭正常工作的控制通道；仓外耳机缺少有效电量时仍会请求恢复，不用缓存冒充新回包。
- 对话感知的手机端降音量和平滑恢复仅作用于当前 AirPods 输出路由；切到扬声器或其他耳机时丢弃旧恢复目标，不把旧音量写到新输出。
- 连接提示、超级岛展开卡片与普通通知统一优先使用设备别名，避免改名后部分卡片继续显示旧名称。
- UUID 延迟发现接收器注册到应用上下文，回调查询本次请求对应的蓝牙服务，避免服务重建后继续使用首次注册时的旧实例。
- 首页、“更多控制”和关于页按稳定分组拆分懒加载条目，保留现有导航、草稿和滚动恢复。首页与超级岛均按已识别型号选择资源，未知型号不冒充已知款式。

上述修复由自动化回归测试覆盖；HyperOS 4 的真实连接时序、输出路由切换与超级岛渲染仍需在手机覆盖安装并重启后验收。以下保留此前版本的功能与适配记录。

此前构建 `versionCode = 19` 包含 AirPods 5 普通款（A3531/A3532/A3533）与无线充电盒款（A3439/A3440/A3441）型号识别，接入本项目已有的听音模式、个性化音量、对话感知、自适应音频调节、按压/麦克风/提示音等控制；仅无线充电盒款开放滑动音量与滑动速度。型号与能力表对照 [LibrePods 89356c0](https://github.com/librepods-org/librepods/blob/89356c08cea3db0b6b54792d9329d09a87cc85fa/android/app/src/main/java/me/kavishdevar/librepods/data/AirPods.kt)。普通款四张独立 PNG 原样取自该提交的 [res-apple/drawable](https://github.com/librepods-org/librepods/tree/89356c08cea3db0b6b54792d9329d09a87cc85fa/android/app/src/main/res-apple/drawable)，无线充电盒款与上游能力表一致复用 AirPods 4 图像。

AirPods 5 首页不再回退到初代图片，超级岛与展开卡片根据协议回报的型号选择图标；型号晚于电量到达时立即刷新图标，不把缓存电量作为新低电量回报。新增型号以可选字符串传递，不改变电量/佩戴 Parcelable，也不改变其他型号的通知图标或原生 Hook。协议连接、固件回报、超级岛最终显示仍需 AirPods 5 实机验收，代码支持不等于全部功能已在实机验证。

### 头部手势与入睡暂停（新增，待实机验收）

- 设置的“更多控制”按型号能力显示“头部手势”和“入睡后暂停媒体”。AirPods Pro 2 的两款补齐上游的手势能力标记。旧型号或未知型号不新增不支持的入口。
- 头部手势默认关闭，选择保存在应用私有设置中，不写入耳机。开启后仅在电话来电、至少一只耳机确认佩戴且控制通道在线时采集姿态：点头发送接听请求，摇头发送拒接请求。采用 [LibrePods v1.0.4 手势识别](https://github.com/librepods-org/librepods/blob/v1.0.4/android/app/src/main/java/me/kavishdevar/librepods/utils/GestureDetector.kt) 的平滑、峰谷、速度及置信度逻辑，保留 GPL-3.0-or-later 归属说明；增加过期样本清理、混合轴/单向运动抑制、单次来电只执行一次等约束，不携带上游的界面、付费、音效或服务依赖。
- 来电处理借鉴 [LibrePods AirPodsService](https://github.com/librepods-org/librepods/blob/v1.0.4/android/app/src/main/java/me/kavishdevar/librepods/services/AirPodsService.kt)，使用同一组默认 alternate 姿态启停包和 Telecom 接听/拒接 API。监听系统电话状态并读取双卡聚合状态，不读取或记录电话号码。识别结束、摘下全部耳机、通话结束、关闭功能或断开时停止姿态流；5 秒没有有效姿态或 60 秒识别超时则退出本次识别。姿态包不逐帧广播诊断，避免高频 IPC。
- 通话控制在现有 LSPosed 蓝牙作用域内运行，使用蓝牙进程已有的 `READ_PHONE_STATE` 与 `ANSWER_PHONE_CALLS` 或 `MODIFY_PHONE_STATE` 权限；权限或服务不可用时在页面/诊断显示原因，不申请默认拨号器身份、不执行 root 提权。仅适配普通电话来电，不支持 Siri 或微信等第三方通话；不移植上游跨设备强制抢占、自动重连或音频路由切换。其他设备占用连接时可能不回报姿态，届时显示“未收到姿态数据”。
- 入睡暂停沿用 [LibrePods 设置协议](https://github.com/librepods-org/librepods/blob/v1.0.4/android/app/src/main/java/me/kavishdevar/librepods/presentation/screens/AirPodsSettingsScreen.kt#L520)：向 `SLEEP_DETECTION_CONFIG (0x35)` 写入启用 `0x01` / 禁用 `0x02`，由耳机固件检测入睡并暂停媒体，不在手机侧推断睡眠、启动定时器或自行恢复播放。需要兼容固件。成功写入后先更新开关并标为“已发送”，后续耳机回报覆盖本地值；发送失败不改变状态。此较新选项缺少回报不阻塞原有电量/设置初始化，也不自动修改耳机原有的配置。

自动化测试只覆盖协议字节、识别样本、通话状态/权限/生命周期以及设置交互；并不能替代目标 HyperOS 4 手机的真实来电、姿态数据与真实入睡验收。本次没有启用 ATT、听力辅助或心率功能。

此前构建 `versionCode = 17` 新增模块加载自检、数据回报时间和脱敏事件记录。在耳机首页的“连接诊断”可查看系统蓝牙、小米蓝牙和系统界面进程实际加载的构建版本；与当前 APK 不同则提示重启。未收到进程回报只说明本次自检没有响应，不等于模块未启用。原生 Hook 结果、通知接收器注册、系统界面插件加载分别报告，不把插件已加载当作所有 Hook 都成功。

首页区分蓝牙音频已连接、控制状态同步中和控制通道异常。左右耳及在线耳机仓显示各自最近有效电量回报时间，待刷新或通道故障时标注缓存；诊断页另显示佩戴回报时间。正常回报是事件驱动的，因此不设置固定时间失效，也不因数据时间较早而断开耳机。分量更新仅刷新对应组件时间，入仓、断开和待刷新记录不会把旧电量冒充新回报。

连接诊断只保留耳机首页入口，当前信息按模块、连接、数据回报和耳机设置分组；“诊断日志”独立页面集中查看最近异常和逐条事件，最新事件显示在前，返回时保留各页滚动位置。最近事件最多保留 40 条，记录控制连接、状态恢复、主耳切换、佩戴变化和设置发送/回报，在应用关闭时仍可接收并保留。可复制或通过系统分享面板分享文本诊断报告；仅保存和导出固定状态代码、设置项标识、构建版本与时间，不包含设备地址/名称、改名内容、序列号、密钥或原始协议包。新字段使用兼容的诊断 Bundle，不修改现有电量/佩戴 Parcelable 的格式。以上跨进程自检及耳机实际显示仍需安装并重启目标手机后验收。

此前构建 `versionCode = 14` 修复下拉通知卡片单行电量时耳机图标与分隔线重叠，双行内容恢复原间距。保留左右耳与耳机仓低电量提醒、独立阈值、两级提醒和跨重连去重，以及可选的对话感知手机端降音量与平滑恢复、设置操作反馈、回包时间与最近失败诊断、确认驱动初始化、同一控制连接内有限重试、四项按压/滑动/提示音设置，以及个性化音量与对话感知的即时本地更新。降低高音量目前禁用，独立 ATT 控制尚未实现。

通知卡片修复仅针对小米蓝牙扩展发送且 `miui.targetPkg` 为 HyperPods 的展开卡片。没有仓电量或提醒说明时，为标题区补足系统已有的 12dp 底部间距；有内容或视图被其他通知复用时恢复原值，保留更大的原始间距。未改变图标、电量、断开按钮、状态栏左右耳短岛或蓝牙控制。本版通过 140 项单元测试、Lint、Release 编译、原生边界测试和 16KB ZIP 对齐检查；实际系统显示及字体缩放仍需覆盖安装并重启手机后验收。

低电量提醒位于“更多控制 → 低电量提醒”，耳机与耳机仓默认开启，阈值默认 20%，可分别选择 10–50%（每档 5%）。左右耳独立判断，短时间内分批到达的信息合并为一次提示；达到阈值和 10% 各提醒一次，阈值为 10% 时只提醒一次。仅新收到的有效、在线且非充电电量参与判断，待刷新缓存不触发或重置提醒。每级收到高于对应阈值至少 5 个百分点的新电量后重新允许提醒，重连或重启不清空记录。

提醒沿用现有耳机通知卡片，并增加一次短暂强提示（接口异常时尝试普通文字 Toast），不增加第二条常驻通知、不播报、不改变音频或蓝牙连接。耳机仓离线时无法监测其实际电量。去重记录保存在小米蓝牙扩展的私有存储，以随机盐加硬件地址散列区分设备，不保存原始地址或名称；清除该应用数据会清空记录。实际低电量提示及系统跨进程显示仍需目标手机验收。

手机端降音量选项位于“更多控制 → 音频”，默认开启以兼容旧版行为。关闭它不会关闭耳机的对话感知，也不会写入耳机配置；开启时对话结束后约半秒内逐步恢复音量，用户手动修改则保留其选择。设置显示“已发送”不等于耳机已经确认；历史失败也不等于当前连接仍然故障。

## 1. 文档目的

本文档记录从上游 `Art-Chen/HyperPods` 的 `os3-dev` 分支适配到 Android 17 / HyperOS 4 的完整修改，重点解释：

- 原版本为什么在 HyperOS 4 上失效；
- 每处代码修改解决了什么问题；
- 为什么选择当前实现，而不是继续沿用 HyperOS 3 的逻辑；
- 已完成的实机验证，以及未来系统更新时需要重点复查的位置。

Fork 信息：

- 上游仓库：<https://github.com/Art-Chen/HyperPods>
- 当前 Fork：<https://github.com/Mo-SeTian/HyperPods>
- HyperOS 4 分支：`os4-dev`
- 当前版本：`4.0.0-AAP-W-HyperOS4`，`versionCode = 34`

## 2. 测试环境

本次适配和问题定位基于以下实机环境：

| 项目 | 信息 |
| --- | --- |
| 设备型号 | Xiaomi `2509FPN0BC` |
| 设备代号 | `popsicle` |
| Android | Android 17 |
| HyperOS | `OS4.0.0.23.XPBCNXM` |
| Build fingerprint | `Xiaomi/popsicle/popsicle:17/CP2A.260605.016/OS4.0.0.23.XPBCNXM:user/release-keys` |
| SoC | Qualcomm SM8850 |
| Hook 框架 | LSPosed |
| 耳机 | AirPods Pro |

分析时使用了 HyperOS 4 的以下系统组件：

- 蓝牙：`com.android.bluetooth`
- 蓝牙扩展：`com.xiaomi.bluetooth`
- 系统界面：`com.android.systemui`
- Bluetooth APEX 中的 `libbluetooth_jni.so`

## 3. 问题与修改总览

| 用户可见问题 | 根因 | 主要修改 |
| --- | --- | --- |
| AirPods 连接后蓝牙反复关闭、重启 | 旧 Socket 构造不兼容；后续又发现电量同步访问了已删除字段 | 适配 Android 17 `BluetoothSocket`；改用 `getAdapterService()`；增加异常边界 |
| 控制页无法切换降噪、通透等模式 | AAP Classic L2CAP 控制通道没有真正建立 | 反射匹配新版构造器，继续连接 PSM `0x1001` |
| 连接后没有超级岛 | 小米蓝牙扩展中的广播接收器注册依赖了不稳定的类加载/构造时机 | 在 `MiuiApplication.onCreate()` 后主动注册接收器 |
| 官方 AirPods 弹窗/超级岛与模块冲突 | HyperOS 4 新增官方 AirPods Fast Connect 处理链路 | 仅阻断官方 AirPods BLE 扫描入口，保留其他小米快连能力 |
| 系统界面控制卡片 Hook 失效 | HyperOS 4 调整了 SystemUI 插件对象和 ClassLoader 保存位置 | 同时兼容 OS4 新字段与 OS3 旧字段 |
| 系统提示 ELF 不符合 16 KB 对齐 | Native Hook 的 LOAD 段仍按 4 KB 链接 | 链接时设置 `max-page-size=16384` |
| 系统提示正在测试可调试应用 | Debug APK 的 manifest 带有 `debuggable=true` | 测试构建关闭 debuggable |
| Release 无法通过 R8 | KavaRef 引用了 Android 平台中不可用的反射类型 | 增加精确的 `-dontwarn` 规则 |
| Release 依赖本地手工签名 | 原工作流使用可选的第三方二次签名步骤 | 改为 GitHub Secrets 恢复 keystore，由 Gradle 直接签名 |

## 4. AAP L2CAP 控制通道适配

修改文件：

```text
app/src/main/java/moe/chenxy/hyperpods/pods/L2CAPController.kt
```

### 4.1 原来的问题

HyperOS 3 代码直接反射两个固定的 `BluetoothSocket` 构造器：

```kotlin
BluetoothSocket(
    type,
    auth,
    encrypt,
    device,
    port,
    uuid,
)
```

Android 17 的实际构造器在参数开头增加了 `BluetoothAdapter`，顺序变为：

```text
BluetoothSocket(
    BluetoothAdapter,
    BluetoothDevice,
    int,
    boolean,
    boolean,
    int,
    ParcelUuid,
    ...可能存在其他扩展参数
)
```

旧反射签名无法命中，AAP 通道没有建立，因此 UI 虽然能发送“切换降噪”的请求，实际并没有 Socket 可以把命令发给耳机。

### 4.2 当前实现

新代码不再假定构造器只有固定数量的参数，而是：

1. 枚举 `BluetoothSocket` 的所有声明构造器；
2. 匹配已经从实机日志确认的前七个参数类型；
3. 如果有多个候选，选择参数数量最少的一个；
4. 为 OS4 后续附加参数提供按类型生成的默认值；
5. 设置构造器可访问后创建 Socket。

关键参数含义：

```kotlin
0 -> BluetoothAdapter.getDefaultAdapter()
1 -> AirPods BluetoothDevice
2 -> 3       // TYPE_L2CAP，经典蓝牙 BR/EDR
3 -> true    // authenticated
4 -> true    // encrypted
5 -> 0x1001  // AirPods AAP PSM
6 -> AAP ParcelUuid
```

这里必须保留 `TYPE_L2CAP = 3`。Android 公共 API 中的某些 L2CAP 创建方式会走 LE 通道，而 AirPods AAP 控制需要的是经典蓝牙 PSM `0x1001`。

### 4.3 为什么不再递归重试

旧代码连接失败后会直接再次调用 `connectPod()`。这样会重复：

- 创建协程；
- 注册广播接收器；
- 启动媒体路由扫描；
- 创建 Socket 并再次连接。

当构造签名永久不匹配时，这不是“短暂网络重试”，而是无上限的失败风暴，可能拖慢或杀死蓝牙进程。

现在连接失败后会：

```kotlin
Log.e(TAG, "failed to connect to AirPods socket; stop retrying", error)
runCatching { socket.close() }
return@launch
```

也就是说，本轮连接失败会安全结束，下一次真正的耳机连接状态变化再触发新的连接流程。

## 5. 蓝牙重启崩溃修复

修改位置：`L2CAPController.setRegularBatteryLevel()`。

### 5.1 崩溃证据

AAP Socket 修通后，日志已经能够读取 AirPods 的型号、序列号和固件，随后蓝牙进程发生：

```text
java.lang.NoSuchFieldError:
com.android.bluetooth.a2dp.A2dpService#mAdapterService
```

崩溃调用链来自：

```text
onBatteryInfoReceived
  -> handleBatteryChanged
  -> setRegularBatteryLevel
  -> XposedHelpers.getObjectField(mContext, "mAdapterService")
```

因此，当时“蓝牙自动关闭重启”并不是 L2CAP 本身导致，而是通道成功后收到第一批电量数据，触发了旧字段访问。

### 5.2 OS4 变化

HyperOS 4 的 `A2dpService` 不再直接持有 `mAdapterService` 字段。该对象由新的父类结构管理，并通过 `getAdapterService()` 暴露。

### 5.3 兼容策略

当前代码优先使用 OS4 方法，失败时回退 OS3 字段：

```kotlin
val service = try {
    XposedHelpers.callMethod(mContext, "getAdapterService")
} catch (_: Throwable) {
    XposedHelpers.getObjectField(mContext, "mAdapterService")
}
```

外层再捕获 `Throwable`，原因是 Xposed 反射失败不一定只抛出 `Exception`，也可能抛出 `NoSuchFieldError` 等 `Error`。电量镜像属于增强功能，不应因为失败而终止整个 `com.android.bluetooth` 进程。

## 6. 超级岛接收器注册时机修复

修改文件：

```text
app/src/main/java/moe/chenxy/hyperpods/hook/MiBluetoothToastHook.kt
```

### 6.1 原来的注册方式

原模块在 `MiuiBluetoothNotification` 的构造 Hook 回调中注册 HyperPods 广播接收器。这个方案隐含两个条件：

1. YukiHookAPI 使用的 ClassLoader 能找到该类；
2. 模块安装并注入后，该类还会再次执行构造函数。

HyperOS 4 的蓝牙扩展包含插件化和延迟加载机制，这两个条件不再稳定。结果是 `com.xiaomi.bluetooth` 虽然被注入，但模块接收器可能没有注册，所以 `com.android.bluetooth` 发出的连接广播无人处理。

### 6.2 新的注册方式

现在 Hook 蓝牙扩展应用的生命周期入口：

```kotlin
"com.android.bluetooth.ble.MiuiApplication".toClass().method {
    name = "onCreate"
    emptyParam()
}.hook {
    after {
        registerHyperPodsReceiver(this.instance as Context)
    }
}
```

这样可以在真实 Application Context 已经可用后注册，并避免把注册动作完全绑定到某个后续业务类是否被加载。

同时保留：

- `appContext` 已可用时的立即注册；
- 原 `MiuiBluetoothNotification` 构造路径作为旧系统兼容后备；
- `receiverRegistered` 防止同一进程重复注册。

接收器处理四类模块内部事件：

| Action | 用途 |
| --- | --- |
| `chen.action.hyperpods.podconnecting` | 显示 AirPods 连接超级岛 |
| `chen.action.hyperpods.sendstrongtoast` | 显示耳机/充电盒电量超级岛 |
| `chen.action.hyperpods.updatepodsnotification` | 更新常驻耳机通知 |
| `chen.action.hyperpods.cancelpodsnotification` | 取消耳机通知 |

## 7. 屏蔽 HyperOS 4 官方 AirPods 快连

### 7.1 冲突来源

HyperOS 4 的 `Bluetooth Extension` 已新增官方 AirPods 支持，主要链路包括：

```text
Apple BLE Manufacturer Data (Company ID 76)
  -> MiuiAirPodsFastConnectHelper
  -> airpodsRepository
  -> MiuiFastConnectActivity / Controller
  -> 官方连接弹窗和超级岛
```

实机日志中的典型标签包括：

```text
MiuiAirPodsFastConnectHelper_Plugin
MiuiAirPodsFastConnectController_Plugin
```

官方链路与 HyperPods 同时识别同一副 AirPods，并同时管理弹窗、超级岛和电量状态，会造成状态竞争。实机表现是官方和模块两边都可能无法正常展示。

### 7.2 当前屏蔽点

反编译确认 `b1.d.U(ScanResult)` 是官方 AirPods BLE 扫描数据的入口。因此模块把该方法替换为空实现：

```kotlin
"b1.d".toClass().method {
    name = "U"
    param(ScanResult::class.java)
}.hook {
    replaceUnit {
        Log.v("Art_Chen", "Blocked official HyperOS AirPods fast-connect scan")
    }
}
```

选择这个位置的原因：

- 足够靠前，可避免官方仓库状态、弹窗和超级岛继续运行；
- 只针对官方 AirPods Helper；
- 不需要关闭整个 `com.xiaomi.bluetooth`；
- 不影响 HyperPods 自己的经典 L2CAP/AAP 控制；
- 不屏蔽普通小米耳机或其他设备的 Fast Connect。

注意：`b1.d` 是系统 APK 中的混淆类名。升级到新的 Bluetooth Extension 版本后，这是最需要重新反编译核对的 Hook 点之一。

## 8. SystemUI 插件 ClassLoader 适配

修改文件：

```text
app/src/main/java/moe/chenxy/hyperpods/hook/SystemUIPluginHook.kt
```

HyperOS 的控制中心组件不一定由 SystemUI 主 ClassLoader 直接加载。模块必须拿到 `miui.systemui.plugin` 的 ClassLoader，才能继续加载 `DeviceCardHook`。

HyperOS 3 使用：

```text
PluginInstance.mPluginFactory
  -> mClassLoaderFactory
  -> get()
```

HyperOS 4 使用：

```text
PluginInstance.pluginData
  -> context
  -> getClassLoader()
```

包名读取也从旧的 `getPackage()` 迁移到了 `getPackageName()`。当前实现先走 OS4 路径，再通过 `runCatching/getOrElse` 回退 OS3，避免为了支持新系统而破坏旧分支兼容性。

## 9. 16 KB Page Size 兼容

修改文件：

```text
app/src/main/cpp/CMakeLists.txt
```

HyperOS 4 的兼容性检查指出：

```text
lib/arm64-v8a/libhyperpods_hook.so: LOAD 区段未对齐
```

原库的 ELF LOAD 段对齐为 `2**12`，即 4 KB。现在给链接器增加：

```cmake
target_link_options(${CMAKE_PROJECT_NAME} PRIVATE
    "-Wl,-z,max-page-size=16384")
```

重新构建后，arm64 库的所有 LOAD 段均为：

```text
align 2**14
```

即 16 KB，同时仍可在 4 KB page size 设备上加载。

APK 还使用以下命令验证 ZIP 内 native library 对齐：

```bash
zipalign -c -P 16 -v 4 HyperPods.apk
```

## 10. 构建与版本调整

修改文件：`app/build.gradle.kts`。

### 10.1 版本

```kotlin
versionCode = 14
versionName = "3.0.0-AAP-W-HyperOS4"
```

提升 `versionCode` 是为了允许系统把新包识别为可覆盖升级版本；新的 `versionName` 明确区分 HyperOS 3 与 HyperOS 4 构建。

### 10.2 不可调试标记

Debug 构建也设置：

```kotlin
isDebuggable = false
```

原因是 HyperOS 4 会对可调试应用显示醒目的兼容性警告。代价是 `BuildConfig.DEBUG` 同样会变为 `false`，依赖它的详细调试日志不会输出。后续若需要长期维护测试日志，建议新增独立的 `buildConfigField`，不要再依赖 `BuildConfig.DEBUG`。

### 10.3 R8 兼容

Release 首次构建时，R8 报告 KavaRef 引用：

```text
java.lang.reflect.AnnotatedType
```

Android 运行时不提供该 Java SE 类型，且这里只是可选反射能力。根据 R8 生成的最小规则，在 `app/proguard-rules.pro` 中加入：

```proguard
-dontwarn java.lang.reflect.AnnotatedType
```

该规则只压制这个明确的缺失类型，不使用宽泛的 `-ignorewarnings`，避免隐藏其他真实依赖问题。

## 11. GitHub Actions 与正式签名

修改文件：`.github/workflows/build.yml`。

工作流触发条件：

- 推送到 `os4-dev`：构建并上传签名 Release APK；
- 向 `os4-dev` 提交 Pull Request：构建 Debug APK，不读取发布密钥；
- 手动 `workflow_dispatch`：构建签名 Release APK；
- 推送 `v*` 标签：构建 APK 并创建 GitHub Release。

产物命名为 `HyperPods-版本名-MD5前8位.apk`，版本名自动读取构建元数据，MD5 在 APK 构建、签名完成后计算。Debug 构建在版本名后附加 `-debug`，便于区分。

Actions 使用 `actions/upload-artifact@v7` 的 `archive: false` 直接上传单个 APK，下载后无需解压 ZIP。标签发布也使用相同的 APK 文件名，不再使用长提交 SHA 作为产物名。

短 MD5 仅用于识别构建，不替代完整文件校验或 APK 签名验证。新增 Git 提交说明统一使用简体中文，历史提交保持不变。

签名流程：

```text
GitHub Secret: SIGNING_KEY
  -> Base64 解码到 $RUNNER_TEMP
  -> 通过 -PKEYSTORE_* 参数交给 Gradle
  -> apksign 插件在 packageRelease 阶段直接签名
  -> 上传已签名 APK
```

需要的 Secrets：

| Secret | 说明 |
| --- | --- |
| `SIGNING_KEY` | JKS 文件的单行 Base64 |
| `ALIAS` | 私钥别名 |
| `KEY_STORE_PASSWORD` | 密钥库密码 |
| `KEY_PASSWORD` | 私钥密码 |

keystore 和密码不能提交进仓库，并且必须离线永久备份。丢失同一签名私钥后，新 APK 无法覆盖安装旧版本。

## 12. 适配过程与测试版本

### test3

- 目标：阻止错误 Socket 重试导致蓝牙反复异常；
- 结果：蓝牙不再闪退，但 AAP 通道仍未建立；
- 日志发现：Android 17 构造器参数顺序与初始假设不同。

### test4

- 目标：匹配实际 Android 17 Socket 构造器、增加 16 KB 对齐、调整超级岛接收器；
- 结果：AAP 通道成功建立并读出设备信息；
- 新问题：收到电量数据后访问 `mAdapterService`，导致 `NoSuchFieldError` 和蓝牙进程重启。

### test5

- 目标：改用 `getAdapterService()` 并为电量同步增加异常保护；
- 结果：蓝牙稳定，耳机控制页面和降噪切换正常。

### test6

- 目标：屏蔽 HyperOS 4 官方 AirPods Fast Connect，并固定模块超级岛注册时机；
- 实机结果：
  - 官方 AirPods 弹窗/超级岛成功阻断；
  - HyperPods 超级岛正常弹出；
  - 降噪、通透等控制功能正常；
  - 蓝牙保持稳定。

test6 的实机结果构成当前 `os4-dev` 的功能基线。

## 13. 验证方法

### 13.1 构建

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

### 13.2 APK 元数据

```bash
aapt dump badging HyperPods.apk
```

需要确认：

- `versionCode='6'`；
- `versionName='3.0.0-AAP-W-HyperOS4'`；
- 不存在 `application-debuggable`；
- 包含目标 ABI。

### 13.3 签名

```bash
apksigner verify --verbose --print-certs HyperPods.apk
```

### 13.4 16 KB 对齐

```bash
zipalign -c -P 16 -v 4 HyperPods.apk
llvm-objdump -p libhyperpods_hook.so
```

ELF LOAD 段应显示 `align 2**14`。

### 13.5 实机功能回归

每次系统或蓝牙扩展更新后，至少验证：

1. AirPods 连接不会导致蓝牙关闭或重启；
2. 能进入控制页面；
3. 降噪、通透、关闭模式可以实际切换；
4. 入耳检测正常；
5. 左右耳和充电盒电量更新；
6. 官方 AirPods 快连不再出现；
7. HyperPods 超级岛正常出现；
8. 控制中心耳机卡片正常加载；
9. 断开、重连和重启手机后功能仍正常。

## 14. 后续维护重点

HyperOS 更新后优先检查以下位置：

1. `BluetoothSocket` 构造器前缀和附加参数；
2. `A2dpService.getAdapterService()` 是否仍存在；
3. 官方 AirPods Helper 的混淆类名 `b1.d` 与扫描方法 `U(ScanResult)`；
4. `MiuiApplication` 和 `MiuiBluetoothNotification` 的包名及加载时机；
5. `PluginInstance.pluginData.context` 的 SystemUI 插件 ClassLoader 路径；
6. Bluetooth APEX 中 Native Hook 目标函数的签名；
7. APK 中所有第三方 `.so` 的 16 KB 对齐状态。

建议每次只更新一个 Hook 点，并先确认日志中的类、方法和字段真实存在，再进行实机测试。蓝牙服务属于系统关键进程，所有非关键增强路径都应设置异常边界，避免单个 Hook 失败导致整个蓝牙栈重启。
