"""
device_manager.py – Multi-controller device manager.

Manages up to 4 simultaneous controller connections. Each phone is
assigned a unique player slot (0–3) backed by its own virtual Xbox 360
gamepad via ViGEmBus / vgamepad, including real-time rumble feedback.
"""

from __future__ import annotations

import threading
import time
from dataclasses import dataclass, field
from typing import Callable, Dict, Optional, Tuple

import vgamepad as vg

from logger import get_logger

log = get_logger("device_mgr")

MAX_PLAYERS = 4


@dataclass
class DeviceInfo:
    """Metadata for one connected controller device."""
    device_id: str
    device_name: str
    ip_address: str
    player_index: int  # 0-based

    udp_addr: Optional[Tuple[str, int]] = None
    connected_at: float = field(default_factory=time.time)
    last_packet_at: float = field(default_factory=time.time)
    packet_count: int = 0
    recent_packets: int = 0
    last_rate_calc: float = field(default_factory=time.time)
    current_rate_hz: float = 0.0

    # Telemetry & sequencing
    last_seq: int = -1
    packets_lost: int = 0
    jitter_ms: float = 0.0
    packet_loss_pct: float = 0.0

    def packets_per_sec(self) -> float:
        return self.current_rate_hz


class DeviceManager:
    """Allocates player slots and virtual gamepads for connected devices."""

    def __init__(
        self,
        on_device_changed: Optional[Callable[[], None]] = None,
        on_rumble: Optional[Callable[[int, int, int], None]] = None,
    ) -> None:
        self._lock = threading.RLock()
        self._gamepads: list[Optional[vg.VX360Gamepad]] = [None] * MAX_PLAYERS
        self._devices: list[Optional[DeviceInfo]] = [None] * MAX_PLAYERS
        self._rumble_callbacks: list[Optional[Callable]] = [None] * MAX_PLAYERS
        self._id_to_slot: Dict[str, int] = {}
        self._on_device_changed = on_device_changed
        self._on_rumble = on_rumble

    # ── Query ─────────────────────────────────────────────────────────

    @property
    def connected_devices(self) -> list[DeviceInfo]:
        """Return a snapshot list of all currently connected devices."""
        with self._lock:
            return [d for d in self._devices if d is not None]

    def get_device(self, player_index: int) -> Optional[DeviceInfo]:
        if 0 <= player_index < MAX_PLAYERS:
            return self._devices[player_index]
        return None

    def get_gamepad(self, player_index: int) -> Optional[vg.VX360Gamepad]:
        if 0 <= player_index < MAX_PLAYERS:
            return self._gamepads[player_index]
        return None

    def slot_for_device(self, device_id: str) -> Optional[int]:
        with self._lock:
            return self._id_to_slot.get(device_id)

    @property
    def player_count(self) -> int:
        with self._lock:
            return len(self._id_to_slot)

    def set_rumble_callback(self, callback: Optional[Callable[[int, int, int], None]]) -> None:
        self._on_rumble = callback

    # ── Registration ──────────────────────────────────────────────────

    def register(
        self, device_id: str, device_name: str, ip_address: str
    ) -> Optional[int]:
        """Assign a player slot to *device_id*. Returns 0-based slot or None."""
        with self._lock:
            if device_id in self._id_to_slot:
                slot = self._id_to_slot[device_id]
                log.info("Device %s already in slot %d – reconnecting", device_id, slot)
                info = self._devices[slot]
                if info is not None:
                    info.ip_address = ip_address
                    info.connected_at = time.time()
                    info.last_packet_at = time.time()
                    info.packet_count = 0
                    info.last_seq = -1
                return slot

            for idx in range(MAX_PLAYERS):
                if self._devices[idx] is None:
                    return self._allocate(idx, device_id, device_name, ip_address)

            log.warning("All %d slots occupied – rejecting %s", MAX_PLAYERS, device_id)
            return None

    def ensure_udp_slot(self, player_index: int, ip_address: str) -> Optional[int]:
        """Ensure a slot exists for a direct UDP client if not yet registered via WS."""
        if not (0 <= player_index < MAX_PLAYERS):
            return None
        with self._lock:
            if self._devices[player_index] is not None and self._gamepads[player_index] is not None:
                return player_index
            device_id = f"udp-p{player_index}-{ip_address}"
            return self._allocate(player_index, device_id, f"UDP Controller ({ip_address})", ip_address)

    def unregister(self, device_id: str) -> None:
        """Free the slot occupied by *device_id*."""
        with self._lock:
            slot = self._id_to_slot.pop(device_id, None)
            if slot is None:
                return
            gp = self._gamepads[slot]
            if gp is not None:
                try:
                    gp.unregister_notification()
                except Exception:
                    pass
                try:
                    gp.reset()
                    gp.update()
                except Exception:
                    pass
                self._gamepads[slot] = None
            self._rumble_callbacks[slot] = None
            dev = self._devices[slot]
            if dev and dev.udp_addr and self._on_rumble:
                try:
                    self._on_rumble(slot, 0, 0)
                except Exception:
                    pass
            log.info(
                "Player %d (%s) disconnected after %d packets",
                slot + 1,
                dev.device_name if dev else "?",
                dev.packet_count if dev else 0,
            )
            self._devices[slot] = None
        self._notify()

    def unregister_all(self) -> None:
        with self._lock:
            ids = list(self._id_to_slot.keys())
        for did in ids:
            self.unregister(did)

    # ── Sequencing & Telemetry ────────────────────────────────────────

    def update_udp_addr(self, player_index: int, addr: Tuple[str, int]) -> None:
        dev = self.get_device(player_index)
        if dev is not None:
            dev.udp_addr = addr

    def is_newer_seq(self, player_index: int, seq: int) -> bool:
        """Check 1-byte wrapping sequence number to drop stale/out-of-order UDP packets."""
        dev = self.get_device(player_index)
        if dev is None:
            return False
        now = time.time()
        # Reset sequence tracking after >0.5s idle/restart gap
        if dev.last_seq < 0 or (now - dev.last_packet_at) > 0.5:
            return True
        diff = (seq - dev.last_seq) & 0xFF
        # 1..127 = forward progress; 0 = duplicate; 128..255 = out-of-order / stale
        return 0 < diff < 128

    def record_packet(self, player_index: int, seq: int = -1) -> None:
        """Update packet counter and telemetry for *player_index*."""
        dev = self.get_device(player_index)
        if dev is None:
            return
        now = time.time()

        if seq != -1:
            if dev.last_seq != -1:
                expected_seq = (dev.last_seq + 1) & 0xFF
                if seq != expected_seq:
                    gap = (seq - expected_seq) & 0xFF
                    if gap < 100:
                        dev.packets_lost += gap
            dev.last_seq = seq

        if dev.packet_count > 0:
            dt = (now - dev.last_packet_at) * 1000.0
            expected_dt = 1000.0 / dev.current_rate_hz if dev.current_rate_hz > 0 else 4.16
            deviation = abs(dt - expected_dt)
            dev.jitter_ms = dev.jitter_ms + (deviation - dev.jitter_ms) / 16.0

        dev.packet_count += 1
        dev.recent_packets += 1
        dev.last_packet_at = now

        elapsed = now - dev.last_rate_calc
        if elapsed >= 1.0:
            dev.current_rate_hz = dev.recent_packets / elapsed
            total_expected = dev.recent_packets + dev.packets_lost
            dev.packet_loss_pct = (
                (dev.packets_lost / total_expected) * 100.0 if total_expected > 0 else 0.0
            )
            dev.recent_packets = 0
            dev.packets_lost = 0
            dev.last_rate_calc = now

    # ── Private ───────────────────────────────────────────────────────

    def _allocate(
        self, slot: int, device_id: str, name: str, ip: str
    ) -> Optional[int]:
        try:
            gp = vg.VX360Gamepad()
        except Exception as exc:
            log.error(
                "Failed to create virtual Xbox 360 gamepad (is ViGEmBus driver installed?): %s",
                exc,
            )
            return None

        # Register ViGEmBus force-feedback / rumble notification callback
        def _rumble_cb(client, target, large_motor, small_motor, led_number, user_data):
            if self._on_rumble is not None:
                try:
                    self._on_rumble(slot, int(large_motor), int(small_motor))
                except Exception:
                    pass

        try:
            gp.register_notification(callback_function=_rumble_cb)
        except Exception as exc:
            log.warning("Could not register ViGEmBus rumble notification for P%d: %s", slot + 1, exc)

        self._rumble_callbacks[slot] = _rumble_cb
        self._gamepads[slot] = gp
        self._devices[slot] = DeviceInfo(
            device_id=device_id,
            device_name=name,
            ip_address=ip,
            player_index=slot,
        )
        self._id_to_slot[device_id] = slot
        log.info("Player %d assigned → %s (%s)", slot + 1, name, ip)
        self._notify()
        return slot

    def _notify(self) -> None:
        if self._on_device_changed:
            try:
                self._on_device_changed()
            except Exception:
                pass
