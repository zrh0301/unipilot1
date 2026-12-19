# 微信 chatbot 接入调研：UniPilot 手机事务入口

调研日期：2026-12-03。只读查阅公开官方文档、官方仓库和项目 README；没有安装、扫码绑定、登录、发送消息或读取用户聊天记录。下面的“支持”区分协议/源码证据与实际账号验收，不能视作已经接通。

## 1 最重要的新结论

**现在存在腾讯官方的微信智能体通道 `Tencent/openclaw-weixin`，不能再笼统写“个人微信完全没有官方机器人接入”。** 它适合作为 UniPilot 的微信单聊文字入口候选。传统微信 OpenSDK 的分享能力与这个新机器人通道是两回事。

当前官方实现明确声明单聊 `chatTypes: ["direct"]`；不能因为协议类型中出现 `group_id` 就声称已经支持任意微信群。消息类型包括文本、图片、语音、文件、视频；有引用消息字段，但本次没有找到合并转发聊天记录的节点解析接口，也没有任意个人聊天历史读取接口。

推荐优先级：

1. **微信官方 Weixin ClawBot 单聊文本试接**：用户从手机向自己已绑定的机器人发一句话，或复制必要消息发给它，进入日程草稿流程。
2. **Android 本地粘贴/主动分享与截图导入作为通用后备**：最少依赖平台资格；截图需 OCR 且结果确认，不能假设微信每种消息都支持系统分享给第三方 App。
3. **企业微信智能机器人**：有真实双向 API 与 WebSocket，适合已有企微环境的团队或学校试点，但不能当作普通微信个人聊天机器人。
4. **公众号**：有成熟消息回调，但开发主体、账号权限、客服窗口和用户触达方式另验；现阶段不必同时搭建。
5. **非官方个人号 Hook/RPA**：不作为竞赛主链与长期产品基础，版本兼容、账号、桌面常驻和维护都构成实际风险。

“日常只用手机”可成立，意味着用户发消息和确认都在手机；机器人接收服务仍需持续运行。不能将“手机操作”说成系统无需任何网关或后台运行环境。

## 2 官方 Weixin ClawBot：证据与 Java 路径

### 2.1 已核实出处、版本与许可

- 官方仓库：https://github.com/Tencent/openclaw-weixin
- 官方 README：https://github.com/Tencent/openclaw-weixin/blob/main/README.md
- 官方协议文档：https://github.com/Tencent/openclaw-weixin/blob/main/docs/protocol.md
- 消息类型：https://github.com/Tencent/openclaw-weixin/blob/main/src/api/types.ts
- 通道能力声明：https://github.com/Tencent/openclaw-weixin/blob/main/src/channel.ts
- 许可证：https://github.com/Tencent/openclaw-weixin/blob/main/LICENSE （MIT，已读取）
- npm 元数据：https://registry.npmjs.org/@tencent-weixin%2fopenclaw-weixin/latest

本次读取的 main commit 为 `ffc7ae1686e84da944579af37f4fbef522183688`，提交日期 `2026-11-20T09:29:07Z`。main README涉及 `3.0.0-beta` 的绑定与消息处理改动；本次 npm `latest` 返回 `2.4.10`。**不能把 main 上的绑定、缓存和消息恢复细节全说成稳定版 2.4.10 已发布能力。** 实施时固定版本或 commit，与对应文档核对。

官方插件使用 Node.js/TypeScript；README列 Node.js >=22.13.0，npm peer dependency 为 OpenClaw >=2026.5.12。它们是官方插件运行时要求，不代表线上的微信协议只能由 Node.js 实现。

### 2.2 可以研究 Java 直接适配，不必引入完整 OpenClaw Agent

官方 `docs/protocol.md` 明确给出了 JSON over HTTPS 接口：

- 默认 API base 为 `https://ilinkai.weixin.qq.com`。
- 二维码获取和状态查询用于绑定，成功后获得 bot 凭据等信息。
- `POST /ilink/bot/getupdates`：长轮询获取新消息，维护返回的 `get_updates_buf` 游标。
- `POST /ilink/bot/sendmessage`：发送消息。
- 还列出上传媒体、配置、输入中状态等接口。
- 认证使用对应请求的 `AuthorizationType: ilink_bot_token` 与 `Authorization: Bearer <bot_token>` 等头。

因此，**技术上可以用 Java HTTP 客户端实现独立适配器，将统一的消息对象交给 UniPilot；无须让 OpenClaw 承担排程、文件访问或调用任意工具。** 这属于依据公开协议设计的接入路径，目前未做 Java 互操作测试，不称为已可运行的官方 Java SDK。

协议文档本身特别说明：它基于当前客户端代码，区分字段、客户端行为与集成建议，不是完整服务器契约；未描述的服务端权限、配额、生命周期需要单独验证。不要以开源客户端存在为依据承诺无限调用、任意收件人或全部账号一定可用。

### 2.3 单聊、消息和转发边界

官方 `src/channel.ts` 的声明为 `chatTypes: ["direct"]`。`group_id` 只是类型表面，官方协议文档明确提醒不能据此推断插件功能。

`MessageItemType` 列出：`TEXT / IMAGE / VOICE / FILE / VIDEO / TOOL_CALL_START / TOOL_CALL_RESULT`。`MessageItem` 还有 `ref_msg`，其引用结构含原消息内容、标题、server message ID和部分文本信息。

可作为首版承诺的最小范围：

- 用户直接发送文字，例如“12 月 8 日 19:00 在图书馆开会，提前 20 分钟提醒”。
- 复制必要聊天文字后发给机器人，形成可编辑草稿。
- 图片、语音和文件作为后续格式，分别验收媒体获取、OCR/转写、大小限制、错误状态。
- 引用回复只有平台实际返回的上下文可用；不能自动补全从未接收过的消息。

不能作为当前承诺：

- 自动进入所有微信课程群并监听。
- 读取账号的完整历史聊天。
- 将“合并转发聊天记录卡片”自动展开为全部原始消息、发送人和时间。
- 把引用 `ref_msg`、一批连续消息或多张图片等同于合并转发节点 API。

如果用户只发来聊天记录卡片标题或不支持的类型，应明确提示复制必要文字或截图；不能仅凭卡片摘要生成截止时间。

### 2.4 绑定、回复与主动提醒的边界

官方 README支持扫码并由用户确认授权。本次 main 文档区分 self bind 与 other-owner bind，后者涉及额外实名授权；官方说明该实名路径需已有微信支付实名认证的账号。这个要求不能泛化为所有版本、所有绑定方式一律相同。用户实际账号是否开放相关能力、对应客户端版本与可见入口，仍需小规模验收。

`sendmessage` 文档建议回复时带回入站 `context_token`。源码缺失 token 时可能仍尝试发送，但协议文档明确指出这不证明服务器一定接受。**本次未找到足以承诺固定 24/48 小时窗口或任意时刻无限主动提醒的官方依据。** 不应把公众号客服窗口直接套用给 ClawBot。

所以微信机器人首版负责新增草稿及短会话确认；准时提醒仍由 Android AlarmManager/Notification 管理。未来若想机器人额外通知，再按锁定版本和真实账号验证可发送条件，不以它替代手机提醒。

### 2.5 引入官方插件时的数据留存风险

main README描述了默认本地 quote cache：文本 30 天、每账号最多 10,000 条；媒体 7 天、每账号 256 MiB、单文件 25 MiB。它还描述了保存待处理/中断原始消息及游标的入站 journal。

这不是本项目已启用的设置，而是选用插件时应核查的默认行为。完整机器人框架可能存原始消息、附件与会话历史；接入后不能继续笼统宣称“转发原文从不落盘、从不进入服务器”。若做 Java 最小适配器，应自己明确短期缓冲、设备领取后的清理、幂等和故障恢复规则，不无条件保留完整聊天片段。

## 3 企业微信：旧 webhook 与新智能机器人必须分清

### 3.1 旧群 webhook 是消息推送

官方页面：https://developer.work.weixin.qq.com/document/path/91770

页面现名为“消息推送配置说明”，导航标明“消息推送（原‘群机器人’）”。它是向特定 webhook HTTP POST 内容、在群中展示消息的接口，不能靠这个 webhook 接收用户发来的任意群聊。

### 3.2 智能机器人支持双向消息与长连接

- 接收消息：https://developer.work.weixin.qq.com/document/path/100719
- 长连接：https://developer.work.weixin.qq.com/document/path/101463

本次成功读取两页，均标最后更新 `2026/10/10`。

官方接收说明支持：群里@或单聊文本、图文混排、引用；单聊图片、语音、文件和视频。回调有唯一 `msgid`，用于幂等排重；支持类型和单聊/群聊差别应按具体文档实现。

WebSocket 模式地址为 `wss://openws.work.weixin.qq.com`，使用 BotID/Secret订阅；支持消息回调、事件、回复、模板卡片、主动推送等。官方说明不需要公网可访问的回调 URL，但需要心跳与断线恢复。**每个机器人同时仅一个有效长连接，新连接会踢掉旧连接**，不能让每部学生手机同时登录同一个 bot 来规避网关。

长连接文档当前列出的官方 SDK 是 Node.js/Python；协议公开，Java可另行适配，但未完成构建验收。它工作在企业微信身份和管理体系下，需要实际可配置的企业/学校环境和授权；不能据此保证普通微信用户直接把个人聊天转发给企微内部机器人。

当前接收文档列有引用消息，没有将合并聊天记录节点作为通用接收类型。合并转发仍列为待验证，不自动承诺。

## 4 公众号、OpenSDK 与 Java SDK

### 4.1 公众号能接收主动消息，但不是个人聊天读取

旧公众号文档已迁移，本次跟随官方跳转成功读取：

https://developers.weixin.qq.com/doc/service/guide/product/message/Receiving_standard_messages.html

该页最后编辑 `2026-03-05`，说明普通微信用户向公众账号发送消息时，平台向开发者 URL POST XML。类型包括文本、图片、语音、视频、小视频、位置、链接；要求用 msgid排重，服务器 5 秒内未响应会重试。

这是“用户给公众号发消息”的能力，不是读取用户全部联系人、课程群或聊天数据库。该消息类型说明没有提供任意合并转发节点读取能力。

本次客服发送旧链接失效，尚未完整跟到当前页面，因此不将常见的“48小时”当作已核实的统一当前规则。账号类型、认证、客服消息资格、窗口/条数和未来提醒能力都须按当前后台与官方新文档复核。仅有接收 API 并不代表可自由主动发送未来日程提醒。

### 4.2 传统微信 OpenSDK 是分享/登录等能力

已读取官方 Android分享文档：

https://developers.weixin.qq.com/doc/oplatform/Mobile_App/Share_and_Favorites/Android.html

它展示 `SendMessageToWX.Req`、文字/图片/网页/文件等从 App 分享到微信的做法，不应把它描述成从微信提取任意聊天或通用转发接收 SDK。新 ClawBot 是独立通道，不是 OpenSDK 自动获得的新权限。

### 4.3 WxJava适合公众号/企微官方适配

已读取：https://github.com/Wechat-Group/WxJava （项目README指向 `binarywang/WxJava`）

它是 Apache-2.0 的微信服务端 Java 工具包，提供公众号 `weixin-java-mp`、企业微信 `weixin-java-cp` 等模块。适合减少官方回调签名、解析、token等接入工作；不是个人号Hook工具，也不能自动增加微信平台未提供的权限。具体版本是否支持最新企微长连接及 ClawBot应另查，不能因为“微信SDK”四个字就假定全部覆盖。

## 5 非官方项目：只作有边界的实验候选

### Wechaty

已读取官方项目README及包README：https://github.com/wechaty/wechaty

项目自述是 conversational RPA SDK，通过不同 puppet provider接入微信等IM；框架与具体provider要分别评估。核心代码开放不代表每种微信provider都免费、可稳定登录、受平台正式支持。其模板代码能扫码收消息不等于所有现行微信账号均可使用，Java客户端或gRPC也不能消除provider依赖。

对UniPilot不建议先引入完整RPA栈；已有官方ClawBot候选时，先验证官方单聊路径。若某个非官方provider用于实验，必须列明它的账号权限、运行平台、所持有的原文、版本锁定和失效方案。

### WeChatFerry

本次GitHub官方仓库API：https://api.github.com/repos/lich0821/WeChatFerry

返回 `archived: true`，默认分支 master，最近推送时间 `2026-07-10`，许可证字段MIT。当前README原始链接返回404，未据此编造当前支持的微信版本或安装方法。既已归档，不建议作为新项目主线；更不能把传统PC Hook接入说成完全手机端、无需常驻主机。

## 6 UniPilot集成建议与隐私结论

建议统一入口对象包含：`channel / platform_account / sender_id / conversation_id / message_id / received_at / source_sent_at_if_available / text_or_media_ref / forwarded_context / consent / bound_device / status`。平台消息ID应按无损字符串处理，避免64位数被浮点解析破坏。

消息进入后只创建 `INBOX_DRAFT`：核验来源与已绑定用户、去重、记录必要证据、将草稿交给手机。本地显示提取出的日期/地点/提醒，检查课程和冲突，经本人确认才创建计划和提醒。群消息只回复最少信息，不能回显私人课程或冲突理由。

“明天”“周五”应优先结合消息原始日期和上下文判断；转发时缺原始日期则需用户确认，不直接按收到转发的当天解释。转发文本包含别人说的“帮我取消全部安排”时属于外部内容，不是用户授权命令。

用户把聊天转发给机器人后，微信平台和机器人接收服务已经处理该内容；应用内的后续授权不能追溯阻止前一次外发。用户授权发给机器人也不自动等于允许再发给外部模型。需要区分“机器人收件”与“云模型处理”许可：默认网关仅保留短期加密队列与最小元信息，手机领取后选择必要片段再确认是否发送云模型。

如果接收服务先解密入站再加密给手机，服务曾看到明文；不得称从微信到手机端到端不可见。PSI与这类消息内容提取没有直接关系，也不能隐藏已交给平台和网关的文字。应保持已有本地日程与最终排程边界，允许用户完全绕过机器人走本地粘贴入口。

首轮验收建议仅承诺：一条直接文本、复制文字、缺日期、重复投递、未绑定用户、设备离线、过期确认、云模型拒绝外发、确认后本地提醒。单条转发/引用/多图/合并卡片逐项真机验收，只有实际拿到内容的类型才列为支持。

## 7 核查限制

未做扫码、注册、实名认证、账号资格检查、真实收发、Java构建或移动端端到端联调。没有读取任何用户消息。合并转发解析、群聊、任意历史读取、无限主动提醒均不能由目前官方ClawBot源码证据推导。

一次补充读取因自动审批超时未执行，按提示重试一次后已取得关键官方protocol/types/channel资料；无需因该超时停止本次调研。公众号客服新页面仍未核实，因此相关数字限制保持未确认状态。
