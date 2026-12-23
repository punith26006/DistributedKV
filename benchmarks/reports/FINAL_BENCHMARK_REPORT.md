# Final benchmark report

The later [controlled queue experiment](../../docs/evidence/PERFORMANCE_OPTIMIZATION.md) keeps the original WAL durability settings and compares 32 and 64 queue entries at 1, 8, 32 and 64 clients. The expanded queue eliminated rejections in the measured 64-client workload at a higher p99.

The primary analysis covers all 117 recorded samples. The Windows host had an Intel Core i5-12450H with 8 cores, 12 logical processors and 15.7 GiB RAM. Docker Desktop reported approximately 7.6 GiB for Linux workloads. The standalone servers used the Windows filesystem and JDK 25 running Java 21 bytecode. Compose and kind used the Java 21 runtime image. Kubernetes included a local port-forward.

The primary runs used 256 binary keys and 256-byte values, fixed random seed 20261223, 600 ms nominal warm-up and 1,200 ms nominal observation. Samples used closed-loop GET/SET mixes with 95%, 80% or 20% reads. Rates are successful operations per actual second. Latency columns are medians of per-sample success percentiles. The raw rows do not contain the combining histograms needed for a pooled p99.

| Deployment | Durability on OK | Samples | Max clients | Peak ops/s | Median ops/s | p50 ms | p95 ms | p99 ms | Errors | Timeouts |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Cache | Volatile writes | 36 | 64 | 33,282.4 | 7,230.2 | 0.778 | 3.391 | 5.407 | 0.013% | 0.000% |
| Standalone WAL | One WAL append and commit forced | 36 | 64 | 4,094.4 | 884.2 | 7.012 | 43.254 | 59.245 | 78.858% | 0.000% |
| Compose majority | Leader and follower append plus leader commit forced | 27 | 32 | 558.1 | 107.1 | 29.884 | 199.229 | 205.521 | 0.000% | 0.000% |
| Kubernetes majority | Leader and follower append plus leader commit forced | 18 | 8 | 566.0 | 116.7 | 5.767 | 70.779 | 161.481 | 0.000% | 0.000% |

## Matched workload at eight clients, 80% GET and 20% SET

| Deployment | Samples | Median ops/s | p50 ms | p95 ms | p99 ms | Errors |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Cache | 3 | 6,214.1 | 0.598 | 4.588 | 7.930 | 0.000% |
| Standalone WAL | 3 | 1,030.3 | 0.231 | 36.176 | 37.749 | 0.000% |
| Compose majority | 3 | 143.2 | 3.736 | 199.229 | 205.521 | 0.000% |
| Kubernetes majority | 3 | 130.2 | 6.488 | 211.812 | 255.853 | 0.000% |

Client count and operation mix are controlled in this table. The filesystem, container resource limits and Kubernetes port-forward differ between modes.

## Saturation and timed follow-up

The original standalone WAL run recorded 233,931 errors across its 64-client samples and zero through 32 clients. The first majority attempt retained 10 completed samples. Its first 64-client sample recorded 3,015 errors and the next dataset setup stopped on UNKNOWN. The primary majority dataset contains the completed 1–32 client rerun.

| Deployment | Clients | Runs | Median ops/s | Errors | Worker rejects | Lock timeouts | Mean lock wait ms | Mean WAL sync ms | Mean peer RPC ms | Peak observed heap MiB |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Standalone WAL | 32 | 2 | 635.9 | 0 | 0 | 0 | 45.024 | 2.541 | — | 12.6 |
| Standalone WAL | 64 | 2 | 553.7 | 428 | 428 | 0 | 42.374 | 2.676 | — | 15.6 |
| Compose majority | 32 | 2 | 102.9 | 0 | 0 | 0 | 148.906 | 8.130 | 5.885 | 9.5 |
| Compose majority | 64 | 2 | 82.9 | 984 | 990 | 0 | 285.716 | 7.909 | 7.718 | 10.9 |

Timed-window client errors and server deltas have different boundaries. Server deltas include warm-up and initial dataset load when present. The 12-worker pool and 32-entry queue govern admission. Durable writes serialize on the mutation lock, including forced records and follower exchanges when replication is enabled.

The mean peer RPC time includes encoding, transport, scheduling and follower work and excludes socket setup. Heap is sampled at each run's end. CPU deltas cover the interval between scrapes, including warm-up. These measurements identify application admission, lock and storage costs. They cannot isolate network transit or establish host-wide CPU saturation.

The diagnostic standalone WAL run recorded 428 timed errors and 428 worker rejects at 64 clients, with zero mutation lock timeouts. The two 64-client majority trials were highly variable. One sample recorded 984 timed errors, while the other completed only 21 successful operations with zero errors. The replica and lock timings show why low throughput and overload rejection should be reported separately.

## Recovery and hashing

- The original live Compose scrape recorded 0.532429909 seconds for WAL recovery and most recent catch-up durations of 0.006849765 and 0.013572179 seconds. These are node observations. [Original scrape](../../docs/evidence/monitoring-queries.txt)
- Adding a fourth ring owner moved 4,833 of 20,000 keys, or **24.165%**. Starting distribution was 6,485 / 6,631 / 6,884. [Hash test output](../../docs/evidence/java21-tests.txt)

## Raw data and reproduction

- [cache.csv](../raw/cache.csv)
- [durable.csv](../raw/durable.csv)
- [majority.csv](../raw/majority.csv)
- [kubernetes.csv](../raw/kubernetes.csv)
- [majority-first-attempt.csv](../raw/majority-first-attempt.csv)
- [diagnostic-durable.csv](../raw/diagnostic-durable.csv)
- [diagnostic-majority.csv](../raw/diagnostic-majority.csv)

See [the original local run](LOCAL.md) for initial commands and topology. Repeat the diagnostic combinations against quiet, isolated endpoints.

```powershell
./scripts/benchmark.ps1 -Mode durable -Port 17511 -MetricsPort 17513 -Clients 32,64 -ReadPercent 80 -Repetitions 2 -WarmMs 800 -SampleMs 2500 -Output benchmarks/raw/diagnostic-durable-new.csv
./scripts/benchmark.ps1 -Mode majority -Clients 32,64 -ReadPercent 80 -Repetitions 2 -WarmMs 800 -SampleMs 2500 -Output benchmarks/raw/diagnostic-majority-new.csv
```
