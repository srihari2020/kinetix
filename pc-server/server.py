#!/usr/bin/env python3
"""
Kinetix PC Server v2.1
======================
Offline-first, ultra-low-latency (up to 240Hz) controller server for Windows.

*  **UDP** (port 5743) – high-priority binary controller input (17 bytes),
   1-byte sequence check, pong latency echo (5 bytes), and real-time
   ViGEmBus rumble feedback (4 bytes).
*  **WebSocket** (port 8765) – lightweight LAN pairing / slot assignment.
*  **UDP broadcast** (port 5742) – offline LAN & Mobile Hotspot discovery.

Supports up to 4 simultaneous Xbox 360 controllers via ViGEmBus.

Usage:
    python server.py [--host 0.0.0.0] [--ws-port 8765] [--udp-port 5743] [--no-tray] [--debug-dpad]
"""

from __future__ import annotations

import argparse
import asyncio
import ctypes
import ipaddress
import json
import os
import select
import signal
import socket
import sys
import threading
import time
from typing import Any, Dict, List, Optional, Set, Tuple

import websockets

try:
    WebSocketServerProtocol = websockets.WebSocketServerProtocol
except AttributeError:
    try:
        from websockets.legacy.server import WebSocketServerProtocol
    except ImportError:
        WebSocketServerProtocol = Any  # type: ignore

from controller_mapper import (
    BINARY_INPUT_SIZE,
    PING_MAGIC,
    PING_SIZE,
    is_dpad_debug,
    pack_rumble,
    parse_binary,
    set_dpad_debug,
    update_from_binary,
    update_from_json,
)
from device_manager import DeviceManager
from discovery import DiscoveryBroadcaster
from logger import get_logger, setup_logging
from plugin_manager import plugin_mgr

log = get_logger("server")

device_mgr: DeviceManager | None = None
discovery: DiscoveryBroadcaster | None = None
udp_receiver: "_UdpReceiver | None" = None

_ws_to_device: Dict[WebSocketServerProtocol, str] = {}
_ws_clients: Set[WebSocketServerProtocol] = set()

_udp_port: int = 5743
_ws_port: int = 8765
game_detector = None
telemetry_task = None


# ------------------------------------------------------------------ #
#  Offline local IPv4 enumeration (zero external internet calls)      #
# ------------------------------------------------------------------ #

_VIRTUAL_ADAPTER_KEYWORDS = (
    "vethernet",
    "vmware",
    "virtualbox",
    "vbox",
    "wsl",
    "hyper-v",
    "docker",
    "loopback",
    "tailscale",
    "zerotier",
    "hamachi",
)


def _ip_priority(iface_name: str, ip: str) -> Tuple[int, int, str]:
    """Lower tuple sorts first: prefer real Wi-Fi/Hotspot/LAN adapters and 192.168.x.x subnets."""
    low = iface_name.lower()
    is_virtual = any(k in low for k in _VIRTUAL_ADAPTER_KEYWORDS)
    is_wifi_or_hotspot = any(k in low for k in ("wi-fi", "wifi", "wlan", "hotspot", "local area connection*"))
    try:
        addr = ipaddress.IPv4Address(ip)
        is_private = addr.is_private
    except Exception:
        is_private = False

    if ip.startswith("192.168."):
        subnet_rank = 0
    elif ip.startswith("10."):
        subnet_rank = 1
    elif is_private:
        subnet_rank = 2
    else:
        subnet_rank = 3

    if not is_virtual and is_wifi_or_hotspot and is_private:
        return (0, subnet_rank, ip)
    if not is_virtual and is_private:
        return (1, subnet_rank, ip)
    if not is_virtual:
        return (2, subnet_rank, ip)
    if is_private:
        return (3, subnet_rank, ip)
    return (4, subnet_rank, ip)


def get_local_ips() -> List[str]:
    """Return all active local IPv4 addresses without touching the internet."""
    candidates: List[Tuple[Tuple[int, int, str], str]] = []
    seen: Set[str] = set()

    try:
        import psutil
        stats = psutil.net_if_stats()
        addrs = psutil.net_if_addrs()
        for iface, addr_list in addrs.items():
            st = stats.get(iface)
            if st and not st.isup:
                continue
            for addr in addr_list:
                if addr.family != socket.AF_INET:
                    continue
                ip = addr.address
                if not ip or ip.startswith("127.") or ip.startswith("169.254."):
                    continue
                if ip not in seen:
                    seen.add(ip)
                    candidates.append((_ip_priority(iface, ip), ip))
    except Exception:
        pass

    if not candidates:
        try:
            hostname = socket.gethostname()
            for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
                ip = info[4][0]
                if ip and not ip.startswith("127.") and not ip.startswith("169.254.") and ip not in seen:
                    seen.add(ip)
                    candidates.append((_ip_priority("host", ip), ip))
        except Exception:
            pass

    if not candidates:
        return ["127.0.0.1"]

    candidates.sort(key=lambda item: item[0])
    return [ip for _, ip in candidates]


def get_local_ip() -> str:
    """Return the primary local LAN/Hotspot IPv4 address."""
    return get_local_ips()[0]


def resource_path(relative: str) -> str:
    """PyInstaller-compatible resource path resolver."""
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, relative)


# ------------------------------------------------------------------ #
#  High-priority non-blocking UDP input & rumble server               #
# ------------------------------------------------------------------ #


class _UdpReceiver:
    """Dedicated high-priority UDP thread with minimal receive buffer.

    Drains all queued packets per wakeup so stale packets are dropped
    instead of buffered, and enforces a 1-byte wrapping sequence check.
    """

    def __init__(self, host: str, port: int) -> None:
        self._host = host
        self._port = port
        self._running = False
        self._thread: Optional[threading.Thread] = None
        self._sock: Optional[socket.socket] = None
        self._send_lock = threading.Lock()
        self._last_api_push = 0.0

    def start(self) -> None:
        if self._running:
            return
        self._sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        # Keep OS receive buffer minimal so stale frames never pile up
        try:
            self._sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
        except OSError:
            pass
        self._sock.bind((self._host, self._port))
        self._sock.setblocking(False)

        self._running = True
        self._thread = threading.Thread(
            target=self._run, daemon=True, name="udp-receiver"
        )
        self._thread.start()
        log.info("High-priority UDP server listening on %s:%d (SO_RCVBUF=4096)", self._host, self._port)

    def stop(self) -> None:
        self._running = False
        if self._thread is not None:
            self._thread.join(timeout=1.5)
            self._thread = None
        if self._sock is not None:
            try:
                self._sock.close()
            except OSError:
                pass
            self._sock = None

    def send_rumble_udp(self, player_index: int, large_motor: int, small_motor: int) -> None:
        """Send 4-byte binary rumble packet directly to the client's UDP endpoint."""
        if device_mgr is None or self._sock is None:
            return
        dev = device_mgr.get_device(player_index)
        if dev is None or dev.udp_addr is None:
            return
        pkt = pack_rumble(player_index, large_motor, small_motor)
        try:
            with self._send_lock:
                self._sock.sendto(pkt, dev.udp_addr)
        except OSError:
            pass

    def _elevate_thread_priority(self) -> None:
        if sys.platform != "win32":
            return
        try:
            kernel32 = ctypes.windll.kernel32
            handle = kernel32.GetCurrentThread()
            # THREAD_PRIORITY_HIGHEST = 2
            kernel32.SetThreadPriority(handle, 2)
        except Exception:
            pass

    def _run(self) -> None:
        self._elevate_thread_priority()
        sock = self._sock
        if sock is None:
            return

        while self._running:
            try:
                readable, _, _ = select.select([sock], [], [], 0.05)
            except (OSError, ValueError):
                break
            if not readable:
                continue

            # Drain all currently buffered UDP datagrams, keeping only the latest
            # in-order input packet per player to eliminate queue-induced lag.
            latest_by_player: Dict[int, dict] = {}

            while self._running:
                try:
                    data, addr = sock.recvfrom(128)
                except BlockingIOError:
                    break
                except OSError:
                    break

                if not data:
                    continue

                # 5-byte latency ping -> immediate echo back as pong
                if data[0] == PING_MAGIC and len(data) >= PING_SIZE:
                    try:
                        with self._send_lock:
                            sock.sendto(data[:PING_SIZE], addr)
                    except OSError:
                        pass
                    continue

                if len(data) < BINARY_INPUT_SIZE or device_mgr is None:
                    continue

                result = parse_binary(data)
                if result is None:
                    continue

                player_index, vals = result
                slot = device_mgr.ensure_udp_slot(player_index, addr[0])
                if slot is None:
                    continue

                device_mgr.update_udp_addr(slot, addr)
                seq = vals["seq"]

                if not device_mgr.is_newer_seq(slot, seq):
                    # Drop out-of-order / duplicate UDP packet
                    continue

                device_mgr.record_packet(slot, seq)
                latest_by_player[slot] = vals

            if not latest_by_player or device_mgr is None:
                continue

            for player_index, vals in latest_by_player.items():
                vals = plugin_mgr.process_input(player_index, vals)
                gp = device_mgr.get_gamepad(player_index)
                if gp is not None:
                    update_from_binary(gp, vals, player_index=player_index)

            # Throttle live dashboard updates (~30Hz) only if a UI client is watching
            now = time.monotonic()
            if now - self._last_api_push >= 0.033:
                self._last_api_push = now
                try:
                    import api_server
                    if api_server.state.active_connections:
                        for player_index, vals in latest_by_player.items():
                            api_server.push_live_update(
                                {"type": "input", "player": player_index, "data": vals}
                            )
                except Exception:
                    pass


# ------------------------------------------------------------------ #
#  WebSocket control channel (pairing & legacy JSON fallback)         #
# ------------------------------------------------------------------ #


async def ws_handler(websocket):
    """Handle a single WebSocket client (pairing/control channel)."""
    remote = websocket.remote_address
    log.info("WebSocket connected: %s:%s", remote[0], remote[1])
    _ws_clients.add(websocket)

    try:
        async for message in websocket:
            try:
                packet = json.loads(message)
                await _process_ws_message(websocket, packet, remote)
            except json.JSONDecodeError:
                log.warning("Bad JSON from %s", remote[0])
            except Exception as exc:
                log.error("Error processing WS message: %s", exc)
    except websockets.exceptions.ConnectionClosed:
        pass
    finally:
        _ws_clients.discard(websocket)
        device_id = _ws_to_device.pop(websocket, None)
        if device_id and device_mgr:
            device_mgr.unregister(device_id)
        log.info("WebSocket disconnected: %s:%s", remote[0], remote[1])


async def _process_ws_message(websocket, packet: dict, remote) -> None:
    msg_type = packet.get("type", "")

    if msg_type == "register":
        await _handle_register(websocket, packet, remote)
    elif msg_type == "settings":
        log.info("Settings received: %s", packet)
    elif msg_type == "input":
        _handle_json_input(packet)
    elif "lx" in packet or "a" in packet:
        _handle_json_input(packet)
    else:
        log.debug("Unknown WS message type: %s", msg_type)


async def _handle_register(websocket, packet: dict, remote) -> None:
    if device_mgr is None:
        return
    device_id = packet.get("device_id", f"unknown-{remote[0]}")
    device_name = packet.get("device_name", "Unknown Device")
    ip = remote[0]

    slot = device_mgr.register(device_id, device_name, ip)
    _ws_to_device[websocket] = device_id

    if slot is not None:
        plugin_mgr.notify_network_connect(device_id, ip)
        response = {
            "type": "assigned",
            "player": slot,
            "udp_port": _udp_port,
            "status": "ok",
        }
        log.info("Registered %s as Player %d (device_id=%s)", device_name, slot + 1, device_id)
    else:
        response = {
            "type": "assigned",
            "player": -1,
            "status": "full",
            "message": "All 4 controller slots are occupied.",
        }
        log.warning("Registration rejected – slots full: %s", device_name)

    await websocket.send(json.dumps(response))


def _handle_json_input(packet: dict) -> None:
    if device_mgr is None:
        return
    device_id = packet.get("device_id")
    slot = device_mgr.slot_for_device(device_id) if device_id else packet.get("player", 0)
    if slot is None:
        return

    packet = plugin_mgr.process_input(slot, packet)
    gp = device_mgr.get_gamepad(slot)
    if gp is None:
        return

    update_from_json(gp, packet, player_index=slot)
    device_mgr.record_packet(slot)


async def _safe_ws_send(ws, msg: str) -> None:
    try:
        await ws.send(msg)
    except Exception:
        pass


# ------------------------------------------------------------------ #
#  Server lifecycle                                                   #
# ------------------------------------------------------------------ #


async def _telemetry_loop():
    """Periodically aggregates telemetry for the Control Center API."""
    try:
        import api_server
    except Exception:
        return

    while True:
        await asyncio.sleep(0.5)
        if not device_mgr:
            continue
        devices = device_mgr.connected_devices
        if not devices:
            continue

        total_rate = sum(d.packets_per_sec() for d in devices)
        avg_jitter = sum(d.jitter_ms for d in devices) / len(devices)
        avg_loss = sum(d.packet_loss_pct for d in devices) / len(devices)
        avg_latency = avg_jitter / 2.0 + 1.0

        stats = {
            "latency_ms": avg_latency,
            "packet_rate_in": total_rate,
            "packet_loss_pct": avg_loss,
            "jitter_ms": avg_jitter,
        }
        api_server.update_network_stats(stats)
        if api_server.state.active_connections:
            api_server.push_live_update({"type": "telemetry", "data": stats})


async def serve(host: str, ws_port: int, udp_port: int, stop_event: asyncio.Event) -> None:
    """Run UDP input/rumble + WebSocket pairing servers until *stop_event* is set."""
    global device_mgr, discovery, udp_receiver, _udp_port, _ws_port, game_detector, telemetry_task
    _udp_port = udp_port
    _ws_port = ws_port

    local_ip = get_local_ip()
    loop = asyncio.get_running_loop()

    # Dedicated high-priority UDP server (handles both input and rumble replies)
    udp_receiver = _UdpReceiver(host, udp_port)

    def on_rumble(player_index: int, large_motor: int, small_motor: int) -> None:
        if udp_receiver is not None:
            udp_receiver.send_rumble_udp(player_index, large_motor, small_motor)

    device_mgr = DeviceManager(on_rumble=on_rumble)
    plugin_mgr.load_plugins()

    udp_receiver.start()

    from game_detector import GameDetector

    def on_profile_switch(profile_data):
        msg = json.dumps({"type": "profile", "data": profile_data})
        for ws in list(_ws_clients):
            try:
                asyncio.run_coroutine_threadsafe(_safe_ws_send(ws, msg), loop)
            except Exception:
                pass

    game_detector = GameDetector(on_profile_switch)
    game_detector.start()

    try:
        import api_server
        api_server.start_api_server_thread(port=8080)
        telemetry_task = asyncio.create_task(_telemetry_loop())
    except ImportError:
        log.warning("FastAPI not installed; Control Center API disabled.")
    except Exception as exc:
        log.warning("Could not start API server: %s", exc)

    discovery = DiscoveryBroadcaster(local_ip, ws_port, udp_port)
    discovery.start()

    async with websockets.serve(ws_handler, host, ws_port):
        log.info("WebSocket pairing server listening on %s:%d", host, ws_port)
        await stop_event.wait()

    # Cleanup
    if telemetry_task:
        telemetry_task.cancel()
    if game_detector:
        game_detector.stop()
    if udp_receiver:
        udp_receiver.stop()
    if discovery:
        discovery.stop()
    if device_mgr:
        device_mgr.unregister_all()
        device_mgr = None
    plugin_mgr.unload_plugins()
    log.info("Server stopped")


def _run_server_thread(host: str, ws_port: int, udp_port: int, stop_event: asyncio.Event) -> asyncio.AbstractEventLoop:
    loop = asyncio.new_event_loop()

    def thread_fn():
        asyncio.set_event_loop(loop)
        loop.run_until_complete(serve(host, ws_port, udp_port, stop_event))
        loop.close()

    t = threading.Thread(target=thread_fn, daemon=True, name="server")
    t.start()
    return loop


# ------------------------------------------------------------------ #
#  Entry points                                                       #
# ------------------------------------------------------------------ #


def main_with_tray(host: str, ws_port: int, udp_port: int) -> None:
    from tray_icon import TrayIcon

    setup_logging()
    local_ips = get_local_ips()
    _print_banner(host, ws_port, udp_port, local_ips)

    stop_event = asyncio.Event()
    loop = _run_server_thread(host, ws_port, udp_port, stop_event)

    def on_quit():
        loop.call_soon_threadsafe(stop_event.set)

    def get_devices():
        return device_mgr.connected_devices if device_mgr else []

    tray = TrayIcon(
        ip_address=local_ips[0],
        all_ips=local_ips,
        ws_port=ws_port,
        udp_port=udp_port,
        on_quit=on_quit,
        get_devices=get_devices,
        is_dpad_debug=is_dpad_debug,
        on_toggle_dpad_debug=lambda: set_dpad_debug(not is_dpad_debug()),
    )
    try:
        tray.run()
    except KeyboardInterrupt:
        on_quit()

    log.info("Bye!")


def main_headless(host: str, ws_port: int, udp_port: int) -> None:
    setup_logging()
    local_ips = get_local_ips()
    _print_banner(host, ws_port, udp_port, local_ips)

    stop_event = asyncio.Event()
    loop = asyncio.new_event_loop()
    asyncio.set_event_loop(loop)

    try:
        loop.add_signal_handler(signal.SIGINT, stop_event.set)
    except NotImplementedError:
        pass

    try:
        loop.run_until_complete(serve(host, ws_port, udp_port, stop_event))
    except KeyboardInterrupt:
        stop_event.set()
        loop.run_until_complete(asyncio.sleep(0.3))
    finally:
        loop.close()


# ------------------------------------------------------------------ #
#  Helpers                                                            #
# ------------------------------------------------------------------ #


def _print_banner(host: str, ws_port: int, udp_port: int, local_ips: List[str]) -> None:
    primary_ip = local_ips[0]
    log.info("=" * 56)
    log.info("  Kinetix PC Server v2.1 (Offline LAN / Hotspot)")
    log.info("=" * 56)
    log.info("  Bind Interface : %s", host)
    for idx, ip in enumerate(local_ips):
        tag = " (Primary)" if idx == 0 else ""
        log.info("  Local IPv4     : %s%s", ip, tag)
    log.info("  UDP Input/Rumble: %s:%d (up to 240Hz)", primary_ip, udp_port)
    log.info("  WS Pairing     : ws://%s:%d", primary_ip, ws_port)
    log.info("  Discovery      : UDP broadcast on port 5742")
    log.info("  D-Pad Debug    : %s", "ON" if is_dpad_debug() else "OFF (--debug-dpad to enable)")
    log.info("  Max Players    : 4")
    log.info("=" * 56)

    # Print ASCII QR code if qrcode package is installed
    try:
        import qrcode
        qr = qrcode.QRCode(border=1)
        qr.add_data(f"kinetix://{primary_ip}:{ws_port}:{udp_port}")
        qr.make(fit=True)
        print("\nScan or enter IP in Android Kinetix app:")
        qr.print_ascii(invert=True)
        print()
    except ImportError:
        pass


# ------------------------------------------------------------------ #
#  CLI                                                                #
# ------------------------------------------------------------------ #


def parse_args():
    p = argparse.ArgumentParser(description="Kinetix PC Server v2.1 (Offline LAN/Hotspot)")
    p.add_argument("--host", default="0.0.0.0", help="Bind address (default 0.0.0.0)")
    p.add_argument("--ws-port", type=int, default=8765, help="WebSocket pairing port (default 8765)")
    p.add_argument("--udp-port", type=int, default=5743, help="UDP input/rumble port (default 5743)")
    p.add_argument("--no-tray", action="store_true", help="Console-only mode")
    p.add_argument("--debug-dpad", action="store_true", help="Log D-pad packets and XInput bitmasks")
    return p.parse_args()


if __name__ == "__main__":
    args = parse_args()
    if args.debug_dpad:
        set_dpad_debug(True)
    try:
        if args.no_tray:
            main_headless(args.host, args.ws_port, args.udp_port)
        else:
            main_with_tray(args.host, args.ws_port, args.udp_port)
    except KeyboardInterrupt:
        log.info("Interrupted – goodbye!")
        sys.exit(0)
