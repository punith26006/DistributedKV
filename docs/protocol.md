# Binary TCP protocol v1

All integers use big-endian byte order. The signed 32-bit frame prefix counts the body and is capped at 263,168 bytes. A connection processes requests in frame order.

| Request field | Bytes | Value |
| --- | ---: | --- |
| Frame length | 4 | Bytes following this field |
| Version | 1 | 1 |
| Operation | 1 | `PING=1`, `GET=2`, `SET=3`, `DELETE=4` |
| Request UUID | 16 | Most-significant and least-significant 64-bit words |
| Argument | 8 | SET TTL in milliseconds. Zero for other client commands |
| Key size | 4 | 0 for PING, otherwise 1–512 bytes |
| Value size | 4 | 0–262,144 for SET, otherwise zero |
| Key and value | Variable | Binary bytes |

Mutations require a nonzero UUID. TTL supports 0 or a duration up to 365 days. The leader translates the TTL to an absolute expiry when it first accepts a SET. Empty values are valid.

| Response field | Bytes | Value |
| --- | ---: | --- |
| Frame length | 4 | Bytes following this field |
| Version | 1 | 1 |
| Status | 1 | Code below |
| Index | 8 | Committed mutation index on successful durable writes, otherwise 0 for public commands |
| Value size | 4 | Number of returned bytes |
| Value | Variable | Stored bytes on successful GET |

| Code | Name | Meaning |
| ---: | --- | --- |
| 0 | OK | Command succeeded |
| 1 | MISSING | Key is absent or expired |
| 2 | BAD_REQUEST | Invalid version, request fields or in-range frame |
| 3 | NOT_LEADER | This follower serves PING only on its public listener |
| 4 | CAPACITY | Resource bound rejected the operation |
| 5 | UNAVAILABLE | Busy or blocked by an earlier pending entry |
| 6 | UNKNOWN | This mutation may complete later |
| 7 | CONFLICT | UUID is bound to a different mutation |
| 8 | UNAUTHORIZED | Peer commands require the follower peer listener and credential |
| 9 | STORAGE_ERROR | Node requires recovery |

An out-of-range length closes the connection before payload allocation. The server permits one in-flight command per connection. A frame and its response share a 15-second deadline beginning at accept or the previous response. The Java client closes a failed connection. After a timeout or UNKNOWN, retry the original UUID, key, operation, value and relative TTL.

## Peer listener

`STATUS=16`, `APPEND=17` and `COMMIT=18` use UUID zero. The key field carries the leader principal and bearer credential. STATUS uses argument zero and an empty value. Its response index gives the committed prefix and its value contains the last index as an eight-byte integer followed by the follower ID. APPEND uses the target index and an encoded mutation. COMMIT uses the target index with an empty payload. An OK append acknowledges a forced WAL entry.

## Transport settings

The v1 frame and response codes stay the same with the configurable client worker queue. An overload response before execution is `UNAVAILABLE`; a lost response still requires a mutation retry using the original UUID and payload. Raw TCP is for trusted private links. The optional gRPC gateway can require TLS on its loopback listener and forwards requests using the existing TCP framing. [Gateway TLS](grpc.md)
