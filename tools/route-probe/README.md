# 微信路由字段离线探测

本目录独立构建，只复用安卓项目的 Gradle 和编译配置。执行 `bash build.sh /tmp/route-probe.apk` 会运行合成测试并生成独立调试包。构建过程不连接设备。不要把探测服务合入常驻机器人清单。

只统计授权后新到达的微信通知回调，排除分组摘要。不调用通知动作，不读取聊天标题和正文，不记录字段值。仅在内存中用单次随机密钥比较字段，匿名计数保存在应用私有目录。达到 100 次回调或 30 分钟时主动解绑。断开或重启后不恢复采集。解绑与系统撤权是两件事，使用时必须有独立撤权和回读机制。

- `new_key` 仅表示本轮第一次观察到这个通知键。更新可能对应新消息，通知键也可能复用。
- `one_reply` 表示微信创建的一个动作含自由输入框。即使 `semantic_reply` 存在，也不证明收件人身份、原会话未被替换或实际送达。
- `image_input` 和 `doc_input` 统计显式声明的 MIME 类型，不表示微信接受机器人上传。未声明也不能排除其他分享方式。
- 分别统计 shortcut、ranked、channel、locus，禁止直接将不同命名空间的值当作微信用户 ID。complete 只表示明确非群、入口创建者匹配、自身与对端键非空且不同、对应标识存在。pair 和 route 分别检查双向映射，冲突后保留冲突计数。
- 任意计数都不能放行真实发送。必须另有可信私聊身份依据、与目标一致的发送入口、事件生命周期复核及防重放。身份缺失、撤权、超时或入口被替换都应拒发。

## 无人值守回信的边界

安卓的 [PendingIntent 文档](https://developer.android.com/reference/android/app/PendingIntent#FLAG_UPDATE_CURRENT) 允许创建方复用已有对象并更新附加数据。持有最早那次通知的对象，仍不足以保证它一直指向原会话。原机器人的 ChatRegistry 还会按应用和显示名更新最近的对象。同名群、同名好友、跨账号切换都需要单独排除。

[Ranking.getConversationShortcutInfo](https://developer.android.com/reference/android/service/notification/NotificationListenerService.Ranking#getConversationShortcutInfo()) 可能在会话通知中返回空，系统的会话分类也不能区分单聊和群聊。[RemoteInput](https://developer.android.com/reference/android/app/RemoteInput) 说明了如何提交文本和指定 MIME 类型的数据，不承诺收件人身份或实际送达。

无人值守需要把来源消息、账户、对端、私聊会话与任务绑定，并且发送目标自身受同一身份约束。只有后台计算结果尚不构成发送许可。相同通知更新、会话入口替换或失效、系统重启、账户切换、目标证据缺失都要使旧许可失效。快捷回复失效时不得自动切到按昵称搜索，超时后不得自动补发。附件分享选择器没有同等的收件人证明时仍应拒发。

## 第二轮匿名核对

本轮并排测试包使用独立 applicationId `io.github.tonieeie.sparedroid.routeprobe2`，服务类仍为 `io.github.tonieeie.sparedroid.routeprobe.Probe`。构建时为清单补上完整类名和新包名，minSdk 31，targetSdk 34。包仅有系统通知监听服务，未声明网络权限。计数文件由 ADB 的 run-as 读取。不要将这个临时调试包作为正式机器人使用。

本轮只接受授权后自然发布的个人微信通知，汇总通知只计排除数，更新计入总量。posted 达 100 或到期即结束。删除回调只统计本窗口已见且尚在跟踪的通知键。停止后释放比较用的一次性密钥和映射，保留计数。服务断开或进程重启不会延长窗口。系统授权需另行撤销并回读。

- group_flag_false 表示收到布尔 false。即使字段存在，应用也可能沿用系统默认值。旧字段 private 已改名，避免误读。
- text_shape 要求只有一个含自由文本输入框的动作，该动作仅有一个普通输入框，创建包、UID 和 Android 用户匹配，语义为回复，按钮可变且没有显式要求解锁。仅反映结构，不能确认微信会接收输入。旧 one_reply 指标更宽松。
- joint_fields 要求同一回调同时有 group_flag_false、不同的本人和发送者键、系统会话分类和相等的通知与系统快捷方式 ID，并且当前没有发现关联冲突。joint_fresh 还要求 text_shape 且本窗口首次见到该通知键。repeat_across_keys 只比较不同通知键上的同一组字段，不能代表不同的真实消息。
- action_bucket_collision 仅提示按钮的短哈希值可能在不同目标间出现，可能由哈希碰撞造成。未观察到冲突也无法证明按钮不会被复用。action_changed 计数同键合格观察中按钮桶的变化。observed_removal 和 key_reappeared 不保证通知仍有效。
- 同一应用环境下快捷方式与账号对的映射发生冲突时，当前和之后涉及该冲突键的观察都会降级。过去的计数不会回滚，不能按累计数量签发授权。任一指标缺少样本时，存在率均不可估计。

### 在 Android 16 上核实的边界

1. [MessagingStyle 源码](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/app/Notification.java#9038) 中群聊布尔字段默认 false，[写入 extras 时](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/app/Notification.java#9371)不附带是否显式设置的标志。
2. [Person.Builder.setKey](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/app/Person.java#266) 的键由应用提供，系统没有将其认证为微信号。[系统会话快捷方式](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/service/notification/NotificationListenerService.java#2174) 即便对会话通知也可能为空。
3. [PendingIntent 更新语义](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/app/PendingIntent.java#243) 允许创建者替换附加参数。只持有最初的按钮、比对其创建者或重复观察同一对象，均不足以锁定收件人。
4. 安卓标签 v0.5.3-dm-title-fix 的 AppNotificationListener 将缺失群聊标志填成 false，can_reply 仅依据 contentIntent。ChatRegistry 按显示名覆盖通知。桥接参考提交 e22b10e 的 remote_worker.py 将回复排为 send_text，参数未携带通知动作或受信会话标识。直接打开 prefer_quick 还可能回退到按名称发送。

即使存在重复且一致的字段，也必须先独立确认谁是主人。任意陌生人的多次私聊同样可能形成稳定字段，不能将首位、最常出现者或同名者自动认作主人。快捷回复最多是通知存活期间的候选通道。若没有受信收件人和消息关联以及不可改投的发送接口，应拒绝自动发送。异步任务完成后遇到删除、更新、撤权或重启不能以新按钮代替原按钮。
