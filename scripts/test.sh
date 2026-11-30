#!/usr/bin/env bash
# 后端测试入口（Git Bash / WSL 用；PowerShell 请用 scripts/test.ps1）
#
# 用法：
#   bash scripts/test.sh
#   bash scripts/test.sh -Dtest=GrabRunnerTest
#   INVOICE_TEST_NETWORK=1 INVOICE_TEST_MAIL=you@qq.com INVOICE_TEST_AUTH_CODE=xxxx \
#     bash scripts/test.sh -Dtest=MailLiveTest
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
POM="$ROOT/backend/pom.xml"

if [ ! -f "$POM" ]; then
  echo "未找到 $POM，请确认脚本位于项目的 scripts 目录下" >&2
  exit 1
fi

exec mvn -f "$POM" test "$@"
