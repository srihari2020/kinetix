"""
discovery.py – Offline LAN & Mobile Hotspot auto-discovery for Kinetix PC Server.

Broadcasts ``KINETIX_SERVER:<ip>:<ws_port>:<udp_port>`` on UDP port 5742
across all active local IPv4 interfaces (including Wi-Fi LAN and Mobile
Hotspot subnets) every 1.5 seconds for instant offline pairing.
"""

from __future__ import annotations

import ipaddress
import socket
import threading
import time
from typing import List, Tuple

from logger import get_logger

log = get_logger("discovery")

DISCOVERY_PORT = 5742
BROADCAST_INTERVAL = 1.5  # seconds


def _get_broadcast_targets(fallback_ip: str) -> List[Tuple[str, str]]:
    """Return list of (interface_ip, broadcast_ip) for all active IPv4 NICs."""
    targets: List[Tuple[str, str]] = []
    seen = set()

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
                bcast = addr.broadcast
                if not bcast and addr.netmask:
                    try:
                        net = ipaddress.IPv4Network(f"{ip}/{addr.netmask}", strict=False)
                        bcast = str(net.broadcast_address)
                    except Exception:
                        bcast = "255.255.255.255"
                bcast = bcast or "255.255.255.255"
                key = (ip, bcast)
                if key not in seen:
                    seen.add(key)
                    targets.append(key)
    except Exception:
        pass

    if not targets:
        targets.append((fallback_ip, "255.255.255.255"))

    return targets


class DiscoveryBroadcaster:
    """Periodically broadcasts the server's presence on local interfaces."""

    def __init__(
        self,
        server_ip: str,
        ws_port: int = 8765,
        udp_port: int = 5743,
    ) -> None:
        self._fallback_ip = server_ip
        self._ws_port = ws_port
        self._udp_port = udp_port
        self._running = False
        self._thread: threading.Thread | None = None

    def start(self) -> None:
        if self._running:
            return
        self._running = True
        self._thread = threading.Thread(
            target=self._broadcast_loop, daemon=True, name="discovery"
        )
        self._thread.start()
        log.info("Offline discovery broadcaster started on UDP port %d", DISCOVERY_PORT)

    def stop(self) -> None:
        self._running = False
        if self._thread is not None:
            self._thread.join(timeout=2)
            self._thread = None
        log.info("Discovery broadcaster stopped")

    def _broadcast_loop(self) -> None:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.settimeout(1.0)

        while self._running:
            targets = _get_broadcast_targets(self._fallback_ip)
            sent_global = False
            for ip, bcast in targets:
                msg = f"KINETIX_SERVER:{ip}:{self._ws_port}:{self._udp_port}".encode("utf-8")
                try:
                    sock.sendto(msg, (bcast, DISCOVERY_PORT))
                except OSError:
                    pass
                if not sent_global:
                    try:
                        sock.sendto(msg, ("255.255.255.255", DISCOVERY_PORT))
                        sent_global = True
                    except OSError:
                        pass
            time.sleep(BROADCAST_INTERVAL)

        sock.close()
