#!/usr/bin/env python3
"""Check that legacy lab archives reflow without exporting identifying names."""
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from reflow_device_fixture import _associated_display, _display_lines, _extract


class ReflowPrivacyProjectionTests(unittest.TestCase):
    def make_legacy_archive(self, *, rear_name=True, display_text=False, cutout_bounds=None):
        manifest = {
            "captureSource": "L3_ADB_TOOL",
            "device": {
                "manufacturer": "Test maker", "brand": "Test maker", "model": "Test model",
                "device": "test-device", "sdkInt": 35, "release": "15", "miuiVersion": "OS2",
            },
        }
        private_display_name = "Alice's Custom Rear Display" if rear_name else "Alice's Custom Panel"
        displays = [
            {"displayId": 0, "width": 1200, "height": 2600, "densityDpi": 480,
             "type": "INTERNAL", "flags": ["FLAG_DEFAULT", "FLAG_PRIVATE_alice"],
             "isInternal": True, "name": "Owner Alice Main Panel"},
            {"displayId": 1, "width": 976, "height": 596, "densityDpi": 450,
             "type": "INTERNAL", "flags": ["FLAG_PRESENTATION"],
             "isInternal": True, "name": private_display_name},
        ]
        snapshots = {
            "manifest.json": json.dumps(manifest),
            "snapshots/compatibility_raw.json": json.dumps({"displays": displays}),
            "snapshots/camera_cutout_geometry.json": json.dumps({
                "physicalWidth": 976, "physicalHeight": 596,
                "safeTopPx": 28, "safeBottomPx": 0,
                "cutoutBounds": [10, 20, 40, 60] if cutout_bounds is None else cutout_bounds,
            }),
            "snapshots/input_devices_getevent.txt": (
                'add device 1: /dev/input/event1\n name: "Alice secret internal touch panel"\n'
                "  properties: INPUT_PROP_DIRECT\n  ABS_MT_POSITION_X : max 999\n  ABS_MT_POSITION_Y : max 1999\n"
                'add device 2: /dev/input/event2\n name: "Bob secret rear touch panel"\n'
                "  properties: INPUT_PROP_DIRECT\n  ABS_MT_POSITION_X : max 899\n  ABS_MT_POSITION_Y : max 1499\n"
                'add device 3: /dev/input/event3\n name: "Touch_3 Keyboard"\n'
            ),
            "snapshots/dumpsys_after_input.txt": (
                'Device 1: "Alice secret internal touch panel"\n'
                "  Viewport INTERNAL: displayId=0\n"
                'Device 2: "Bob secret rear touch panel"\n'
                "  Viewport EXTERNAL: displayId=1\n"
            ),
            "snapshots/launcher_candidates.txt": "com.private.alice/.SecretLauncher\n",
        }
        if display_text:
            snapshots.pop("snapshots/compatibility_raw.json")
            snapshots["snapshots/dumpsys_after_display.txt"] = (
                "Display 0: type=INTERNAL name=Owner Alice Main Panel, 1200 x 2600, density 480\n"
                "Display 1: type=INTERNAL name=Alice's Custom Rear Display, 976 x 596, density 450\n"
            )
        handle = tempfile.NamedTemporaryFile(suffix=".zip", delete=False)
        handle.close()
        archive_path = Path(handle.name)
        with zipfile.ZipFile(archive_path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for name, value in snapshots.items():
                archive.writestr(name, value)
        self.addCleanup(archive_path.unlink, missing_ok=True)
        return archive_path

    def test_legacy_archive_keeps_rear_and_input_associations_but_drops_names(self):
        sample = _extract(self.make_legacy_archive())

        self.assertEqual(1, sample["sanitizedExcerpts"]["rearDisplayId"])
        self.assertEqual(["Display 0", "Rear display"], [item["name"] for item in sample["displays"]])
        self.assertEqual([0, 1, None], [item["associatedDisplayId"] for item in sample["inputDevices"]])
        self.assertEqual(["Touch_1", "Touch_2", "Input_3"], [item["name"] for item in sample["inputDevices"]])
        self.assertEqual([True, True, False], [item["isTouchscreen"] for item in sample["inputDevices"]])
        self.assertEqual([], sample["launchers"])
        self.assertEqual(["FLAG_DEFAULT"], sample["displays"][0]["flags"])
        self.assertEqual(["FLAG_PRESENTATION"], sample["displays"][1]["flags"])
        self.assertEqual({"widthPx": 976, "heightPx": 596, "safeTopPx": 28, "safeBottomPx": 0,
                          "cutoutBounds": [10, 20, 40, 60]}, sample["geometry"])

        exported = json.dumps(sample)
        for private_value in ("Alice", "Bob", "secret", "com.private", "SecretLauncher"):
            self.assertNotIn(private_value, exported)

    def test_dump_text_legacy_archive_keeps_rear_role(self):
        sample = _extract(self.make_legacy_archive(display_text=True))

        self.assertEqual(1, sample["sanitizedExcerpts"]["rearDisplayId"])
        self.assertEqual(["Display 0", "Rear display"], [item["name"] for item in sample["displays"]])

    def test_empty_cutout_bounds_are_valid_and_remain_empty(self):
        sample = _extract(self.make_legacy_archive(cutout_bounds=[]))

        self.assertEqual([], sample["geometry"]["cutoutBounds"])

    def test_display_info_prefers_real_dimensions_over_resolution_in_name(self):
        displays = _display_lines(
            'Display 1: DisplayInfo{"Rear real 16 x 9, type EXTERNAL, density 120", displayId 1, type INTERNAL, real 976 x 596, density 450}\n'
        )

        self.assertEqual(1, displays[0]["displayId"])
        self.assertEqual((976, 596), (displays[0]["width"], displays[0]["height"]))
        self.assertEqual("INTERNAL", displays[0]["type"])
        self.assertEqual(450, displays[0]["densityDpi"])

    def test_escaped_quotes_in_display_name_do_not_change_structural_fields(self):
        displays = _display_lines(
            r'Display 1: DisplayInfo{"Rear \"real 16 x 9\", type EXTERNAL", displayId 1, type INTERNAL, real 976 x 596, density 450}' + "\n"
        )

        self.assertEqual(1, len(displays))
        self.assertEqual((976, 596), (displays[0]["width"], displays[0]["height"]))
        self.assertEqual("INTERNAL", displays[0]["type"])

    def test_unclosed_quoted_display_name_cannot_supply_fake_fields(self):
        displays = _display_lines(
            'Display 1: DisplayInfo{"Rear real 16 x 9, type INTERNAL, density 450\n'
        )

        self.assertEqual([], displays)

    def test_incomplete_real_dimensions_do_not_fall_back_to_name_resolution(self):
        displays = _display_lines(
            'Display 1: DisplayInfo{"Rear real 16 x 9, type EXTERNAL, density 120, displayId 99, type INTERNAL, real 976 x, density 450}\n'
        )

        self.assertEqual([], displays)

    def test_display_type_from_text_is_limited_to_known_values(self):
        displays = _display_lines(
            "Display 2: type=AliceSecret name=Alice's private display, 500 x 600, density 320\n"
        )

        self.assertEqual("UNKNOWN", displays[0]["type"])
        self.assertNotIn("AliceSecret", json.dumps(displays))

    def test_duplicate_device_blocks_ignore_missing_viewports_and_refuse_conflicts(self):
        later_viewport = (
            "Device 1: Shared controller\n"
            "Device 2: Shared controller\n  Viewport INTERNAL: displayId=1\n"
        )
        conflicting = (
            "Device 1: Shared controller\n  Viewport INTERNAL: displayId=0\n"
            "Device 2: Shared controller\n  Viewport EXTERNAL: displayId=1\n"
        )

        self.assertEqual(1, _associated_display(later_viewport, "Shared controller"))
        self.assertIsNone(_associated_display(conflicting, "Shared controller"))

    def test_unknown_display_name_does_not_get_guessed_as_rear(self):
        sample = _extract(self.make_legacy_archive(rear_name=False))

        self.assertIsNone(sample["sanitizedExcerpts"]["rearDisplayId"])
        self.assertEqual(["Display 0", "Display 1"], [item["name"] for item in sample["displays"]])


if __name__ == "__main__":
    unittest.main()
