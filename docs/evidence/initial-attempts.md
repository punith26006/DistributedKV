# Development attempts and recoveries

| Attempt | Observed result | Remedy |
| --- | --- | --- |
| First sandboxed Maven call | Maven could not acquire a cache lock in the user repository | Ran the locally authorized Maven build with cache access |
| First sandboxed remote and Docker checks | Network proxy and Docker API pipe denied access | Used approved read-only remote and Docker checks |
| Initial kind 1.35 cluster | kubeadm timed out waiting for kubelet. Docker Desktop reported cgroup v1 | Used a scoped kind KubeletConfiguration patch and recreated the isolated cluster successfully |
| Kubernetes status listing | Unquoted comma-separated resource types were parsed by PowerShell as separate arguments | Quoted the resource type list |
| First pod fault script | PowerShell dropped the end-of-options marker before Bash flags | Passed the literal marker and reran the fault suite |
| First majority benchmark | At the 64-client stage the queue rejected thousands of requests, and a later setup write returned UNKNOWN | Retained the raw partial run, bounded same-UUID setup retries and used 1, 8 and 32 clients for the repeat |

[Raw benchmark failure](benchmark-first-attempt.txt) · [Kind bootstrap](kind-bootstrap.txt)
