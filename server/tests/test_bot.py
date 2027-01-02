"""End-to-end through the Bot (no phone, no network): notification -> read -> handler -> command."""

import hashlib
import json
import threading
import urllib.error
import urllib.request
import uuid
from http.server import ThreadingHTTPServer

import pytest

from sparedroid import Message, Reply
from sparedroid.bot import Bot
from sparedroid.config import Config
from sparedroid.http import make_handler
from sparedroid.store import Store
from sparedroid.text import norm

NBSP = "\xa0"
CHAT = "客户群A"
TOKEN = "t" * 32
NOTICE = "[有人@我]Alice : @mybot 营业时间是几点"
BUBBLE = f"@mybot{NBSP}营业时间是几点"


@pytest.fixture
def make_bot(tmp_path):
    def make(handler=lambda m, b: f"echo:{m.body}", **cfg):
        alerts = []
        c = Config(token=TOKEN, bot_name="mybot", chats=frozenset({CHAT}), data_dir=tmp_path, **cfg)
        bot = Bot(c, Store(tmp_path / "db.sqlite"), handler, alert=alerts.append)
        return bot, alerts
    return make


def ev(kind, payload):
    return {"event_id": uuid.uuid4().hex, "type": kind, "payload": payload}


def mention(bot, chat=CHAT, text=NOTICE):
    bot.handle_events([ev("notification", {"chat": chat, "mentioned": True, "can_reply": True, "text": text})])


def report(bot, cmd, ok=True, **extra):
    bot.handle_events([ev("command_result", {"command_id": cmd["id"], "type": cmd["type"], "ok": ok, **extra})])


def screen(*bubbles):
    return {"nodes": [{"text": f"{CHAT}(3)"}] + [{"text": b} for b in bubbles]}


def converse(bot, bubbles=(BUBBLE,), notice=NOTICE):
    mention(bot, text=notice)
    [snap] = bot.commands()
    assert snap["type"] == "snapshot"
    report(bot, snap, screen=screen(*bubbles))
    return bot.commands()


def test_reply_flows_back_with_sender_prefix(make_bot):
    bot, alerts = make_bot()
    [cmd] = converse(bot)
    assert cmd["type"] == "send_text" and cmd["args"] == {
        "chat": CHAT, "text": "@Alice echo:营业时间是几点", "expires_at": cmd["args"]["expires_at"],
        "app": "com.tencent.wework", "send_label": "发送", "quote_label": "引用", "prefer_quick": True}
    assert alerts == []


def test_handler_gets_a_clean_message(make_bot):
    seen = []
    bot, _ = make_bot(handler=lambda m, b: seen.append(m))
    converse(bot)
    [m] = seen
    assert (m.chat, m.sender, m.body, m.mention_first) == (CHAT, "Alice", "营业时间是几点", True)


def test_unlisted_chat_and_ignore_list(make_bot):
    bot, _ = make_bot()
    mention(bot, chat="陌生群")
    assert bot.commands() == []
    bot.cfg.chats = frozenset({"*"})
    bot.cfg.ignore_chats = frozenset({"内部群"})
    mention(bot, chat="陌生群")
    assert len(bot.commands()) == 1
    mention(bot, chat="内部群")
    assert bot.commands() == []


def test_none_means_no_reply(make_bot):
    bot, _ = make_bot(handler=lambda m, b: None)
    assert converse(bot) == []


def test_quote_reply_and_no_mention(make_bot):
    bot, _ = make_bot(handler=lambda m, b: Reply("ok", quote=True, mention_sender=False))
    [cmd] = converse(bot)
    assert cmd["type"] == "reply_quote"
    assert cmd["args"]["quote_key"] == norm(BUBBLE) and cmd["args"]["text"] == "ok"


def test_only_the_triggering_message_is_answered(make_bot):
    seen = []
    bot, _ = make_bot(handler=lambda m, b: seen.append(m.body))
    converse(bot, bubbles=(f"@mybot{NBSP}旧问题", "Alice(Alice)", f"@mybot{NBSP}你好"),
             notice="[2条]Alice : @mybot 你好")
    assert seen == ["你好"]


def test_message_off_screen_is_not_answered(make_bot):
    bot, _ = make_bot()
    assert converse(bot, bubbles=("别的消息",)) == []


def test_duplicate_events_processed_once(make_bot):
    bot, _ = make_bot()
    e = ev("notification", {"chat": CHAT, "mentioned": True, "can_reply": True, "text": NOTICE})
    bot.handle_events([e, e])
    bot.handle_events([e])
    assert len(bot.commands()) == 1


def test_handler_crash_alerts_and_does_not_reply(make_bot):
    bot, alerts = make_bot(handler=lambda m, b: 1 / 0)
    assert converse(bot) == []
    assert len(alerts) == 1 and "ZeroDivisionError" in alerts[0]


def test_later_reply_by_message_id(make_bot):
    bot, _ = make_bot(handler=lambda m, b: None)
    converse(bot)
    [m] = bot.store.recent_messages()
    bot.reply(m["id"][:6], "done!", quote=True)
    [cmd] = bot.commands()
    assert cmd["type"] == "reply_quote" and cmd["args"]["text"] == "@Alice done!"
    with pytest.raises(KeyError):
        bot.reply("nope", "x")


def test_rate_limit_per_chat(make_bot):
    bot, alerts = make_bot(handler=lambda m, b: None, per_chat_per_minute=2)
    converse(bot)
    mid = bot.store.recent_messages()[0]["id"]
    ids = [bot.reply(mid, f"r{i}") for i in range(3)]
    assert ids[0] and ids[1] and ids[2] == ""
    assert len(bot.commands()) == 2 and "rate limit" in alerts[-1]


def test_failed_send_alerts(make_bot):
    bot, alerts = make_bot()
    [cmd] = converse(bot)
    report(bot, cmd, ok=False, error="no_route", message="no notification yet")
    assert len(alerts) == 1 and CHAT in alerts[0] and "did not go out" in alerts[0]


def test_lost_and_expired_commands_alert_once(make_bot):
    bot, alerts = make_bot(handler=lambda m, b: None)
    bot.send(CHAT, "hi")
    bot.commands()
    bot.store.conn.execute("UPDATE commands SET sent_at = sent_at - 600")
    bot.send(CHAT, "never fetched")
    bot.store.conn.execute("UPDATE commands SET expires_at = 0 WHERE state = 'pending'")
    bot.tick()
    bot.tick()
    assert len(alerts) == 2 and bot.commands() == []


def test_phone_silence_and_service_health(make_bot):
    bot, alerts = make_bot()
    ok = {"accessibility_connected": True, "listener_connected": True}
    bot.heartbeat(ok)
    bot.store.set_meta("last_heartbeat", "1")
    bot.tick()
    bot.tick()
    assert len(alerts) == 1 and "no heartbeat" in alerts[0]
    bot.heartbeat(ok)
    assert "back online" in alerts[1]
    bot.heartbeat({"accessibility_connected": True, "listener_connected": False})
    bot.heartbeat({"accessibility_connected": True, "listener_connected": False})
    assert len(alerts) == 3 and "notification listener" in alerts[2]


def test_keep_alive_drop_alerts_and_old_apps_are_not_flagged(make_bot):
    bot, alerts = make_bot()
    ok = {"accessibility_connected": True, "listener_connected": True}
    bot.heartbeat(ok)  # older phone apps don't report keep_alive
    bot.heartbeat(dict(ok, keep_alive=True))
    assert alerts == []
    bot.heartbeat(dict(ok, keep_alive=False))
    assert alerts == []  # bad news must show twice in a row
    bot.heartbeat(dict(ok, keep_alive=False))
    assert len(alerts) == 1 and "keep-alive" in alerts[0]
    bot.heartbeat(dict(ok, keep_alive=True))
    assert len(alerts) == 2 and "healthy again" in alerts[1]


def test_send_file_is_served_only_after_fetch_and_unchanged(make_bot, tmp_path):
    bot, _ = make_bot()
    src = tmp_path / "quote.pdf"
    src.write_bytes(b"%PDF-1.4 hello")
    cid = bot.send_file(CHAT, src, caption="your quote")
    assert bot.file(cid) is None  # not fetched yet
    [cmd] = bot.commands()
    assert cmd["args"]["filename"] == "quote.pdf" and cmd["args"]["path"] == f"files/{cid}"
    src.write_bytes(b"changed later")  # the original can change; we copied it
    assert bot.file(cid) == b"%PDF-1.4 hello"
    (tmp_path / "files" / cid).write_bytes(b"tampered")
    assert bot.file(cid) is None
    assert bot.file("../db") is None


def test_http_requires_token_everywhere(make_bot):
    bot, _ = make_bot()
    srv = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(bot, "/sparedroid"))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{srv.server_address[1]}"

    def call(path, token=None, body=None):
        req = urllib.request.Request(base + path, headers={"Authorization": f"Bearer {token}"} if token else {},
                                     data=None if body is None else json.dumps(body).encode())
        try:
            return json.loads(urllib.request.urlopen(req).read())
        except urllib.error.HTTPError as e:
            return e.code

    try:
        assert call("/sparedroid/commands") == 404
        assert call("/sparedroid/commands", "wrong") == 404
        assert call("/commands", TOKEN) == 404  # wrong prefix
        assert call("/sparedroid/commands", TOKEN) == {"commands": []}
        assert call("/sparedroid/heartbeat", TOKEN, {"accessibility_connected": True}) == {"ok": True}
    finally:
        srv.shutdown()


def test_config_problems():
    assert Config(token="short", bot_name="", chats=frozenset()).problems() and \
        Config(token="x" * 24, bot_name="b", chats=frozenset({"*"})).problems() == []


def test_bad_health_on_app_start_is_not_alerted_if_it_recovers(make_bot):
    bot, alerts = make_bot()
    ok = {"accessibility_connected": True, "listener_connected": True}
    bot.heartbeat(ok)
    bot.heartbeat(dict(ok, accessibility_connected=False))  # first seconds after a restart
    bot.heartbeat(ok)
    assert alerts == []


def test_switched_off_accessibility_says_to_turn_it_back_on(make_bot):
    bot, alerts = make_bot()
    hb = {"accessibility_connected": False, "listener_connected": True, "a11y_enabled": False,
          "listener_enabled": True}
    bot.heartbeat(hb)
    bot.heartbeat(hb)
    assert len(alerts) == 1
    assert "accessibility service" in alerts[0] and "Accessibility **was turned off**" in alerts[0]
    assert "Notification access" not in alerts[0]




def test_app_start_explains_crash_reboot_and_exit_reason(make_bot):
    bot, alerts = make_bot()
    bot.handle_events([ev("app_start", {"uptime_ms": 3 * 60000, "device": "Acme X1 / Android 14 (API 34)"})])
    assert "rebooted recently" in alerts[-1] and "Acme X1" in alerts[-1]
    bot.handle_events([ev("app_start", {"uptime_ms": 5 * 3600000, "crash":
                                            "1700000000000\nthread: main\njava.lang.IllegalStateException: boom\n at x"})])
    assert "crashed" in alerts[-1] and "IllegalStateException: boom" in alerts[-1]
    bot.handle_events([ev("app_start", {"uptime_ms": 5 * 3600000,
                                            "exit_reasons": [{"reason": "user_stopped", "description": ""}]})])
    assert "force-stopped" in alerts[-1]
    bot.handle_events([ev("app_start", {"uptime_ms": 5 * 3600000})])
    assert "unknown" in alerts[-1]
    assert bot.store.get_meta("last_app_start")


def test_server_recognises_the_bot_name_when_the_phone_did_not(make_bot):
    bot, _ = make_bot()
    bot.handle_events([ev("notification", {"chat": CHAT, "mentioned": False, "can_reply": True,
                                            "text": "Alice: @mybot hi"})])
    [cmd] = bot.commands()
    assert cmd["type"] == "snapshot"
    bot.handle_events([ev("notification", {"chat": CHAT, "mentioned": False, "can_reply": True,
                                            "text": "Alice: hello everyone"})])
    assert bot.commands() == []


# ---- WeChat: same @mention flow, commands go to com.tencent.mm ----

WECHAT = "com.tencent.mm"


def test_wechat_group_is_read_and_answered_in_wechat(make_bot, tmp_path):
    bot, _ = make_bot(apps=("com.tencent.wework", WECHAT))
    bot.handle_events([ev("notification", {"package": WECHAT, "chat": CHAT, "mentioned": True, "can_reply": True,
                                           "text": "[2条]Alice: @mybot 营业时间是几点"})])
    [snap] = bot.commands()
    assert snap["type"] == "snapshot" and snap["args"]["app"] == WECHAT
    report(bot, snap, screen=screen(BUBBLE))
    [reply] = bot.commands()
    assert reply["type"] == "send_text" and reply["args"]["app"] == WECHAT

    f = tmp_path / "quote.pdf"
    f.write_bytes(b"%PDF")
    bot.send_file(CHAT, f)  # days later: still goes to the app the chat lives in
    [share] = bot.commands()
    assert share["type"] == "share_file" and share["args"]["package"] == WECHAT


def test_chat_app_defaults_to_the_allow_listed_one(make_bot):
    bot, _ = make_bot(apps=(WECHAT,))
    bot.send("从没来过通知的群", "hi")
    assert bot.commands()[0]["args"]["app"] == WECHAT
    bot, _ = make_bot()
    bot.send("从没来过通知的群", "hi")
    assert bot.commands()[0]["args"]["app"] == "com.tencent.wework"


def test_capture_media_passes_media_items_and_strips_base64_from_command_brief(make_bot):
    seen = []
    bot, _ = make_bot(
        handler=lambda m, b: seen.append(m),
        apps=(WECHAT,),
        capture_media=True,
        max_media_per_turn=2,
    )
    # 1. Recent [图片] notice in group followed by @mybot mention asks phone to capture images.
    bot.handle_events([
        ev("notification", {"package": WECHAT, "chat": CHAT, "mentioned": False, "can_reply": True,
                            "text": "Alice: [图片]"}),
        ev("notification", {"package": WECHAT, "chat": CHAT, "mentioned": True, "can_reply": True,
                            "text": "Alice: @mybot 看一下这个"}),
    ])
    [snap] = bot.commands()
    assert snap["args"]["capture_images"] is True
    assert snap["args"]["capture_documents"] is True
    assert snap["args"]["max_images"] == 2
    assert snap["args"]["max_documents"] == 2
    sample_media = [{"kind": "image", "ext": "jpg", "filename": "chat_img_1.jpg", "data_b64": "AAAA"}]
    report(bot, snap, screen=screen(f"@mybot{NBSP}看一下这个"), media_items=sample_media)
    assert len(seen) == 1
    assert seen[0].media_items == tuple(sample_media)
    stored = bot.store.command(snap["id"])["result"]
    assert "AAAA" not in stored and '"media_count": 1' in stored

    # 2. Pure [图片] DM snapshot triggers handler when media_items are returned.
    seen.clear()
    bot.store.enqueue(
        "snapshot",
        {"chat": "Felix", "app": WECHAT, "capture_images": True},
        ttl_s=120,
        context={"purpose": "read", "sender": "Felix", "content": "[图片]", "app": WECHAT},
    )
    [dm_snap] = bot.commands()
    report(bot, dm_snap, screen={"nodes": [{"text": "Felix"}]}, media_items=sample_media)
    assert len(seen) == 1
    assert seen[0].body == "[图片]"
    assert seen[0].media_items == tuple(sample_media)


def test_send_chat_media_serves_bytes_only_after_phone_fetches_command(make_bot, tmp_path):
    bot, _ = make_bot(apps=(WECHAT,))
    img = tmp_path / "chart.png"
    payload = b"\x89PNG\r\n\x1a\nfake-png-bytes"
    img.write_bytes(payload)
    cid = bot.send_chat_media(CHAT, img, is_group=True, caption="Q1趋势")
    assert bot.file(cid) is None  # not yet fetched by phone
    [cmd] = bot.commands()
    assert cmd["id"] == cid
    assert cmd["type"] == "send_media"
    assert cmd["args"]["is_group"] is True
    assert cmd["args"]["kind"] == "image"
    assert cmd["args"]["path"] == f"files/{cid}"
    assert bot.file(cid) == payload


def test_foreground_a11y_group_mention_enqueues_snapshot_with_allow_search(make_bot):
    bot, _ = make_bot(apps=(WECHAT,))
    # Unverified or non-bool foreground_verified (even with can_reply=True) must be rejected.
    for bad_verified, can_reply in (
        (False, False),
        (False, True),
        (None, True),
        ("false", False),
        ("true", False),
        (1, False),
    ):
        bot.handle_events([ev("notification", {
            "source": "foreground_a11y",
            "foreground_verified": bad_verified,
            "package": WECHAT,
            "chat": CHAT,
            "is_group": True,
            "mentioned": True,
            "can_reply": can_reply,
            "text": "Alice: @mybot 营业时间是几点",
        })])
    assert bot.commands() == []

    # Substring collisions (@mybot2, foo@mybot) must not trigger server-side mention detection.
    for fake_text in ("Alice: @mybot2 营业时间是几点", "Alice: foo@mybot 营业时间是几点"):
        bot.handle_events([ev("notification", {
            "package": WECHAT,
            "chat": CHAT,
            "is_group": True,
            "mentioned": False,
            "can_reply": True,
            "text": fake_text,
        })])
    assert bot.commands() == []

    # Verified foreground_a11y group mention enqueues snapshot with allow_search=True and is_group=True.
    bot.handle_events([ev("notification", {
        "source": "foreground_a11y",
        "foreground_verified": True,
        "foreground_seq": 7,
        "foreground_session_id": "sess-abc123",
        "package": WECHAT,
        "chat": CHAT,
        "is_group": True,
        "mentioned": True,
        "can_reply": False,
        "text": "Alice: @mybot 营业时间是几点",
    })])
    [snap] = bot.commands()
    assert snap["type"] == "snapshot"
    assert snap["args"]["chat"] == CHAT
    assert snap["args"]["app"] == WECHAT
    assert snap["args"]["is_group"] is True
    assert snap["args"]["allow_search"] is True
    stored_cmd = bot.store.command(snap["id"])
    assert stored_cmd["context"]["source"] == "foreground_a11y"
    assert stored_cmd["context"]["foreground_seq"] == 7
    assert stored_cmd["context"]["foreground_session_id"] == "sess-abc123"

    # Cross-source duplicate from real notification within 15s is suppressed.
    bot.handle_events([ev("notification", {
        "source": "notification",
        "package": WECHAT,
        "chat": CHAT,
        "is_group": True,
        "mentioned": True,
        "can_reply": True,
        "text": "[有人@我]Alice : @mybot 营业时间是几点",
    })])
    assert bot.commands() == []

    # Consecutive identical group @mention on foreground_a11y IS enqueued.
    bot.handle_events([ev("notification", {
        "source": "foreground_a11y",
        "foreground_verified": True,
        "foreground_seq": 8,
        "foreground_session_id": "sess-abc123",
        "package": WECHAT,
        "chat": CHAT,
        "is_group": True,
        "mentioned": True,
        "can_reply": False,
        "text": "Alice: @mybot 营业时间是几点",
    })])
    [snap2] = bot.commands()
    assert snap2["type"] == "snapshot"

    report(bot, snap, screen=screen(BUBBLE))
    [reply] = bot.commands()
    assert reply["type"] == "send_text" and reply["args"]["app"] == WECHAT


def test_notification_does_not_trust_phone_mentioned_flag_on_collisions(tmp_path):
    """Even when the phone sends mentioned=True, collisions must not enqueue or leak mentioned=True."""
    seen_notifications = []
    alerts = []
    cfg = Config(
        token=TOKEN,
        bot_name="mybot",
        chats=frozenset({CHAT}),
        apps=("com.tencent.wework", WECHAT),
        data_dir=tmp_path,
    )
    bot = Bot(
        cfg,
        Store(tmp_path / "db.sqlite"),
        lambda m, b: f"echo:{m.body}",
        alert=alerts.append,
        hooks={"on_notification": lambda n, b: seen_notifications.append(n)},
    )

    collision_samples = (
        "Alice: @mybot2 营业时间是几点",
        "Alice: @mybot_dev 营业时间是几点",
        "Alice: @mybot小助手 营业时间是几点",
        "Alice: foo@mybot 营业时间是几点",
        "Alice: @我们 去吃饭",
        "Alice: @我 看看",
        "Alice: 别@我了",
        "Alice: 手机弹了[有人@我]",
        "[有人@我]Alice : @mybot2 营业时间是几点",
        "[有人@我]Alice : @mybot_dev 营业时间是几点",
        "[有人@我]Alice : @我们 去吃饭",
        "[有人@我]Alice : @我 看看",
        "",
    )
    for text in collision_samples:
        for flag in (True, "true", "false", 1):
            bot.handle_events([ev("notification", {
                "source": "notification",
                "package": WECHAT,
                "chat": CHAT,
                "is_group": True,
                "mentioned": flag,
                "can_reply": True,
                "text": text,
            })])
        bot.handle_events([ev("notification", {
            "source": "foreground_a11y",
            "foreground_verified": True,
            "package": WECHAT,
            "chat": CHAT,
            "is_group": True,
            "mentioned": True,
            "can_reply": False,
            "text": text,
        })])

    assert bot.commands() == []
    assert seen_notifications and all(n.mentioned is False for n in seen_notifications)
    stored_rows = bot.store.recent_notifications(limit=200)
    assert stored_rows and all(row["mentioned"] == 0 for row in stored_rows)

    # Verified foreground_a11y DM with mentioned=False stays off the group mention path even if text has @mybot.
    seen_notifications.clear()
    bot.handle_events([ev("notification", {
        "source": "foreground_a11y",
        "foreground_verified": True,
        "package": WECHAT,
        "chat": CHAT,
        "is_group": False,
        "mentioned": False,
        "can_reply": False,
        "text": "@mybot 你好",
    })])
    assert bot.commands() == []
    assert len(seen_notifications) == 1 and seen_notifications[0].mentioned is False

    # Exact boundary @mybot (including U+2005 four-per-em space) still succeeds.
    seen_notifications.clear()
    bot.handle_events([ev("notification", {
        "source": "notification",
        "package": WECHAT,
        "chat": CHAT,
        "is_group": True,
        "mentioned": True,
        "can_reply": True,
        "text": "[2条]Alice: @mybot\u2005营业时间是几点",
    })])
    [snap] = bot.commands()
    assert snap["type"] == "snapshot"
    assert len(seen_notifications) == 1 and seen_notifications[0].mentioned is True
    assert alerts == []
