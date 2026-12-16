#!/usr/bin/env python3
"""Stand in for the backend's call push between two Android phones, with adb instead of FCM.

The demo logs the push the backend would send ("push for the backend: {...}") when a call starts, and a cancel
when the caller gives up. This script watches both phones' logs and delivers each push to the other phone's
debug-only SimulatedPushReceiver, which hands it to the SDK as an FCM service would.

    python3 tools/simulate_push.py 10BF381582002CL emulator-5554

An iOS simulator can be the receiving phone: name it `sim:<udid>` (or `sim:booted`). Its pushes go out with
`xcrun simctl push` as a notification that carries the same data entry; the demo's debug build hands it to the SDK
when the app is in front, or when the user opens the notification. The simulator's own pushes aren't relayed,
since its log isn't readable here.

    python3 tools/simulate_push.py emulator-5554 sim:booted

A real iPhone can be the receiving phone too, through Apple's push service: name it `apns:<VoIP token>` (the demo's
debug build prints "VoIP token: ..."). Rings go out as real VoIP pushes to Apple's sandbox, which wake a closed app;
cancels aren't sent, since every VoIP push must show a call (see the SDK README). It needs an APNs auth key from
the Apple team the app is signed with, in these environment variables:

    APNS_KEY_FILE=~/AuthKey_ABC123.p8 APNS_KEY_ID=ABC123 APNS_TEAM_ID=<team ID> APNS_TOPIC=<bundle ID>.voip \
        python3 tools/simulate_push.py emulator-5554 apns:<token>

Stop it with Ctrl+C.

What it can't copy from FCM: like FCM, it can't reach an app that was force-stopped. Unlike FCM, it can't reach an
app the phone has frozen (Vivo defers the broadcast until the app runs again); FCM comes from Google Play
services, which phone makers usually let through. It is faithful when the app isn't running.
"""
import argparse
import base64
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import threading
import time

PACKAGE = "com.lokalapps.sdk.calling"
RECEIVER = f"{PACKAGE}/com.lokalapps.sdk.calling.demo.SimulatedPushReceiver"
DATA_KEY = "lokal_calling"
# Foreground priority, as FCM gives a high-priority message.
FLAG_RECEIVER_FOREGROUND = "0x10000000"
# A high-priority FCM message puts the app on Android's temporary allowlist for about 10 s, which lifts Doze's
# and background network blocks so it can connect. Without it, a dozing phone's app can't reach Agora.
ALLOWLIST_MILLIS = "10000"
# How long one adb, simctl or openssl command may take. A stalled one must not hold up the pushes that follow.
COMMAND_SECONDS = 15
PUSH_LINE = re.compile(r"LokalCallingDemo \S+ cmd push for the backend: (\{.*\})(?: \[[^\]]*\])?\s*$")


def find_adb():
    sdk = os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Library/Android/sdk")
    local = os.path.join(sdk, "platform-tools", "adb")
    return shutil.which("adb") or (local if os.path.exists(local) else None)


def device_time(adb, serial):
    """The phone's clock in logcat's format, so only lines from now on are read."""
    # One shell word: adb joins arguments with spaces for the phone's shell.
    return subprocess.run([adb, "-s", serial, "shell", "date '+%m-%d %H:%M:%S.000'"],
                          capture_output=True, text=True, check=True, timeout=COMMAND_SECONDS).stdout.strip()


def is_simulator(phone):
    return phone.startswith("sim:")


def deliver_to_simulator(phone, push_json):
    """A notification for the simulator, as an APNs alert push would be: its text, plus the SDK's data entry."""
    push = json.loads(push_json)
    ring = push.get("action") == "ring"
    caller = (push.get("metadata") or {}).get("caller_name") or "Lokal Calling"
    aps = {"alert": {"title": caller, "body": "Incoming call" if ring else "Missed call"}}
    if ring:
        aps["sound"] = "default"
    payload = json.dumps({"Simulator Target Bundle": PACKAGE, "aps": aps, DATA_KEY: push_json})
    result = subprocess.run(["xcrun", "simctl", "push", phone[len("sim:"):], PACKAGE, "-"],
                            input=payload, capture_output=True, text=True, timeout=COMMAND_SECONDS)
    return (result.stdout + result.stderr).strip()


def is_apns(phone):
    return phone.startswith("apns:")


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def der_to_raw(der):
    """openssl signs ECDSA as DER; a JWT wants r and s as 32 bytes each."""
    assert der[0] == 0x30
    i = 2 if der[1] < 0x80 else 3
    parts = []
    for _ in range(2):
        assert der[i] == 0x02
        length = der[i + 1]
        parts.append(der[i + 2:i + 2 + length].lstrip(b"\0").rjust(32, b"\0"))
        i += 2 + length
    return b"".join(parts)


_apns_jwt = {"value": None, "at": 0}


def apns_jwt():
    """Apple's provider token: ES256, signed with the team's APNs key. Reused for 30 minutes, as Apple asks."""
    if _apns_jwt["value"] and time.time() - _apns_jwt["at"] < 30 * 60:
        return _apns_jwt["value"]
    header = b64url(json.dumps({"alg": "ES256", "kid": os.environ["APNS_KEY_ID"]}).encode())
    claims = b64url(json.dumps({"iss": os.environ["APNS_TEAM_ID"], "iat": int(time.time())}).encode())
    signing_input = f"{header}.{claims}".encode()
    der = subprocess.run(["openssl", "dgst", "-sha256", "-sign", os.path.expanduser(os.environ["APNS_KEY_FILE"])],
                         input=signing_input, capture_output=True, check=True, timeout=COMMAND_SECONDS).stdout
    _apns_jwt.update(value=f"{header}.{claims}.{b64url(der_to_raw(der))}", at=time.time())
    return _apns_jwt["value"]


def deliver_to_apns(phone, push_json):
    """A real VoIP push through Apple's sandbox, carrying the SDK's data entry. Only rings: see the docstring."""
    if json.loads(push_json).get("action") != "ring":
        return "not sent: only rings go as VoIP pushes"
    token = phone[len("apns:"):]
    result = subprocess.run([
        # A stalled connection must not hold up the pushes that follow.
        "/usr/bin/curl", "-sS", "--http2", "--max-time", "15", "-o", "-", "-w", " HTTP %{http_code}",
        "-H", f"authorization: bearer {apns_jwt()}",
        "-H", f"apns-topic: {os.environ['APNS_TOPIC']}",
        "-H", "apns-push-type: voip", "-H", "apns-priority: 10", "-H", "apns-expiration: 0",
        "--data", json.dumps({DATA_KEY: push_json}),
        f"https://api.sandbox.push.apple.com/3/device/{token}",
    ], capture_output=True, text=True)
    return (result.stdout + result.stderr).strip()


def deliver(adb, serial, push_json):
    if is_simulator(serial):
        return deliver_to_simulator(serial, push_json)
    if is_apns(serial):
        return deliver_to_apns(serial, push_json)
    subprocess.run([adb, "-s", serial, "shell", "cmd", "deviceidle", "tempwhitelist", "-d", ALLOWLIST_MILLIS, PACKAGE],
                   capture_output=True, text=True, timeout=COMMAND_SECONDS)
    command = ["shell", "am", "broadcast", "-f", FLAG_RECEIVER_FOREGROUND, "-n", RECEIVER,
               "--es", DATA_KEY, shlex.quote(push_json)]
    result = subprocess.run([adb, "-s", serial, *command], capture_output=True, text=True, timeout=COMMAND_SECONDS)
    return (result.stdout + result.stderr).strip()


def relay(adb, source, target):
    try:
        watch(adb, source, target)
    except Exception as e:
        print(f"Stopped watching {source}: {e}", flush=True)
    else:
        print(f"Stopped watching {source}: its log ended. Is the phone still connected?", flush=True)


def watch(adb, source, target):
    since = device_time(adb, source)
    logcat = subprocess.Popen([adb, "-s", source, "logcat", "-v", "raw", "-T", since, "System.out:I", "*:S"],
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
    print(f"Watching {source}; its pushes go to {target}", flush=True)
    for line in logcat.stdout:
        match = PUSH_LINE.search(line)
        if not match:
            continue
        push = match.group(1)
        print(f"{time.strftime('%H:%M:%S')} {source} -> {target}: {push}", flush=True)
        try:
            print(f"    {deliver(adb, target, push)}", flush=True)
        except Exception as e:
            print(f"    not delivered: {e}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("phones", nargs=2, metavar="SERIAL", help="the two phones: adb serials, sim:<udid> for an iOS simulator, or apns:<token> for an iPhone")
    parser.add_argument("--adb", default=find_adb(), help="path to adb")
    args = parser.parse_args()
    if not args.adb:
        sys.exit("adb not found: pass --adb or set ANDROID_HOME")
    first, second = args.phones
    if any(is_apns(p) for p in args.phones):
        missing = [k for k in ("APNS_KEY_FILE", "APNS_KEY_ID", "APNS_TEAM_ID", "APNS_TOPIC") if not os.environ.get(k)]
        if missing:
            sys.exit(f"apns: needs {', '.join(missing)}; see the docstring")
        key = os.path.expanduser(os.environ["APNS_KEY_FILE"])
        if not os.path.isfile(key):
            sys.exit(f"apns: no key file at {key}")
        try:
            apns_jwt()
        except subprocess.CalledProcessError as e:
            sys.exit(f"apns: openssl couldn't sign with {key}: {e.stderr.decode().strip()}")
        except subprocess.TimeoutExpired:
            sys.exit(f"apns: openssl didn't sign with {key} within {COMMAND_SECONDS} s")
    watchers = []
    for source, target in ((first, second), (second, first)):
        if is_apns(source):
            print(f"Not watching {source}: an iPhone's log isn't read here, so its pushes aren't relayed", flush=True)
            continue
        if is_simulator(source):
            print(f"Not watching {source}: its log isn't readable here, so its pushes aren't relayed", flush=True)
            continue
        watchers.append(threading.Thread(target=relay, args=(args.adb, source, target), daemon=True))
    for watcher in watchers:
        watcher.start()
    try:
        # Until Ctrl+C, or until no phone is being watched any more: a phone that reconnects isn't picked up again.
        while any(watcher.is_alive() for watcher in watchers):
            time.sleep(1)
        sys.exit("Nothing left to watch. Start the relay again once the phones are connected.")
    except KeyboardInterrupt:
        print("Stopped")


if __name__ == "__main__":
    main()
