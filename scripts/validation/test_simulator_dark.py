"""Run with python3 -B -m unittest scripts.validation.test_simulator_dark."""
import unittest
from unittest.mock import patch

from scripts.validation import simulator_dark


class SimulatorDarkTests(unittest.TestCase):
    def test_switch_only_once_on_a_stable_device(self):
        running = "123\t0\tcom.apple.SpringBoard"
        restarted = "456\t0\tcom.apple.SpringBoard"
        cases = [
            ("cold boot", [running, "light", running, "", "dark", running], True, 1),
            ("already dark", [running, "dark", running, "dark", running], True, 0),
            ("unavailable", ["-\t0\tcom.apple.SpringBoard"], False, 0),
            ("unknown", [running, "unknown"], False, 0),
            ("restart before", [running, "light", restarted], False, 0),
            ("restart after", [running, "light", running, "", "dark", restarted], False, 1),
            ("still light", [running, "light", running, "", "light"], False, 1),
        ]
        for name, replies, success, switches in cases:
            with self.subTest(name=name):
                events = []

                def invoke(*args):
                    events.append(args)
                    return replies.pop(0)

                with patch.object(simulator_dark, "simctl", invoke), \
                        patch.object(simulator_dark.time, "sleep", events.append):
                    if success:
                        simulator_dark.set_dark("device")
                    else:
                        with self.assertRaises(RuntimeError):
                            simulator_dark.set_dark("device")
                switch = ("ui", "device", "appearance", "dark")
                self.assertFalse(replies)
                self.assertEqual(events.count(switch), switches)
                if switches:
                    index = events.index(switch)
                    self.assertIn(12, events[:index])
                    self.assertIn(4, events[index + 1:])
