import unittest
from unittest.mock import Mock
from monitor import monitor


class MonitorTests(unittest.TestCase):
    def test_recovery(self):
        delay = Mock()
        self.assertEqual(monitor("test.invalid", Mock(side_effect=[TimeoutError(), True]), delay), 0)
        delay.assert_called_once_with(30)

    def test_alert(self):
        for failure in (TimeoutError(), ValueError(), ConnectionError()):
            probe = Mock(side_effect=failure)
            self.assertEqual(monitor("test.invalid", probe, Mock()), 2)
            self.assertEqual(probe.call_count, 3)

    def test_certificate(self):
        wait = Mock()
        self.assertEqual(monitor("test.invalid", lambda host: False, wait), 2)
        wait.assert_not_called()
