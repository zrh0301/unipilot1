# UniPilot 天气、地图与提醒接口调研

核查日期：2026-12-03。资料以供应商官方文档、官方源码许可证和 Android 官方文档为依据。本文没有完成 APK 接入、校园覆盖率或真机后台提醒测试。

## 推荐组合

- 天气：Open-Meteo REST API 作为竞赛原型候选；Android Java 可用成熟 HTTP 客户端调用。不应把其免费公共 API 理解成无条件免费商用。
- 地图：如要求开源，MapLibre Native Android 负责显示；路线另接自托管 OSRM/GraphHopper 或合法申请的服务。校园内部先维护经核验的建筑与步行通行时间表，避免全地图平台拖累工期。
- 提醒：应用内事项和提醒状态由本地数据库管理；精确且用户可见的必要提醒使用 AlarmManager，普通后台刷新使用 WorkManager。系统闹钟交接可用 AlarmClock Intent，系统日历交接可用 ACTION_INSERT。
- 国内地图备选：高德 Android SDK/路线服务是开放商业服务，不是开源替代品；申请 Key、许可、配额和隐私初始化另行落实。

## 天气

### Open-Meteo

已读取官方条款：免费 API 限非商业用途，每日少于 10,000 次、每小时少于 5,000 次、每分钟少于 600 次；限额按 IP 与应用执行。数据采用 CC BY 4.0，需要署名。收费服务另有条件。此限制是公共服务条款，不是源码许可。

官方源码许可证为 GNU AGPL v3；直接调用公共 API 与修改/部署服务端源码是不同使用方式，不能把 AGPL 自动描述为所有 API 客户端必须开源。

- 条款：https://open-meteo.com/en/terms
- 源码许可证：https://raw.githubusercontent.com/open-meteo/open-meteo/main/LICENSE
- API 文档入口（本轮未完整读取）：https://open-meteo.com/en/docs

实施时按校园/粗粒度位置查询，附数据来源、查询时刻、预报覆盖范围；不附带课表、用户身份、任务标题。缓存同区域同时间范围查询。实际校园网络连通性、预报质量、商业使用资格需要 D1 实测/确认，不在本报告中假定已通过。

### MET Norway

已读取官方服务条款：需带可联系的 User-Agent；数据需按 CC BY 4.0 署名；遵守缓存规则，官方当前文本要求总流量低于 20 次/秒。直接由设备请求时，供应商可看到 IP；位置查询也会暴露被查询区域，TLS 或 PSI 不会消除这类暴露。

- 条款：https://api.met.no/doc/TermsOfService
- 接口入口：https://api.met.no/weatherapi/locationforecast/2.0/documentation

可作为备用开放天气 API，不把其开放数据服务直接称为 Android 开源 SDK。

## 地图

### 四层必须分别选型

1. 渲染 SDK：地图显示、标记、手势。
2. 地图数据/瓦片：底图以及离线数据的来源与许可。
3. 地理编码与 POI：地点搜索、坐标解析。
4. 路线服务：步行、骑行、驾车路径及时间估计。

MapLibre Native 不能独自提供以上全部能力，也不自动提供实时公交和实时路况。

### 已核实的源码许可

| 项目 | 角色 | 核实的源码许可 | Java 项目接入建议 |
|---|---|---|---|
| MapLibre Native | Android 地图渲染 SDK | BSD-2-Clause | 使用 Android SDK；Java API/具体版本兼容性待最小构建验证 |
| OSRM | 路线引擎 | 两条款 BSD | 作为服务运行，Java 调用 HTTP API；不建议首版移植整个引擎进 APK |
| GraphHopper | 路线引擎 | Apache-2.0 | 可自托管后由 Java 调用 API；开源引擎与商业托管 API 分开计费与授权 |

- MapLibre 许可证：https://raw.githubusercontent.com/maplibre/maplibre-native/main/LICENSE.md
- MapLibre Android 文档入口：https://maplibre.org/maplibre-native/android/
- MapLibre API 入口：https://maplibre.org/maplibre-native/android/api/
- OSRM 许可证：https://raw.githubusercontent.com/Project-OSRM/osrm-backend/master/LICENSE.TXT
- OSRM API 文档入口：https://project-osrm.org/docs/v5.24.0/api/
- GraphHopper 许可证：https://raw.githubusercontent.com/graphhopper/graphhopper/master/LICENSE.txt
- GraphHopper 源码：https://github.com/graphhopper/graphhopper

本轮已取得上述三份许可证全文；MapLibre API 网页未完成读取，因此不声明某一精确依赖版本、Java 示例已经构建通过。OSRM 与 GraphHopper 的具体模式、配置、地图覆盖和时效性需要选定版本后实测，不声称天然支持实时路况或校园禁行规则。

### OSM 公共服务器限制

已读取 OSM 标准栅格瓦片政策：显示署名，使用可识别的应用 User-Agent，遵守 HTTP 缓存（不能读取缓存头时至少缓存 7 天）；禁止批量抓取、离线预取以及从公共服务构建城市离线包。

已读取 Nominatim 公共实例政策：绝对上限为应用总计每秒 1 请求，要求身份标识与署名。公共实例应按其适用范围使用；不把它作为可无限扩展的生产搜索基础设施。具体 autocomplete 禁止条目本轮未抓到完整段落，实施前再查原文。

- 瓦片政策：https://operations.osmfoundation.org/policies/tiles/
- Nominatim 政策：https://operations.osmfoundation.org/policies/nominatim/
- OSM 数据许可证说明：https://www.openstreetmap.org/copyright

离线地图应使用允许离线的服务或合法获取的数据自建，不能因 OSM 数据开放就默认 OSM 公共瓦片服务器允许下载离线包。地图数据、样式、字体与服务器分别有许可；坐标系也必须明确，国内服务坐标不能直接与 OSM 数据混用。

### 高德备选

已读取官方 Android SDK 简介：需要注册、创建应用并申请 Key；Android SDK 有隐私合规初始化要求。页面对法人或非法人组织使用提出技术服务许可要求，未购买时 Key 与配额仅供短期少量测试，公开发布、长期或大量调用等需要按条款重新确认。个人学生原型也不应被概括成永久免费商用。

- 官方简介：https://lbs.amap.com/api/android-sdk/summary

## 闹钟、提醒与日历

这些功能已有 Android 系统开放接口；无需为了“有开源接口”另外寻找云端闹钟服务。底层 Android/AOSP 的开放性不等于每家厂商闹钟应用实现和行为完全一致。

### AlarmClock：交给系统闹钟应用

官方 `android.provider.AlarmClock` 提供 `ACTION_SET_ALARM`、`ACTION_SET_TIMER` 等 Intent，通过 `startActivity()` 由闹钟应用处理。创建闹钟涉及 `com.android.alarm.permission.SET_ALARM`；实现时按官方要求声明并检查可处理该 Intent 的应用。默认展示用户可确认的界面，不依赖跳过 UI。

适合用户明确提出“明天几点叫我”。不是完整的课表/任务数据库接口；不能默认读取全部闹钟、拿到稳定闹钟 ID 或获得可靠的创建回执。调用后标记“已交给系统闹钟”，未经核验不能写“已设置成功”。

- 官方文档：https://developer.android.google.cn/reference/android/provider/AlarmClock?hl=en

### AlarmManager：应用自己的提醒

已核查官方 schedule 文档：

- Android 12+、目标相应版本的精确提醒需处理“闹钟与提醒”特殊访问权限。
- target 33+ 可按用途声明 `SCHEDULE_EXACT_ALARM` 或 `USE_EXACT_ALARM`；后者用途更受限并涉及商店政策，不能因为想避开授权就使用。
- `SCHEDULE_EXACT_ALARM` 可被撤销；设置前调用 `canScheduleExactAlarms()`。
- Android 14 新装/恢复等情形不能假定该权限已授予；授权撤销会取消未来精确闹钟。
- 只有真正需要精确时刻的用户功能才使用精确提醒；不要用它来高频轮询天气或唤醒后台模型。

建议同时处理开机重建、时区/时间改变、计划更新取消旧提醒、唯一 PendingIntent、通知授权与厂商电量限制。上述行为必须真机验收，不能承诺所有机型在任意状态下准时响铃。

- 官方文档：https://developer.android.google.cn/develop/background-work/services/alarms/schedule?hl=en

### WorkManager 与通知权限

同一官方 schedule 文档说明周期工作最短 15 分钟；WorkManager 适合可延期任务，不保证准确时间。使用它做天气缓存刷新、失败重试等；不以它单独实现准点上课提醒。

Android 13+ 普通非豁免通知需要 `POST_NOTIFICATIONS` 运行时权限；用户拒绝后必须显示提醒不可用/受限状态，不能只因任务已排进数据库就认为已保证通知。

- 通知权限：https://developer.android.google.cn/develop/ui/views/notifications/notification-permission?hl=en
- 周期工作参考入口：https://developer.android.google.cn/reference/androidx/work/PeriodicWorkRequest?hl=en

### CalendarContract

已读取官方文档：直接读取系统日历需 `READ_CALENDAR`，直接添加、修改、删除需 `WRITE_CALENDAR`；官方提供 Java 示例。另一条路径是 `ACTION_INSERT` + `CalendarContract.Events.CONTENT_URI` 打开系统日历界面，交由用户决定保存。

采用 Intent 交接不能据此声称已写入成功。若应用获得写权限并使用 Provider API，则保存 event ID、检查执行结果并实现幂等。用户拒绝日历权限时仍可管理应用内计划。

- 官方文档：https://developer.android.google.cn/identity/providers/calendar-provider?hl=en

## 本轮核查限制

网络读取中，Python requests 因环境证书链问题未能读取部分官方页面；改用正常验证证书的 curl 后，核心许可及 Android 官方中国站文档读取成功。没有关闭 TLS 证书校验。

最后对 MapLibre Java API、OSRM 详细模式和 PeriodicWorkRequest 单独页面的补充查询，两次自动审批均因超时未执行；这不是内容危险的判断。已使用现有成功读取资料完成建议，将精确版本、Java 最小构建与具体路线模式列为开工实测项，不把未取得的内容描述为已验证。
