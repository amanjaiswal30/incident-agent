# Services and dependencies

## Errors calling a dependency

Timeouts mean the dependency is slow. Fast rejections mean it is refusing work. Compare calls sent with requests
received: more calls than requests means retries are adding load.

## Retry storm

After a short outage, callers that retry at once can keep a recovering dependency over its limit, so it never
recovers. Look for call volume several times the request rate and rejections that mention a limit.

## Throughput falls but nothing errors

Requests may be waiting for a thread. Compare busy request threads with the limit. Both are needed:
one busy thread means nothing when the limit is 200 and everything when the limit is 1.

## Heap keeps growing

Heap that rises after every collection, more time in garbage collection, then OutOfMemoryError means something is
retained. High but level heap use is normal.

## Errors that start with a release

Line up the first error with the change list. Most changes are harmless, so confirm that the error text is
related to what changed before blaming a release.

## Alert without a problem

If lag drains, errors are zero and latency is normal, the system may simply be busy, or the threshold may be too
low. Report that no fault was found instead of inventing a cause.
