# Object storage (MinIO)

Since EG-885 the self-hosted MinIO holds two private buckets: the game
recordings (`S3_BUCKET`, production's existing `pc2e-recordings`) and identity
documents plus appeal attachments (`S3_PRIVATE_BUCKET`, default
`playinchess-private-files`). Google Cloud Storage is no longer used for
private files. Avatars and sponsor logos (`FileService`) are still on GCS.

## How it runs

- **Image**: `cgr.dev/chainguard/minio@sha256:b76ffa2ab2e8ce1e2616995370c6c512c8acca40643f3c4240be6b1a67ae504c`.
  MinIO publishes no images any more (`quay.io/minio/*` and `minio/*` on
  Docker Hub refuse every pull), so compose runs Chainguard's build, pinned by
  digest. It runs as **uid 65532**, not root.
- **No profile in production**, and the root pair is required:
  `MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD` in `.env`, or
  `docker compose config` fails.
- **No `minio-init`.** pc2e creates both buckets when they are missing and
  deletes any bucket policy on them (`S3BucketInitializer`), off the startup
  thread, retrying every 15 s for ten minutes. No lifecycle rule is ever set:
  recordings retention is the app's sweep (`RecordingRetentionService`, EG-639),
  which keeps a recording a Tribunal case still holds.
- **Nothing depends on MinIO being healthy.** pc2e boots without it; until it
  answers, a document upload answers 503.

## Production `.env`

```
MINIO_ROOT_USER=<own value>
MINIO_ROOT_PASSWORD=<own value>
S3_ENDPOINT=http://minio:9000
S3_PUBLIC_ENDPOINT=https://files.playinchess.com
S3_REGION=us-east-1
S3_ACCESS_KEY=<a MinIO user, better not the root pair>
S3_SECRET_KEY=<its secret>
S3_PATH_STYLE_ACCESS=true
S3_BUCKET=pc2e-recordings
S3_PRIVATE_BUCKET=playinchess-private-files
```

Remove `GCP_KYC_BUCKET_NAME`, and `minio` from `COMPOSE_PROFILES`.

## Browser access to presigned links

Every link (recording, document, attachment) is signed on
`S3_PUBLIC_ENDPOINT`. The host nginx serves that host on its own and proxies to
`127.0.0.1:9000`:

- `proxy_set_header Host $http_host;` and **no path prefix**: host and path
  are inside the V4 signature, so a rewritten Host or a stripped prefix makes
  every link 403 SignatureDoesNotMatch;
- GET and HEAD only (the server writes through `minio:9000` on the Docker
  network), `proxy_buffering off` for video and Range;
- a TLS certificate and a DNS record for the host.

`deploy/gcp-stand/nginx.conf` has the reference server block.

## One-time host steps

1. Set the `.env` values above.
2. Hand the data directory to the image's user:
   `sudo chown -R 65532:65532 minio_data` in the checkout. `scripts/deploy.sh`
   does this itself (through the image, no sudo) whenever the owner is not
   65532, so a normal deploy covers it.
3. Add the `files.` host to nginx, DNS and the certificate.
4. Deploy. The first pc2e boot creates `playinchess-private-files` and leaves
   `pc2e-recordings` and its objects as they are.
