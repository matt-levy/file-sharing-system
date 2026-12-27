FROM cgr.dev/chainguard/minio-client@sha256:42e12600bb3c827e81f6d65edd19d1f627f781963c614061b8b00d4453b02a86 AS client
FROM alpine:3.22
COPY --from=client /usr/bin/mc /usr/local/bin/mc
ENTRYPOINT ["/bin/sh", "/init.sh"]
