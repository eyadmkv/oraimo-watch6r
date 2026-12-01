import unittest

from bridge.windows_media import (
    FEE3,
    MEDIA_EVENTS,
    MEDIA_KEYS,
    decode_media_event,
)


class MediaEventTests(unittest.TestCase):
    def decode(self, packet, uuid=FEE3, direction="in"):
        return decode_media_event(uuid, bytes.fromhex(packet), direction)

    def test_existing_media_events(self):
        self.assertEqual(MEDIA_EVENTS[0x01], "previous_track")
        self.assertEqual(MEDIA_EVENTS[0x02], "next_track")
        self.assertEqual(MEDIA_EVENTS[0x06], "play_pause")

    def test_volume_up(self):
        self.assertEqual(
            self.decode("FE EA 20 06 67 04"),
            "volume_up",
        )

    def test_volume_down(self):
        self.assertEqual(
            self.decode("FE EA 20 06 67 05"),
            "volume_down",
        )

    def test_mute_button_is_ignored(self):
        self.assertIsNone(self.decode("FE EA 20 06 B0 50"))

    def test_windows_virtual_keys(self):
        self.assertEqual(MEDIA_KEYS["volume_up"], 0xAF)
        self.assertEqual(MEDIA_KEYS["volume_down"], 0xAE)

    def test_ignores_outgoing_packets(self):
        self.assertIsNone(
            self.decode("FE EA 20 06 67 04", direction="out")
        )

    def test_ignores_other_characteristics(self):
        self.assertIsNone(
            self.decode(
                "FE EA 20 06 67 04",
                uuid="0000fee1-0000-1000-8000-00805f9b34fb",
            )
        )

    def test_ignores_unknown_media_events(self):
        self.assertIsNone(self.decode("FE EA 20 06 67 FF"))


if __name__ == "__main__":
    unittest.main()
