"""One isolated QA20 task. Reads just one random challenge from the test app."""
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import uuid

CLI = "/home/zhang/.orca/cli/bin/orca"
APP = "io.github.tonieeie.sparedroid.ownerqa20"
PHONE = """
set -e
cd cache
echo READY
for i in $(seq 1 1000); do
    if test -f check-request; then
        challenge=$(cat check-request)
        echo "$challenge"
        exit 0
    fi
    sleep 0.2
done
exit 3
"""

def require(ok):
    if not ok:
        raise ValueError("receipt validation failed")

def checked(result, lookup, run, spec, method, previous=None):
    task = result["task"]
    mid = result["mutation"]["requestId"]
    require(str(uuid.UUID(mid)) == mid and result["mutation"]["replayed"] is False)
    require(lookup["state"] == "completed" and lookup["requestId"] == mid)
    require(lookup["method"] == "orchestration." + method and lookup["receipt"] == result)
    require(re.fullmatch("task_[0-9a-f]{12}", task["id"]))
    require(task["run_id"] == run and task["spec"] == spec)
    if previous is None:
        require(method == "taskCreate" and task["status"] == "ready" and task["result"] is None)
    else:
        require(method == "taskUpdate" and task["status"] == "completed" and task["completed_at"])
        require(task["id"] == previous[0] and mid != previous[1] and task["result"] == "QA20 verified")
    return task["id"], mid

def main(folder):
    os.umask(0o077)
    record = json.loads((folder / "run.json").read_text())
    run = record["result"]["run"]["id"]
    require(re.fullmatch("run_[0-9a-f]{12}", run))
    require(record["result"]["run"]["objective"] == "SpareDroid QA20 synthetic receipt validation only")

    def cli(*args):
        out = subprocess.run([CLI, "orchestration", *args, "--full", "--json"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=5, check=True)
        data = json.loads(out.stdout)
        require(data["ok"] is True and data["_meta"]["runtimeId"] == record["_meta"]["runtimeId"])
        return data["result"]

    command = "run-as " + APP + " sh -c " + shlex.quote(PHONE)
    script = """set -eo pipefail
device=$(adb devices </dev/null | tr -d '\\r' | awk 'NR>1&&NF{n++; if($2=="device")d=$1}END{if(n==1&&d!="")print d;else exit 1}')
test "$(adb -s "$device" shell am get-current-user </dev/null |tr -d '\\r')" = 0
exec timeout 230 adb -s "$device" shell -T """ + shlex.quote(command)
    with subprocess.Popen(["ssh","-T","-oBatchMode=yes","-oConnectTimeout=10",
            "meeting-worker-office-wsl","bash -c " + shlex.quote(script)],
            stdout=subprocess.PIPE,stdin=subprocess.PIPE,text=True) as proc:
        try:
            require(proc.stdout.readline().strip() == "READY")
            print("READY", flush=True)
            key = proc.stdout.readline().strip()
            require(re.fullmatch("[a-f0-9]{32}", key))
            spec = "QA20 local receipt " + key
            with (folder / ("attempt-" + key)).open("x") as log:
                def verify(name, result, prior=None):
                    mid = result["mutation"]["requestId"]
                    log.write(name + " " + mid + "\\n")
                    log.flush()
                    os.fsync(log.fileno())
                    lookup = cli("request-show", "--request", mid)
                    return checked(result, lookup, run, spec, name, prior)
                first = verify("taskCreate", cli("task-create", "--run", run, "--spec", spec,
                                                 "--task-title", "SpareDroid QA20 receipt"))
                task, update = verify("taskUpdate", cli("task-update", "--run", run, "--id", first[0],
                                      "--status", "completed", "--result", "QA20 verified"), first)
                print("VERIFIED", task, flush=True)
                # A separate non-interactive invocation avoids buffering on
                # Windows ADB stdin. The app must still hold the original request.
                line = " ".join(["qa20", key, task, first[1], update])
                write = ('set -e; cd cache; test "$(cat check-request)" = ' + shlex.quote(key)
                         + '; echo ' + shlex.quote(line)
                         + ' >check-return; mv check-return check-response; echo RETURNED')
                reply = script.split('exec timeout')[0] + 'exec timeout 6 adb -s "$device" shell -T ' + shlex.quote(
                    "run-as " + APP + " sh -c " + shlex.quote(write))
                ack = subprocess.run(["ssh","-T","-oBatchMode=yes","-oConnectTimeout=4",
                    "meeting-worker-office-wsl", "bash -c " + shlex.quote(reply)],
                    stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, timeout=7, check=True)
                require(ack.stdout.strip() == b"RETURNED")
                print("RETURNED", flush=True)
        finally:
            if proc.poll() is None:
                proc.terminate()

if __name__ == "__main__":
    main(Path(sys.argv[1]))
