"""Server-side protocol, guardrails, dispatch, and receipt round-trip for prepare_voice_chat."""

from __future__ import annotations

import json
from pathlib import Path
import time
import uuid

import pytest

from sparedroid.bot import Bot
from sparedroid.config import Config
from sparedroid.features import FeatureDisabled, for_command, parse
from sparedroid.store import Store

WECHAT = "com.tencent.mm"
TARGET_DM = "0xFehling"


@pytest.fixture
def make_bot(tmp_path):
    def _make(
        *,
        chats=frozenset({TARGET_DM}),
        ignore_chats=frozenset(),
        apps=(WECHAT, "com.tencent.wework"),
        features="default",
    ):
        alerts: list[str] = []
        cfg = Config(
            token="t" * 32,
            bot_name="bot",
            chats=chats,
            ignore_chats=ignore_chats,
            apps=apps,
            data_dir=tmp_path,
            features=parse(features),
        )
        store = Store(tmp_path / "sparedroid.db")
        return Bot(cfg, store, lambda m, b: None, alert=alerts.append), alerts

    return _make


def ev(kind: str, payload: dict) -> dict:
    return {"event_id": uuid.uuid4().hex, "type": kind, "payload": payload}


def test_prepare_voice_chat_feature_mapping_matches_android():
    assert for_command("prepare_voice_chat") == "reply"
    repo = Path(__file__).resolve().parents[2]
    features_kt = (repo / "android/app/src/main/java/io/github/tonieeie/sparedroid/Features.kt").read_text("utf-8")
    runner_kt = (repo / "android/app/src/main/java/io/github/tonieeie/sparedroid/CommandRunner.kt").read_text("utf-8")
    assert '"prepare_voice_chat"' in features_kt
    assert '"prepare_voice_chat"' in runner_kt


def test_prepare_voice_chat_enqueue_dispatch_and_receipt_roundtrip(make_bot):
    bot, alerts = make_bot()
    cid = bot.prepare_voice_chat(TARGET_DM)
    [cmd] = bot.commands()
    assert cmd["id"] == cid
    assert cmd["type"] == "prepare_voice_chat"
    assert cmd["args"]["chat"] == TARGET_DM
    assert cmd["args"]["app"] == WECHAT
    assert cmd["args"]["is_group"] is False
    assert cmd["args"]["allow_search"] is True
    assert cmd["args"]["return_home"] is False
    assert isinstance(cmd["args"]["expires_at"], int)

    now_sec = round(time.time(), 2)
    bot.handle_events([
        ev(
            "command_result",
            {
                "command_id": cid,
                "type": "prepare_voice_chat",
                "ok": True,
                "verified_title": TARGET_DM,
                "package": WECHAT,
                "is_group": False,
                "hold_x": 540,
                "hold_y": 2487,
                "hold_coords": "540,2487",
                "window_id": 42,
                "prepared_at": now_sec,
            },
        )
    ])
    row = bot.store.command(cid)
    assert row is not None
    assert row["state"] == "done"
    stored = json.loads(row["result"])
    assert stored["ok"] is True
    assert stored["command_id"] == cid
    assert stored["verified_title"] == TARGET_DM
    assert stored["package"] == WECHAT
    assert stored["is_group"] is False
    assert stored["hold_x"] == 540
    assert stored["hold_y"] == 2487
    assert stored["hold_coords"] == "540,2487"
    assert stored["window_id"] == 42
    assert stored["prepared_at"] == now_sec
    assert alerts == []


def test_prepare_voice_chat_api_rejects_groups_empty_chat_disallowed_and_disabled(make_bot):
    bot, _ = make_bot()
    with pytest.raises(ValueError, match="non-empty"):
        bot.prepare_voice_chat("   ")
    with pytest.raises(ValueError, match="SPAREDROID_CHATS"):
        bot.prepare_voice_chat("未授权联系人")
    with pytest.raises(ValueError, match=WECHAT):
        bot.prepare_voice_chat(TARGET_DM, app="com.tencent.wework")

    bot_no_wechat, _ = make_bot(apps=("com.tencent.wework",))
    with pytest.raises(ValueError, match="SPAREDROID_APPS"):
        bot_no_wechat.prepare_voice_chat(TARGET_DM)

    bot_no_reply, _ = make_bot(features="default,-reply")
    with pytest.raises(FeatureDisabled):
        bot_no_reply.prepare_voice_chat(TARGET_DM)


def test_commands_dispatch_gate_enforces_allowlist_for_direct_db_inserts(make_bot):
    # P0 regression: direct DB insert of a chat NOT in SPAREDROID_CHATS must be rejected before dispatch.
    bot_restricted, _ = make_bot(chats=frozenset({"内部投研群"}))
    unlisted_cmd = bot_restricted.store.enqueue(
        "prepare_voice_chat",
        {"chat": TARGET_DM, "app": WECHAT, "is_group": False, "allow_search": True, "return_home": False},
        ttl_s=30,
    )
    assert bot_restricted.commands() == []
    unlisted_row = bot_restricted.store.command(unlisted_cmd["id"])
    assert unlisted_row is not None and unlisted_row["state"] == "failed"
    assert json.loads(unlisted_row["result"])["error"] == "chat_not_allowed"


def test_commands_dispatch_gate_blocks_unsafe_direct_db_prepare_voice_chat(make_bot):
    bot, _ = make_bot(
        chats=frozenset({"内部投研群", TARGET_DM}),
        ignore_chats=frozenset({"黑名单联系人"}),
    )

    valid_cmd = bot.store.enqueue(
        "prepare_voice_chat",
        {"chat": TARGET_DM, "app": WECHAT, "is_group": False, "allow_search": True, "return_home": False},
        ttl_s=30,
    )
    not_allowlisted_cmd = bot.store.enqueue(
        "prepare_voice_chat",
        {"chat": "未入白名单同事", "app": WECHAT, "is_group": False, "allow_search": True, "return_home": False},
        ttl_s=30,
    )
    unlisted_group_cmd = bot.store.enqueue(
        "prepare_voice_chat",
        {"chat": "未入白名单群", "app": WECHAT, "is_group": True, "allow_search": True, "return_home": False},
        ttl_s=30,
    )
    empty_cmd = bot.store.enqueue(
        "prepare_voice_chat",
        {"chat": "  ", "app": WECHAT, "is_group": False},
        ttl_s=30,
    )
    ignored_cmd = bot.store.enqueue(
        "prepare_voice_chat",
        {"chat": "黑名单联系人", "app": WECHAT, "is_group": False},
        ttl_s=30,
    )
    wrong_app_cmd = bot.store.enqueue(
        "prepare_voice_chat",
        {"chat": TARGET_DM, "app": "com.tencent.wework", "is_group": False},
        ttl_s=30,
    )

    dispatched = bot.commands()
    assert [c["id"] for c in dispatched] == [valid_cmd["id"]]

    for cid, expected_err in (
        (not_allowlisted_cmd["id"], "chat_not_allowed"),
        (unlisted_group_cmd["id"], "chat_not_allowed"),
        (empty_cmd["id"], "chat_not_allowed"),
        (ignored_cmd["id"], "chat_not_allowed"),
        (wrong_app_cmd["id"], "not_allowed_app"),
    ):
        row = bot.store.command(cid)
        assert row is not None and row["state"] == "failed"
        res = json.loads(row["result"])
        assert res["ok"] is False
        assert res["error"] == expected_err


def test_prepare_voice_chat_allows_allowlisted_group_and_keeps_default_dm(make_bot):
    bot, _ = make_bot(chats=frozenset({TARGET_DM, "内部投研群"}))
    dm_id = bot.prepare_voice_chat(TARGET_DM)
    group_id = bot.prepare_voice_chat("内部投研群", is_group=True)
    dispatched = bot.commands()
    by_id = {cmd["id"]: cmd for cmd in dispatched}
    assert by_id[dm_id]["args"]["is_group"] is False
    assert by_id[group_id]["args"]["chat"] == "内部投研群"
    assert by_id[group_id]["args"]["is_group"] is True
    assert by_id[group_id]["args"]["app"] == WECHAT

    with pytest.raises(ValueError, match="SPAREDROID_CHATS"):
        bot.prepare_voice_chat("未入白名单群", is_group=True)


def test_commands_dispatch_gate_respects_reply_feature_switch(make_bot):
    bot, _ = make_bot(features="default,-reply")
    cmd = bot.store.enqueue(
        "prepare_voice_chat",
        {"chat": TARGET_DM, "app": WECHAT, "is_group": False},
        ttl_s=30,
    )
    assert bot.commands() == []
    row = bot.store.command(cmd["id"])
    assert row is not None and row["state"] == "failed"
    assert json.loads(row["result"])["error"] == "feature_disabled"


def test_go_home_release_command_dispatches_and_finishes(make_bot):
    bot, alerts = make_bot()
    cid = bot.go_home(chat=TARGET_DM)
    [cmd] = bot.commands()
    assert cmd["id"] == cid
    assert cmd["type"] == "home"
    assert isinstance(cmd["args"]["expires_at"], int)

    bot.handle_events([ev("command_result", {"command_id": cid, "type": "home", "ok": True})])
    row = bot.store.command(cid)
    assert row is not None and row["state"] == "done"
    assert alerts == []
