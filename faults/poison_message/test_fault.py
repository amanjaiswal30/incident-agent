import unittest

from fault import count_failures, find_stuck, parse_group

DESCRIBE = """
GROUP         TOPIC   PARTITION  CURRENT-OFFSET  LOG-END-OFFSET  LAG  CONSUMER-ID  HOST        CLIENT-ID
order-worker  orders  0          120             121             1    c-0          /10.0.0.2   c-0
order-worker  orders  1          98              160             62   c-1          /10.0.0.2   c-1
order-worker  orders  2          -               4               -    c-2          /10.0.0.2   c-2
"""


class FaultTest(unittest.TestCase):
    def test_reads_offsets_and_skips_partitions_without_a_commit(self):
        self.assertEqual(parse_group(DESCRIBE), {0: {"offset": 120, "lag": 1}, 1: {"offset": 98, "lag": 62}})

    def test_no_group_yet(self):
        self.assertEqual(parse_group("Error: Consumer group 'order-worker' does not exist."), {})

    def test_stuck_needs_a_still_offset_and_growing_lag(self):
        before = {0: {"offset": 100, "lag": 1}, 1: {"offset": 98, "lag": 20}, 2: {"offset": 50, "lag": 0}}
        after = {0: {"offset": 140, "lag": 2}, 1: {"offset": 98, "lag": 62}, 2: {"offset": 50, "lag": 0}}
        self.assertEqual(find_stuck(before, after), [1])

    def test_counts_only_errors_at_that_record(self):
        logs = "\n".join([
            '{"level":"ERROR","partition":"1","offset":"98","message":"x"}',
            '{"level":"ERROR","partition":"1","offset":"99","message":"x"}',
            '{"level":"INFO","partition":"1","offset":"98","message":"x"}',
            "not json", "42"])
        self.assertEqual(count_failures(logs, 1, 98), 1)


if __name__ == "__main__":
    unittest.main()
