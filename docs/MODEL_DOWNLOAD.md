# Model download (local-model slice 5)

The fifth slice of the on-device model runtime. A pinned catalog model now has a
route from its download URL to an installed record, and every step of that route is
the one built in the previous slices. It is inert: nothing constructs the download,
the metadata store's flag (`LocalModelFeature.METADATA_STORE_ENABLED`) is still
false, and behaviour on the device is unchanged.

## What it adds

| class | role |
|---|---|
| `ModelDownload` | Takes a `CatalogEntry`, builds the record from it, opens the transport and runs the bytes through `ModelIntake`. |
| `HttpModelTransport` | The real transport: one HTTP GET, bounded timeouts, no retries, no resume, 200 only, and no scheme downgrade across redirects. |

## Why the URL and the record come from the catalog entry

`ModelDownload.download(entry, nowMillis)` takes the pinned catalog entry and nothing
else. The URL is `entry.downloadUrl` and the record is built from the same entry, so
the bytes being fetched and the rules they must satisfy cannot disagree: a caller
cannot point the download at a different URL than the one the hash and size were
pinned for. `requireHttps` refuses anything that is not an `https://` URL, even
though `CatalogEntry` already enforces that.

## The route

1. The transport opens the URL and returns the body as a stream.
2. `ModelIntake` stages it into `model.gguf.part`, capped at the entry's byte count.
3. The part file is published under the final name with one atomic rename.
4. `ModelInstaller` verifies size, GGUF header and sha256.
5. Only then is the record published, carrying the verified hash.

So nothing reaches `ModelInstaller` without passing `ArtifactVerifier`, and nothing
appears under the final file name before the bytes are complete. A failure at any
step leaves no record, and leaves no file unless the bytes were verified and only the
store failed, which is the case `ModelIntake` already documents.

## Transport rules

| rule | why |
|---|---|
| `https://` only | enforced in `ModelDownload`, so a catalog edit or a caller cannot fetch over plain http |
| 200 only | a 3xx that survives the redirect handling, a 404 or a 5xx is reported with its status |
| final URL keeps the requested scheme | a redirect cannot downgrade an https download to plain http; a host change is allowed because pinned model URLs commonly redirect to a CDN |
| connect 15 s, read 30 s | a stalled transfer cannot hang a background job forever |
| no retries, no resume | a failed transfer is reported; the part file is removed and the next attempt starts clean |
| no cache | the body is not read from or written to the HTTP cache |
| `User-Agent: Vision` | identifies the client to the host |

The download does not report progress and does not estimate free space; both belong
to the screen that starts it, where the numbers are on hand.

## Tests

20 new JVM tests, no network involved:

- `ModelDownloadTest` (11): a download verified and recorded, the transport asked for exactly the catalog URL, a transport failure leaving nothing, a transport returning no stream, bytes that do not match the pin removed and not recorded, non-GGUF bytes removed, an oversized stream refused, a disabled store never opening the transport, a record carrying every field of the entry, the https rule, and null arguments.
- `HttpModelTransportTest` (9): a 200 body delivered byte for byte, the connection configured with bounded timeouts, redirects followed and caching off, a 404 reported with its status and the connection closed, a scheme-changing redirect refused, a host-changing redirect allowed, a body that cannot be read reported and the connection closed, a null URL refused, and the scheme rule itself.

## What this slice does not add

No download manager, no background scheduling, no resume, no progress reporting, no
free-space estimate, no UI, no native code, no new permission (the manifest already
declares `INTERNET`), no provider wiring and no change to any existing command.
(Slice 6 adds the manager a caller would use to list, download and delete; see
`docs/MODEL_MANAGER.md`.)
Nothing constructs `ModelDownload` or `HttpModelTransport`, so the device cannot
reach either.
