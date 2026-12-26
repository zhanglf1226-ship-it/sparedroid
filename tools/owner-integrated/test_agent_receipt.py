import json
import os
import unittest
from unittest import mock
from agent_receipt import APP, RUN, MODEL, phone, spec, validated_answer


class AgentReceiptTest(unittest.TestCase):
    def setUp(self):
        self.key = "a" * 32
        self.task = "task_0123456789ab"
        self.dispatch = "ctx_0123456789ab"
        link = dict(runId=RUN, taskId=self.task)
        self.worker = dict(
            dispatch=dict(link, id=self.dispatch, status="completed", completedAt="now", assigneeHandle="worker1"),
            projection=dict(link, dispatchId=self.dispatch, outcome="succeeded",
                            provider=dict(id="codex", model=MODEL), evidence=dict(durable=True)))
        self.report = dict(provenance="worker_report", outcome="succeeded", subject="QA21",
                           body=f"QA21 {self.key}. Answer 870. Done.", reportedBy="worker1",
                           completedBy="worker1", filesModified=[], reportPath=None, messageId="msg_0123456789ab")
        self.row = dict(id=self.task, run_id=RUN, spec=spec(self.key), status="completed",
                        completed_at="2026-12-26T06:43:02.776Z", result=json.dumps(self.report))
        self.worker["dispatch"]["completedAt"] = "2026-12-26T06:43:02.774Z"
        self.tasks = dict(runId=RUN, tasks=[self.row])

    def answer(self):
        return validated_answer(self.key, self.task, self.dispatch, self.worker, self.tasks)

    def test_fixture(self):
        self.assertEqual(self.answer(), "870")

    def test_wrong_worker_or_body(self):
        for field, value in [("body", f"QA21 {self.key}. Answer 871. Done."),
                             ("reportedBy", "other"), ("completedBy", "other"),
                             ("provenance", "manual"), ("outcome", "failed"),
                             ("body", "QA21 " + "b"*32 + ". Answer 870. Done.")]:
            self.row["result"] = json.dumps({**self.report, field: value})
            with self.assertRaises(ValueError):
                self.answer()

    def test_reject_unproven(self):
        projection = self.worker["projection"]
        for obj, field, value in [
            (self.row, "status", "ready"), (self.row, "result", "870"),
            (self.row, "result", f"QA21 {self.key}. Answer 871. Done."),
            (self.row, "result", f"QA21 {'b'*32}. Answer 870. Done."),
            (self.row, "spec", "other"), (self.row, "run_id", "other"),
            (self.worker["dispatch"], "status", "dispatched"),
            (self.worker["dispatch"], "completedAt", "2026-12-26T06:43:15.000Z"),
            (projection, "outcome", "in_progress"), (projection, "dispatchId", "wrong"),
            (projection["evidence"], "durable", False),
            (projection["provider"], "model", "other"),
            (self.tasks, "tasks", [self.row, self.row])
        ]:
            with self.subTest(field=field):
                old = obj[field]
                obj[field] = value
                with self.assertRaises(ValueError):
                    self.answer()
                obj[field] = old

    def test_phone_local_adb_and_ssh_modes(self):
        with mock.patch.dict(os.environ, {}, clear=False):
            os.environ.pop("SPAREDROID_ADB", None)
            cmd = phone("echo READY", 10)
            self.assertEqual(cmd[0], "ssh")
            self.assertIn(APP, cmd[-1])
        fake_devices = mock.Mock(stdout="List of devices attached\nSM02G4061995451\tdevice\n")
        fake_user = mock.Mock(stdout="0\r\n")
        with mock.patch.dict(os.environ, {"SPAREDROID_ADB": "/mnt/c/adb.exe"}), \
             mock.patch("agent_receipt.subprocess.run", side_effect=[fake_devices, fake_user]):
            cmd = phone("echo READY", 15)
            self.assertEqual(cmd[:6], ["timeout", "15", "/mnt/c/adb.exe", "-s", "SM02G4061995451", "shell"])
            self.assertIn(APP, cmd[-1])
        bad_devices = mock.Mock(stdout="List of devices attached\nA\tdevice\nB\tdevice\n")
        with mock.patch.dict(os.environ, {"SPAREDROID_ADB": "/mnt/c/adb.exe"}), \
             mock.patch("agent_receipt.subprocess.run", return_value=bad_devices):
            with self.assertRaises(ValueError):
                phone("echo READY", 15)
