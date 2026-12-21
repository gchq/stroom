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

# This script is used to run commands inside a docker container that
# has been set up as a java build environment. It will bind mount
# the root of the git repo you are currently in into the container, so
# your pwd must be somewhere inside the desired repo.
# It comes with some pre-baked commands such as ERD and GRADLE_BUILD

# Script
set -eo pipefail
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
  [[ -z "${CI}" ]] || echo "::endgroup::"
}

determine_host_address() {
  if [ "$(uname)" == "Darwin" ]; then
    # Code required to find IP address is different in MacOS
    ip=$(ifconfig | grep "inet " | grep -Fv 127.0.0.1 | awk 'NR==1{print $2}')
  else
    local ip_binary
    # If ip is not on the path (as seems to be the case with ansible) then
    # try using /sbin instead.
    if command -v ip > /dev/null; then
      ip_binary="ip"
    elif command -v /sbin/ip > /dev/null; then
      ip_binary="/sbin/ip"
    else
      echo
      echo -e "${RED}ERROR${NC} Unable to locate ${BLUE}ip${NC} command." >&2
      exit 1
    fi
    ip=$( \
      "${ip_binary}" route get 1 \
      | awk 'match($0,"src [0-9\\.]+") {print substr($0,RSTART+4,RLENGTH-4)}')
  fi

  if [[ ! "${ip}" =~ ^[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}$ ]]; then
    echo
    echo -e "${RED}ERROR${NC} Unable to determine IP address. [${GREEN}${ip}${NC}] is not valid.${NC}" >&2
    exit 1
  fi

  echo "$ip"
}

docker_login() {
  # The username and password are configured in the travis gui
  if [[ "${IS_DOCKER_LOGGED_IN}" != true ]]; then
    echo "${GRP_START}Docker login"
    if [[ -n "${DOCKER_USERNAME}" ]] && [[ -n "${DOCKER_PAT}" ]]; then
      # Docker login stores the creds in a file so check it to
      # see if we are already logged in
      #local dockerConfigFile="${HOME}/.docker/config.json"
      #if [[ -f "${dockerConfigFile}" ]] \
        #&& grep -q "index.docker.io" "${dockerConfigFile}"; then

        #echo -e "Already logged into docker"
      #else
        echo -e "Logging in to Docker (if this fails, have you provided the" \
          "correct docker creds)"
        # Login is idempotent
        echo "${DOCKER_PAT}" \
          | docker login \
            -u "${DOCKER_USERNAME}" \
            --password-stdin \
            >/dev/null 2>&1
        echo -e "Successfully logged in to docker"
        export IS_DOCKER_LOGGED_IN=true
      #fi
    else
      echo -e "${YELLOW}DOCKER_USERNAME and/or DOCKER_PAT not set so" \
        "skipping docker login. Pulls/builds will be un-authenticated and rate" \
        "limited, pushes will fail.${NC}"
    fi
    end_log_group
  fi
}

# We may be inside a container so the host ip may have been passed in
host_ip="${DOCKER_HOST_IP:-$(determine_host_address)}"

run_cmd=()

if [[ $# -lt 1 ]]; then
  echo -e "${RED}ERROR: Invalid arguments.${NC}"
  echo -e "Usage: $0 bash_command"
  echo -e "e.g:   $0 \"./some_path/a_script.sh arg1 arg2\""
  echo -e "or:    $0 bash  # for a bash prompt in the container"
  echo -e "or:    $0 ERD  # To run the entity relationship diagram build"
  echo -e "or:    $0 GRADLE_BUILD  # To run the full gradle build"
  echo -e "or:    $0 MIGRATE  # To run the db migration"
  echo -e "or:    $0 SVG  # To convert all .puml files to .puml.svg"
  echo -e "Commands are relative to the repo root."
  echo -e "Commands/scripts with args must be quoted as a whole."
  exit 1
else
  func="$1"
  if [[ $# -eq 1 ]] && [[ "${func}" = "bash" ]]; then
    run_cmd=( "bash" )
  elif [[ $# -eq 1 ]] && [[ "${func}" = "ERD" ]]; then
    # Generate an entity relationship diagram from an existing DB
    run_cmd=( \
      "bash" \
      "-c"  \
      "./container_build/runPlantErd.sh" \
    )
  elif [[ $# -eq 1 ]] && [[ "${func}" = "GRADLE_BUILD" ]]; then
    # Run the full CI gradle build
    # Pass in the service start log file location so it can output it
    run_cmd=( \
      "bash" \
      "-c"  \
      "SKIP_TESTS=\"${SKIP_TESTS:-false}\" MAX_WORKERS=\"${MAX_WORKERS:-6}\" GWT_MIN_HEAP=\"${GWT_MIN_HEAP:-1G}\" GWT_MAX_HEAP=\"${GWT_MAX_HEAP:-2G}\" ./container_build/gradleBuild.sh" \
    )
  elif [[ $# -eq 1 ]] && [[ "${func}" = "GRADLE_COMPILE" ]]; then
    # Run the full CI gradle build
    run_cmd=( \
      "bash" \
      "-c"  \
      "MAX_WORKERS=\"${MAX_WORKERS:-6}\" ./container_build/gradleCompile.sh" \
    )
  elif [[ $# -eq 1 ]] && [[ "$1" = "MIGRATE" ]]; then
    # Run the db migration against a running db instance
    # DB is in a sibling container so need to force it to use the IP instead of localhost
    run_cmd=( \
      "bash" \
      "-c"  \
      "./container_build/runDatabaseMigration.sh" \
    )
  elif [[ $# -ge 1 ]] && [[ "${func}" = "SVG" ]]; then
    run_cmd=( \
      "bash" \
      "-c"  \
      "/builder/convert_puml_files.sh ${2:-/builder/shared}" \
    )
  else
    run_cmd=( \
      "bash" \
      "-c" \
      "${func}" \
    )
  fi
fi

user_id=
user_id="$(id -u)"

group_id=
group_id="$(id -g)"

image_tag="java-build-env"

# This path may be on the host or in the container depending
# on where this script is called from
local_repo_root="$(git rev-parse --show-toplevel)"

# This script may be running inside a container so first check if
# the env var has been set in the container
host_abs_repo_dir="${HOST_REPO_DIR:-$local_repo_root}"

dest_dir="/builder/shared"

docker_group_id="$(stat -c '%g' /var/run/docker.sock)"

# So we are not rate limited, login before doing the build as this
# will pull images
docker_login

echo "${GRP_START}Preparing for docker buildx build"

# Create a persistent vol for the home dir, idempotent
builder_vol="builder-home-dir-vol"
echo "${GREEN}Ensuring docker volume ${BLUE}${builder_vol}${NC}"
docker volume create "${builder_vol}" >/dev/null

echo -e "${GREEN}HOME ${BLUE}${HOME}${NC}"
echo -e "${GREEN}Host IP ${BLUE}${host_ip}${NC}"
echo -e "${GREEN}User ID ${BLUE}${user_id}${NC}"
echo -e "${GREEN}Group ID ${BLUE}${group_id}${NC}"
echo -e "${GREEN}Host repo root dir ${BLUE}${host_abs_repo_dir}${NC}"
echo -e "${GREEN}Docker group id ${BLUE}${docker_group_id}${NC}"
echo -e "${GREEN}DOCKER_BUILDX_CACHE_DIR ${BLUE}${DOCKER_BUILDX_CACHE_DIR}${NC}"

cache_args=()
# Release builds won't use caching for a pure build
if [[ -n "${DOCKER_BUILDX_CACHE_DIR:-}" ]]; then
  # Make a hash of the files that impact the docker build so we can
  # use it as the buildx cache key.
  cache_key=
  cache_key="$( \
    "${local_repo_root}/container_build/generate_buildx_cache_key.sh"
  )"
  cache_dir_base="${DOCKER_BUILDX_CACHE_DIR}"
  cache_dir_name="from_${cache_key}"
  cache_dir_from="${cache_dir_base}/${cache_dir_name}"

  echo -e "${GREEN}Using cache_key: ${YELLOW}${cache_key}${NC}"

  mkdir -p "${cache_dir_base}"
  echo -e "${GREEN}Current cache directories${NC}"
  find "${cache_dir_base:?"Variable cache_dir_base not set"}/" \
    -maxdepth 1 \
    -type d \
    -name "from_*"

  # Delete old caches
  # shellcheck disable=SC2012
  if compgen -G  "${cache_dir_base}/from_*" > /dev/null; then
    echo -e "${GREEN}Removing redundant cache directories${NC}"
    # VERY bad if cache_dir_base is not set, i.e. rm -rf /
    find "${cache_dir_base:?"Variable cache_dir_base not set"}/" \
      -maxdepth 1 \
      -type d \
      -name "from_*" \
      ! -name "${cache_dir_name}" \
      -exec rm -rf {} \;
    echo -e "${GREEN}Remaining cache directories${NC}"
    find "${cache_dir_base:?"Variable cache_dir_base not set"}/" \
      -maxdepth 1 \
      -type d \
      -name "from_*"
  fi

  # This stops warnings if the cache is not there
  if [[ -f "$cache_dir_from/index.json" ]]; then
    echo -e "${GREEN}Using existing buildx cache ${BLUE}${cache_dir_from}${NC}"
    cache_args=( "--cache-from=type=local,src=${cache_dir_from}" )
  else
    echo -e "${GREEN}No buildx cache found at ${BLUE}${cache_dir_from}${NC}"
    # No existing cache so write out to the cache dir at the end of the build
    cache_args=( "--cache-to=type=local,dest=${cache_dir_from},mode=max" )
  fi
fi

end_log_group

echo "${GRP_START}Building docker image ${image_tag}"
build_args=(
  "--build-arg" "USER_ID=${user_id}" \
  "--build-arg" "GROUP_ID=${group_id}" \
  "--build-arg" "HOST_REPO_DIR=${host_abs_repo_dir}" \
  "--build-arg" "DOCKER_HOST_IP=${host_ip}" \
  "--build-arg" "DOCKER_GROUP_ID=${docker_group_id}" \
)
echo "Using docker build_args: " "${build_args[@]}"

echo -e "${GREEN}Building image ${BLUE}${image_tag}${NC}"
start_secs=$SECONDS
docker buildx build \
  --tag "${image_tag}" \
  "${build_args[@]}" \
  "${cache_args[@]}" \
  --load \
  "${local_repo_root}/container_build/docker_java"
echo "${GREEN}Build completed in ${BLUE}$((SECONDS - start_secs))s${NC}"

end_log_group


# Mount the whole repo into the container so we can run the build
# The mount src is on the host file system
# group-add gives the permission to interact with the docker cli
# docker.sock allows use to interact with the docker cli
# Need :exec on /tmp else LMDB complains with link errors
# Need to pass in docker creds in case the container needs to do authenticated
# pulls/pushes with dockerhub

# shellcheck disable=SC2145
echo "${GRP_START}Preparing to run docker image ${image_tag} for function '${func}'"

if [ -t 1 ]; then
  # In a terminal
  tty_args=( "--tty" "--interactive" )
else
  tty_args=()
fi

# If GRADLE_BUILD_CACHE_DIR is set (e.g. by CI so it can save/restore the
# gradle build cache between runs), mount it into the container and make gradle
# use it for its local build cache. The path is on the host.
build_cache_args=()
if [[ -n "${GRADLE_BUILD_CACHE_DIR:-}" ]]; then
  container_build_cache_dir="/builder/gradle-build-cache"
  mkdir -p "${GRADLE_BUILD_CACHE_DIR}"
  echo -e "${GREEN}Using gradle build cache dir ${BLUE}${GRADLE_BUILD_CACHE_DIR}${NC}"
  build_cache_args=(
    "--mount" "type=bind,src=${GRADLE_BUILD_CACHE_DIR},dst=${container_build_cache_dir}"
    "--env" "GRADLE_BUILD_CACHE_DIR=${container_build_cache_dir}"
  )
fi

# If GRADLE_USER_HOME_DIR is set (e.g. by CI so it can save/restore the
# downloaded gradle distribution and dependencies between runs), mount it into
# the container and make gradle use it as its user home. The path is on the host.
user_home_args=()
if [[ -n "${GRADLE_USER_HOME_DIR:-}" ]]; then
  container_user_home_dir="/builder/gradle-user-home"
  mkdir -p "${GRADLE_USER_HOME_DIR}"
  echo -e "${GREEN}Using gradle user home dir ${BLUE}${GRADLE_USER_HOME_DIR}${NC}"
  user_home_args=(
    "--mount" "type=bind,src=${GRADLE_USER_HOME_DIR},dst=${container_user_home_dir}"
    "--env" "GRADLE_USER_HOME=${container_user_home_dir}"
  )
fi

# If STROOM_USER_DIR is set (e.g. by CI so it can save/restore the downloaded
# content packs and content git repos between runs), mount it into the
# container as ~/.stroom. The path is on the host.
stroom_user_dir_args=()
if [[ -n "${STROOM_USER_DIR:-}" ]]; then
  mkdir -p "${STROOM_USER_DIR}"
  echo -e "${GREEN}Using stroom user dir ${BLUE}${STROOM_USER_DIR}${NC}"
  stroom_user_dir_args=(
    "--mount" "type=bind,src=${STROOM_USER_DIR},dst=/home/builder/.stroom"
  )
fi

end_log_group

# Each 'function' is responsible for log grouping so the function
# can use more than one log group if it wants
echo -e "${GREEN}Running image ${BLUE}${image_tag}${GREEN} with command${BLUE}" \
  "${run_cmd[@]}" "${NC}"

start_secs=${SECONDS}
docker run \
  "${tty_args[@]+"${tty_args[@]}"}" \
  --rm \
  --tmpfs /tmp:exec \
  --mount "type=bind,src=${host_abs_repo_dir},dst=${dest_dir}" \
  --volume "${builder_vol}:/home/builder" \
  "${build_cache_args[@]}" \
  "${user_home_args[@]}" \
  "${stroom_user_dir_args[@]}" \
  --group-add "${docker_group_id}" \
  --volume /var/run/docker.sock:/var/run/docker.sock \
  --read-only \
  --name "java-build-env" \
  --env "CI=${CI:-}" \
  --env "SERVICES_LOG_FILE_NAME=${SERVICES_LOG_FILE_NAME:-}" \
  --env "BUILD_VERSION=${BUILD_VERSION:-SNAPSHOT}" \
  --env "DOCKER_USERNAME=${DOCKER_USERNAME}" \
  --env "DOCKER_PASSWORD=${DOCKER_PASSWORD}" \
  --env "MYSQL_DB=${MYSQL_DB:-stroom}" \
  "${image_tag}" \
  "${run_cmd[@]}"

echo -e "${GREEN}Finished running image ${BLUE}${image_tag}${GREEN}" \
  "in ${BLUE}$((SECONDS - start_secs))s${NC}"
