# Concurrency

The selector owns socket registration and I/O buffers. Its bounded executor moves disk and replication work off the I/O thread. A concurrent completion queue and `Selector.wakeup` hand results back. A connection has one active request or response, and read interest stays paused until the response drains.

`Store` uses a `ReentrantReadWriteLock`. Durable reads take the read lock and writes the exclusive lock. Cache reads take the write lock so touches and lazy expiration update atomically with lookup. Lock release and acquisition publish complete entries. Caller-visible values are copied.

`Database` serializes mutation decisions, disk state and follower acknowledgement under one fair lock. Lock order is database mutation lock then store lock. Maintenance releases the store lock before trying the database lock. The follower peer pool is distinct from the client worker pool. Metrics counters permit transient scrape skew. Disconnected keys discard queued responses.

Shutdown marks the TCP listeners draining, waits for workers and maintenance, drains pending responses and closes storage. Container and pod termination grace is 45 seconds. OS-level synchronous filesystem I/O and JVM DNS lookup have platform-dependent blocking behavior.
