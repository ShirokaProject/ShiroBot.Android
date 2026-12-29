#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
dashboard=${DASHBOARD:-$root/../Shirobot.Dashboard}
core=${CORE:-$root/../ShiroBot}
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
git -C "$dashboard" archive "${DASHBOARD_REF:-16331d4}" | tar -x -C "$stage"
cat "$root/patches/mobile.vue.fragment" >> "$stage/src/layout/MainLayout.vue"
(cd "$stage" && patch -p0 < "$root/patches/market.patch")
(cd "$stage" && npm ci && npm run build)
dotnet build "$core/Core/ShiroBot.csproj" -c Release \
  -p:DashboardDistPath="$stage/dist" \
  -p:PublishSingleFile=false \
  -p:RequireDashboard=true \
  -o "$stage/bot"
BOT="$stage/bot" bash "$root/scripts/build.sh"
