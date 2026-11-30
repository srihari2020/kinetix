"""
controller_mapper.py – Translates controller input into ViGEmBus
virtual Xbox 360 controller commands via the vgamepad library.

Supports binary-packed UDP input (17 bytes, little-endian) and JSON
fallback input for multi-gamepad sessions managed by DeviceManager.
"""

from __future__ import annotations

import struct
from typing import Optional

import vgamepad as vg

from logger import get_logger

log = get_logger("mapper")

# ------------------------------------------------------------------ #
#  Debug toggle                                                       #
# ------------------------------------------------------------------ #

_debug_dpad: bool = False
_last_dpad_logged: dict[int, int] = {}


def set_dpad_debug(enabled: bool) -> None:
    """Enable or disable D-pad state transition debug logging."""
    global _debug_dpad
    _debug_dpad = bool(enabled)
    _last_dpad_logged.clear()
    log.info("D-Pad debug logging %s", "ENABLED" if _debug_dpad else "DISABLED")


def is_dpad_debug() -> bool:
    return _debug_dpad


# ------------------------------------------------------------------ #
#  XInput D-pad / button constants                                    #
# ------------------------------------------------------------------ #

DPAD_UP = vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_UP        # 0x0001
DPAD_DOWN = vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_DOWN    # 0x0002
DPAD_LEFT = vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_LEFT    # 0x0004
DPAD_RIGHT = vg.XUSB_BUTTON.XUSB_GAMEPAD_DPAD_RIGHT  # 0x0008

_DPAD_FLAGS = (DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT)

_DPAD_MAP = {
    "none":       (),
    "center":     (),
    "up":         (DPAD_UP,),
    "down":       (DPAD_DOWN,),
    "left":       (DPAD_LEFT,),
    "right":      (DPAD_RIGHT,),
    "up-left":    (DPAD_UP, DPAD_LEFT),
    "up-right":   (DPAD_UP, DPAD_RIGHT),
    "down-left":  (DPAD_DOWN, DPAD_LEFT),
    "down-right": (DPAD_DOWN, DPAD_RIGHT),
}

_DPAD_BINARY_NAMES = {
    0: "none",
    1: "up",
    2: "down",
    3: "left",
    4: "right",
    5: "up-left",
    6: "up-right",
    7: "down-left",
    8: "down-right",
}

_DPAD_BINARY = {
    0: (),
    1: (DPAD_UP,),
    2: (DPAD_DOWN,),
    3: (DPAD_LEFT,),
    4: (DPAD_RIGHT,),
    5: (DPAD_UP, DPAD_LEFT),
    6: (DPAD_UP, DPAD_RIGHT),
    7: (DPAD_DOWN, DPAD_LEFT),
    8: (DPAD_DOWN, DPAD_RIGHT),
}

_BUTTON_MAP = {
    "a":      vg.XUSB_BUTTON.XUSB_GAMEPAD_A,
    "b":      vg.XUSB_BUTTON.XUSB_GAMEPAD_B,
    "x":      vg.XUSB_BUTTON.XUSB_GAMEPAD_X,
    "y":      vg.XUSB_BUTTON.XUSB_GAMEPAD_Y,
    "lb":     vg.XUSB_BUTTON.XUSB_GAMEPAD_LEFT_SHOULDER,
    "rb":     vg.XUSB_BUTTON.XUSB_GAMEPAD_RIGHT_SHOULDER,
    "start":  vg.XUSB_BUTTON.XUSB_GAMEPAD_START,
    "select": vg.XUSB_BUTTON.XUSB_GAMEPAD_BACK,
    "ls":     vg.XUSB_BUTTON.XUSB_GAMEPAD_LEFT_THUMB,
    "rs":     vg.XUSB_BUTTON.XUSB_GAMEPAD_RIGHT_THUMB,
}

# Binary button bitfield order (bit 0 = A, bit 1 = B, …)
_BUTTON_BITS = (
    vg.XUSB_BUTTON.XUSB_GAMEPAD_A,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_B,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_X,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_Y,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_LEFT_SHOULDER,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_RIGHT_SHOULDER,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_START,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_BACK,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_LEFT_THUMB,
    vg.XUSB_BUTTON.XUSB_GAMEPAD_RIGHT_THUMB,
)

# ------------------------------------------------------------------ #
#  Binary packet formats (little-endian)                              #
# ------------------------------------------------------------------ #
# Input packet (Client -> Server, 17 bytes):
#   B  player_id   (uint8, 0..3)
#   B  sequence    (uint8, 0..255 wrapping)
#   h  lx          (int16  → -32767..32767)
#   h  ly          (int16)
#   h  rx          (int16)
#   h  ry          (int16)
#   H  lt          (uint16 → 0..65535)
#   H  rt          (uint16)
#   H  buttons     (uint16, bitfield)
#   B  dpad        (uint8, 0..8)
_BINARY_STRUCT = struct.Struct("<BBhhhhHHHB")
BINARY_INPUT_SIZE = _BINARY_STRUCT.size  # 17 bytes

# Ping / Pong packet (5 bytes):
#   B  magic       (0xFE)
#   I  timestamp   (uint32 ms)
PING_MAGIC = 0xFE
_PING_STRUCT = struct.Struct("<BI")
PING_SIZE = _PING_STRUCT.size  # 5 bytes

# Rumble packet (Server -> Client, 4 bytes):
#   B  magic       (0xFD)
#   B  player_id   (uint8)
#   B  large_motor (uint8, 0..255)
#   B  small_motor (uint8, 0..255)
RUMBLE_MAGIC = 0xFD
_RUMBLE_STRUCT = struct.Struct("<BBBB")


def pack_rumble(player_index: int, large_motor: int, small_motor: int) -> bytes:
    """Pack a 4-byte binary rumble UDP packet."""
    return _RUMBLE_STRUCT.pack(
        RUMBLE_MAGIC,
        player_index & 0xFF,
        max(0, min(255, int(large_motor))),
        max(0, min(255, int(small_motor))),
    )


# ------------------------------------------------------------------ #
#  Public API                                                         #
# ------------------------------------------------------------------ #

def _apply_dpad_flags(gamepad: vg.VX360Gamepad, active_flags: tuple, player_index: int, dpad_code: int, dpad_name: str) -> None:
    """Explicitly press and release all 4 XInput D-pad bitmask flags."""
    mask = 0
    for flag in _DPAD_FLAGS:
        if flag in active_flags:
            gamepad.press_button(button=flag)
            mask |= int(flag)
        else:
            gamepad.release_button(button=flag)

    if _debug_dpad and _last_dpad_logged.get(player_index) != dpad_code:
        _last_dpad_logged[player_index] = dpad_code
        log.info(
            "[DPAD-DEBUG] P%d code=%d (%s) -> XInput bitmask=0x%04X",
            player_index + 1,
            dpad_code,
            dpad_name,
            mask,
        )


def update_from_json(gamepad: vg.VX360Gamepad, packet: dict, player_index: int = 0) -> None:
    """Apply a full JSON controller-state *packet* to *gamepad*."""
    gamepad.left_joystick_float(
        x_value_float=_clamp(packet.get("lx", 0.0)),
        y_value_float=_clamp(packet.get("ly", 0.0)),
    )
    gamepad.right_joystick_float(
        x_value_float=_clamp(packet.get("rx", 0.0)),
        y_value_float=_clamp(packet.get("ry", 0.0)),
    )

    gamepad.left_trigger_float(value_float=_clamp01(packet.get("lt", 0.0)))
    gamepad.right_trigger_float(value_float=_clamp01(packet.get("rt", 0.0)))

    for key, btn in _BUTTON_MAP.items():
        if packet.get(key, False):
            gamepad.press_button(button=btn)
        else:
            gamepad.release_button(button=btn)

    dpad_str = str(packet.get("dpad", "none")).lower()
    active_dpad = _DPAD_MAP.get(dpad_str, ())
    _apply_dpad_flags(gamepad, active_dpad, player_index, -1, dpad_str)

    gamepad.update()


def parse_binary(data: bytes) -> Optional[tuple[int, dict]]:
    """Unpack a 17-byte binary UDP input packet.

    Returns ``(player_index, values_dict)`` or ``None`` on error.
    """
    if len(data) < BINARY_INPUT_SIZE:
        return None
    try:
        player_id, seq, lx, ly, rx, ry, lt, rt, buttons, dpad = _BINARY_STRUCT.unpack_from(data)
    except struct.error:
        return None

    return player_id, {
        "seq": seq,
        "lx": lx,
        "ly": ly,
        "rx": rx,
        "ry": ry,
        "lt": lt,
        "rt": rt,
        "buttons": buttons,
        "dpad": dpad,
    }


def update_from_binary(gamepad: vg.VX360Gamepad, vals: dict, player_index: int = 0) -> None:
    """Apply pre-parsed binary values to *gamepad* with explicit press/release."""
    gamepad.left_joystick_float(
        x_value_float=_i16_to_float(vals["lx"]),
        y_value_float=_i16_to_float(vals["ly"]),
    )
    gamepad.right_joystick_float(
        x_value_float=_i16_to_float(vals["rx"]),
        y_value_float=_i16_to_float(vals["ry"]),
    )

    gamepad.left_trigger_float(value_float=vals["lt"] / 65535.0)
    gamepad.right_trigger_float(value_float=vals["rt"] / 65535.0)

    btn_bits = vals["buttons"]
    for i, vg_btn in enumerate(_BUTTON_BITS):
        if btn_bits & (1 << i):
            gamepad.press_button(button=vg_btn)
        else:
            gamepad.release_button(button=vg_btn)

    dpad_code = vals["dpad"]
    active_dpad = _DPAD_BINARY.get(dpad_code, ())
    dpad_name = _DPAD_BINARY_NAMES.get(dpad_code, "none")
    _apply_dpad_flags(gamepad, active_dpad, player_index, dpad_code, dpad_name)

    gamepad.update()


# ------------------------------------------------------------------ #
#  Helpers                                                            #
# ------------------------------------------------------------------ #

def _clamp(v: float, lo: float = -1.0, hi: float = 1.0) -> float:
    return max(lo, min(hi, float(v)))


def _clamp01(v: float) -> float:
    return max(0.0, min(1.0, float(v)))


def _i16_to_float(v: int) -> float:
    """Convert a signed 16-bit int (-32768..32767) to float -1..1."""
    return max(-1.0, min(1.0, v / 32767.0))
