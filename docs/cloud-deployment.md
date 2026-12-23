# Cloud deployment status

```mermaid
flowchart LR
    Operator[Approved SSH source] --> VM[Proposed private Linux VM]
    VM --> Runtime[Container runtime]
    Runtime --> DB[Fixed-leader topology for a single-host demonstration]
    DB --> Disk[Persistent block storage with distinct replica WAL paths]
    Disk --> Backup[Quiesced backups]
```

Cloud configuration is at the design stage. The owner must select a provider and region before provider-specific Terraform can be written and validated. The [Terraform design](../infra/terraform/README.md) records network controls, variables, storage, cost inputs, rollback and cleanup. There is no actual cost estimate for an unselected provider, and there is no provisioned cloud environment.
