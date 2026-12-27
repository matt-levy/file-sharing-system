#!/bin/sh
set -eu
/init &
clam_pid=$!
trap 'kill -TERM "$clam_pid" 2>/dev/null || true; wait "$clam_pid" || true; exit 0' TERM INT
(
  attempts=0
  while [ "$attempts" -lt 300 ]; do
    if echo PING | nc -w 2 127.0.0.1 3310 2>/dev/null | grep -q PONG; then
      # Load any freshclam update completed while clamd was starting.
      echo RELOAD | nc -w 2 127.0.0.1 3310 >/dev/null 2>&1 || true
      exit 0
    fi
    attempts=$((attempts+1))
    sleep 2
  done
) &
wait "$clam_pid"
