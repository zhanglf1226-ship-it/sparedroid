import json
import unittest
from agent_receipt import RUN, MODEL, spec, validated_answer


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
                        completed_at="now", result=json.dumps(self.report))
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
