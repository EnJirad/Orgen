import json, os, re, subprocess, sys, time, urllib.request

RUN_ID = sys.argv[1] if len(sys.argv) > 1 else "47705214195"
REPO = "EnJirad/Orgen"

def token():
    p = os.path.expanduser("~/.git-credentials")
    for line in open(p):
        m = re.match(r"https://([^:]+):([^@]+)@github\.com", line.strip())
        if m:
            return m.group(2)
    raise SystemExit("no token")

TOKEN = token()

def api(path):
    req = urllib.request.Request(
        f"https://api.github.com/repos/{REPO}{path}",
        headers={
            "Authorization": f"Bearer {TOKEN}",
            "Accept": "application/vnd.github+json",
            "User-Agent": "ci-watch",
        },
    )
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)

def log(msg):
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)

deadline = time.time() + 3 * 60 * 60
last = None
while time.time() < deadline:
    run = api(f"/actions/runs/{RUN_ID}")
    status, conclusion = run["status"], run["conclusion"]
    if (status, conclusion) != last:
        log(f"status={status} conclusion={conclusion}")
        last = (status, conclusion)
    if status == "completed":
        log(f"RESULT {conclusion} sha={run['head_sha'][:7]} url={run['html_url']}")
        jobs = api(f"/actions/runs/{RUN_ID}/jobs")
        for job in jobs.get("jobs", []):
            log(f"JOB {job['name']}: {job['status']}/{job['conclusion']}")
            for step in job.get("steps", []):
                if step.get("conclusion") not in (None, "success", "skipped"):
                    log(f"  FAILED STEP: {step['name']} -> {step['conclusion']}")
        sys.exit(0 if conclusion == "success" else 1)
    time.sleep(45)
log("TIMEOUT waiting for the run")
sys.exit(2)
