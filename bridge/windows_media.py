"""Windows media-key and audio-output integration."""

import ctypes
import sys
import threading
import time
import uuid
import webbrowser

from oraimo_watch6r.client import FEE3

MEDIA_EVENTS = {
    0x01: "previous_track",
    0x02: "next_track",
    0x04: "volume_up",
    0x05: "volume_down",
    0x06: "play_pause",
}

MEDIA_KEYS = {
    "previous_track": 0xB1,
    "next_track": 0xB0,
    "play_pause": 0xB3,
    "volume_up": 0xAF,
    "volume_down": 0xAE,
}

WATCH_RENDER_ENDPOINT = (
    "{0.0.0.00000000}.{e377f505-dba9-46d1-95bd-bd9eb027b45b}"
)

MMDEVICE_ENUMERATOR_CLSID = "BCDE0395-E52F-467C-8E3D-C4579291692E"
MMDEVICE_ENUMERATOR_IID = "A95664D2-9614-4F35-A746-DE8DB63617E6"
POLICY_CONFIG_CLSID = "870AF99C-171D-4F9E-AF0D-E63DF40C2BC9"
POLICY_CONFIG_IID = "F8679F50-850A-41CF-9C72-430F290290C8"


def decode_media_event(uuid_value: str, payload: bytes, direction: str) -> str | None:
    """Decode only observed FEE3 watch-control notifications."""
    if uuid_value.casefold() != FEE3.casefold() or direction.casefold() != "in":
        return None

    packet = bytes(payload)

    if (
        len(packet) == 5
        and packet[:2] == bytes((0xFE, 0xEA))
        and packet[3] == 0x05
        and packet[4] == 0x66
    ):
        return "remote_camera"

    if len(packet) != 6:
        return None

    if packet[:2] != bytes((0xFE, 0xEA)) or packet[3] != 0x06:
        return None

    if packet[4:] == bytes((0x62, 0x00)):
        return "find_phone"

    if packet[4:] == bytes((0x62, 0xFF)):
        return "stop_find_phone"

    if packet[4] == 0x67:
        return MEDIA_EVENTS.get(packet[5])

    if packet[4:] == bytes((0xB0, 0x50)):
        return None

    return None


def send_media_key(action: str) -> bool:
    """Send a Windows media key using the built-in user32 API."""
    if sys.platform != "win32":
        return False

    virtual_key = MEDIA_KEYS.get(action)
    if virtual_key is None:
        return False

    user32 = ctypes.WinDLL("user32", use_last_error=True)
    keybd_event = user32.keybd_event
    keybd_event.argtypes = (
        ctypes.c_ubyte,
        ctypes.c_ubyte,
        ctypes.c_ulong,
        ctypes.c_size_t,
    )
    keybd_event.restype = None

    keybd_event(virtual_key, 0, 0, 0)
    keybd_event(virtual_key, 0, 0x0002, 0)
    return True


class _GUID(ctypes.Structure):
    _fields_ = [
        ("Data1", ctypes.c_uint32),
        ("Data2", ctypes.c_uint16),
        ("Data3", ctypes.c_uint16),
        ("Data4", ctypes.c_ubyte * 8),
    ]

    @classmethod
    def from_string(cls, value: str):
        parsed = uuid.UUID(value)
        return cls(
            parsed.time_low,
            parsed.time_mid,
            parsed.time_hi_version,
            (ctypes.c_ubyte * 8).from_buffer_copy(parsed.bytes[8:]),
        )


def _com_method(pointer, index, result_type, *argument_types):
    vtable = ctypes.cast(
        pointer, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))
    ).contents
    address = vtable[index]
    return ctypes.WINFUNCTYPE(
        result_type, ctypes.c_void_p, *argument_types
    )(address)


def _check_hresult(result: int, operation: str) -> None:
    if result < 0:
        raise OSError(
            f"{operation} failed with HRESULT 0x{result & 0xFFFFFFFF:08X}"
        )


def switch_audio_output() -> bool:
    """Make the Watch Hands-Free speaker the default Windows output."""
    if sys.platform != "win32":
        return False

    ole32 = ctypes.WinDLL("ole32", use_last_error=True)
    ole32.CoInitialize.argtypes = (ctypes.c_void_p,)
    ole32.CoInitialize.restype = ctypes.c_long
    ole32.CoUninitialize.argtypes = ()
    ole32.CoUninitialize.restype = None

    ole32.CoTaskMemFree.argtypes = (ctypes.c_void_p,)
    ole32.CoTaskMemFree.restype = None

    initialized = False
    enumerator = ctypes.c_void_p()
    collection = ctypes.c_void_p()
    device = ctypes.c_void_p()
    policy = ctypes.c_void_p()

    try:
        result = ole32.CoInitialize(None)
        _check_hresult(result, "CoInitialize")
        initialized = True

        clsid = _GUID.from_string(MMDEVICE_ENUMERATOR_CLSID)
        iid = _GUID.from_string(MMDEVICE_ENUMERATOR_IID)

        ole32.CoCreateInstance.argtypes = (
            ctypes.POINTER(_GUID),
            ctypes.c_void_p,
            ctypes.c_uint32,
            ctypes.POINTER(_GUID),
            ctypes.POINTER(ctypes.c_void_p),
        )
        ole32.CoCreateInstance.restype = ctypes.c_long

        result = ole32.CoCreateInstance(
            ctypes.byref(clsid), None, 1, ctypes.byref(iid),
            ctypes.byref(enumerator),
        )
        _check_hresult(result, "Create audio device enumerator")

        enum_endpoints = _com_method(
            enumerator, 3, ctypes.c_long,
            ctypes.c_int, ctypes.c_uint32, ctypes.POINTER(ctypes.c_void_p),
        )
        result = enum_endpoints(enumerator, 0, 0x0F, ctypes.byref(collection))
        _check_hresult(result, "Enumerate audio outputs")

        get_count = _com_method(
            collection, 3, ctypes.c_long, ctypes.POINTER(ctypes.c_uint),
        )
        count = ctypes.c_uint()
        _check_hresult(get_count(collection, ctypes.byref(count)), "Get endpoint count")

        get_item = _com_method(
            collection, 4, ctypes.c_long,
            ctypes.c_uint, ctypes.POINTER(ctypes.c_void_p),
        )
        get_id = None
        selected_id = None

        for index in range(count.value):
            result = get_item(collection, index, ctypes.byref(device))
            _check_hresult(result, "Get audio endpoint")

            get_id = _com_method(
                device, 5, ctypes.c_long, ctypes.POINTER(ctypes.c_void_p),
            )
            raw_id = ctypes.c_void_p()
            result = get_id(device, ctypes.byref(raw_id))
            _check_hresult(result, "Get audio endpoint ID")

            try:
                endpoint_id = ctypes.wstring_at(raw_id.value)
            finally:
                ole32.CoTaskMemFree(raw_id)

            if WATCH_RENDER_ENDPOINT in endpoint_id.casefold():
                selected_id = endpoint_id

            release = _com_method(device, 2, ctypes.c_ulong)
            release(device)
            device = ctypes.c_void_p()

            if selected_id:
                break

        if not selected_id:
            raise RuntimeError(
                "Oraimo Watch 6R speaker endpoint was not found. "
                "Reconnect the watch and check Windows Sound output devices."
            )

        policy_clsid = _GUID.from_string(POLICY_CONFIG_CLSID)
        policy_iid = _GUID.from_string(POLICY_CONFIG_IID)
        result = ole32.CoCreateInstance(
            ctypes.byref(policy_clsid), None, 1, ctypes.byref(policy_iid),
            ctypes.byref(policy),
        )
        _check_hresult(result, "Create Windows audio policy interface")

        set_default = _com_method(
            policy, 13, ctypes.c_long, ctypes.c_wchar_p, ctypes.c_int,
        )

        for role in (0, 1, 2):
            result = set_default(policy, selected_id, role)
            _check_hresult(result, f"Set default audio output for role {role}")

        return True

    finally:
        for pointer in (policy, device, collection, enumerator):
            if pointer and pointer.value:
                try:
                    release = _com_method(pointer, 2, ctypes.c_ulong)
                    release(pointer)
                except Exception:
                    pass

        if initialized:
            ole32.CoUninitialize()




_FIND_PHONE_STOP = threading.Event()
_FIND_PHONE_LOCK = threading.Lock()
_FIND_PHONE_THREAD: threading.Thread | None = None


def play_find_phone_alert(duration: float = 15.0) -> bool:
    """Start a cancellable repeating Windows alert."""
    global _FIND_PHONE_THREAD

    if sys.platform != "win32":
        return False

    with _FIND_PHONE_LOCK:
        if _FIND_PHONE_THREAD is not None and _FIND_PHONE_THREAD.is_alive():
            return True

        _FIND_PHONE_STOP.clear()

        def alert() -> None:
            import winsound

            deadline = time.monotonic() + duration

            while not _FIND_PHONE_STOP.is_set() and time.monotonic() < deadline:
                try:
                    winsound.Beep(1400, 350)
                    if _FIND_PHONE_STOP.wait(0.2):
                        break

                    winsound.Beep(1000, 350)
                    if _FIND_PHONE_STOP.wait(0.3):
                        break
                except RuntimeError:
                    break

        _FIND_PHONE_THREAD = threading.Thread(
            target=alert,
            name="watch-find-laptop",
            daemon=True,
        )
        _FIND_PHONE_THREAD.start()

    return True


def stop_find_phone_alert() -> bool:
    """Stop the active Find Phone alert."""
    _FIND_PHONE_STOP.set()
    return True



def open_youtube() -> bool:
    """Open YouTube in a new browser tab."""
    return bool(webbrowser.open_new_tab("https://youtube.com"))
