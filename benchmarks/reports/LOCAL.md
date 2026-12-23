# Local benchmark report

Measured on December 23, 2026 IST. The host was a Windows 11 machine with an Intel Core i5-12450H (8 cores, 12 logical processors) and 15.7 GiB RAM. The Docker Desktop Linux VM reported 12 CPUs and approximately 7.6 GiB of memory. The Windows client and standalone servers used Temurin 25.0.2 with Java 21 target bytecode. Compose and kind used the Java 21 runtime image.

Each primary mix issues a fixed-seed closed-loop GET/SET workload over persistent TCP connections. There are 256 binary keys and 256-byte values. Read mixes are 95%, 80% and 20%. Nominal warm-up is 600 ms plus a short worker start interval, and nominal observation is 1,200 ms. Throughput uses actual elapsed sample time including the last in-flight response. Percentiles use the upper bound of the client histogram for successful operations. Each row below reports the median of independent runs, rather than a pooled quantile.

Standalone values use the local Windows disk for WAL mode and no WAL for cache mode. Majority and Kubernetes force WAL entries on two containers or pods, and then force the leader's commit. Kind adds Kubernetes port-forward transport to the measurement path. The client and all replicas share one physical host. The trials are short, include OS and runtime noise, and took place alongside local integration verification. Cross-mode figures do not isolate fsync overhead.

| Mode | Clients | GET % | Runs | Median successful ops/s | Median p50 ms | Median p95 ms | Median p99 ms | Error count | Timeout count |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| cache | 1 | 95 | 3 | 4,057.5 | 0.205 | 0.389 | 0.852 | 0 | 0 |
| cache | 1 | 80 | 3 | 3,196.8 | 0.223 | 0.520 | 3.080 | 0 | 0 |
| cache | 1 | 20 | 3 | 3,242.5 | 0.217 | 0.442 | 2.654 | 0 | 0 |
| cache | 8 | 95 | 3 | 7,158.1 | 0.549 | 4.162 | 7.406 | 0 | 0 |
| cache | 8 | 80 | 3 | 6,214.1 | 0.598 | 4.588 | 7.930 | 0 | 0 |
| cache | 8 | 20 | 3 | 7,302.2 | 0.541 | 3.834 | 5.767 | 0 | 0 |
| cache | 32 | 95 | 3 | 6,681.0 | 4.260 | 9.175 | 11.928 | 0 | 0 |
| cache | 32 | 80 | 3 | 14,335.7 | 1.950 | 4.030 | 5.505 | 0 | 0 |
| cache | 32 | 20 | 3 | 18,249.9 | 1.556 | 3.408 | 6.685 | 0 | 0 |
| cache | 64 | 95 | 3 | 22,253.0 | 2.753 | 4.653 | 6.488 | 6 | 0 |
| cache | 64 | 80 | 3 | 25,897.6 | 2.130 | 4.325 | 5.571 | 35 | 0 |
| cache | 64 | 20 | 3 | 22,888.5 | 2.589 | 4.391 | 5.308 | 33 | 0 |
| durable | 1 | 95 | 3 | 2,249.3 | 0.158 | 4.063 | 6.685 | 0 | 0 |
| durable | 1 | 80 | 3 | 849.9 | 0.229 | 5.374 | 5.833 | 0 | 0 |
| durable | 1 | 20 | 3 | 242.0 | 4.981 | 5.636 | 6.619 | 0 | 0 |
| durable | 8 | 95 | 3 | 4,003.7 | 0.156 | 29.098 | 35.652 | 0 | 0 |
| durable | 8 | 80 | 3 | 1,030.3 | 0.231 | 36.176 | 37.749 | 0 | 0 |
| durable | 8 | 20 | 3 | 263.7 | 35.127 | 41.943 | 44.564 | 0 | 0 |
| durable | 32 | 95 | 3 | 3,239.4 | 4.719 | 54.526 | 76.546 | 0 | 0 |
| durable | 32 | 80 | 3 | 855.6 | 25.166 | 88.080 | 96.469 | 0 | 0 |
| durable | 32 | 20 | 3 | 184.9 | 163.578 | 190.841 | 195.035 | 0 | 0 |
| durable | 64 | 95 | 3 | 3,722.0 | 8.782 | 36.176 | 76.546 | 61,468 | 0 |
| durable | 64 | 80 | 3 | 893.2 | 37.224 | 104.858 | 119.538 | 82,724 | 0 |
| durable | 64 | 20 | 3 | 197.6 | 201.327 | 222.298 | 226.492 | 89,739 | 0 |
| majority | 1 | 95 | 3 | 187.6 | 2.884 | 13.238 | 37.749 | 0 | 0 |
| majority | 1 | 80 | 3 | 102.2 | 3.473 | 37.749 | 42.992 | 0 | 0 |
| majority | 1 | 20 | 3 | 32.7 | 29.884 | 48.759 | 50.856 | 0 | 0 |
| majority | 8 | 95 | 3 | 509.3 | 6.750 | 46.137 | 171.966 | 0 | 0 |
| majority | 8 | 80 | 3 | 143.2 | 3.736 | 199.229 | 205.521 | 0 | 0 |
| majority | 8 | 20 | 3 | 37.2 | 216.007 | 276.824 | 297.796 | 0 | 0 |
| majority | 32 | 95 | 3 | 398.5 | 34.079 | 339.739 | 436.208 | 0 | 0 |
| majority | 32 | 80 | 3 | 107.1 | 148.898 | 524.288 | 578.814 | 0 | 0 |
| majority | 32 | 20 | 3 | 25.5 | 830.472 | 1023.410 | 1040.187 | 0 | 0 |
| kubernetes | 1 | 95 | 3 | 127.5 | 5.112 | 21.496 | 46.662 | 0 | 0 |
| kubernetes | 1 | 80 | 3 | 94.7 | 5.636 | 37.749 | 44.564 | 0 | 0 |
| kubernetes | 1 | 20 | 3 | 32.0 | 31.195 | 46.137 | 46.137 | 0 | 0 |
| kubernetes | 8 | 95 | 3 | 563.1 | 5.374 | 71.303 | 178.258 | 0 | 0 |
| kubernetes | 8 | 80 | 3 | 130.2 | 6.488 | 211.812 | 255.853 | 0 | 0 |
| kubernetes | 8 | 20 | 3 | 44.4 | 197.132 | 241.172 | 243.270 | 0 | 0 |

## Raw run files

- [cache.csv](../raw/cache.csv) contains 36 completed samples, 584,176 attempts, 0.013% errors and 0.000% timeouts.
- [durable.csv](../raw/durable.csv) contains 36 completed samples, 296,649 attempts, 78.858% errors and 0.000% timeouts.
- [kubernetes.csv](../raw/kubernetes.csv) contains 18 completed samples, 3,955 attempts, 0.000% errors and 0.000% timeouts.
- [majority-first-attempt.csv](../raw/majority-first-attempt.csv) contains 10 completed samples, 5,319 attempts, 56.684% errors and 0.000% timeouts.
- [majority.csv](../raw/majority.csv) contains 27 completed samples, 6,377 attempts, 0.000% errors and 0.000% timeouts.

The first majority run saturated the worker queue at 64 clients and a later dataset write returned UNKNOWN. Its completed rows and the failure are preserved. Setup now retries uncertain population requests with the same UUID and later samples reuse the populated keys. Measured samples still count rejected responses and timeouts as observed. At 64 clients, durable Windows samples also showed substantial backpressure; the full majority rerun used 1, 8 and 32 clients. [First-attempt evidence](../../docs/evidence/benchmark-first-attempt.txt)

All recorded standalone WAL errors occurred in the 64-client trials. The aggregate error percentage is dominated by rapidly rejected operations under saturation. Use the per-concurrency rows to compare the successful operating range.

CPU columns report cumulative server process CPU seconds consumed between scrapes around each client run, including setup and warm-up. Heap bytes and WAL bytes are end-of-run observations. Recovery and catch-up timing are emitted by the live cluster. [Monitoring queries](../../docs/evidence/monitoring-queries.txt)

## Reproduce

```powershell
./scripts/benchmark.ps1 -Mode cache -Port 17511 -MetricsPort 17513 -Output benchmarks/raw/cache-new.csv
./scripts/benchmark.ps1 -Mode durable -Port 17511 -MetricsPort 17513 -Output benchmarks/raw/durable-new.csv
./scripts/fault-test.ps1 -Project distributed-kv-evidence -Monitoring -Keep
./scripts/benchmark.ps1 -Mode majority -Clients 1,8,32 -Output benchmarks/raw/majority-new.csv
```

For kind, port-forward the leader pod's client and HTTP ports to 17711 and 17713 and run `./scripts/benchmark.ps1 -Mode kubernetes -Port 17711 -MetricsPort 17713 -Clients 1,8 -Output benchmarks/raw/kubernetes-new.csv`.
