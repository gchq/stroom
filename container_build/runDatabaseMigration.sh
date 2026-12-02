#!/usr/bin/env bash
#
# Copyright 2016-2025 Crown Copyright
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

set -euo pipefail
IFS=$'\n\t'

# Shell Colour constants for use in 'echo -e'
# e.g.  echo -e "My message ${GREEN}with just this text in green${NC}"
# shellcheck disable=SC2034
{
  RED='\033[1;31m'
  GREEN='\033[1;32m'
  YELLOW='\033[1;33m'
  BLUE='\033[1;34m'
  NC='\033[0m' # No Colour
}

# Only use Github action log grouping when in CI
if [[ -n "${CI}" ]]; then
  GRP_START="::group::"
else
  GRP_START=""
fi
export GRP_START
export GRP_ERD

end_log_group() {
  [[ -n "${CI}" ]] && echo "::endgroup::"
}

run_db_migration() {
  local db_name="${MYSQL_DB:-stroom}"
  echo -e "${GREEN}Running database migration on DB ${BLUE}${db_name}${NC} on host ${BLUE}${host_ip}${NC}"

  # DB is in a sibling container so need to force it to use the IP instead of localhost
  export STROOM_JDBC_DRIVER_URL="jdbc:mysql://${host_ip}:3307/${db_name}?useUnicode=yes&characterEncoding=UTF-8"
  java \
    -jar \
    ./stroom-app/build/libs/stroom-app-all.jar \
    migrate \
    ./local.yml
  echo -e "${GREEN}Migration complete${NC}"
}

main() {
  #pushd "${SCRIPT_DIR}" > /dev/null
  echo "${GRP_START}Running database migration"

  local host_ip
  #host_ip="${DOCKER_HOST_IP:-$(determine_host_address)}"
  host_ip="${DOCKER_HOST_IP:-NOT_SET}"

  if [[ "${host_ip}" = "NOT_SET" ]]; then
    echo "ERROR DOCKER_HOST_IP is not set. Set it with IP of the host"
    exit 1
  fi

  run_db_migration

  end_log_group
}

main "$@"
