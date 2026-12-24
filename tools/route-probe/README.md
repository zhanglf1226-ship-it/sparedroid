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
