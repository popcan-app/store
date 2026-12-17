"""Runs on the Docker host: boots the throwaway image and drives the store through the test caller. smoke.py <name> [keep]."""
import base64
import json
import os
import re
import sqlite3
import subprocess
import sys
import time

NAME, KEEP = sys.argv[1], len(sys.argv) > 2
WORK = os.path.dirname(os.path.abspath(__file__))
STORE, GMS, VENDING = "app.popcan.store", "com.google.android.gms", "com.android.vending"
OPT_IN = (STORE, GMS, VENDING)
SERVICES_CERTIFICATE = "f0e672af4dda73004c2493a2e5b45642935fad005731cf491049abf542e62910"
PLAY_CERTIFICATE = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"
STRANGERS = ("app.popcan.stranger", "app.popcan.insider")
REFUSED = "call=refused other=refused interface=refused dump=refused"
QUERY, LOOKED_UP = "periodic table", "org.mozilla.focus"
PAGE = {"downloads", "ads", "ageRating", "stars", "contact", "privacyPolicy", "permissions", "dataSafety"}
SMALL, SPLIT, BIG = "com.google.android.calculator", "com.google.android.apps.authenticator2", "com.google.android.apps.maps"
PRIVATE = "/data/user/0/app.popcan.store/no_backup"
CHECKIN = "content://com.google.android.gms.microg.settings/check-in"
NFT = """
add table inet smoke
flush table inet smoke
add set inet smoke uids { type uid; flags dynamic; counter; size 4096; }
add chain inet smoke out { type filter hook output priority 300; }
add chain inet smoke broken
add rule inet smoke out oifname != "lo" update @uids { meta skuid counter }
add rule inet smoke out jump broken
"""

passed, failed, environment = [], [], []


def sh(*command, stdin=None):
    done = subprocess.run(command, input=stdin, capture_output=True, text=True, errors="replace")
    return (done.stdout + done.stderr).strip()


def android(*command, user="0", classpath=None):
    flags = [part for pair in environment for part in ("-e", pair)]
    if classpath:
        flags += ["-e", f"CLASSPATH={classpath}"]
    return sh("docker", "exec", "-u", user, *flags, NAME, *command)


def script(text, **options):
    return android("/system/bin/sh", "-c", text, **options)


def content(authority, method, argument=None):
    extra = ["--arg", base64.b64encode(json.dumps(argument).encode()).decode()] if argument is not None else []
    out = android("/system/bin/content", "call", "--uri", f"content://{authority}", "--method", method, *extra)
    found = re.search(r"\{r=(.*)\}\]", out, re.S)
    return found[1] if found else out


def hook(method, **argument):
    answer = content("app.popcan.device.smoke", method, argument)
    try:
        return json.loads(base64.b64decode(answer))
    except ValueError:
        return {"exception": answer}


def call(method, **params):
    return hook("call", request=json.dumps({"v": 1, "id": "smoke", "method": method, "params": params}))


def result(method, **params):
    return call(method, **params).get("response", {}).get("result", {})


def code(method, **params):
    return call(method, **params).get("response", {}).get("error", {}).get("code")


def network(*command, stdin=None):
    pid = sh("docker", "inspect", "-f", "{{.State.Pid}}", NAME)
    return sh("sudo", "nsenter", "-t", pid, "-n", *command, stdin=stdin)


def control(method, **params):
    return json.loads(network(f"{WORK}/devicectl", "-addr", "@popcan.device", "-timeout", "2m", "call", method, json.dumps(params)).splitlines()[0])


def packets(package):
    rows = json.loads(network("nft", "-j", "list", "set", "inet", "smoke", "uids"))["nftables"]
    elements = next(row["set"] for row in rows if "set" in row).get("elem", [])
    return next((e["elem"]["counter"]["packets"] for e in elements if e["elem"]["val"] == uids[package]), 0)


def break_network(rule):
    network("nft", "add", "rule", "inet", "smoke", "broken", "meta", "skuid", str(uids[STORE]), *rule.split())


def mend_network():
    network("nft", "flush", "chain", "inet", "smoke", "broken")


def processes(package):
    return [line for line in android("/system/bin/ps", "-A", "-o", "NAME").splitlines() if line.split(":")[0] == package]


def log():
    return android("/system/bin/logcat", "-d", "-b", "all", "-v", "uid").splitlines()


def check(name, good, detail=""):
    (passed if good else failed).append(name)
    print(f"{'ok  ' if good else 'FAIL'} {name}" + (f": {detail}" if detail != "" and (not good or detail is not True) else ""), flush=True)


def until(condition, seconds, step=0.2):
    end = time.monotonic() + seconds
    while True:
        value = condition()
        if value or time.monotonic() > end:
            return value
        time.sleep(step)


def booted():
    network("nft", "-f", "-", stdin=NFT)
    if not until(lambda: sh("docker", "exec", NAME, "/system/bin/getprop", "sys.boot_completed") == "1", 240, 1):
        sys.exit("smoke: Android did not boot")
    variables = script("cat /proc/$(pidof system_server)/environ").split("\0")
    environment[:] = [v for v in variables if re.match(r"(PATH|ANDROID_(ROOT|DATA|ART_ROOT|I18N_ROOT|TZDATA_ROOT)|\w*CLASSPATH)=", v)]
    until(lambda: '"ready":true' in network(f"{WORK}/devicectl", "-addr", "@popcan.device", "hello").replace(" ", ""), 120, 1)
    listed = re.findall(r"package:(\S+) uid:(\d+)", android("/system/bin/pm", "list", "packages", "-U"))
    uids.update({name: int(uid) for name, uid in listed})


def restart():
    sh("docker", "restart", NAME)
    booted()
    time.sleep(15)


def staged():
    return script(f"find {PRIVATE}/staging -type f").splitlines()


def started(package):
    details = result("details", packages=[package])["apps"][0]
    return details, result("download", package=package, versionCode=details["versionCode"])["download"]


def finished(download, seconds=240):
    until(lambda: result("download.status", download=download).get("state") in ("ready", "failed", "cancelled"), seconds)
    return result("download.status", download=download)


def top():
    return script("dumpsys activity activities 2>/dev/null | grep topResumedActivity")


def picture():
    network(f"{WORK}/devicectl", "-addr", "@popcan.device", "screenshot", f"{WORK}/sign-in.png")
    return os.path.getsize(f"{WORK}/sign-in.png")


def drawn():
    return until(lambda: picture() > 50_000, 60, 1)


def sign_in_state():
    return result("auth.status").get("signIn", {}).get("state")


def cookies():
    path = f"/data/user/0/{STORE}/app_webview/Default/Cookies"
    with open(f"{WORK}/cookies", "wb") as copy:
        subprocess.run(["docker", "exec", NAME, "/system/bin/cat", path], stdout=copy, check=True)
    with sqlite3.connect(f"{WORK}/cookies") as database:
        return database.execute("SELECT host_key, name FROM cookies").fetchall()


def signatures():
    rows = [row.split("=", 1) for row in content("app.popcan.stranger", "signatures").split()]
    return {name: value.split("/") for name, value in rows}


def certificates():
    listed = control("packages.list", thirdParty=False)["result"]["packages"]
    return {p["package"]: (p["signers"], p.get("signerLineage", [])) for p in listed}


def disabled():
    return {p for p in OPT_IN if f"package:{p}" in android("/system/bin/pm", "list", "packages", "-d").split()}


def installed():
    signers = {package: value[0] for package, value in certificates().items()}
    own = open(f"{WORK}/certificate").read().strip()
    check("the store is signed as built", signers.get(STORE) == [own], signers.get(STORE))
    for package in (GMS, VENDING):
        check(f"{package} has the Popcan Services certificate", signers.get(package) == [SERVICES_CERTIFICATE], signers.get(package))
    for package in OPT_IN:
        dump = script(f"dumpsys package {package}")
        check(f"{package} is a privileged system app", "codePath=/system/priv-app/" in dump and "PRIVILEGED" in dump)
    dump = script(f"dumpsys package {STORE}")
    granted = set(re.findall(r"(android\.permission\.\w+): granted=true", dump))
    check("the store holds its two permissions", granted == {"android.permission.INTERNET", "android.permission.GET_ACCOUNTS_PRIVILEGED"}, sorted(granted))
    complaints = [line for line in log() if "not in privileged permission allowlist" in line and any(p + " " in line for p in OPT_IN)]
    reported = android("/system/bin/getprop", "ro.control_privapp_permissions") == "log"
    check("the allowlist covers every privileged permission", reported and not complaints, (reported, complaints[:3]))


def quiet():
    check("everything is disabled on the first boot", disabled() == set(OPT_IN), disabled())
    births = [line for line in log() if "am_proc_start" in line and any(f",{p}" in line for p in OPT_IN)]
    check("nothing has started", not births and not any(processes(p) for p in OPT_IN), births)
    check("nothing has sent a packet", not any(packets(p) for p in OPT_IN))
    answer = hook("bind")
    check("a disabled store cannot be bound", not answer.get("connected"), answer)
    for package in OPT_IN:
        android("/system/bin/pm", "enable", package)
    check("root cannot enable them behind the owner's back", disabled() == set(OPT_IN), disabled())
    switched = control("services.configure", store=True)
    time.sleep(5)
    check("the owner's switch enables the store only", disabled() == {GMS, VENDING}, (switched, disabled()))
    check("enabling the store starts nothing", not processes(STORE) and not packets(STORE))


def gate():
    check("the system app is served", hook("bind").get("connected") and result("hello").get("protocol") == 1)
    check("a stranger cannot bind", content("app.popcan.stranger", "bind") == "SecurityException")
    check("an installer that binds is refused every transaction", content("app.popcan.insider", "bind") == f"bound {REFUSED}")
    for who in ("stranger", "insider"):
        check(f"the {who} is refused on a borrowed binder", content(f"app.popcan.{who}", "transact") == REFUSED)
    for user in ("0", "1000", "2000"):
        answer = android("/system/bin/app_process", "/", "app.popcan.stranger.Shell", user=user, classpath="/system/app/Stranger/Stranger.apk")
        check(f"uid {user} is refused", answer == f"uid {user} {REFUSED}", answer)
    android("/system/bin/cmd", "activity", "start-service", "-n", f"{STORE}/.StoreService", user="2000")
    time.sleep(1)
    check("the shell cannot keep the service started", "startRequested=true" not in script(f"dumpsys activity services {STORE}"))
    answer = android("/system/bin/cmd", "activity", "start-activity", "-n", f"{STORE}/.auth.SignInActivity", user="2000")
    check("the shell cannot open the sign-in page", "not exported" in answer)


def no_mode():
    check("the mode is none", result("auth.status").get("mode") == "none")
    codes = [code("search", query=QUERY), code("details", packages=[LOOKED_UP]), code("reviews", package=LOOKED_UP), code("download", package=LOOKED_UP, versionCode=1)]
    check("without a mode every lookup is refused", codes == ["mode_required"] * 4, codes)
    time.sleep(5)
    lookups = [line for line in log() if "resolv" in line and f" {uids[STORE]} " in line]
    check("without a mode nothing is sent", packets(STORE) == 0 and not lookups, lookups[:3])


def anonymous():
    check("anonymous is selected", result("auth.select", mode="anonymous").get("action", "") is None)
    time.sleep(3)
    check("selecting anonymous sends nothing yet", packets(STORE) == 0)
    apps = result("search", query=QUERY).get("apps", [])
    check("search answers", len(apps) > 5, f"{len(apps)} apps")
    check("search sends packets, so the counter works", packets(STORE) > 0)
    answer = result("details", packages=[LOOKED_UP, "com.example.missing"])
    check("details answer", [a["package"] for a in answer.get("apps", [])] == [LOOKED_UP] and answer["missing"] == ["com.example.missing"])
    page = result("details", packages=[LOOKED_UP])["apps"][0]
    absent = PAGE - page.keys()
    check("the details of one app fill the page", not absent, sorted(absent))
    first = result("reviews", package=LOOKED_UP)
    second = result("reviews", package=LOOKED_UP, page=first.get("next") or "none")
    check("two pages of reviews arrive", first.get("reviews") and second.get("reviews") and first["reviews"] != second["reviews"], len(first.get("reviews", [])))


def download():
    hook("events")
    details, number = started(SMALL)
    status = finished(number)
    kinds = [f["kind"] for f in status.get("files", [])]
    check("a small app is downloaded with its splits", status.get("state") == "ready" and kinds.count("base") == 1 and "split" in kinds, (status.get("state"), kinds))
    events = [e for e in hook("events").get("events", []) if e["data"]["download"] == number]
    seen = [e["data"]["state"] for e in events]
    moving = [e["data"]["received"] for e in events if e["data"]["state"] == "downloading"]
    check("progress arrives", seen[:2] == ["resolving", "downloading"] and seen[-1] == "ready" and moving == sorted(moving), list(zip(seen, [e["data"]["received"] for e in events])))
    check("events are one-way and from the store", all(e["oneway"] and e["uid"] == uids[STORE] for e in events))
    opened = [call("download.open", download=number, file=f["file"]) for f in status["files"]]
    check("the descriptors hold the announced bytes", [o.get("sha256") for o in opened] == [f["sha256"] for f in status["files"]])
    check("the descriptors are read-only", not any(o.get("writable", True) for o in opened))
    answer = hook("install", package=SMALL, download=number, files=len(kinds))
    paths = android("/system/bin/pm", "path", SMALL).splitlines()
    check("Android installs the files", answer.get("status") == 0 and len(paths) == len(kinds), answer.get("message", answer))
    signers, lineage = certificates()[SMALL]
    check("Play named the installed certificate or one it was rotated from", set(signers + lineage) & set(details["certSha256"]), (signers, lineage))
    result("download.release", download=number)
    check("release deletes the files", not staged() and code("download.status", download=number) == "unknown_download")


def cancel():
    _, number = started(BIG)
    until(lambda: result("download.status", download=number).get("received", 0) > 0, 60, 0)
    before = result("download.status", download=number)
    state = result("download.cancel", download=number).get("state")
    time.sleep(2)
    check("a running download is cancelled", before.get("state") == "downloading" and state == "cancelled" and not staged(), (before.get("state"), state, staged()))
    at = packets(STORE)
    time.sleep(5)
    check("a cancelled download sends nothing more", packets(STORE) - at < 10, packets(STORE) - at)


def broken():
    break_network("drop")
    codes = [code("search", query=QUERY), code("details", packages=[LOOKED_UP])]
    check("no network is the error network", codes == ["network"] * 2, codes)
    mend_network()
    break_network("quota over 100 kbytes drop")
    _, number = started(BIG)
    status = finished(number)
    check("a transfer that breaks fails with network", (status.get("state"), status.get("error")) == ("failed", "network") and not staged(), {k: status.get(k) for k in ("state", "error", "received", "total")})
    mend_network()
    break_network("quota over 100 kbytes drop")
    _, number = started(BIG)
    until(lambda: result("download.status", download=number).get("received", 0) > 0, 60)
    time.sleep(4)
    mend_network()
    status = finished(number)
    check("a transfer that breaks for a moment goes on", status.get("state") == "ready", {k: status.get(k) for k in ("state", "error")})
    result("download.release", download=number)


def unbound():
    break_network("quota over 100 kbytes drop")
    _, number = started(BIG)
    until(lambda: result("download.status", download=number).get("received", 0) > 0, 60)
    running = result("download.status", download=number).get("state")
    hook("unbind")
    mend_network()
    time.sleep(3)
    check("unbinding cancels a download and deletes its files", running == "downloading" and not staged(), (running, staged()))
    services = script(f"dumpsys activity services {STORE}")
    check("unbinding stops the service", "/.StoreService" not in services)
    at = packets(STORE)
    time.sleep(30)
    check("after unbinding nothing is sent", packets(STORE) - at < 10, f"{packets(STORE) - at} packets in 30 s")
    check("the process is only cached", "cached=true" in script(f"dumpsys activity processes {STORE}"))
    check("the mode stays after binding again", hook("bind").get("connected") and result("auth.status").get("mode") == "anonymous")


def kept():
    vault = f"{PRIVATE}/vault/auth"
    readable = script(f"grep -c -a -i -E 'anonymous|gsf|token' {vault}")
    check("the stored session is not readable", readable == "0", readable)
    before = script(f"sha256sum {vault}")
    restart()
    check("after a restart nothing starts by itself", not processes(STORE) and packets(STORE) == 0)
    check("the Keystore opens the session after a restart", hook("bind").get("connected") and result("auth.status").get("mode") == "anonymous")
    found = result("details", packages=[LOOKED_UP]).get("apps")
    check("the stored session still works and is the same", bool(found) and script(f"sha256sum {vault}") == before)


def sign_in():
    def opened():
        answer = call("auth.select", mode="manual", signIn=True)
        return answer.get("screen") and answer["response"]["result"]["action"] == "sign_in" and "exception" not in hook("show")

    check("the sign-in page opens", opened() and until(lambda: "SignInActivity" in top(), 20) and sign_in_state() == "open", top())
    check("Google's page is drawn", drawn(), f"{os.path.getsize(WORK + '/sign-in.png')} bytes, see sign-in.png")
    check("the returned screen works once", "exception" in hook("show"))
    page = os.path.getsize(f"{WORK}/sign-in.png")
    android("/system/bin/input", "tap", "180", "952")
    moved = until(lambda: picture() not in range(page - 2000, page + 2000), 20, 1)
    android("/system/bin/input", "keyevent", "BACK")
    time.sleep(3)
    check("back returns to the previous page", moved and "SignInActivity" in top() and sign_in_state() == "open", (moved, top()))
    android("/system/bin/input", "keyevent", "BACK")
    closed = until(lambda: "SignInActivity" not in top(), 10)
    state = sign_in_state()
    check("back on the first page closes the sign-in at once", closed and state == "idle", (closed, state))
    opened()
    first = top()
    check("selecting again opens a new page instead", opened() and until(lambda: "SignInActivity" in top() and top() != first, 10) and drawn() and sign_in_state() == "open", (first, top()))
    result("auth.select", mode="anonymous")
    check("selecting another mode closes the page", until(lambda: "SignInActivity" not in top(), 10))
    opened()
    drawn()
    hook("unbind")
    check("unbinding closes the page", until(lambda: "SignInActivity" not in top(), 10), top())
    time.sleep(10)
    at = packets(STORE)
    time.sleep(30)
    check("after the page nothing is sent", packets(STORE) - at < 10, f"{packets(STORE) - at} packets in 30 s")
    hook("bind")
    for seconds in (1, 2, 3, 4, 6):
        opened()
        time.sleep(seconds)
        result("auth.select", mode="anonymous")
        time.sleep(1)
    time.sleep(35)
    check("no cookie is left, even when the page closes while it loads", cookies() == [], cookies())


def system_app():
    hook("unbind")
    selected = control("store.auth.select", mode="anonymous")
    check("the system app selects anonymous itself", selected.get("result", {}).get("status", {}).get("mode") == "anonymous", selected)
    found = control("store.search", query=QUERY)
    check("the system app understands the search", len(found.get("result", {}).get("apps", [])) > 5, found.get("error", True))
    answer = control("store.details", packages=[SPLIT, "com.example.missing"])
    details = answer.get("result", {})
    check("the system app understands the details", [a["package"] for a in details.get("apps", [])] == [SPLIT] and details["missing"] == ["com.example.missing"], answer.get("error", True))
    queued = control("store.install", id="smoke", package=SPLIT, versionCode=details["apps"][0]["versionCode"], users=[0])

    def stage():
        return next((i for i in control("store.installs").get("result", {}).get("installs", []) if i["id"] == "smoke"), {})

    done = until(lambda: stage().get("stage") in ("installed", "failed"), 240, 2) and stage()
    check("the system app installs an app with its splits", done and done["stage"] == "installed" and len(android("/system/bin/pm", "path", SPLIT).splitlines()) > 1, (queued, done))
    check("it leaves no files in the store", not staged(), staged())
    hook("bind")


def signed_out():
    check("none deletes the stored session", result("auth.select", mode="none")["status"]["mode"] == "none" and not script(f"ls {PRIVATE}/vault"))
    at = packets(STORE)
    codes = code("search", query=QUERY)
    time.sleep(5)
    check("after none nothing is sent", codes == "mode_required" and packets(STORE) - at < 10, packets(STORE) - at)


def silent():
    lines = log()
    found = [line for line in lines if QUERY in line.lower() or LOOKED_UP in line or re.search(r"ya29\.|aas_et/|oauth2_4/|oauth_token", line)]
    check("the log has no search text, lookup or token", len(lines) > 1000 and not found, found[:3] or f"{len(lines)} lines")


def microg():
    plain = signatures()
    check("disabled microG shows its own certificate", all(plain[p] == [SERVICES_CERTIFICATE] * 2 for p in (GMS, VENDING)))
    control("signatures.set", enabled=True)
    control("device.gcm", mode="off")
    restart()
    check("disabled microG stays off after a restart", disabled() == {GMS, VENDING} and not processes(GMS) and not packets(GMS) and not packets(VENDING), disabled())

    def checked_in():
        found = re.search(r"lastCheckin=(\d+)", android("/system/bin/content", "query", "--uri", CHECKIN))
        return bool(found) and found[1] != "0"

    def pushing():
        return ":5228" in network("ss", "-Htn", "state", "established")

    switched = control("services.configure", microg=True)
    check("the owner's switch enables microG", not disabled() and switched.get("result", {}).get("push") == "off", switched)
    restart()
    faked = {name for name, value in signatures().items() if value != plain.get(name)}
    check("the signature override covers microG and its store and nothing else", faked == {GMS, VENDING}, sorted(faked))
    check("they show Google's certificate", all(signatures()[p] == [PLAY_CERTIFICATE] * 2 for p in (GMS, VENDING)))
    check("apps that only ask for an override get none", all(signatures()[p] == plain[p] for p in STRANGERS))
    time.sleep(30)
    check("microG starts", bool(processes(GMS)), processes(GMS))
    check("with push off microG neither checks in nor sends", not checked_in() and not pushing() and packets(GMS) == 0, packets(GMS))

    hook("bind")
    check("the microg mode without an account says so", code("auth.select", mode="microg") == "account_unknown")
    check("an unknown account is refused", code("auth.select", mode="microg", account="nobody@example.com") == "account_unknown")
    check("the mode stays none", result("auth.status").get("mode") == "none" and packets(STORE) == 0)

    control("device.gcm", mode="real")
    restart()
    check("with push on microG checks in and connects", until(lambda: checked_in() and pushing(), 120, 2), (checked_in(), pushing()))
    row = android("/system/bin/content", "query", "--uri", CHECKIN)
    secrets = [v for v in re.findall(r"(?:androidId|securityToken)=(-?\d+)", row) if v != "0"]
    check("microG keeps its device token out of the log", len(secrets) == 2 and not any(s in line for line in log() for s in secrets), f"{len(secrets)} secrets")
    control("device.gcm", mode="off")
    check("push off closes the connection", until(lambda: not pushing(), 60, 2))
    control("services.configure", microg=False, store=False)
    check("switched off again, nothing is left running", disabled() == set(OPT_IN) and not any(processes(p) for p in OPT_IN), disabled())
    crashes = android("/system/bin/logcat", "-d", "-b", "crash")
    check("nothing crashed", not any(p in crashes for p in OPT_IN), crashes[:500])


uids = {}
sh("docker", "rm", "-f", NAME)
sh("docker", "volume", "rm", f"{NAME}-data")
boot = subprocess.run(["bash", f"{WORK}/device/scripts/boot.sh"], env={**os.environ, "IMAGE": f"{NAME}:latest", "NAME": NAME, "ADB_KEY": "", "ADB_PORT": ""}, capture_output=True, text=True)
if boot.returncode != 0:
    sys.exit(f"smoke: {boot.stderr.strip()}")
try:
    booted()
    time.sleep(15)
    for step in (installed, quiet, gate, no_mode, anonymous, download, cancel, broken, unbound, kept, sign_in, system_app, silent, signed_out, microg):
        print(f"-- {step.__name__}", flush=True)
        try:
            step()
        except Exception as error:
            check(f"{step.__name__} ran to its end", False, repr(error))
            mend_network()
finally:
    if not KEEP:
        sh("docker", "rm", "-f", NAME)
        sh("docker", "volume", "rm", f"{NAME}-data")
print(f"smoke: {len(passed)} passed, {len(failed)} failed")
sys.exit(1 if failed else 0)
