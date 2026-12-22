# Postgres

## Connection pool exhausted

Active connections at the maximum with threads waiting. Then look at the sessions. Many idle sessions whose last
query was short points to connections that were taken and never returned. Sessions that are all running or waiting
on a lock mean the pool is a victim of slow queries, not the cause.

## Sessions waiting on a lock

A session waiting on Lock names the session that blocks it. Follow that chain to the first session that is not
blocked itself. A long transaction from a report or a migration is a common holder.

## Slow query after no code change

Compare sequential scans with index scans on large tables, and check that the expected index still exists. Reading
the whole table for every query makes average time rise with table size.

## Authentication failures

Password errors for one user, while other users connect normally, usually follow a credential rotation that did
not reach every service.
