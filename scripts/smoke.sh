#!/usr/bin/env bash
# Quick end-to-end check against a running server:  ADMIN_PASSWORD=... ./scripts/smoke.sh [http://localhost:3000]
set -euo pipefail
BASE="${1:-http://localhost:3000}"; APW="${ADMIN_PASSWORD:?set ADMIN_PASSWORD}"
J=$(mktemp); trap 'rm -f "$J" "$J.b"' EXIT
call() { curl -fsS -b "$J" -c "$J" -H 'Content-Type: application/json' -H 'X-Requested-With: chereta' "${@}"; }
SUF=$RANDOM
echo "1. admin login";            call -X POST "$BASE/api/login" -d "{\"identifier\":\"admin\",\"password\":\"$APW\"}" >/dev/null
echo "2. create branch";          BR=$(call -X POST "$BASE/api/admin/branches" -d "{\"name\":\"Smoke Branch\",\"username\":\"smoke$SUF\"}")
BID=$(echo "$BR" | sed -E 's/.*"id":([0-9]+).*/\1/')
echo "3. post a special lot (no documents needed, sealed)"
LOT=$(call -X POST "$BASE/api/lots" -d "{\"orgId\":$BID,\"title\":\"Smoke test lot\",\"cat\":\"goods\",\"src\":\"seized\",\"duty\":\"incl\",\"mode\":\"sealed\",\"price\":50000,\"days\":30,\"special\":true}")
LID=$(echo "$LOT" | sed -E 's/.*"id":"([^"]+)".*/\1/'); echo "   lot $LID"
echo "4. admin sees it";          call "$BASE/api/admin/lots" | grep -q "$LID"
call -X POST "$BASE/api/logout" >/dev/null
echo "5. bidder registers";       PH="9$(printf '%08d' $((RANDOM*RANDOM % 100000000)))"
call -X POST "$BASE/api/register" -d "{\"name\":\"Smoke Bidder\",\"phone\":\"$PH\",\"password\":\"password123\"}" >/dev/null
echo "6. entry (auto-approved for special lots)"; call -X POST "$BASE/api/lots/$LID/entry" -d '{}' | grep -q approved
echo "7. place sealed bid";       call -X POST "$BASE/api/lots/$LID/bid" -d '{"amount":60000}' | grep -q CH-
echo "8. state shows my bid";     call "$BASE/api/state" | grep -q '"myBid"'
echo "9. CSRF header is enforced"; test "$(curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' "$BASE/api/logout")" = 403
echo "OK"
