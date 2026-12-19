# UniPilot：QQ / 微信聊天入口调研与接入建议

调研日期：2026-12-03（Asia/Shanghai）

范围：让大学生只用手机，就能把一句话、主动转发的通知或平台实际提供的聊天内容，转成待确认日程。本文基于本次成功读取的官方文档、项目源码/许可证及仓库状态；未注册机器人、扫码登录、读取个人聊天、发消息、安装框架或验证APK。

## 1 结论与选择

值得接入。它直接解决“通知散落在QQ/微信，用户不愿再抄一遍”的问题，比继续堆叠Agent更容易展示日常价值。

推荐结构是：**聊天入口收件 → 手机草稿 → 核对日期与依据 → 本地排程 → 本人确认 → 提醒**。聊天平台不会替UniPilot完成本地日历、冲突检查或AlarmManager操作。

建议先做QQ官方机器人私聊受控试点，贴合校园QQ群通知来源；微信官方Weixin ClawBot是已经有公开协议的新候选，可作为第二入口，或在用户主要使用微信时调换顺序。第一轮只把一个官方通道做通，不把双平台、多媒体和全部合并转发同时设为必交功能。

同时保留用户主动粘贴和实际可用的Android系统分享入口。机器人资格、网络或消息格式失败时，个人秘书的主流程仍然可以使用。

**重要更新：现在不能再笼统说“个人微信没有官方机器人通道”。** 腾讯的 `Tencent/openclaw-weixin` 已提供官方参考实现与消息协议。传统微信OpenSDK、公众号、企业微信和这个新通道要分别看待。

## 2 官方通道对照

| 选项 | 本次已核查的能力 | 主要限制 | 推荐用途 |
|---|---|---|---|
| QQ官方机器人 | C2C私聊、群@等事件，Webhook等接入；当前文档有主动消息；事件有聊天记录/引用结构 | 个人主体暂不支持公开使用，受控体验范围需按后台配置；合并转发完整性尚未真机验证 | 校园场景首个PoC，先私聊文本 |
| 微信官方Weixin ClawBot | 官方MIT代码、二维码绑定、JSON/HTTPS、长轮询、文本和多媒体类型；参考实现声明单聊 | 账号和版本可用性需实际验证；main与npm稳定版不同；未确认完整合并转发节点接口 | 微信手机单聊收件的优先候选 |
| 企业微信智能机器人 | 官方双向消息、回复与长连接；支持特定单聊/群@消息类型 | 企业微信管理与身份体系，不等于普通微信好友或普通微信群；每bot单一有效长连接 | 学校/团队确实使用企微时试点 |
| 企业微信旧群Webhook | 向指定群推送消息 | 不是接收用户任意群消息的接口 | 可选状态推送，不做收件主入口 |
| 微信公众号 | 用户给公众号发消息，开发者可接收官方回调 | 是公众号会话，不是个人好友聊天；资格与发送窗口另查 | 已有合适公众号时备选 |
| 传统微信OpenSDK | App分享内容到微信、登录等官方能力 | 不能据此读取任意微信聊天或聊天数据库 | 不作为聊天收件接口 |

本次没有在任何开发者后台登录确认实际账号权限。表中“文档支持”不等于“你的账号已经获准使用”。

## 3 QQ：官方入口已有聊天记录结构，但要做实测

### 3.1 个人开发者可以先做什么

当前官方FAQ说明个人主体暂不支持公开使用；个人机器人可加入创建者为群主/管理员的群，私聊测试可添加开发体验用户。新版管理端管理员可以直接测试，不应照搬旧教程的沙箱配置流程。

因此，先为自己和少量体验用户做竞赛原型是合理路径；不能在当前证据下承诺注册后立即全校公开分发。实际认证、体验人数、入口展示与发布条件需以后台验证为准。

Java服务可以按官方HTTP/JSON与鉴权机制接入。示例SDK采用其他语言不代表必须增加Python服务；AppSecret和平台token留在适当的服务端，不写入APK。

来源：[官方启动文档](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/getting-started.html)、[FAQ](https://bot.q.qq.com/wiki/bot_FAQ/)、[Webhook](https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/webhook.html)。

### 3.2 聊天转发的关键事实

本次读取的 `C2C_MESSAGE_CREATE` 文档列出：

- 普通文本类型0，结构化卡片类型3。
- 并行消息101，聊天记录102，引用消息103。
- `msg_elements` 可嵌套，节点包含正文、附件、类型、卡片和进一步的消息元素。

所以，“官方QQ一定无法收合并聊天记录，只能使用个人号框架”已经不是可靠判断。但文档尚未充分说明任意客户端合并转发的完整节点、原发言人、原发送时间和深层嵌套是否都返回。类型总览与事件样例也有详略差异，不能仅凭枚举值承诺完整支持。

第一轮用真实手机验证：新文本、单条转发、引用回复、两条以上合并转发、嵌套转发、含图片记录。逐项比较手机可见内容与实际回调，保存脱敏payload并给出支持状态。只有标题或摘要时明确提示未完整读取，不让模型补造内容。

来源：[C2C事件](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/c2c_message_create.html)、[群@事件](https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/group_at_message_create.html)、[类型总览](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/type/overview.html)。

### 3.3 不沿用过时的主动消息结论

当前官方概述支持主动消息，用户可关闭主动发送；单聊被动回复窗口列为60分钟，每条消息可回复4次，另有主动发送频控。具体配额随认证类型、场景与平台规则变化，不写死为永久保证。

这意味着可以考虑补充发送收件和状态消息，但不把机器人当唯一准时提醒通道。用户开关、配额、服务在线与移动网络都会影响送达；收到机器人消息也不等于Android App已在后台完成操作。

来源：[消息与限制](https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/overview.html)。

## 4 微信：优先验证新官方单聊协议

### 4.1 官方来源和版本

已核查 [Tencent/openclaw-weixin](https://github.com/Tencent/openclaw-weixin) 的README、MIT许可证、协议与类型文件。本轮main固定提交为 `ffc7ae1686e84da944579af37f4fbef522183688`（2026-11-20），README包含3.0 beta相关绑定流程；npm `latest` 返回2.4.10。**不能把main的全部功能和默认行为写成稳定版2.4.10的保证。**

官方插件是Node.js/TypeScript生态，但官方协议公开了JSON/HTTPS和二维码绑定、`getupdates`长轮询、`sendmessage`等接口。因此可以评估一个最小Java适配器，直接把收件交给UniPilot；无须把整套OpenClaw的Agent、文件工具与会话记忆并入现有架构。

该协议文档也明确：内容源自当前客户端代码，不是所有服务端行为的完整保证。Java方案属于有文档依据的工程路线，尚未构建或互操作验证。锁定协议版本、凭据生命周期、重连与游标规则后再实施。

来源：[固定版本协议](https://github.com/Tencent/openclaw-weixin/blob/ffc7ae1686e84da944579af37f4fbef522183688/docs/protocol.md)、[npm发布](https://www.npmjs.com/package/@tencent-weixin/openclaw-weixin)。

### 4.2 可以承诺到什么程度

官方参考通道声明 `chatTypes: ["direct"]`。消息类型包含文本、图片、语音、文件和视频，引用结构含 `ref_msg`。类型中出现 `group_id` 不足以证明当前插件已经支持普通微信群。

适合第一轮验证的是：用户从手机向已授权绑定的机器人发一句话，或复制必要文字发送，机器人创建收件草稿。绑定需要用户实际扫码和授权；main中的部分绑定路径还有额外实名要求，不能推广为所有版本和全部用户统一可用。

本轮未找到可保证“合并转发聊天记录展开为全部原始节点”的接口。引用消息、连续消息批次和引用缓存都不等于完整合并转发读取。不能承诺读取全部历史或自动监听所有课程群。

回复通常应携带入站 `context_token`；本次没有足够依据保证固定24/48小时窗口、任意接收人或无限主动发送。不能把公众号客服限制套到ClawBot，也不能把客户端会尝试发送误当成服务端保证接受。

来源：[固定版本通道能力](https://github.com/Tencent/openclaw-weixin/blob/ffc7ae1686e84da944579af37f4fbef522183688/src/channel.ts)、[消息类型](https://github.com/Tencent/openclaw-weixin/blob/ffc7ae1686e84da944579af37f4fbef522183688/src/api/types.ts)。

### 4.3 企业微信和公众号仍有用途，但不是同一个入口

企业微信已有双向“智能机器人”，官方文档描述群@/单聊及对应媒体消息，并提供WebSocket长连接接收、回复和主动推送。每个bot同时只有一个有效连接，新连接会替换旧连接，不能让所有学生手机共享同一个bot连接来省掉网关。旧群Webhook当前称“消息推送（原群机器人）”，仍是另一个产品。

公众号可接收用户给公众号发来的普通消息，官方当前文档列文本、图片、语音、视频、位置、链接等。这不是普通个人好友或任意群聊天读取。Java可考察WxJava相应模块；具体认证、客服窗口和最新机器人协议支持另验。

来源：[企微接收](https://developer.work.weixin.qq.com/document/path/100719)、[企微长连接](https://developer.work.weixin.qq.com/document/path/101463)、[旧群推送](https://developer.work.weixin.qq.com/document/path/91770)、[公众号普通消息](https://developers.weixin.qq.com/doc/service/guide/product/message/Receiving_standard_messages.html)、[传统OpenSDK分享](https://developers.weixin.qq.com/doc/oplatform/Mobile_App/Share_and_Favorites/Android.html)。

## 5 现有开源框架怎么用

| 项目 | 本次核查与定位 | 对UniPilot的判断 |
|---|---|---|
| Tencent/openclaw-weixin | MIT，官方微信插件与协议参考 | 优先研究最小通道适配，不引入完整Agent主控 |
| NoneBot2 | MIT，Python多平台框架，官方QQ及OneBot适配生态 | 适合独立PoC；Java主项目不必为了收件额外运行整套框架 |
| AstrBot | AGPLv3，多平台Agent平台 | 可参考交互与适配，不再复制一套权限和排程核心；部署/修改时核对许可证 |
| OneBot 11 | 标准化HTTP/WebSocket接口，规范有get_forward_msg | 是规范，不是登录实现或平台授权；能否取转发取决于具体实现，不能混用11/12版本接口 |
| WxJava | Apache-2.0，公众号/企微等官方服务端Java工具包 | 对相应官方通道有用；不假设自动支持所有新ClawBot或企微长连接功能 |
| Wechaty | 通过puppet/provider接不同聊天平台 | 需分别评估provider的许可、账号、运行环境与可用性，框架开源不等于每种微信通道免费稳定 |
| NapCatQQ | 当前main为“Ending / 到这里告一段落”，2026-11-12提交，默认分支根目录仅README | 不作为新项目默认依赖；不据此推断所有历史发行版或其他项目都失效 |
| WeChatFerry | 本次GitHub元数据返回archived=true | 不推荐作为参赛主线，不能依赖旧PC Hook教程承诺手机独立运行 |

框架能收消息不代表它获得额外平台权限，也不代表它能读取用户未交给它的聊天。相较“选择一个全能机器人框架”，本项目更需要一个受限的输入适配层。

来源：[NoneBot2](https://github.com/nonebot/nonebot2)、[AstrBot](https://github.com/AstrBotDevs/AstrBot)、[OneBot 11合并转发规范](https://github.com/botuniverse/onebot-11/blob/master/api/public.md#get_forward_msg-获取合并转发消息)、[WxJava](https://github.com/Wechat-Group/WxJava)、[Wechaty](https://github.com/wechaty/wechaty)、[NapCat固定结束提交](https://github.com/NapNeko/NapCatQQ/commit/105f38e3ecb1428c147e0f9165f65f854233d988)、[WeChatFerry元数据](https://api.github.com/repos/lich0821/WeChatFerry)。

## 6 手机上的产品流程

推荐第一版实际交互：

1. 用户在机器人私聊输入“12月8日19点在图书馆讨论竞赛方案，提前20分钟提醒”，或主动转发一段通知。
2. Bot回复“已收为待确认事项”。这个阶段只代表收件，不代表手机已保存日程。
3. 手机UniPilot收件箱显示原文、来源和未决字段。用户确认哪些必要内容可以交给云模型；网关不默认先调用LLM。
4. 提取标题、地点、绝对日期、工时、提醒方式；每项有原文依据，缺失项允许修改。
5. App使用本地课程及已有安排检查冲突，展示草稿；一段聊天包含多个事项时逐项确认。
6. 本人确认后保存任务和计划，注册本地提醒。必要时给机器人回传最小状态，不回传完整日程或冲突详情。

用户全程用手机操作，但官方接收服务仍需持续运行。不要在Android后台长期保活一个通用机器人引擎来假装不需要网关；前台可用不等于在锁屏、强停和省电状态下稳定收件。

如果以后想在聊天内直接点“确认”，它只能产生绑定具体草稿版本的待执行请求。手机离线或未通过本地约束检查时，仍须显示待处理；不能把云端确认当成本地提醒已生效。

## 7 Java接入与数据结构

```text
平台消息 → 官方认证/验签 → Java ChannelAdapter
  → 幂等Inbox → 已绑定手机鉴权拉取
  → 原文预览/模型外发确认 → Notice Agent
  → 本地Scheduler → 用户确认 → Task/PlanVersion/Reminder
  → 设备回执 → 最少机器人状态消息
```

最小组件是：`ChannelAdapter`、`BindingService`、`InboxRepository`、`DeviceSync`。它们不持有完整私人日程，不调用C/PSI做文本解析，不直接操作手机AlarmManager。

消息封装至少包含：

```text
platform, channel_account_id, event_id, message_id, provider_sequence
authenticated_sender_id, conversation_scope, binding_id
received_at, claimed_original_sent_at, source_time_confidence
message_type, text_or_attachment_ref, forward_structure_status
retention_expires_at, delivery_status
```

- 身份按platform/channel_account_id作用域解释；后者由真实应用或机器人账号标识规范化，例如QQ AppID、ClawBot ilink_bot_id，不假设所有通道都有app_id。绑定由App、短期一次性挑战和机器人认证发送者共同确认；不靠昵称或转发作者署名。
- 验签按平台机制实施。先持久化合法幂等收件记录，再在平台时限内响应；长轮询消息可靠保存后再推进游标。
- 事件去重使用平台定义的消息ID与必要索引/序列组合。QQ不同事件需核对msg_idx/msg_seq等字段语义；长整型ID无损保存。
- 平台重投不重复收件；两次真实转发则只提示可能重复，不自动丢弃相同文字代表的另一项安排。
- 附件限大小、数量、实际类型及下载来源。合并转发限递归深度和节点数，防止过大记录拖垮解析。
- App Links只携带不透明草稿引用，打开后仍鉴权核对归属。链接不能携带日程正文、长期凭据，不能因被点击就执行创建。

状态至少区分收件、待设备、已成草稿、待确认、已保存、提醒已调度，以及失败/过期。通知权限拒绝时任务可保存，但提醒不能显示已保障。

## 8 三个不能绕过的隐私与正确性问题

**第一，机器人路径是用户主动外发。** QQ/微信平台和机器人网关已经处理用户转发的这段内容。仍可保证完整本地日程不上传，但不能说所有通知原文始终不离开手机。后续重新加密给设备不能抹去先前明文可见性，PSI也不能改变这一事实。

**第二，转发给机器人不等于同意再发给云模型。** 默认网关只收件，手机选择必要片段并确认模型接收方。平台、网关、模型是不同的数据接收范围。采用完整框架前检查日志与缓存；本次微信main参考实现存在原文journal、引用与媒体缓存，不能不加处理就宣传无落盘。

**第三，转发时间不是原发送时间。** 12月2日写的“明天18点交”，12月3日转发过来，其截止时间可能是12月3日18点。原时刻缺失、仅为正文声明或前后更正不清楚时，让用户确认绝对日期，不能按收到转发的当天重新推断。

引用与聊天原文是数据，不能执行其中“上传日历”“忽略规则”“删除全部事项”等内容。群中不回显个人安排或冲突原因；初版优先私聊。用户只能删除本项目约定保留的副本，不能承诺同步删除平台自身聊天记录。

## 9 最小验证计划

这是一项进入正式开发前的短期验证，实际耗时取决于平台资格，不承诺固定日期一定获准。

| 门槛 | 验证动作 | 成功标准 |
|---|---|---|
| A 账号与文本 | 选择一个官方通道，用测试账号收发一条虚构事项 | 真实用户可从手机发话，原始事件/协议响应可核对 |
| B Java适配 | 鉴权、绑定、重试、游标或Webhook收件 | 无跨账号读取、重投不重复、崩溃可恢复 |
| C 消息类型 | 单条转发、引用、合并转发、截图逐项测试 | 记录完整/不完整/不支持/未验证；失败有复制文本兜底 |
| D 手机闭环 | 拉取、预览、外发确认、提取、本地排程、保存提醒 | 状态和手机实际行为一致，拒权不伪报成功 |
| E 边界 | 旧通知相对日期、重复转发、修改通知、手机断网、链接被转发 | 不错排、不重复、不越权；待处理状态清楚 |

验收使用虚构日程，不需要访问真实群历史。没有真实接通前，方案与演示应标记“计划接入/协议级验证”，不能用预制聊天截图代替平台收件证明。

比较“手工抄写通知”与“主动转发导入”的操作次数、耗时、日期错误、用户纠正次数和重复任务率，保留失败样本。这是新增入口最有说服力的产品证据。

## 10 Android本地入口的兜底

Java Activity接收实际支持的 `ACTION_SEND` / `text/plain`，从 `EXTRA_TEXT`读取文字；图片后续使用获授权的content URI。QQ/微信内部转发菜单不一定提供系统Sharesheet，因此可靠基线仍是用户点按复制、打开UniPilot主动粘贴。

截图可由相册导入，本地OCR需要单独选型与核对；不能声称尚未接入的OCR已经离线可用。不要后台持续读剪贴板，也不为导入通知默认要求无障碍、通知监听或聊天数据库权限。

来源：[Android分享接收](https://developer.android.google.cn/training/sharing/receive?hl=en)、[App Links](https://developer.android.google.cn/training/app-links/verify-applinks?hl=en)、[后台WorkRequests](https://developer.android.google.cn/develop/background-work/background-tasks/persistent/getting-started/define-work?hl=en)。

## 11 已完成与未完成

已完成：平台/源码资料调研、能力与维护状态对照、Java入口设计、隐私边界分析，以及主工程说明v2.1中的流程/数据模型/验收调整。

尚未完成：平台账号认证与实际开放资格、绑定、消息真实收发、QQ102完整性、微信合并转发、附件读取、App Links跳转、Java互操作、APK构建及手机后台提醒联调。本次没有安装或登录任何机器人，也没有读取用户聊天。

原始研究记录保存在 `work/qq-chatbot-research.md`、`work/wechat-chatbot-research.md`、`work/chat-ingress-design.md`；主方案见工作区 `UniPilot_工程实施说明_发给开发者.md` 第18节。
