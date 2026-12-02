#**********************************************************************
# Copyright 2018 Crown Copyright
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
#**********************************************************************

# This is our java build image for building stroom
# It also contains plantuml for plant uml image generation and plant ERD for
# ERD diagram generation
# It also has docker engine for running container-in-container

# IMPORTANT - If you change this, copy the tag+sha into docker/Dockerfile
# so they can both use the same base.
FROM eclipse-temurin:25.0.5.1_2-jdk-ubi10-minimal@sha256:d9f1eda186c16a82fb75fb6c6c5777b4378ee3da7dca9518ac97f144de0e8c39

# Work from the shared git repo dir
WORKDIR /builder/shared

ARG PLANTUML_VERSION=1.2026.10
ARG PLANTUML_URL="https://github.com/plantuml/plantuml/releases/download/v${PLANTUML_VERSION}/plantuml-${PLANTUML_VERSION}.jar"

ARG PLANT_ERD_VERSION="v0.4.13"
ARG PLANT_ERD_URL="https://github.com/sue445/plant_erd/releases/download/${PLANT_ERD_VERSION}/plant_erd_linux_amd64"
ARG PLANT_ERD_BINARY="/builder/plant_erd_linux_amd64"

ENV LANG=en_GB.UTF-8

CMD [ "id" ]

# graphviz and DejaVu fonts for PlantUML
# rsync for gradle task :stroom-app:gwt:jakarta
# Split into two RUN commands to avoid cache invalidation
RUN set -eu; \
    microdnf install -y --nodocs \
      bash \
      ca-certificates \
      curl \
      dejavu-sans-fonts \
      fontconfig \
      git \
      graphviz \
      procps-ng \
      rsync \
      shadow-utils; \
    mkdir -p /etc/yum.repos.d; \
    curl \
      -fsSL \
      https://download.docker.com/linux/centos/docker-ce.repo \
      -o /etc/yum.repos.d/docker-ce.repo; \
    microdnf install -y --nodocs \
      docker-ce-cli\

# Pass in the uid/gid of the running user so we can use the same user id
# in the container so that any files created can be read outside the
# container.
ARG USER_ID
ARG GROUP_ID
# The gid of the docker group on the host, needed so we can add our
# non-root user to it to get access to the docker.sock
ARG DOCKER_GROUP_ID

RUN set -eu; \
    curl -Ls "${PLANTUML_URL}" -o "/builder/plantuml.jar"; \
    curl -Ls "${PLANT_ERD_URL}" -o "${PLANT_ERD_BINARY}"; \
    chmod u+x "${PLANT_ERD_BINARY}"; \
    echo "USER_ID: [$USER_ID]"; \
    echo "GROUP_ID: [$GROUP_ID]"; \
    echo "PLANTUML_VERSION: [$PLANTUML_VERSION]"; \
    echo "PLANT_ERD_VERSION: [$PLANT_ERD_VERSION]"; \
    echo "DOCKER_GROUP_ID: [$DOCKER_GROUP_ID]"; \
    echo; \
    echo "Ensuring group exists for group id [${GROUP_ID}]"; \
    group_name="$(cat /etc/group | grep ":${GROUP_ID}:" | awk -F ":" '{ print $1 }')"; \
    echo "group_name from /etc/group: [$group_name"]; \
    if [ -n "${group_name}" ]; then echo "Found group [${group_name}] with id ${GROUP_ID}"; fi; \
    if [ ! -n "${group_name}" ]; then echo "Creating group [builder] with id ${GROUP_ID}"; fi; \
    if [ ! -n "${group_name}" ]; then groupadd --gid "$GROUP_ID" --system builder; fi; \
    if [ ! -n "${group_name}" ]; then group_name="builder"; fi; \
    echo "group_name: [$group_name"]; \
    echo; \
    echo "Ensuring user exists for user id [${USER_ID}]"; \
    user_name="$(getent passwd "$USER_ID" | cut -d: -f1)"; \
    echo "user_name from passwd with id ${USER_ID}: [$user_name]"; \
    if [ -n "${user_name}" ]; then echo "Found user [${user_name}] with id ${USER_ID}"; fi; \
    if [ ! -n "${user_name}" ]; then echo "Creating user [builder] with id ${USER_ID}"; fi; \
    if [ ! -n "${user_name}" ]; then \
      useradd \
      --uid "$USER_ID" \
      --system \
      --gid "$GROUP_ID" \
      --home-dir /home/builder \
      --create-home \
      --shell /sbin/nologin \
      builder; \
    fi; \
    if [ ! -n "${user_name}" ]; then user_name="builder"; fi; \
    echo "user_name: [$user_name]"; \
    echo; \
    echo "Ensuring group exists for docker group id [${DOCKER_GROUP_ID}]"; \
    docker_group_name="$(getent group "${DOCKER_GROUP_ID}" | cut -d: -f1)"; \
    echo "Group id [${DOCKER_GROUP_ID}] has group name [${docker_group_name}]"; \
    if [ -n "${docker_group_name}" ]; then \
      echo "Found group [${docker_group_name}] with docker group id ${DOCKER_GROUP_ID}"; \
    elif getent group docker >/dev/null 2>&1; then \
      docker_group_name="docker"; \
      echo "Found existing docker group; changing its id to ${DOCKER_GROUP_ID}"; \
      groupmod --gid "${DOCKER_GROUP_ID}" "${docker_group_name}"; \
    else \
      echo "Creating group [docker] with id ${DOCKER_GROUP_ID}"; \
      groupadd --gid "${DOCKER_GROUP_ID}" --system docker; \
      docker_group_name="docker"; \
    fi; \
    echo "docker_group_name: $docker_group_name"; \
    echo "Adding user [builder] to docker group [${docker_group_name}]"; \
    usermod --append --groups "${docker_group_name}" "${user_name}"; \
    mkdir -p /home/builder; \
    chown "$USER_ID:$GROUP_ID" /home/builder; \
    mkdir -p /builder/shared; \
    chown -R $USER_ID:$GROUP_ID /builder; \
    echo "alias ll='ls -la'" >> /etc/bash.bashrc

COPY --chown=$USER_ID:$GROUP_ID *.sh /builder/

# Pass in the abs path to the repo root on the docker host
# Needed to allow us to mount it in containers we spawn from here.
ARG HOST_REPO_DIR

# The IP/hostname of the docker host so we can comminicate with other containers
# via the host's address
# The name DOCKER_HOST is used by docker so don't use that.
ARG DOCKER_HOST_IP
# As this container will be trying to use the docker cli to run/interact with other
# containers we need to add our non-root user to the docker group i.e. the same gid as
# on the host, but may have a different name or that gid in the container or none at all.
# If we have the gid then find its name and add the user to it, if not create a group
# with that gid then add the user.
# We need this membership to have access to docker.sock.

# Set the user ID into an env var so the entrypoint can see it
# Do this at the end because DOCKER_HOST_IP will likely vary between runs
ENV CONTAINER_USER_ID=$USER_ID \
    HOST_REPO_DIR=$HOST_REPO_DIR \
    DOCKER_HOST_IP=$DOCKER_HOST_IP

USER $USER_ID
