# Feature acceptance matrix

The [row-level CSV](acceptance.csv) contains source and implementation locations, test commands and locations, actual results, evidence, source commits and residual limitations. M01–M40 trace the master requirements and their enumerated subitems. 41.A–41.J trace the supplemental contract. Overlapping criteria are intentionally retained.

| Status | All tracked rows | Supplemental detailed rows |
| --- | ---: | ---: |
| VERIFIED | 619 | 226 |
| IMPLEMENTED_NOT_VERIFIED | 18 | 5 |
| PARTIAL | 581 | 7 |
| DEFERRED | 113 | 18 |
| **Total** | **1331** | **256** |

A VERIFIED row is supported within the listed test scope. PARTIAL rows identify narrower evidence or a prerequisite. IMPLEMENTED_NOT_VERIFIED rows have code or configuration with a remaining execution check. DEFERRED rows identify explicitly excluded or gated work.

See [final evidence](FINAL.md) for the build, runtime, benchmark and failure-domain summaries.
