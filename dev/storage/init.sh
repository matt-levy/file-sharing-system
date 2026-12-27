#!/bin/sh
set -eu
until mc alias set local http://storage:9000 "$STORAGE_ROOT_USER" "$STORAGE_ROOT_PASSWORD" >/dev/null 2>&1; do sleep 2; done
mc mb --ignore-existing local/filesharing-private
mc anonymous set none local/filesharing-private
mc version enable local/filesharing-private
if ! mc admin user info local "$STORAGE_APP_USER" >/dev/null 2>&1; then
  mc admin user add local "$STORAGE_APP_USER" "$STORAGE_APP_PASSWORD" >/dev/null
fi
mc admin policy create local filesharing-objects /policy.json
mc admin policy attach local filesharing-objects --user "$STORAGE_APP_USER"
if ! mc admin user info local "$STORAGE_RECONCILER_USER" >/dev/null 2>&1; then
  mc admin user add local "$STORAGE_RECONCILER_USER" "$STORAGE_RECONCILER_PASSWORD" >/dev/null
fi
mc admin policy create local filesharing-reconciler /reconcile-policy.json
mc admin policy attach local filesharing-reconciler --user "$STORAGE_RECONCILER_USER"
