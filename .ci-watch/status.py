import json, os, re, sys, urllib.request

REPO = "EnJirad/Orgen"
SHA = sys.argv[1] if len(sys.argv) > 1 else "12cba9f"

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

runs = api(f"/actions/runs?head_sha={SHA}&per_page=10")
rs = runs.get("workflow_runs", [])
if not rs:
    print(f"no runs for {SHA}")
    sys.exit(1)
for run in rs:
    print(f"run {run['id']} name={run['name']} status={run['status']} conclusion={run['conclusion']} sha={run['head_sha'][:7]}")
    if run["status"] == "completed":
        jobs = api(f"/actions/runs/{run['id']}/jobs")
        for job in jobs.get("jobs", []):
            print(f"  JOB {job['name']}: {job['status']}/{job['conclusion']}")
            for step in job.get("steps", []):
                c = step.get("conclusion")
                if c not in (None, "success", "skipped"):
                    print(f"    FAILED STEP: {step['name']} -> {c}")
