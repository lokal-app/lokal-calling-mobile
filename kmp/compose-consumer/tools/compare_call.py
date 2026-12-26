#!/usr/bin/env python3
"""Compares both phones' summaries of one call, and each summary with itself.

The demo logs each finished call's summary as one JSON line. This reads those lines from two Android phones'
logs, pairs them by call ID and prints what agrees and what doesn't.

    python3 tools/compare_call.py <serial> <serial>            # the last call both phones logged
    python3 tools/compare_call.py <serial> <serial> <call id>  # one call
    python3 tools/compare_call.py a.json b.json                # two summaries saved to files

A file holds what the summary page's Copy gives, or the SDK's own `toJson()`.

Each phone measures its own link to the provider's server, so loss, delay and the network grade are shown side by
side but never compared. Nor are the phones' clocks, which can be wrong or changed: times are measured on the
timeline's steady clock. The script exits with 1 when a check fails.
"""
import json
import os
import re
import subprocess
import sys

ADB = os.environ.get("ADB") or os.path.expanduser("~/Library/Android/sdk/platform-tools/adb")
MARK = "call summary json: "


def summaries(source):
    """Every summary a phone logged, or the one in a file, by call ID. The last one of a call wins."""
    if os.path.isfile(source):
        with open(source) as file:
            one = json.load(file)
        return {one["call_id"]: one}
    log = subprocess.run([ADB, "-s", source, "logcat", "-d"], capture_output=True, text=True, errors="replace").stdout
    found = {}
    for line in log.splitlines():
        at = line.find(MARK)
        if at < 0:
            continue
        # The demo ends the line with the call's ID in brackets.
        text = re.sub(r"\s*\[[^\[\]]*\]\s*$", "", line[at + len(MARK):])
        try:
            one = json.loads(text)
        except ValueError:
            continue
        found[one["call_id"]] = one
    return found


class Report:
    def __init__(self):
        self.failed = 0

    def check(self, name, ok, detail):
        if ok is None:
            print(f"  SKIP  {name}: {detail}")
            return
        if not ok:
            self.failed += 1
        print(f"  {'OK  ' if ok else 'FAIL'}  {name}: {detail}")

    def near(self, name, a, b, by, unit=""):
        """Two numbers that should agree to within [by]."""
        if a is None or b is None:
            self.check(name, None, f"{a} and {b}: one side has no value")
        else:
            self.check(name, abs(a - b) <= by, f"{a}{unit} and {b}{unit}, allowed difference {round(by, 1)}{unit}")


def quality(summary, key):
    return (summary.get("quality") or {}).get(key)


# The SDK keeps this many timeline events for a call. Its counters go on past it.
MAX_EVENTS = 500


def timeline_events(summary):
    """The call's events. The demo's log line has them at the top; the SDK's own JSON has them under `timeline`."""
    return summary.get("events") or (summary.get("timeline") or {}).get("events") or []


def span(events, on, off):
    """The time between each [on] event and the [off] after it, in all.

    None when one is still on at the end. The summary doesn't say when the call was over: `duration_seconds` can stop
    earlier, as Agora's does when the other person leaves and the call waits two more seconds for the END message.
    """
    total, since = 0, None
    for event in events:
        if event["type"] == on and since is None:
            since = event["at_millis"]
        elif event["type"] == off and since is not None:
            total += event["at_millis"] - since
            since = None
    return total if since is None else None


def itself(report, name, s):
    """Checks one summary's numbers against each other."""
    print(f"\n{name}, against itself ({s['direction'].lower()}, {s['provider']})")
    events = timeline_events(s)
    # A long call's timeline is full: later events are missing, so it can't be set against the totals.
    full = len(events) >= MAX_EVENTS
    connected_at = next((event["at_millis"] for event in events if event["type"] == "CONNECTED"), None)
    # About when the call ended, on the timeline's own steady clock. The epoch times follow the phone's clock, which can
    # be changed during a call, so they aren't used to measure with. The call can go on a little past this.
    end = connected_at + s["duration_seconds"] * 1000 if connected_at is not None and s["duration_seconds"] is not None else None
    for label, on, off, key in (("muted", "MUTED", "UNMUTED", "muted_millis"), ("on hold", "HELD", "RESUMED", "held_millis"),
                                ("reconnecting", "RECONNECTING", "RECONNECTED", "reconnect_millis")):
        name = f"time {label}: the total and the timeline"
        timed = span(events, on, off)
        if full:
            report.check(name, None, f"the timeline is full at {MAX_EVENTS} events")
        elif timed is None:
            report.check(name, None, f"{s[key]} ms in all; it lasted until the call ended, and the summary doesn't say when that was")
        else:
            report.near(name, s[key], timed, 1_500, " ms")
    for label, kind, key in (("mutes", "MUTED", "mute_count"), ("holds", "HELD", "hold_count"), ("reconnects", "RECONNECTING", "reconnect_count")):
        counted = sum(1 for event in events if event["type"] == kind)
        if full:
            report.check(f"{label}: the count and the timeline", None, f"{s[key]} counted; the timeline is full at {MAX_EVENTS} events")
        else:
            report.check(f"{label}: the count and the timeline", s[key] == counted, f"{s[key]} and {counted}")
    report.check("connected: the summary and the timeline", s["connected"] == (connected_at is not None), f"{s['connected']} and an event at {connected_at}")
    if end is not None and events:
        last = max(event["at_millis"] for event in events)
        # The duration is in whole seconds, and the call can wait two more for the other side's END.
        report.check("duration: no event comes long after the call's end", last <= end + 3_500, f"the last event at {last} ms, the end at {end} ms")
        # By the phone's clock. A difference here is shown, not failed: the clock may have been changed during the call.
        by_clock = s["ended_at_epoch_millis"] - s["started_at_epoch_millis"]
        apart = abs(by_clock - end)
        print(f"  {'OK  ' if apart <= 3_000 else 'INFO'}  duration by the phone's clock: {by_clock} ms, by the timeline {end} ms"
              + ("" if apart <= 3_000 else "; the phone's clock may have changed during the call"))
    # The average bitrate is the bytes over the time they were counted in, which is about the call's duration.
    for way, bytes_key, rate_key in (("sent", "bytes_sent", "send_kbps"), ("received", "bytes_received", "receive_kbps")):
        count, rate = quality(s, bytes_key), quality(s, rate_key)
        if count is None or rate is None or not s["duration_seconds"]:
            report.check(f"bitrate {way}: the average and the bytes", None, "not measured")
        elif "BYTES_UP_TO_LAST_REPORT" in (quality(s, "notes") or []):
            # The phone says its byte totals stop before the call's end, so they can't be set against its length.
            print(f"  INFO  bitrate {way}: {round(rate, 1)} kbps on average; the {count} bytes stop at the provider's last report")
        else:
            from_bytes = count * 8 / 1000 / s["duration_seconds"]
            report.near(f"bitrate {way}: the average and the bytes", round(rate, 1), round(from_bytes, 1), max(2.0, from_bytes * 0.25), " kbps")
    talk = quality(s, "local_talk_millis")
    if talk is not None:
        report.check("own talk time fits in the call", talk <= s["duration_seconds"] * 1000 + 2_000, f"{talk} ms in {s['duration_seconds']} s")


def both(report, a, b):
    """Checks what the two phones should agree on."""
    print("\nThe two phones, against each other")
    # The SDK's own JSON has "agora" where the demo's log line has "AGORA".
    report.check("provider", a["provider"].lower() == b["provider"].lower(), f"{a['provider']} and {b['provider']}")
    report.check("one called and one was called", {a["direction"], b["direction"]} == {"OUTGOING", "INCOMING"}, f"{a['direction']} and {b['direction']}")
    report.check("connected", a["connected"] == b["connected"], f"{a['connected']} and {b['connected']}")
    report.near("duration", a["duration_seconds"], b["duration_seconds"], 3, " s")
    # The phones' own clocks, which the user can change: shown, not judged.
    apart = abs(a["ended_at_epoch_millis"] - b["ended_at_epoch_millis"])
    print(f"  {'OK  ' if apart <= 5_000 else 'INFO'}  when it ended, by each phone's clock: {apart} ms apart" + ("" if apart <= 5_000 else "; a phone's clock is off, or was changed"))
    for sender, receiver in ((a, b), (b, a)):
        who = sender["direction"].lower()
        sent, got = quality(sender, "bytes_sent"), quality(receiver, "bytes_received")
        if sent is None or got is None:
            report.check(f"bytes the {who} side sent and the other received", None, f"{sent} and {got}")
        elif any("BYTES_UP_TO_LAST_REPORT" in (quality(phone, "notes") or []) for phone in (sender, receiver)):
            print(f"  INFO  bytes the {who} side sent and the other received: {sent} and {got}; a total stops at the provider's last report")
        elif sent == 0:
            # Zero is a measured value. With nothing sent there is no percentage to give.
            report.check(f"bytes the {who} side sent and the other received", got <= 2_000, f"{sent} and {got}, allowed 2000 bytes apart")
        else:
            report.check(f"bytes the {who} side sent and the other received", abs(sent - got) <= max(2_000, sent * 0.35),
                         f"{sent} and {got}, {round((got - sent) * 100 / sent)}% apart, allowed 35%")
        talk, heard = quality(sender, "local_talk_millis"), quality(receiver, "remote_talk_millis")
        if talk is None or heard is None:
            report.check(f"talk time of the {who} side: its own count and what the other heard", None, f"{talk} and {heard}")
        elif "REMOTE_TALK_BY_VOLUME" in (quality(receiver, "notes") or []):
            # The receiver's own notes say its count is a guess from volume. Shown, not judged.
            print(f"  INFO  talk time of the {who} side: its own count {talk} ms, heard by the other as about {heard} ms (a guess from volume)")
        else:
            report.near(f"talk time of the {who} side: its own count and what the other heard", talk, heard, max(3_000, talk * 0.3), " ms")
        if talk and quality(receiver, "remote_audio_received") is False:
            report.check(f"the {who} side spoke, and the other heard something", False, "the other phone received no sound")
    print("\nEach phone's own link to the provider, side by side (not compared)")
    for key in ("uplink_loss_percent", "downlink_loss_percent", "round_trip_millis", "worst_network_quality"):
        print(f"  {key}: {a['direction'].lower()} {quality(a, key)} | {b['direction'].lower()} {quality(b, key)}")


def main():
    if len(sys.argv) not in (3, 4):
        sys.exit(__doc__)
    first, second = summaries(sys.argv[1]), summaries(sys.argv[2])
    shared = [call for call in first if call in second]
    if len(sys.argv) == 4:
        call = sys.argv[3]
        if call not in shared:
            sys.exit(f"Call {call} isn't in both logs. In both: {', '.join(shared) or 'none'}")
    elif not shared:
        sys.exit(f"No call is in both logs. First: {', '.join(first) or 'none'}. Second: {', '.join(second) or 'none'}. A phone's log may have rolled over: run this soon after the call.")
    else:
        # The call that ended last.
        call = max(shared, key=lambda one: first[one]["ended_at_epoch_millis"])
    a, b = first[call], second[call]
    print(f"Call {call}")
    report = Report()
    itself(report, sys.argv[1], a)
    itself(report, sys.argv[2], b)
    both(report, a, b)
    print(f"\n{'All checks passed.' if not report.failed else str(report.failed) + ' checks failed.'}")
    sys.exit(1 if report.failed else 0)


if __name__ == "__main__":
    main()
