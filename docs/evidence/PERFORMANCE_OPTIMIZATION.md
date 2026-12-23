# Bounded worker queue experiment

The TCP selector dispatches one request per connection to a bounded worker pool. With 12 workers and a 32-slot queue, up to 44 requests can be in that pool. At 64 closed-loop clients, both baseline trials reached 12 active workers and all 32 queue slots. Rejected requests returned `UNAVAILABLE` before database execution. In both candidate trials the queue held up to 52 requests, and every timed request succeeded.

The default client queue is now 64. `KV_CLIENT_QUEUE` accepts 1–256 entries and `KV_CLIENT_WORKERS` accepts 1–32 workers. The experiment kept the workers at 12, the connection cap at 128 and the existing socket and mutation-lock deadlines. Durable writes still serialize and force both the WAL entry and its commit marker. Enlarging the queue trades faster overload rejection for time in queue at this client count.

## Controlled standalone WAL runs

Windows host, Temurin 25 with Java 21 bytecode, local WAL and loopback TCP. Both queue sizes used the same instrumented JAR, fresh WAL per trial, 80% reads, 256 keys, 256-byte values, seed 20261223, 900 ms nominal warm-up and 2,600 ms nominal sample. Each trial ran clients in the same order. Queue order across trials was 32, 64, 64, 32.

| Clients | Queue | Median OK/s | p50 ms | p95 ms | p99 ms | Timed errors | Timeouts | Worker rejects | CPU, one core % | Peak JVM heap MiB |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 32 | 820.1 | 0.344 | 5.407 | 7.012 | 0 | 0 | 0 | 45.4 | 17.1 |
| 1 | 64 | 757.6 | 0.332 | 5.636 | 7.176 | 0 | 0 | 0 | 44.8 | 17.1 |
| 8 | 32 | 943.2 | 0.292 | 40.108 | 46.137 | 0 | 0 | 0 | 60.9 | 15.7 |
| 8 | 64 | 930.3 | 0.332 | 41.943 | 46.924 | 0 | 0 | 0 | 60.8 | 15.7 |
| 32 | 32 | 933.2 | 23.200 | 90.178 | 102.236 | 0 | 0 | 0 | 52.8 | 17.0 |
| 32 | 64 | 949.8 | 22.807 | 90.178 | 103.809 | 0 | 0 | 0 | 44.0 | 17.1 |
| 64 | 32 | 1,006.3 | 38.011 | 101.712 | 117.965 | 55,832 | 0 | 66,328 | 112.2 | 21.0 |
| 64 | 64 | 964.6 | 54.788 | 122.159 | 145.752 | 0 | 0 | 0 | 33.3 | 18.9 |

Throughput and percentiles are medians across two trials. Percentiles cover successful operations. The 32-slot queue's 64-client error rate was 91.19% across both timing windows. All other measured error rates and all timeout rates in the table were 0%. Rejections, CPU, heap and queue observations include warm-up and setup between scrapes. CPU is JVM process CPU divided by scrape-window wall time, expressed against one core. Heap and concurrent queue position are sampled approximately every 125 ms and represent observed peaks.

| 64-client server measurement | Queue 32 | Queue 64 |
| --- | ---: | ---: |
| Peak active workers / peak queue depth | 12 / 32 | 12 / 52 |
| Worker occupied time as share of 12-worker capacity | 82.4% | 82.8% |
| Mean queue time to worker start | 28.912 ms | 48.624 ms |
| Mean worker processing time | 11.631 ms | 11.597 ms |
| Mean mutation-lock wait | 53.514 ms | 51.679 ms |
| Mean WAL force | 2.340 ms | 2.225 ms |
| Mutation-lock timeouts | 0 | 0 |
| GC collections / reported collection time | 14 / 16 ms | 1 / 2 ms |
| Partial response socket writes | 0 | 0 |

The queue limit caused the observed rejections. Occupied workers include threads waiting for the mutation lock, so their occupancy exceeds process CPU utilization. Similar worker processing and force times across the two settings indicate that the change addressed admission capacity. The large reduction in process CPU coincided with eliminating the rapid failed-request loop. The data cover a short loopback workload and do not isolate filesystem latency from scheduling or quantify host-wide or replicated workload saturation. Requests beyond the bounded queue still receive `UNAVAILABLE` or can time out before execution. Group commit, buffer pooling and more workers were left out of this change to isolate the queue effect and preserve the existing durability path.

A separate 128-client smoke on the 64-slot queue achieved 1,898.8 successful operations per second, with 5,151 successes, 21 rejections, zero timeouts and 111.149 ms p99. This single run took place later and is evidence of remaining overload at higher concurrency, outside the matched comparison. [128-client sample](../../benchmarks/raw/queue-128-smoke.csv)

## Reproduction

```powershell
./mvnw.cmd -B -DskipTests package
./scripts/benchmark.ps1 -Mode durable -Output .local/queue-32-first.csv -Queue 32 -ReadPercent 80 -Repetitions 1 -WarmMs 900 -SampleMs 2600
./scripts/benchmark.ps1 -Mode durable -Output .local/queue-64-first.csv -Queue 64 -ReadPercent 80 -Repetitions 1 -WarmMs 900 -SampleMs 2600
./scripts/benchmark.ps1 -Mode durable -Output .local/queue-64-second.csv -Queue 64 -ReadPercent 80 -Repetitions 1 -WarmMs 900 -SampleMs 2600
./scripts/benchmark.ps1 -Mode durable -Output .local/queue-32-second.csv -Queue 32 -ReadPercent 80 -Repetitions 1 -WarmMs 900 -SampleMs 2600
```

[32-slot first](../../benchmarks/raw/queue-ab-a.csv) · [64-slot first](../../benchmarks/raw/queue-ab-b.csv) · [64-slot second](../../benchmarks/raw/queue-ab-c.csv) · [32-slot second](../../benchmarks/raw/queue-ab-d.csv) · [Historical 117-sample analysis](../../benchmarks/reports/FINAL_BENCHMARK_REPORT.md)
