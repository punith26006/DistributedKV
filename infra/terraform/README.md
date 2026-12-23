# Cloud provider selection

Provider-specific Terraform is deferred until the owner chooses a provider. The local Docker and Kubernetes deployments are independent of this decision. Cloud resources and billing configuration were outside the local implementation.

| Required input | Design |
| --- | --- |
| Provider and region | Choose a provider and region with a documented budget and explicit owner approval. Check regional quotas and storage pricing before proposing a deployment. |
| VM | Expose VM image, architecture, instance type and region as variables. Use a pinned provider release and an approved Linux image. |
| Network | Private address space and private database ports. If administrative access requires SSH, restrict it to one approved CIDR with an SSH public key. |
| Storage | Attach a configurable persistent block volume. Mount a separate WAL path for each replica even on a single VM. Apply backup protections to the volume. |
| Outputs | Return resource IDs, private VM address and volume IDs. Keep credentials out of output and state. |
| Cost | Budget compute hours, volume capacity, snapshots, public IPv4, data transfer and taxes. Estimate charges before approval. A single VM provides one failure domain. |
| Validation | Run formatting, initialization with the backend disabled and configuration validation after the provider is selected. |
| Rollback and cleanup | Stop database writes and verify a quiesced backup. Record volume IDs and confirm retention before any separately authorized cleanup. |
