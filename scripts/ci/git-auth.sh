#!/usr/bin/env bash
# Source me in a workflow step that must talk to the git remote with the job token:
#   GH_PUSH_TOKEN=<token> SERVER_URL=https://github.com source scripts/ci/git-auth.sh
# The credential becomes an http.extraheader for git child processes of THIS step only. It is never
# written into any .git/config, and a step that sources this must not run repository or test code.
set -euo pipefail
: "${GH_PUSH_TOKEN:?GH_PUSH_TOKEN is required}" "${SERVER_URL:?SERVER_URL is required}"
_b64="$(printf 'x-access-token:%s' "$GH_PUSH_TOKEN" | base64 -w0)"
# Standard GitHub Actions practice: keep the derived credential out of the job log.
echo "::add-mask::$_b64"
export GIT_CONFIG_COUNT=1
export GIT_CONFIG_KEY_0="http.${SERVER_URL}/.extraheader"
export GIT_CONFIG_VALUE_0="AUTHORIZATION: basic ${_b64}"
unset GH_PUSH_TOKEN _b64
