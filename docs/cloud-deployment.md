# Cloud deployment feasibility

```mermaid
flowchart LR
    Operator[Approved SSH source] --> VM[Proposed private Linux VM]
    VM --> Runtime[Container runtime]
    Runtime --> DB[Fixed-leader topology for a single-host demonstration]
    DB --> Disk[Persistent block storage with distinct replica WAL paths]
    Disk --> Backup[Quiesced backups]
```

## A single-VM evaluation

Use Linux and a container runtime. Plan around **4 vCPUs, 8 GiB RAM and 25–40 GiB of total persistent storage** for a single-host Kubernetes, database and monitoring evaluation. This is a sizing estimate. The verified workload ran in a Docker Desktop Linux VM with approximately 7.6 GiB RAM and 12 visible CPU threads.

| Component | Resource planning input |
| --- | --- |
| Three database pods | 100m CPU and 128 MiB requested each, with 1 CPU and 384 MiB limits each. The JVM heap max is 192 MiB. |
| Persistent data | Three independent 1 GiB WAL claims. The database defaults to 128 MiB or 200,000 WAL entries per member. Keep separate capacity for the OS, images, monitoring data and backups. |
| Kubernetes | Three database identities, one fixed writer, policy-capable CNI and a CSI driver that honors durable persistence. Running all pods on one VM provides a single physical failure domain. |
| Network | Private peer TCP 7412 and Prometheus scrape HTTP 7413. Limit client TCP 7411 to approved private clients. Use authenticated management access or an SSH tunnel. Treat outbound connectivity and external IPv4 as separate cost items. |

## Zero-cost candidates

| Provider | Practical fit |
| --- | --- |
| Oracle Cloud Infrastructure Always Free | The documented Ampere A1 allowance is 1,500 OCPU-hours and 9,000 GB-hours monthly, described as 2 OCPUs and 12 GB for Always Free tenancies. It also lists 200 GB of qualifying block storage. A small Arm64 demo may fit with reduced CPU expectations, subject to home-region availability, supported images and idle reclamation. Arm64 runtime execution was outside local verification. [Oracle Always Free terms](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm) |
| Azure for Students | Eligible full-time students receive a $100 credit for 12 months. New Azure customers can use introductory monthly allowances on specific burstable VMs. The listed B2pts v2 and B2ats v2 sizes have 2 vCPUs and 1 GiB each, below the full topology's memory plan. A larger credit-funded VM is time-limited. Estimate its cost after selecting a region and confirming disk and networking allowances. [Student offer](https://azure.microsoft.com/en-us/free/students) · [Arm sizes](https://learn.microsoft.com/en-us/azure/virtual-machines/sizes/general-purpose/bpsv2-series) · [AMD sizes](https://learn.microsoft.com/en-us/azure/virtual-machines/sizes/general-purpose/basv2-series) |
| Google Cloud Compute Engine Free Tier | Eligible usage includes one e2-micro instance in specified US regions and 30 GB-months of standard persistent disk. Its shared compute budget makes it a candidate for a tiny standalone demo, with the full Kubernetes and monitoring setup beyond this plan. A billing account is required and overages can be charged. [Free Tier limits](https://docs.cloud.google.com/free/docs/free-cloud-features), [E2 shared-core behavior](https://docs.cloud.google.com/docs/compute-area/vcpus) |

Check actual regional quota, boot disk plus data volume eligibility, outbound transfer, snapshots, public IP charges, load balancers, managed Kubernetes fees and log retention before approval. Even an unused reserved public IP can incur charges. Treat trials and credits as time-limited. [Google Cloud external IP pricing guidance](https://docs.cloud.google.com/compute/docs/ip-addresses/configure-static-external-ip-address)

## Candidate cloud configuration

OCI is the best fit for an approval-dependent full-topology trial. Size one Arm64 VM at **2 OCPUs and 10 GiB RAM**, with a 50 GB OS disk and 50 GB persistent data disk from eligible storage in the home region. A 31-day month uses 1,488 OCPU-hours and 7,440 GB-hours, leaving “Always Free” headroom under the published 1,500/9,000 limits if the tenancy has no competing usage. Oracle's general Arm product documentation advertises a different allowance. Base the estimate on the smaller figure and verify the actual tenancy offer and home-region capacity before committing to a deployment. [Always Free terms](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm) · [Oracle Arm compute overview](https://docs.oracle.com/en-us/iaas/Content/Compute/References/arm.htm)

Use a pinned Arm64 Linux image and K3s with verified NetworkPolicy enforcement. Its documented server minimum is two cores and 2 GB before adding database and monitoring workloads. Put the Kubernetes data and three explicitly provisioned WAL paths on persistent storage. Pin compatible Arm64 images for the database, Calico or the chosen policy-capable CNI, and monitoring. Require an isolated acceptance run before trusting the cloud topology. [K3s requirements](https://docs.k3s.io/installation/requirements)

Use private IPs and ClusterIP services for database traffic. Permit administration only from approved endpoints through an existing private path or restricted SSH. Do not publish the database, peer, Prometheus or Grafana ports. Run one Prometheus and Grafana instance with capped retention and local access. Keep a verified quiesced backup off VM after checking transfer and storage cost.

The monthly target is **₹0 conditional on verified tenancy eligibility**, home-region capacity, qualifying disks and usage inside free limits. The estimate includes no managed cluster, NAT gateway, load balancer, reserved public IP or paid backup service. Azure and Google Cloud can support smaller credit/allowance-scoped standalone demonstrations, subject to account eligibility; their listed free VM offers do not establish a zero-cost path for this full Kubernetes plan.

## Backup, rollback and cleanup

1. Before any rollout, freeze client writes, wait for equal applied indexes on the intended replica set, and make quiesced copies of the distinct WALs. Keep checksums and a separate verified restore location. [Backup and restore procedure](backup-recovery.md)
2. Pin the image digest and preserve the previous Helm revision and volume identities. Roll back the application separately from any data restoration and verify keys and committed state before accepting writes. [Kubernetes recovery runbook](kubernetes.md)
3. If cleanup is separately authorized, inventory instances, boot and data disks, snapshots, IP reservations, monitoring retention and any load balancers. Retain the approved backups and verify that billable resources have been released.

Provider choice, region, quotas and approval are prerequisites for provider-specific Terraform. The current repository contains the [provider-neutral Terraform requirements](../infra/terraform/README.md). This assessment created no cloud resources and incurred ₹0 in spending.
