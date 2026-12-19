# QQ Chatbot 接入 UniPilot 调研

核查日期：2026-12-03（Asia/Shanghai）。本轮读取官方 QQ 文档、官方开源仓库 README/许可证及 GitHub 元数据；未申请账号、登录、安装、发消息或跑真机。网页含第三方命令示例，仅作为文档阅读，没有执行。

## 结论

优先做“QQ 官方机器人私聊入口 → UniPilot 收件箱草稿 → 手机 App 确认排程”。学生个人主体可以做受控体验，不能假设一注册就能向所有同学公开发布。合并转发不是只能依靠非官方账号框架：当前官方事件结构已经出现 `message_type=102` 聊天记录和递归 `msg_elements`，但文档未充分说明完整节点/原始作者与时间的返回保证，必须真机验证。

不要把机器人入口变成全量群消息采集器。默认私聊直接输入或用户主动转发；收到消息只创建草稿，不自动承诺手机提醒已经生效。

## QQ 官方平台：已核查的能力和限制

### 1. 场景与传输

- 官方启动文档明确：机器人可以加入群聊/频道，QQ 用户也可与机器人单独对话。
- 单聊事件：`C2C_MESSAGE_CREATE`；群触发事件：`GROUP_AT_MESSAGE_CREATE`，当前文档也列出 `GROUP_MESSAGE_CREATE` 全量群事件。
- FAQ 明确群主可以设置接收全量消息、主动群消息等能力。这是平台能力，不是本项目默认启用项；个人日程入口不需要收集整个班群。
- 支持 HTTP Webhook 和 WebSocket。Webhook 需要 HTTPS 回调及签名验证；Java 服务可实现标准 HTTP/JSON/签名校验，无须为了 SDK 示例另加 Python。
- 官方启动文档列出 Go/Python/Node SDK 示例，注明示例仅作接入参考，能力以接口文档为准；没有列 Java SDK 不等于不支持 Java 接 API。
- 当前使用 AppID/AppSecret 获取 Access Token；旧 Token 鉴权已废弃。

来源：
- https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/getting-started.html
- https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/overview.html
- https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/webhook.html

### 2. 个人开发者与测试范围

当前 FAQ（页面更新标记 2026-11-11）说明：

- 企业主体公开使用已开放；个人主体暂不支持公开使用。
- 个人机器人可以加入创建者是群主或管理员的群。
- 私聊测试可在“开发设置”添加开发体验用户号码。
- 新版管理端下管理员账号可以直接测试，无需旧沙箱；旧版管理端不再添加沙箱群/频道配置。
- 个人认证开发者支持创建 5 个机器人。实际账号认证、可用权限和体验名额以管理端为准，未登录检查。

因此适合先做自己和少量体验用户的竞赛验证，不能承诺现阶段可以直接全校公开分发。文档中“个人主体暂不支持公开使用”不能被 Agent 接入指南中笼统的“进群能力全面开放”覆盖；按 FAQ 的具体主体范围实施。

来源：https://bot.q.qq.com/wiki/bot_FAQ/

### 3. 消息回复与主动提醒：旧教程可能已过时

当前消息概述（页面更新标记 2026-11-17）明确支持主动消息，用户可以关闭“允许主动发送”；关闭后发送失败。不能沿用“机器人只能在用户发话后几分钟内回复”的笼统判断。

- 单聊被动回复窗口：60 分钟，每条消息可回复 4 次。
- 群聊被动回复窗口：60 分钟，通常 5 次；满足文档指定管理员条件可更高。
- 当前主动单聊表列出个人认证/企业认证的 Bot 维度 10 QPS、单关系 20 QPM、每日 1000 条/用户；未认证有更低 Bot 频控。
- 主动群消息也有频控与每日上限；频道规则不同，不混用。
- 机器人可用作补充提醒通道，但用户设置、服务在线、配额和平台策略影响送达，不能替代 Android 本地准时提醒，也不等于后台能唤醒并操作手机 App。

实际实现时以当前平台额度为配置，不把表格数字写死为永久保证。

来源：https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/overview.html

### 4. 普通消息、引用与合并聊天记录

当前 `C2C_MESSAGE_CREATE` 事件体列明：

- `message_type=0` 普通文本，`content` 为文本内容；`timestamp` 为该事件消息时间。
- `message_type=3` 结构化卡片，`ark_data` 为卡片内容。
- `101` 并行消息，`102` 聊天记录，`103` 引用消息。
- `msg_elements` 可递归嵌套，节点包含 `message_type/content/attachments/ark_data/msg_elements/msg_idx`。
- `attachments` 包含图片、文件、语音等；语音可能含 ASR 参考结果，但参考转写需要用户校对。

群 @ 事件也使用同样类型枚举与嵌套结构。

重要不确定性：类型总览页面主要解释 0/3/103，事件样例未充分覆盖 102；本次没有看到对任意合并转发完整性、原始发言人、原始时间及深层节点恢复的通用保证。不能把顶层转发时间当成原始聊天发生时间，也不能宣称能抓取用户未转发的历史记录。

建议 POC 用真实手机分别测试直接文字、逐条转发、引用回复、多条合并转发、嵌套合并、图片、失效附件。保存脱敏原始 payload。若 102 仅有摘要或解析不完整，明确提示“该聊天记录未完整读取，请复制必要文字/选择截图”，不根据卡片标题生成正式日程。

来源：
- https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/c2c_message_create.html
- https://bot.q.qq.com/wiki/develop/api-v2/autogen/event/group_at_message_create.html
- https://bot.q.qq.com/wiki/develop/api-v2/server-inter/message/type/overview.html

## 开源机器人生态

| 方案 | 已核查情况 | 对 UniPilot 的建议 |
|---|---|---|
| NoneBot2 | Python 异步机器人框架，MIT；有 QQ 官方、OneBot v11/v12 等适配器；README 提醒 QQ 官方接口调整较多 | 可用于独立验证适配，但不是平台账号权限或聊天记录能力的替代品。Java 项目可直接写接入层，无须引入整个框架 |
| AstrBot | 多平台 Agent/聊天机器人平台，README 列 QQ 官方、OneBot v11、微信公众号等；AGPLv3 | 可作产品原型参考；当前已有本地 Master/权限/排程设计，不建议再引入第二个拥有全工具权限的 Agent 主控 |
| OneBot 11 | 跨实现 API 规范，支持 HTTP、HTTP POST、正/反向 WebSocket；标准含 `get_forward_msg(id)` 返回合并转发 `node` 数组 | Java 可用 HTTP/WS 连接具体实现，但规范本身不登录 QQ，也不保证具体实现可用；OneBot 11 和 12 不应直接混用 |
| NapCatQQ | 本次核查 main README 只有“Ending / 到这里告一段落。”；最新提交是 2026-11-12 的 `docs: ending`；当前默认分支根目录仅 README，GitHub API license 为 null，archived=false | 不应作为当前可直接构建、维护活跃的新项目默认依赖。不能把历史教程或其他 fork 的功能当成当前主仓库仍提供 |

NapCat 可复核固定提交：
https://github.com/NapNeko/NapCatQQ/commit/105f38e3ecb1428c147e0f9165f65f854233d988

本次只判断该仓库当前默认分支状态，不推断所有非官方 QQ 生态停止，也不推断既有发行包必然失效。历史上的桌面 QQNT 注入/适配部署路径不能等同于“直接放进 Android App 的 SDK”；本轮当前仓库已无源码，未完成旧发行版依赖、许可和可用性审查，不推荐安装验证。

其他来源：
- https://github.com/nonebot/nonebot2
- https://raw.githubusercontent.com/nonebot/nonebot2/master/LICENSE
- https://github.com/AstrBotDevs/AstrBot
- https://raw.githubusercontent.com/AstrBotDevs/AstrBot/master/LICENSE
- https://github.com/botuniverse/onebot-11/blob/master/api/public.md#get_forward_msg-获取合并转发消息
- https://github.com/botuniverse/onebot-11/blob/master/communication/README.md
- https://api.github.com/repos/NapNeko/NapCatQQ

## 推荐接入流程与最小验证

1. App 生成短时一次性绑定码；用户在 QQ 官方机器人私聊输入，绑定平台 OpenID 与本地设备/账号。不要拿昵称、转发节点作者或任意填入的 QQ 号作为身份。
2. 用户直接说“下周三下午三点开组会”，或主动转发必要通知。回调接入层验证签名、鉴权、重放与大小，规范化为独立 InboxItem。
3. Bot 回应“已收为待确认事项”，不声称手机日程/闹钟已建立。禁止将完整私人安排回传群聊。
4. App 同步该条收件内容，显示原文及来源；用户选择片段，确认是否交云模型。随后走现有 Notice Agent、本地排程、确认、提醒流程。
5. 如果允许用户在 QQ 确认，也应把它作为待执行的确定版本请求；手机未在线或本地校验未通过时，不能返回“已成功安排提醒”。首版仍推荐在 App 最终确认。
6. 收件 gateway 已见到用户发送内容，平台也处理该消息；不能继续宣称聊天入口全程只在端侧处理或端到端密态。PSI 不能消除入口已经产生的明文暴露。完整日程仍可只留手机。
7. 防重复以平台 bot/app 范围、消息ID、文档定义的消息索引/序列及本地导入指纹为准，保留 provider-specific 去重逻辑。回调重试、用户重复转发不会重复建任务。
8. 将外层转发接收时间、原始消息时间（若可靠取得）、引用/嵌套关系分开。出现“明天/下周五”等相对日期但原始时间缺失，必须让用户确认绝对日期。

PoC 验收优先级：QQ官方个人开发资格与私聊收发 → Java回调鉴权和重复事件 → 手机App收件草稿 → 直接文本任务 → 102聊天记录完整性 → 真实后台回执。各一步都可失败后降级到复制文本/截图，不接入无授权的全群历史抓取。

## 资料限制

上述“支持”主要为文档级核查；没有登录平台验证账号权限、主动消息额度、102 payload、附件下载或客户端跳转行为。部分官方页面表述存在详略差异，已具体标明。当前来源已保存到 `work/qq_sources/` 便于复核，不向用户展示消息或秘密数据。
