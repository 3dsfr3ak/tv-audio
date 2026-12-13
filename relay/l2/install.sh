#!/usr/bin/env bash
# Install and (re)start the AirPlay 2 PTP relay. Run with sudo.
set -euo pipefail

here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)

install -m 0755 "$here/airplay2-ptp-relay" /usr/local/bin/airplay2-ptp-relay
install -m 0644 "$here/airplay2-ptp-relay.service" /etc/systemd/system/airplay2-ptp-relay.service

systemctl daemon-reload
systemctl enable airplay2-ptp-relay.service
# restart, not "enable --now": an already running service would keep the old binary
systemctl restart airplay2-ptp-relay.service
sleep 2
systemctl --no-pager --lines=20 status airplay2-ptp-relay.service || true
