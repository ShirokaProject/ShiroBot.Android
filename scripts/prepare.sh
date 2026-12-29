#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
dashboard=${DASHBOARD:-$root/../Shirobot.Dashboard}
core=${CORE:-$root/../ShiroBot}
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT

(cd "$dashboard" && npm run build)
dotnet publish "$core/Core/ShiroBot.csproj" \
  -c Release \
  -r linux-musl-arm64 \
  --self-contained false \
  -p:PublishSingleFile=true \
  -p:DashboardDistPath="$dashboard/dist" \
  -p:RequireDashboard=true \
  -o "$stage/bot"

BOT="$stage/bot" bash "$root/scripts/build.sh"
