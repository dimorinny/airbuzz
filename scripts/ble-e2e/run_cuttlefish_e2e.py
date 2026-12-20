#!/usr/bin/env python3
"""Real-BLE end-to-end test suite for AirBuzz Custom on Cuttlefish + netsimd + Bumble.

Exercises the real Android BluetoothGatt (autoConnect=true), real NotificationListenerService,
real ACTION_USER_PRESENT keyguard unlock broadcast, and real native Golden Gate
(Gattlink + LWIP + mbedTLS DTLS-PSK + CoAP /settings & /md/606 + handOff) with zero mocks
inside the app.

Assumes Cuttlefish is booted (default serial 127.0.0.1:6520), virtual_fitbit_air.py is
running (default control API http://127.0.0.1:19999), and the virtual Fitbit Air is already
bonded with the Cuttlefish device.
"""

from __future__ import annotations

import argparse
import html
import json
import subprocess
import sys
import time
import urllib.request
from typing import Any

PKG = "com.davort.airbuzz.custom"
MAIN_ACTIVITY = f"{PKG}/com.davort.airbuzz.ui.MainActivity"


def http_json(base_url: str, method: str, path: str) -> dict[str, Any]:
    req = urllib.request.Request(f"{base_url}{path}", method=method)
    with urllib.request.urlopen(req, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))


class Adb:
    def __init__(self, serial: str):
        self.serial = serial

    def run(self, *args: str, check: bool = True) -> str:
        res = subprocess.run(
            ["adb", "-s", self.serial, *args],
            capture_output=True,
            text=True,
            check=False,
        )
        if check and res.returncode != 0:
            raise RuntimeError(f"adb {' '.join(args)} failed ({res.returncode}): {res.stderr.strip()}")
        return res.stdout

    def shell(self, cmd: str, check: bool = True) -> str:
        return self.run("shell", cmd, check=check)

    def post_notification(self, tag: str, title: str, text: str) -> None:
        safe_title = title.replace("'", "'\\''")
        safe_text = text.replace("'", "'\\''")
        self.shell(f"su 2000 cmd notification post -S bigtext -t '{safe_title}' {tag} '{safe_text}'")

    def cancel_all_shell_notifications(self) -> None:
        # Cancel any lingering com.android.shell notifications cleanly via shell uid 2000.
        out = self.shell("dumpsys notification --noredact | grep 'NotificationRecord(' || true", check=False)
        for line in out.splitlines():
            if "pkg=com.android.shell" in line and "tag=" in line:
                pass
        # NotificationManagerService does not expose a shell cancel command on all builds,
        # so we use unique tags per scenario and clear active status bar notifications via statusbar cmd.
        self.shell("cmd statusbar collapse", check=False)

    def sleep_screen(self) -> None:
        self.shell("input keyevent KEYCODE_SLEEP")
        time.sleep(1.0)

    def wake_and_unlock(self) -> None:
        self.shell("input keyevent KEYCODE_WAKEUP")
        time.sleep(0.8)
        self.shell("input swipe 360 1100 360 300 200")
        time.sleep(1.2)

    def debug_log(self) -> str:
        return self.shell(f"cat /data/data/{PKG}/files/debug.log 2>/dev/null || true", check=False)

    def activity_entries(self) -> list[dict[str, Any]]:
        raw = self.shell(f"cat /data/data/{PKG}/files/activity.json 2>/dev/null || true", check=False).strip()
        if not raw:
            return []
        return json.loads(raw)

    def active_airbuzz_notifications(self) -> list[str]:
        out = self.shell("dumpsys notification --noredact | grep 'NotificationRecord(' || true", check=False)
        return [line.strip() for line in out.splitlines() if f"pkg={PKG}" in line]


def wait_until(desc: str, predicate, timeout_s: float = 30.0, poll_s: float = 0.5) -> Any:
    deadline = time.time() + timeout_s
    last_val = None
    while time.time() < deadline:
        last_val = predicate()
        if last_val:
            return last_val
        time.sleep(poll_s)
    raise AssertionError(f"Timed out after {timeout_s:.1f}s waiting for: {desc} (last={last_val!r})")


def seed_settings_and_restart(adb: Adb) -> None:
    settings = {
        "enabled": True,
        "callMode": "ANYONE",
        "people": [],
        "apps": [],
        "messageTaps": 2,
        "strong": False,
        "quietDnd": False,
        "quietHours": False,
        "quietStart": 1380,
        "quietEnd": 420,
        "quietInUse": True,
        "pausedUntil": 0,
        "theme": "SYSTEM",
        "lightAccent": 0,
        "darkAccent": 0,
        "onboarded": True,
        "activityHinted": True,
        "ringAnyway": False,
        "ringAnywayPeople": [],
        "hiddenCallers": [],
        "chats": {},
        "contactsNotNow": True,
        "buzzOnReconnect": True,
        "messageRules": [
            {
                "id": "rule-alert",
                "pkg": None,
                "matchField": "TEXT_OR_TITLE",
                "pattern": "🚨",
                "taps": 3,
                "strong": True,
                "bypassMerge": True,
                "enabled": True,
            },
            {
                "id": "rule-ping",
                "pkg": None,
                "matchField": "TEXT_OR_TITLE",
                "pattern": "💬",
                "taps": 2,
                "strong": False,
                "bypassMerge": False,
                "enabled": True,
            },
        ],
    }
    xml = (
        '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n'
        "<map>\n"
        f'    <string name="v1">{html.escape(json.dumps(settings, ensure_ascii=False))}</string>\n'
        "</map>\n"
    )
    tmp_path = "/tmp/airbuzz_e2e_settings.xml"
    with open(tmp_path, "w", encoding="utf-8") as f:
        f.write(xml)

    adb.shell(f"mkdir -p /data/data/{PKG}/shared_prefs")
    adb.run("push", tmp_path, f"/data/data/{PKG}/shared_prefs/settings.xml")
    app_uid = adb.shell(f"stat -c %u /data/data/{PKG}").strip()
    adb.shell(
        f"chown {app_uid}:{app_uid} /data/data/{PKG}/shared_prefs /data/data/{PKG}/shared_prefs/settings.xml"
        f" && chmod 660 /data/data/{PKG}/shared_prefs/settings.xml"
        f" && am force-stop {PKG}"
        f" && rm -f /data/data/{PKG}/files/activity.json /data/data/{PKG}/files/debug.log"
    )
    time.sleep(0.5)
    adb.shell(f"am start -n {MAIN_ACTIVITY}")


def main() -> int:
    ap = argparse.ArgumentParser(description="Run AirBuzz Custom real-BLE E2E suite on Cuttlefish")
    ap.add_argument("--serial", default="127.0.0.1:6520")
    ap.add_argument("--band-url", default="http://127.0.0.1:19999")
    args = ap.parse_args()

    adb = Adb(args.serial)
    band = args.band_url

    print("=== Setup: Seed settings, ensure virtual Fitbit Air is in range, restart AirBuzz ===")
    http_json(band, "POST", "/in_range")
    seed_settings_and_restart(adb)

    wait_until(
        "AirBuzz open BLE GATT link + RX CCCD subscription",
        lambda: http_json(band, "GET", "/status")["rx_subscribed"],
        timeout_s=25.0,
    )
    print("PASS setup: BLE GATT link open & RX CCCD subscribed")

    # ------------------------------------------------------------------
    # Scenario 1: Live BLE Ping (2x LOW) + Alert (3x HIGH Strong)
    # ------------------------------------------------------------------
    print("\n=== Scenario 1: Live BLE Buzz (2x LOW Ping + 3x HIGH Strong Alert) ===")
    http_json(band, "POST", "/clear_events")
    adb.sleep_screen()
    adb.post_notification("s1_ping", "E2E Ping", "💬 Live ping over real BLE")

    ev = wait_until(
        "2 LOW haptic taps from Ping",
        lambda: http_json(band, "GET", "/events") if len(http_json(band, "GET", "/events")["haptic_taps"]) >= 2 else None,
        timeout_s=20.0,
    )
    taps = ev["haptic_taps"]
    assert len(taps) == 2 and all(t["strength"] == 2 for t in taps), f"Expected 2 LOW taps, got {taps}"
    wait_until("handOff completed after Ping", lambda: "Handed the channel back to Google Health: done" in adb.debug_log(), timeout_s=10.0)
    print(f"PASS S1a (Ping): 2x LOW taps delivered over real DTLS/CoAP + handOff complete")

    # Wait briefly past handOff, then send 3x Strong Alert (bypasses 15s merge!)
    time.sleep(1.5)
    http_json(band, "POST", "/clear_events")
    adb.post_notification("s1_alert", "E2E Alert", "🚨 Urgent strong alert over real BLE")

    ev = wait_until(
        "3 HIGH haptic taps from Alert",
        lambda: http_json(band, "GET", "/events") if len(http_json(band, "GET", "/events")["haptic_taps"]) >= 3 else None,
        timeout_s=20.0,
    )
    taps = ev["haptic_taps"]
    assert len(taps) == 3 and all(t["strength"] == 3 for t in taps), f"Expected 3 HIGH taps, got {taps}"
    print("PASS S1b (Alert): 3x HIGH (Strong) taps delivered immediately (merge bypassed)")

    # ------------------------------------------------------------------
    # Scenario 2: Out of Range -> Missed Ping (2x) + Alert (3x Strong) -> Auto Catch-Up on Reconnect
    # ------------------------------------------------------------------
    print("\n=== Scenario 2: Out of Range -> Missed Ping + Alert -> Reconnect Coalesced 3x Strong Catch-Up ===")
    # Wait past Rules.MERGE_MS (15s) since Scenario 1b also posted from com.android.shell
    time.sleep(16.0)
    http_json(band, "POST", "/clear_events")
    http_json(band, "POST", "/out_of_range")

    wait_until(
        "AirBuzz detects BLE link drop",
        lambda: "Open link: dropped" in adb.debug_log() and not http_json(band, "GET", "/status")["connected"],
        timeout_s=15.0,
    )
    print("  Link dropped cleanly; posting Ping (2x) + Alert (3x Strong) while out of range...")

    adb.sleep_screen()
    adb.post_notification("s2_ping", "Missed Ping", "💬 Missed ping while away")
    time.sleep(1.0)
    adb.post_notification("s2_alert", "Missed Alert", "🚨 Missed urgent alert while away")

    # Wait for AirBuzz's real 30s connect/retry windows to expire and queue both alerts
    wait_until(
        "Both missed messages queued for reconnect",
        lambda: adb.debug_log().count("for Fitbit Air reconnect") >= 2,
        timeout_s=95.0,
        poll_s=1.0,
    )
    taps_while_away = http_json(band, "GET", "/events")["haptic_taps"]
    assert len(taps_while_away) == 0, f"Expected 0 taps while out of range, got {taps_while_away}"
    missed_notifs_before = adb.active_airbuzz_notifications()
    assert len(missed_notifs_before) == 0, (
        f"Expected 0 loud missed complaint notifications while waiting for reconnect, got: {missed_notifs_before}"
    )
    entries_while_away = [e for e in adb.activity_entries() if e.get("w") in ("Missed Ping", "Missed Alert")]
    assert len(entries_while_away) == 2 and all(e.get("why") == "waiting for Fitbit Air" for e in entries_while_away), (
        f"Expected both entries quietly 'waiting for Fitbit Air', got {entries_while_away}"
    )
    print(f"  Both alerts quietly queued for reconnect (0 taps, 0 missed complaints, ActivityLog='waiting for Fitbit Air')")

    # Walk back into BLE range! Android autoConnect=true reconnects automatically.
    print("  Walking virtual Fitbit Air back in range (POST /in_range)...")
    http_json(band, "POST", "/in_range")

    ev = wait_until(
        "Auto-reconnect + 3.2s settle + coalesced 3x HIGH catch-up buzz",
        lambda: http_json(band, "GET", "/events") if len(http_json(band, "GET", "/events")["haptic_taps"]) >= 3 else None,
        timeout_s=30.0,
    )
    # Give 2s extra to ensure no duplicate second catch-up burst fires
    time.sleep(2.5)
    ev = http_json(band, "GET", "/events")
    taps = ev["haptic_taps"]
    assert len(taps) == 3 and all(t["strength"] == 3 for t in taps), f"Expected ONE coalesced 3x HIGH catch-up, got {taps}"

    entries = adb.activity_entries()
    s2_entries = [e for e in entries if e.get("w") in ("Missed Ping", "Missed Alert")]
    assert len(s2_entries) == 2, f"Expected 2 Scenario 2 activity entries, got {s2_entries}"
    assert all(e["r"] == "BUZZED" and e.get("why") == "delivered on reconnect" for e in s2_entries), (
        f"Expected both entries BUZZED / 'delivered on reconnect', got {s2_entries}"
    )
    missed_notifs_after = adb.active_airbuzz_notifications()
    assert len(missed_notifs_after) == 0, f"Expected missed phone notification auto-cleared, still active: {missed_notifs_after}"
    print("PASS S2: Auto-reconnected via real Android autoConnect, fired ONE coalesced 3x HIGH buzz, updated BOTH activity entries to 'delivered on reconnect', and cleared missed notification!")

    # ------------------------------------------------------------------
    # Scenario 3: Brief BLE Flicker (<3.2s settle) Cancels Timer, Stable Reconnect Still Delivers
    # ------------------------------------------------------------------
    print("\n=== Scenario 3: Brief BLE Flicker (<3.2s) -> Stable Reconnect Delivers 2x LOW ===")
    time.sleep(16.0)
    log_before_s3 = len(adb.debug_log())
    http_json(band, "POST", "/clear_events")
    http_json(band, "POST", "/out_of_range")
    wait_until("BLE link dropped for S3", lambda: not http_json(band, "GET", "/status")["connected"], timeout_s=15.0)

    adb.sleep_screen()
    adb.post_notification("s3_ping", "Flicker Ping", "💬 Message before BLE flicker")
    wait_until(
        "S3 message queued for reconnect",
        lambda: "for Fitbit Air reconnect" in adb.debug_log()[log_before_s3:],
        timeout_s=75.0,
        poll_s=1.0,
    )

    # Brief 1.0s reconnect flicker (< 3.2s settle) -> drop again immediately
    print("  Simulating brief 1.0s BLE flicker...")
    http_json(band, "POST", "/in_range")
    wait_until("Brief flicker connected", lambda: http_json(band, "GET", "/status")["rx_subscribed"], timeout_s=15.0)
    time.sleep(1.0)
    http_json(band, "POST", "/out_of_range")
    wait_until("Flicker disconnected", lambda: not http_json(band, "GET", "/status")["connected"], timeout_s=15.0)
    time.sleep(2.5)
    taps_after_flicker = http_json(band, "GET", "/events")["haptic_taps"]
    assert len(taps_after_flicker) == 0, f"Flicker should NOT have buzzed before 3.2s settle, got {taps_after_flicker}"
    print("  Verified 0 taps during <3.2s flicker; now performing stable reconnect...")

    http_json(band, "POST", "/in_range")
    ev = wait_until(
        "Stable reconnect delivers 2x LOW catch-up",
        lambda: http_json(band, "GET", "/events") if len(http_json(band, "GET", "/events")["haptic_taps"]) >= 2 else None,
        timeout_s=30.0,
    )
    time.sleep(2.0)
    taps = http_json(band, "GET", "/events")["haptic_taps"]
    assert len(taps) == 2 and all(t["strength"] == 2 for t in taps), f"Expected 2 LOW taps on stable reconnect, got {taps}"
    print("PASS S3: Brief <3.2s flicker ignored cleanly; stable reconnect delivered 2x LOW catch-up!")

    # ------------------------------------------------------------------
    # Scenario 4: Unlock Phone While Out of Range -> Reconnect Produces ZERO Taps
    # ------------------------------------------------------------------
    print("\n=== Scenario 4: Unlock Phone While Away -> Zero Spurious Buzz on Reconnect ===")
    time.sleep(16.0)
    log_before_s4 = len(adb.debug_log())
    http_json(band, "POST", "/clear_events")
    http_json(band, "POST", "/out_of_range")
    wait_until("BLE link dropped for S4", lambda: not http_json(band, "GET", "/status")["connected"], timeout_s=15.0)

    adb.sleep_screen()
    adb.post_notification("s4_ping", "Seen Ping", "💬 Message user sees on phone before reconnect")
    wait_until(
        "S4 message queued for reconnect",
        lambda: "for Fitbit Air reconnect" in adb.debug_log()[log_before_s4:],
        timeout_s=75.0,
        poll_s=1.0,
    )

    print("  Unlocking Cuttlefish phone (fires real ACTION_USER_PRESENT)...")
    adb.wake_and_unlock()
    wait_until(
        "AirBuzz clears reconnect queue on phone unlock",
        lambda: "Phone unlocked; cleared" in adb.debug_log()[log_before_s4:],
        timeout_s=10.0,
    )
    adb.sleep_screen()

    print("  Walking virtual Fitbit Air back in range; verifying ZERO buzzes for 10s...")
    http_json(band, "POST", "/in_range")
    wait_until("S4 reconnected", lambda: http_json(band, "GET", "/status")["rx_subscribed"], timeout_s=20.0)
    time.sleep(10.0)
    taps = http_json(band, "GET", "/events")["haptic_taps"]
    assert len(taps) == 0, f"Expected 0 taps after unlock cleared queue, got {taps}"
    s4_entries = [e for e in adb.activity_entries() if e.get("w") == "Seen Ping"]
    assert len(s4_entries) == 1 and s4_entries[0]["r"] == "SKIPPED", (
        f"Expected Seen Ping entry updated to SKIPPED after unlock, got {s4_entries}"
    )
    assert len(adb.active_airbuzz_notifications()) == 0, "Expected 0 complaint notifications in S4"
    print("PASS S4: Unlocking phone cancelled reconnect catch-up cleanly -> 0 taps, entry SKIPPED, 0 complaints!")

    # ------------------------------------------------------------------
    # Scenario 5: Deep Doze + Out of Range -> Wake Check + Quiet Queue -> Auto Reconnect Delivery
    # ------------------------------------------------------------------
    print("\n=== Scenario 5: Real Android Deep Doze -> Out of Range -> Quiet Queue -> Reconnect Delivery ===")
    time.sleep(16.0)
    log_before_s5 = len(adb.debug_log())
    http_json(band, "POST", "/clear_events")
    http_json(band, "POST", "/out_of_range")
    wait_until("BLE link dropped for S5", lambda: not http_json(band, "GET", "/status")["connected"], timeout_s=15.0)

    try:
        adb.sleep_screen()
        adb.shell("dumpsys battery unplug", check=False)
        adb.shell("dumpsys deviceidle force-idle", check=False)
        time.sleep(1.5)
        adb.post_notification("s5_doze", "Doze Ping", "💬 Message arrived in Deep Doze while away")

        # Wait for the 25s connect timeout (or AlarmManager WAKE_CHECK) to cleanly queue it without hanging
        wait_until(
            "S5 Doze message quietly queued for reconnect",
            lambda: "for Fitbit Air reconnect" in adb.debug_log()[log_before_s5:],
            timeout_s=55.0,
            poll_s=1.0,
        )
        assert len(adb.active_airbuzz_notifications()) == 0, (
            f"Expected 0 missed complaint notifications during Deep Doze wait, got: {adb.active_airbuzz_notifications()}"
        )
        # Trigger WAKE_CHECK broadcast explicitly while still in Deep Doze to confirm ActionReceiver path
        adb.shell(f"am broadcast -a com.davort.airbuzz.WAKE_CHECK -n {PKG}/com.davort.airbuzz.service.ActionReceiver")
        time.sleep(1.5)

        print("  Walking virtual Fitbit Air back in range while Cuttlefish is STILL in Deep Doze...")
        http_json(band, "POST", "/in_range")
        ev = wait_until(
            "Deep Doze auto-reconnect delivers 2x LOW catch-up",
            lambda: http_json(band, "GET", "/events") if len(http_json(band, "GET", "/events")["haptic_taps"]) >= 2 else None,
            timeout_s=35.0,
        )
        time.sleep(2.0)
        taps = http_json(band, "GET", "/events")["haptic_taps"]
        assert len(taps) == 2 and all(t["strength"] == 2 for t in taps), f"Expected 2 LOW taps in S5, got {taps}"
        s5_entries = [e for e in adb.activity_entries() if e.get("w") == "Doze Ping"]
        assert len(s5_entries) == 1 and s5_entries[0]["r"] == "BUZZED" and s5_entries[0].get("why") == "delivered on reconnect", (
            f"Expected Doze Ping BUZZED / 'delivered on reconnect', got {s5_entries}"
        )
        assert len(adb.active_airbuzz_notifications()) == 0, "Expected 0 complaint notifications after S5 delivery"
        print("PASS S5: Deep Doze connect timed out cleanly (no freeze, no complaint), autoConnect woke phone and delivered 2x LOW!")
    finally:
        adb.shell("dumpsys deviceidle unforce", check=False)
        adb.shell("dumpsys battery reset", check=False)

    print("\n============================================================")
    print("ALL 5 REAL-BLE CUTTLEFISH E2E SCENARIOS PASSED!")
    print("============================================================")
    return 0


if __name__ == "__main__":
    sys.exit(main())
