# Optional gRPC gateway

The Java gateway binds to IPv4 loopback and translates Protobuf unary requests to the existing binary TCP protocol. It has no WAL, local keyspace or replication role. Stable request UUIDs reach the same TCP backend, so a retry over either transport uses that group's existing deduplication rules. The optional module leaves the core server's runtime dependencies and listener configuration intact.

## Build and run

```powershell
.\mvnw.cmd -B clean install
.\mvnw.cmd -B -f adapters/grpc/pom.xml clean verify
java -jar target/distributed-kv-0.1.0.jar server
java -jar adapters/grpc/target/distributed-kv-grpc-0.1.0.jar 7520 127.0.0.1 7411
```

Start the two Java commands in separate terminals. The configured TCP endpoint is the standalone server or the intended shard's fixed leader. The public contract is in [kv.proto](../adapters/grpc/src/main/proto/kv.proto). Example using an installed grpcurl client.

```powershell
grpcurl -plaintext -proto adapters/grpc/src/main/proto/kv.proto -d '{}' 127.0.0.1:7520 distributedkv.v1.KeyValue/Ping
```

GET and SET/DELETE use binary keys and values. SET and DELETE require a caller-supplied nonzero UUID. A TCP storage response is returned in `Reply.outcome`, including `UNKNOWN` and `CONFLICT`. Invalid gateway input returns gRPC `INVALID_ARGUMENT`, saturation returns `RESOURCE_EXHAUSTED`, and TCP transport failures return `UNAVAILABLE` or `DEADLINE_EXCEEDED`. Keep the same UUID and payload for ambiguous mutation retries. A gRPC deadline can expire after the backend received the write.

The listener caps inbound messages and concurrent streams per connection. Eight workers and a 32-entry submission queue bound backend work. The adapter uses one TCP connection per request and caps each backend connect or exchange interval. It is a loopback operator/client adapter. Kubernetes, Compose and the core benchmark continue to use the established TCP listener.

## Optional loopback TLS

Append the PEM certificate-chain and private-key paths to the existing gateway command to require TLS for the gRPC listener.

```powershell
java -jar adapters/grpc/target/distributed-kv-grpc-0.1.0.jar 7443 127.0.0.1 7411 .local/tls/server.pem .local/tls/server-key.pem
```

Configure clients to trust the issuer and verify the server name or IP address against the certificate. The gateway fails startup when only one TLS file is supplied. Keep key material outside version control and restrict access to its directory. The gRPC listener remains loopback-only. Set `KV_CLIENT_TLS=required` and `KV_CLIENT_TLS_CA_FILE` in the gateway process to reach a TLS-required TCP backend. [Native transport settings](transport-security.md) · [gRPC authentication](https://grpc.io/docs/guides/auth/)
