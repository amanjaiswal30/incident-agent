# Kafka consumers

## Lag on one partition only

Compare the committed offset over time. If it does not move, one record is failing and being retried: read the
errors for that offset, then the record itself. If it moves but falls behind, that partition receives more
traffic than its consumer can handle: compare the produce rate per partition and look for one key that dominates.

## Lag on every partition

Check whether the consumer group has members. No members and a service that is down means the consumer stopped.
Members that own no partitions of this topic may be subscribed to a different topic. If the group is healthy and
offsets move slowly, compare processing time per record with the arrival rate.

## Repeated rebalances

A consumer that takes longer than max.poll.interval.ms between polls is removed from the group. Its partitions
are reassigned and the same records are read again. Look for a rising rebalance count and poll timeout warnings.
Slow processing alone causes lag without rebalances.

## A record that always fails

Separate a record that cannot be parsed from one that parses but breaks a database rule. The first shows a parse
error and a malformed payload. The second shows a constraint error and a payload that looks normal. If every
recent record fails in the same way, the cause is a change in the producer or the consumer, not one bad record.

## Before skipping a record

Skipping moves the partition on but loses the record's place in the order. Later records with the same key are
processed without it. Never skip when many records fail, because the next one will fail too.
