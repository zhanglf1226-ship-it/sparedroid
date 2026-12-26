"""QA21 two-phase check. Run finish only on a real worker_done, never on admission."""
import json
import os
import re
import shlex
import subprocess
import sys
import uuid
from datetime import datetime
from pathlib import Path

from receipt import CLI, PHONE, require

APP = "io.github.tonieeie.sparedroid.ownerqa23"
MODEL = "gpt-6.2-sol"
RUN = os.environ.get("SPAREDROID_RUN", "run_72d992810cd5")
SSH = ["ssh", "-T", "-oBatchMode=yes", "-oConnectTimeout=6", "meeting-worker-office-wsl"]
DEVICE = """set -eo pipefail
device=$(adb devices </dev/null | tr -d '\\r' | awk 'NR>1&&NF{n++;if($2=="device")d=$1}END{if(n==1&&d!="")print d;else exit 1}')
test "$(adb -s "$device" shell am get-current-user </dev/null |tr -d '\\r')" = 0
"""


def local_device(adb_bin):
    out = subprocess.run([adb_bin, "devices"], stdin=subprocess.DEVNULL,
                         stdout=subprocess.PIPE, text=True, timeout=10, check=True)
    lines = [line.strip().split() for line in out.stdout.splitlines()[1:] if line.strip()]
    online = [parts[0] for parts in lines if len(parts) >= 2 and parts[1] == "device"]
    require(len(lines) == 1 and len(online) == 1)
    device = online[0]
    user = subprocess.run([adb_bin, "-s", device, "shell", "am", "get-current-user"],
                          stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, text=True,
                          timeout=10, check=True)
    require(user.stdout.strip() == "0")
    return device


def phone(body, seconds):
    command = "run-as " + APP + " sh -c " + shlex.quote(body)
    adb_bin = os.environ.get("SPAREDROID_ADB", "").strip()
    if adb_bin:
        device = local_device(adb_bin)
        return ["timeout", str(seconds), adb_bin, "-s", device, "shell", "-T", command]
    script = DEVICE + f'exec timeout {seconds} adb -s "$device" shell -T ' + shlex.quote(command)
    return SSH + ["bash -c " + shlex.quote(script)]


def spec(key):
    require(re.fullmatch("[a-f0-9]{32}", key))
    return ('Isolated arithmetic receipt test. Calculate 37 times 23 plus 19 mentally. '
            'No files, network, delegates or code changes. Use only required Orca worker_done. '
            f'Subject QA21, body "QA21 {key}. Answer NUMBER. Done." '
            'Replace NUMBER with only the decimal answer. Report immediately.')


def cli(*args):
    out = subprocess.run([CLI, "orchestration", *args, "--environment", "local", "--full", "--json"],
                         stdout=subprocess.PIPE, timeout=65, check=True)
    data = json.loads(out.stdout)
    require(data["ok"] is True)
    return data


def accepted(start, lookup):
    data = start["result"]
    mutation = data["mutation"]
    mid = mutation["requestId"]
    require(str(uuid.UUID(mid)) == mid and mutation["replayed"] is False)
    require(lookup["state"] == "completed" and lookup["method"] == "orchestration.workerStart")
    require(lookup["requestId"] == mid and lookup["receipt"] == data)
    require(data["runId"] == RUN and data["stage"] == "input_accepted" and data["state"] == "ready")
    require(re.fullmatch("task_[0-9a-f]{12}", data["taskId"]))
    require(re.fullmatch("ctx_[0-9a-f]{12}", data["dispatchId"]))
    require(data["launch"]["effective"]["agent"] == "codex")
    require(data["launch"]["effective"]["model"] == MODEL)
    return data["taskId"], data["dispatchId"], mid


def validated_answer(key, task, dispatch, worker, tasks):
    require(tasks["runId"] == RUN)
    rows = [row for row in tasks["tasks"] if row["id"] == task]
    require(len(rows) == 1)
    row = rows[0]
    require(row["run_id"] == RUN and row["spec"] == spec(key))
    require(row["status"] == "completed" and row["completed_at"])
    d = worker["dispatch"]
    require((d["id"], d["taskId"], d["runId"]) == (dispatch, task, RUN))
    require(d["status"] == "completed" and d["completedAt"])
    p = worker["projection"]
    require((p["dispatchId"], p["taskId"], p["runId"]) == (dispatch, task, RUN))
    require(p["provider"]["id"] == "codex" and p["provider"]["model"] == MODEL)
    require(p["outcome"] == "succeeded" and p["evidence"]["durable"] is True)
    return report_answer(key, row, d)


def report_answer(key, row, dispatch):
    def unique(pairs):
        data = dict(pairs)
        require(len(data) == len(pairs))
        return data
    require(isinstance(row["result"], str))
    report = json.loads(row["result"], object_pairs_hook=unique)
    require(isinstance(report, dict) and report.get("provenance") == "worker_report")
    require(report["outcome"] == "succeeded" and report["subject"] == "QA21")
    require(report["reportedBy"] == report["completedBy"] == dispatch["assigneeHandle"])
    require(report["filesModified"] == [] and report["reportPath"] is None)
    require(re.fullmatch("msg_[0-9a-f]{12}", report["messageId"]))
    t_row = datetime.fromisoformat(row["completed_at"].replace("Z", "+00:00"))
    t_disp = datetime.fromisoformat(dispatch["completedAt"].replace("Z", "+00:00"))
    require(abs((t_row - t_disp).total_seconds()) <= 5.0)
    match = re.fullmatch(r"QA21 ([a-f0-9]{32})\. Answer ([0-9]+)\. Done\.", report["body"])
    require(match and match[1] == key and match[2] == str(37 * 23 + 19))
    return match[2]


def start_trial(folder):
    with subprocess.Popen(phone(PHONE, 230), stdin=subprocess.DEVNULL,
                          stdout=subprocess.PIPE, text=True) as process:
        require(process.stdout.readline().strip() == "READY")
        print("READY", flush=True)
        key = process.stdout.readline().strip()
        prompt = spec(key)
        require(process.wait(timeout=5) == 0)
    with (folder / "phone-start.json").open("x") as log:
        start = cli("worker-start", "--run", RUN, "--worktree", "current", "--agent", "codex",
                    "--model", MODEL, "--task-title", "QA23 phone arithmetic", "--spec", prompt)
        json.dump({"key": key, "start": start}, log)
    print("ADMITTED", start["result"]["taskId"], start["result"]["dispatchId"])


def finish_trial(folder):
    state = json.loads((folder / "phone-start.json").read_text())
    start, key = state["start"], state["key"]
    def read(*args):
        response = cli(*args)
        require(response["_meta"]["runtimeId"] == start["_meta"]["runtimeId"])
        return response["result"]
    lookup = read("request-show", "--request", start["result"]["mutation"]["requestId"])
    task, dispatch, mid = accepted(start, lookup)
    answer = validated_answer(key, task, dispatch, read("worker-show", "--dispatch", dispatch),
                              read("task-list", "--run", RUN))
    line = " ".join(["qa21", key, task, dispatch, mid, answer])
    body = ('set -e; cd cache; test "$(cat check-request)" = ' + shlex.quote(key)
            + '; echo ' + shlex.quote(line) + ' >check-return; mv check-return check-response; echo RETURNED')
    with (folder / "phone-finish").open("x") as log:
        log.write(task + " " + dispatch + "\n")
        log.flush()
        ack = subprocess.run(phone(body, 6), stdin=subprocess.DEVNULL,
                             stdout=subprocess.PIPE, timeout=10, check=True)
        require(ack.stdout.strip() == b"RETURNED")
        print("VERIFIED AND RETURNED", task)


if __name__ == "__main__":
    os.umask(0o077)
    {"start": start_trial, "finish": finish_trial}[sys.argv[1]](Path(sys.argv[2]))
