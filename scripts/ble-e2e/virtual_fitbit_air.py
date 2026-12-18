#!/usr/bin/env python3
"""Virtual Fitbit Air BLE peripheral over Cuttlefish netsimd/RootCanal + Golden Gate stack.

Speaks the real wire protocol end-to-end with AirBuzz's Android BluetoothGatt + native
Golden Gate (Gattlink + LWIP + mbedTLS DTLS-PSK + CoAP /settings & /md/606) stack:

  Android Cuttlefish (AirBuzz)
    <-- real BLE GATT (netsimd / Bumble) -->
      virtual_fitbit_air.py (abbaff00 service, TX=abbaff01, RX=abbaff02)
        <-- UDP 19000/19001 (raw Gattlink) -->
          gg-stack-tool (official Golden Gate C Node DSNG + BOOTSTRAP PSK)
            <-- UDP 19200/19201 (plaintext CoAP) -->
              CoAP /settings & /md/606 handler (records real haptic taps!)

Control HTTP API on 127.0.0.1:19999:
  GET  /status       - live link, advertising, silent, strength, tap counts
  GET  /events       - full event & haptic tap trace
  POST /clear_events - reset recorded taps/events
  POST /out_of_range - stop advertising & disconnect BLE ACL
  POST /in_range     - resume BLE advertising (triggers Android autoConnect)
  POST /silent       - stop answering Tracker TX writes (simulate silent spell)
  POST /wake         - resume answering and emit a wake packet on RX
"""

from __future__ import annotations

import argparse
import asyncio
import json
import os
import signal
import socket
import struct
import subprocess
import sys
import time
from typing import Any

from bumble.core import AdvertisingData, UUID
from bumble.device import Connection, Device
from bumble.gatt import Characteristic, CharacteristicValue, Service
from bumble.hci import Address, HCI_REMOTE_USER_TERMINATED_CONNECTION_ERROR, OwnAddressType
from bumble.pairing import PairingConfig, PairingDelegate
from bumble.transport import open_transport_or_link

# Exact Fitbit Air Tracker GATT UUIDs (AirBand.kt)
TRACKER_SERVICE_UUID = UUID("abbaff00-e56a-484c-b832-8b17cf6cbfe8")
TRACKER_TX_UUID = UUID("abbaff01-e56a-484c-b832-8b17cf6cbfe8")  # Phone writes here
TRACKER_RX_UUID = UUID("abbaff02-e56a-484c-b832-8b17cf6cbfe8")  # Band notifies here

# Official Golden Gate public BOOTSTRAP PSK (jni_gg_stackbuilder.cpp)
BOOTSTRAP_PSK_SPEC = "BOOTSTRAP:810654e336adcab0a03c60f74aa0b6fb"

# AirHaptics payloads (AirHaptics.kt)
HAPTICS_LOW = 2
HAPTICS_HIGH = 3
HAPTICS_READ_REQ = bytes([0x0A, 0x01, 0x01])


def haptics_entry(strength: int) -> bytes:
    return bytes([0x0A, 0x04, 0x0A, 0x02, 0x08, strength & 0xFF])


def encode_battery_payload(percent: int = 87, on_charger: bool = False, millivolts: int = 4020) -> bytes:
    """Protobuf fields 10 (charger), 12 (millivolts), 13 (percent) for AirBattery.decode."""
    def varint(n: int) -> bytes:
        out = bytearray()
        while True:
            b = n & 0x7F
            n >>= 7
            if n:
                out.append(b | 0x80)
            else:
                out.append(b)
                return bytes(out)

    out = bytearray()
    out += bytes([(10 << 3) | 0]) + varint(1 if on_charger else 0)
    out += bytes([(12 << 3) | 0]) + varint(millivolts)
    out += bytes([(13 << 3) | 0]) + varint(percent)
    return bytes(out)


def parse_coap(data: bytes) -> dict[str, Any] | None:
    if len(data) < 4:
        return None
    b0, code, msg_id = struct.unpack("!BBH", data[:4])
    ver = (b0 >> 6) & 0x03
    msg_type = (b0 >> 4) & 0x03
    tkl = b0 & 0x0F
    if ver != 1 or len(data) < 4 + tkl:
        return None
    token = data[4 : 4 + tkl]
    idx = 4 + tkl
    opt_num = 0
    uri_paths: list[str] = []
    payload = b""
    while idx < len(data):
        byte = data[idx]
        idx += 1
        if byte == 0xFF:
            payload = data[idx:]
            break
        delta = (byte >> 4) & 0x0F
        length = byte & 0x0F
        if delta == 13:
            delta = data[idx] + 13
            idx += 1
        elif delta == 14:
            delta = struct.unpack("!H", data[idx : idx + 2])[0] + 269
            idx += 2
        if length == 13:
            length = data[idx] + 13
            idx += 1
        elif length == 14:
            length = struct.unpack("!H", data[idx : idx + 2])[0] + 269
            idx += 2
        opt_num += delta
        val = data[idx : idx + length]
        idx += length
        if opt_num == 11:  # Uri-Path
            uri_paths.append(val.decode("utf-8", errors="replace"))
    return {
        "type": msg_type,
        "code": code,
        "msg_id": msg_id,
        "token": token,
        "path": "/" + "/".join(uri_paths) if uri_paths else "/",
        "payload": payload,
    }


def build_coap_response(msg_type: int, code: int, msg_id: int, token: bytes, payload: bytes = b"") -> bytes:
    # msg_type: 2 = ACK (piggybacked response to CON), 1 = NON
    b0 = (1 << 6) | ((msg_type & 0x03) << 4) | (len(token) & 0x0F)
    hdr = struct.pack("!BBH", b0, code & 0xFF, msg_id & 0xFFFF) + token
    if payload:
        return hdr + b"\xFF" + payload
    return hdr


class VirtualFitbitAir:
    def __init__(
        self,
        gg_stack_tool: str,
        transport_spec: str,
        control_port: int = 19999,
        address: str = "F1:7B:17:A1:00:01",
        name: str = "Fitbit Air",
    ) -> None:
        self.gg_stack_tool = gg_stack_tool
        self.transport_spec = transport_spec
        self.control_port = control_port
        self.address = address
        self.name = name

        # UDP ports connecting this script to gg-stack-tool
        self.gg_bottom_in_port = 19000   # we send BLE TX -> gg-stack-tool receives
        self.gg_bottom_out_port = 19001  # gg-stack-tool sends -> we listen & BLE RX notify
        self.gg_top_in_port = 19200      # we send CoAP resp -> gg-stack-tool receives
        self.gg_top_out_port = 19201     # gg-stack-tool sends CoAP req -> we listen
        self.gg_cmd_port = 17001
        self.gg_evt_port = 17101

        self.loop: asyncio.AbstractEventLoop | None = None
        self.device: Device | None = None
        self.connection: Connection | None = None
        self.rx_char: Characteristic | None = None
        self.rx_subscribed = False
        self.advertising = False
        self.silent = False
        self.in_range = True
        self.strength = HAPTICS_LOW

        self.gg_proc: subprocess.Popen[bytes] | None = None
        self.udp_send_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.notify_queue: asyncio.Queue[bytes] = asyncio.Queue()

        self.events: list[dict[str, Any]] = []
        self.haptic_taps: list[dict[str, Any]] = []
        self.handshakes = 0
        self.dtls_sessions = 0
        self.tx_packets = 0
        self.rx_packets = 0

    def log_event(self, kind: str, **data: Any) -> None:
        ev = {"ts": round(time.time(), 3), "kind": kind, **data}
        self.events.append(ev)
        print(f"[VirtualAir] {kind}: {json.dumps(data, ensure_ascii=False)}", flush=True)

    def _start_gg_stack_tool(self) -> None:
        self._stop_gg_stack_tool()
        env = os.environ.copy()
        env["GG_LOG_CONFIG"] = "plist:.level=INFO"
        cmd = [
            self.gg_stack_tool,
            "--dtls-key",
            BOOTSTRAP_PSK_SPEC,
            "--gattlink",
            "244",
            "0",
            "0",
            "--bottom",
            "127.0.0.1",
            str(self.gg_bottom_out_port),
            str(self.gg_bottom_in_port),
            "--top",
            "coap",
            "127.0.0.1",
            str(self.gg_top_out_port),
            str(self.gg_top_in_port),
            "--command-port",
            str(self.gg_cmd_port),
            "--event-port",
            str(self.gg_evt_port),
            "node",
            "DSNG",
        ]
        self.gg_proc = subprocess.Popen(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            env=env,
        )
        self.log_event("gg_started", pid=self.gg_proc.pid)
        assert self.loop is not None
        self.loop.create_task(self._watch_gg_stdout())

    def _stop_gg_stack_tool(self) -> None:
        if self.gg_proc is not None:
            try:
                self.gg_proc.terminate()
                self.gg_proc.wait(timeout=2)
            except Exception:
                try:
                    self.gg_proc.kill()
                except Exception:
                    pass
            self.gg_proc = None

    def _reset_gg_stack(self, reason: str) -> None:
        if self.gg_proc is None or self.gg_proc.poll() is not None:
            self._start_gg_stack_tool()
            return
        self.udp_send_sock.sendto(b"@reset", ("127.0.0.1", self.gg_cmd_port))
        self.log_event("gg_reset", reason=reason)

    async def _watch_gg_stdout(self) -> None:
        proc = self.gg_proc
        if proc is None or proc.stdout is None:
            return
        loop = asyncio.get_running_loop()
        while True:
            line_b = await loop.run_in_executor(None, proc.stdout.readline)
            if not line_b:
                break
            line = line_b.decode("utf-8", errors="replace").strip()
            if not line:
                continue
            if "DTLS State: HANDSHAKE" in line:
                self.handshakes += 1
                self.log_event("dtls_handshake")
            elif "DTLS State: SESSION" in line:
                self.dtls_sessions += 1
                self.log_event("dtls_session_up", count=self.dtls_sessions)
            elif "DTLS State: ERROR" in line:
                self.log_event("dtls_error", detail=line)
                # Real Fitbit Air resets Gattlink when Hub refuses its PSK during handOff()
                if self.connection is not None and not self.silent:
                    await asyncio.sleep(0.05)
                    self._reset_gg_stack("dtls_error_handoff")

    async def _notify_worker(self) -> None:
        while True:
            packet = await self.notify_queue.get()
            if self.silent or not self.in_range:
                continue
            conn = self.connection
            char = self.rx_char
            if conn is None or char is None or not self.rx_subscribed or self.device is None:
                continue
            try:
                await self.device.notify_subscriber(conn, char, value=packet)
                self.rx_packets += 1
            except Exception as exc:
                self.log_event("notify_error", error=str(exc))

    def _on_gg_bottom_packet(self, data: bytes) -> None:
        if self.silent or not self.in_range:
            return
        if self.connection is not None and self.rx_subscribed:
            self.notify_queue.put_nowait(data)

    def _on_coap_request(self, data: bytes) -> None:
        req = parse_coap(data)
        if req is None:
            self.log_event("coap_malformed", hex=data.hex())
            return
        code = req["code"]
        path = req["path"]
        payload: bytes = req["payload"]
        resp_type = 2 if req["type"] == 0 else 1  # ACK for CON, NON for NON

        if code == 3 and path == "/settings" and payload == HAPTICS_READ_REQ:
            # PUT /settings read strength
            body = haptics_entry(self.strength)
            resp = build_coap_response(resp_type, 0x45, req["msg_id"], req["token"], body)
            self.udp_send_sock.sendto(resp, ("127.0.0.1", self.gg_top_in_port))
            self.log_event("coap_read_strength", strength=self.strength)
            return

        if code == 2 and path == "/settings":
            # POST /settings haptic tap!
            # Tap payload is either 1x entry (6 bytes) or 2x entries (12 bytes); last byte is target strength
            target = payload[-1] if len(payload) >= 6 and payload[-1] in (HAPTICS_LOW, HAPTICS_HIGH) else self.strength
            self.strength = target
            tap = {
                "ts": round(time.time(), 3),
                "strength": target,
                "strength_name": "HIGH" if target == HAPTICS_HIGH else "LOW",
                "payload_hex": payload.hex(),
            }
            self.haptic_taps.append(tap)
            self.log_event("haptic_tap", **tap)
            resp = build_coap_response(resp_type, 0x44, req["msg_id"], req["token"])
            self.udp_send_sock.sendto(resp, ("127.0.0.1", self.gg_top_in_port))
            return

        if code == 1 and path == "/md/606":
            body = encode_battery_payload(percent=87, on_charger=False, millivolts=4020)
            resp = build_coap_response(resp_type, 0x45, req["msg_id"], req["token"], body)
            self.udp_send_sock.sendto(resp, ("127.0.0.1", self.gg_top_in_port))
            self.log_event("coap_read_battery", percent=87, millivolts=4020)
            return

        self.log_event("coap_unhandled", code=code, path=path, payload_hex=payload.hex())
        resp = build_coap_response(resp_type, 0x84, req["msg_id"], req["token"])
        self.udp_send_sock.sendto(resp, ("127.0.0.1", self.gg_top_in_port))

    def _on_ble_tx_write(self, connection: Connection, value: bytes) -> None:
        self.tx_packets += 1
        if self.silent or not self.in_range:
            return
        if self.gg_proc is None or self.gg_proc.poll() is not None:
            self._start_gg_stack_tool()
        self.udp_send_sock.sendto(value, ("127.0.0.1", self.gg_bottom_in_port))

    def _on_rx_subscription(self, connection: Connection, notify_enabled: bool, indicate_enabled: bool) -> None:
        self.rx_subscribed = bool(notify_enabled or indicate_enabled)
        self.log_event(
            "cccd_subscription",
            peer=str(connection.peer_address),
            notify=notify_enabled,
            indicate=indicate_enabled,
        )
        # Keep Golden Gate stack warm and ready once subscribed, without blasting unprompted traffic
        if self.rx_subscribed and self.gg_proc is None:
            self._start_gg_stack_tool()

    async def start_advertising(self) -> None:
        if self.device is None:
            return
        self.in_range = True
        if not self.advertising and self.connection is None:
            try:
                await self.device.start_advertising(
                    own_address_type=OwnAddressType.PUBLIC,
                    auto_restart=False,
                )
                self.advertising = True
                self.log_event("advertising_started", name=self.name, address=self.address)
            except Exception as exc:
                self.log_event("advertising_error", error=str(exc))

    async def go_out_of_range(self) -> None:
        self.in_range = False
        if self.device is not None and self.advertising:
            try:
                await self.device.stop_advertising()
            except Exception:
                pass
            self.advertising = False
        if self.connection is not None:
            conn = self.connection
            try:
                await conn.disconnect(reason=HCI_REMOTE_USER_TERMINATED_CONNECTION_ERROR)
            except Exception as exc:
                self.log_event("disconnect_error", error=str(exc))
        self.rx_subscribed = False
        self._stop_gg_stack_tool()
        self.log_event("out_of_range")

    async def come_back_in_range(self) -> None:
        self.in_range = True
        self.silent = False
        self._start_gg_stack_tool()
        await self.start_advertising()
        self.log_event("in_range")

    async def go_silent(self) -> None:
        self.silent = True
        self.log_event("silent_on")

    async def wake_up(self) -> None:
        self.silent = False
        self._reset_gg_stack("wake_from_silent")
        # Emit a benign notification on RX so AirBand detects band activity (onHeardAgain)
        if self.connection is not None and self.rx_char is not None and self.rx_subscribed and self.device is not None:
            await self.device.notify_subscriber(self.connection, self.rx_char, value=b"\x00")
        self.log_event("silent_off_woke")

    async def _handle_http(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        try:
            req_line = (await reader.readline()).decode("utf-8", errors="replace").strip()
            while True:
                hdr = await reader.readline()
                if not hdr or hdr in (b"\r\n", b"\n"):
                    break
            parts = req_line.split(" ")
            method = parts[0] if len(parts) >= 1 else "GET"
            path = parts[1] if len(parts) >= 2 else "/status"

            body_obj: dict[str, Any]
            if method == "GET" and path == "/status":
                body_obj = {
                    "ok": True,
                    "name": self.name,
                    "address": self.address,
                    "connected": self.connection is not None,
                    "peer": str(self.connection.peer_address) if self.connection else None,
                    "rx_subscribed": self.rx_subscribed,
                    "advertising": self.advertising,
                    "in_range": self.in_range,
                    "silent": self.silent,
                    "strength": self.strength,
                    "taps_count": len(self.haptic_taps),
                    "events_count": len(self.events),
                    "handshakes": self.handshakes,
                    "dtls_sessions": self.dtls_sessions,
                    "tx_packets": self.tx_packets,
                    "rx_packets": self.rx_packets,
                }
            elif method == "GET" and path == "/events":
                body_obj = {
                    "ok": True,
                    "haptic_taps": self.haptic_taps,
                    "events": self.events,
                }
            elif method == "POST" and path == "/clear_events":
                self.haptic_taps.clear()
                self.events.clear()
                body_obj = {"ok": True}
            elif method == "POST" and path == "/out_of_range":
                await self.go_out_of_range()
                body_obj = {"ok": True, "in_range": False}
            elif method == "POST" and path == "/in_range":
                await self.come_back_in_range()
                body_obj = {"ok": True, "in_range": True}
            elif method == "POST" and path == "/silent":
                await self.go_silent()
                body_obj = {"ok": True, "silent": True}
            elif method == "POST" and path == "/wake":
                await self.wake_up()
                body_obj = {"ok": True, "silent": False}
            else:
                body_obj = {"ok": False, "error": f"unknown route {method} {path}"}

            payload = json.dumps(body_obj, ensure_ascii=False).encode("utf-8")
            writer.write(
                b"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                + str(len(payload)).encode()
                + b"\r\nConnection: close\r\n\r\n"
                + payload
            )
            await writer.drain()
        except Exception as exc:
            self.log_event("http_error", error=str(exc))
        finally:
            writer.close()

    async def run(self) -> None:
        self.loop = asyncio.get_running_loop()

        class UdpDispatch(asyncio.DatagramProtocol):
            def __init__(self, cb):
                self.cb = cb

            def datagram_received(self, data: bytes, addr: tuple[str, int]) -> None:
                self.cb(data)

        await self.loop.create_datagram_endpoint(
            lambda: UdpDispatch(self._on_gg_bottom_packet),
            local_addr=("127.0.0.1", self.gg_bottom_out_port),
        )
        await self.loop.create_datagram_endpoint(
            lambda: UdpDispatch(self._on_coap_request),
            local_addr=("127.0.0.1", self.gg_top_out_port),
        )
        self.loop.create_task(self._notify_worker())
        http_server = await asyncio.start_server(self._handle_http, "127.0.0.1", self.control_port)
        self.log_event("control_api_listening", port=self.control_port)

        async with await open_transport_or_link(self.transport_spec) as hci_transport:
            device = Device.with_hci(
                name=self.name,
                address=Address(self.address),
                hci_source=hci_transport.source,
                hci_sink=hci_transport.sink,
            )
            self.device = device
            device.le_enabled = True
            device.classic_enabled = False
            device.pairing_config_factory = lambda _conn: PairingConfig(
                sc=True,
                mitm=False,
                bonding=True,
                delegate=PairingDelegate(io_capability=PairingDelegate.NO_OUTPUT_NO_INPUT),
            )

            tx_char = Characteristic(
                TRACKER_TX_UUID,
                Characteristic.Properties.WRITE_WITHOUT_RESPONSE | Characteristic.Properties.WRITE,
                Characteristic.Permissions.WRITEABLE,
                CharacteristicValue(write=self._on_ble_tx_write),
            )
            rx_char = Characteristic(
                TRACKER_RX_UUID,
                Characteristic.Properties.NOTIFY,
                Characteristic.Permissions.READABLE,
            )
            rx_char.on("subscription", self._on_rx_subscription)
            self.rx_char = rx_char
            device.add_service(Service(TRACKER_SERVICE_UUID, [tx_char, rx_char]))

            device.advertising_data = bytes(
                AdvertisingData(
                    [
                        (AdvertisingData.FLAGS, bytes([0x06])),
                        (AdvertisingData.COMPLETE_LOCAL_NAME, self.name.encode("utf-8")),
                    ]
                )
            )
            device.scan_response_data = bytes(
                AdvertisingData(
                    [
                        (AdvertisingData.COMPLETE_LIST_OF_128_BIT_SERVICE_CLASS_UUIDS, bytes(TRACKER_SERVICE_UUID.to_bytes())),
                    ]
                )
            )

            def on_connection(conn: Connection) -> None:
                self.connection = conn
                self.advertising = False
                self.log_event("ble_connected", peer=str(conn.peer_address), handle=conn.handle)
                self._reset_gg_stack("ble_connected")

                def on_disconnection(reason: int) -> None:
                    self.log_event("ble_disconnected", peer=str(conn.peer_address), reason=reason)
                    if self.connection is conn:
                        self.connection = None
                        self.rx_subscribed = False
                    if self.in_range and self.device is not None:
                        assert self.loop is not None
                        async def _restart() -> None:
                            await asyncio.sleep(0.25)
                            if self.in_range and self.connection is None:
                                await self.start_advertising()
                        self.loop.create_task(_restart())

                def on_pairing(_keys: Any) -> None:
                    self.log_event("ble_paired", peer=str(conn.peer_address))

                conn.on("disconnection", on_disconnection)
                conn.on("pairing", on_pairing)

            device.on("connection", on_connection)

            await device.power_on()
            if device.public_address and device.public_address != Address.ANY:
                self.address = str(device.public_address)
            self._start_gg_stack_tool()
            await self.start_advertising()
            self.log_event("ready", transport=self.transport_spec, address=self.address, name=self.name)

            stop_evt = asyncio.Event()
            for sig in (signal.SIGINT, signal.SIGTERM):
                self.loop.add_signal_handler(sig, stop_evt.set)
            await stop_evt.wait()

        http_server.close()
        self._stop_gg_stack_tool()


def main() -> int:
    ap = argparse.ArgumentParser(description="Virtual Fitbit Air BLE peripheral for Cuttlefish E2E tests")
    ap.add_argument("--gg-stack-tool", default="/tmp/gg-host-build/apps/stack-tool/gg-stack-tool")
    ap.add_argument("--transport", default="android-netsim")
    ap.add_argument("--control-port", type=int, default=19999)
    ap.add_argument("--address", default="F1:7B:17:A1:00:01")
    ap.add_argument("--name", default="Fitbit Air")
    args = ap.parse_args()

    air = VirtualFitbitAir(
        gg_stack_tool=args.gg_stack_tool,
        transport_spec=args.transport,
        control_port=args.control_port,
        address=args.address,
        name=args.name,
    )
    asyncio.run(air.run())
    return 0


if __name__ == "__main__":
    sys.exit(main())
