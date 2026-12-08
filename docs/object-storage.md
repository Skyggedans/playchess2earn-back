# Object storage (MinIO)

The self-hosted MinIO holds three buckets:

| Bucket | Env (default) | What | Anonymous access |
|---|---|---|---|
| recordings | `S3_BUCKET` (`pc2e-recordings`) | game recordings (Egress) | none |
| private files | `S3_PRIVATE_BUCKET` (`playinchess-private-files`) | identity documents, appeal attachments (EG-885) | none |
| public files | `S3_PUBLIC_BUCKET` (`playinchess-public-files`) | avatars, sponsor logos (`FileService`, EG-888) | `s3:GetObject` on objects only |

Google Cloud Storage is no longer used at all, and the backend has no Google
Cloud dependency or setting left (`GCP_PROJECT_ID`, `GCP_BUCKET_NAME`,
`GCP_CREDENTIALS_LOCATION` are gone). Avatars and logos uploaded before EG-888
keep their `https://storage.googleapis.com/playchess2earn/<uuid>` URLs in the
database and still render from there, so **do not delete that GCS bucket**
until those objects have been copied and the URLs rewritten. gorush still
mounts `credentials.json` for FCM; that is gorush's, not the backend's.

## How it runs

- **Image**: `cgr.dev/chainguard/minio@sha256:b76ffa2ab2e8ce1e2616995370c6c512c8acca40643f3c4240be6b1a67ae504c`.
  MinIO publishes no images any more (`quay.io/minio/*` and `minio/*` on
  Docker Hub refuse every pull), so compose runs Chainguard's build, pinned by
  digest. It runs as **uid 65532**, not root.
- **No profile in production**, and the root pair is required:
  `MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD` in `.env`, or
  `docker compose config` fails.
- **No `minio-init`.** pc2e creates the three buckets when they are missing
  (`S3BucketInitializer`), off the startup thread, retrying every 15 s for ten
  minutes and then once a minute until MinIO answers (EG-888: it never gives
  up, so a MinIO that crash-loops for a while needs no pc2e restart after). On
  every pass it deletes any policy on the recordings and private files buckets
  and writes the public files bucket's one policy, replacing whatever was
  there:

  ```json
  {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},
   "Action":["s3:GetObject"],"Resource":["arn:aws:s3:::playinchess-public-files/*"]}]}
  ```

  No `s3:ListBucket` (nobody can enumerate the pictures) and no write. If
  `S3_ACCESS_KEY` is a MinIO user rather than the root pair, it needs
  `s3:CreateBucket`, `s3:PutBucketPolicy` and `s3:DeleteBucketPolicy` on
  these buckets besides object read/write. No lifecycle rule is ever set:
  recordings retention is the app's sweep (`RecordingRetentionService`, EG-639),
  which keeps a recording a Tribunal case still holds.
- **Nothing depends on MinIO being healthy.** pc2e boots without it; until it
  answers, a document, avatar or logo upload answers 503.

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
S3_PUBLIC_BUCKET=playinchess-public-files
```

Remove `GCP_KYC_BUCKET_NAME`, `GCP_PROJECT_ID`, `GCP_BUCKET_NAME`,
`GCP_CREDENTIALS_LOCATION`, and `minio` from `COMPOSE_PROFILES`. Keep
`credentials.json` in the checkout: gorush mounts it.

## Browser access

Every presigned link (recording, document, attachment) is signed on
`S3_PUBLIC_ENDPOINT`, and every avatar or logo URL is the unsigned, stable
`S3_PUBLIC_ENDPOINT/S3_PUBLIC_BUCKET/<uuid>`, path-style. Both go through the
same host. MinIO answers CORS for any origin by default, which Flutter web
needs to draw a picture from another host. The host nginx serves that host on its own and proxies to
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
4. Deploy. The first pc2e boot creates `playinchess-private-files` and
   `playinchess-public-files` and leaves `pc2e-recordings` and its objects as
   they are.

`scripts/deploy.sh` hands `minio_data` over before every `docker compose up`,
the rollback's included, and when its own pull changed `scripts/deploy.sh` it
re-runs as the new script before going on (EG-888): bash keeps executing the
file it started on, which is how EG-885's handover first ran a deploy late.
