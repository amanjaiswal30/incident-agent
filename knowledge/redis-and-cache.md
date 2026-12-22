# Redis and caching

## Cache miss rate suddenly high

Three causes look alike. Redis down: connection errors. Evictions: memory at its limit and an eviction rate above
zero. Very short expiry: no evictions, memory low, and a recent change to the time to live.

## Redis unavailable

Connection errors in every service that uses it. Whether the service fails or only slows down depends on whether
it can work without the cache.
