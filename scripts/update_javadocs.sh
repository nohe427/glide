#!/usr/bin/env bash
#
# Usage: ./scripts/update_javadocs.sh
#
# The version name is pulled automatically from gradle.properties.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${REPO_ROOT}"

JAVADOC_GH_PAGES_DIR="javadocs"
TEMP_DIR=""

cleanup() {
  if [[ -n "${TEMP_DIR}" && -d "${TEMP_DIR}" ]]; then
    rm -rf -- "${TEMP_DIR}"
  fi
}
trap cleanup EXIT

read_gradle_property() {
  local key="$1"
  local props_file="$2"
  local matches
  matches="$(grep -E "^${key}[[:space:]]*=" "${props_file}" || true)"
  if [[ -z "${matches}" ]]; then
    echo "Missing required property ${key} in ${props_file}." >&2
    exit 1
  fi
  local line_count
  line_count="$(printf '%s\n' "${matches}" | wc -l | tr -d '[:space:]')"
  if [[ "${line_count}" -ne 1 ]]; then
    echo "Expected exactly one ${key} entry in ${props_file}, found ${line_count}." >&2
    exit 1
  fi
  local value="${matches#*=}"
  value="${value//$'\r'/}"
  value="${value#"${value%%[![:space:]]*}"}"
  value="${value%"${value##*[![:space:]]}"}"
  printf '%s\n' "${value}"
}

if [[ ! -f "gradle.properties" ]]; then
  echo "Missing gradle.properties in ${REPO_ROOT}." >&2
  exit 1
fi

major_version="$(read_gradle_property "VERSION_MAJOR" "gradle.properties")"
minor_version="$(read_gradle_property "VERSION_MINOR" "gradle.properties")"

if [[ ! "${major_version}" =~ ^[0-9]+$ || ! "${minor_version}" =~ ^[0-9]+$ ]]; then
  echo "Invalid numeric version components in gradle.properties: major='${major_version}', minor='${minor_version}'." >&2
  exit 1
fi

version="${major_version}${minor_version}0"
if [[ ! "${version}" =~ ^[0-9]+$ ]]; then
  echo "Invalid computed javadoc version: '${version}'." >&2
  exit 1
fi

echo "Updating javadocs for ${version}"

if [[ -n "$(git status -uno --porcelain)" ]]; then
  echo "One or more changes, commit or revert first."
  git status -uno --porcelain
  exit 1
fi

if [[ -e "${JAVADOC_GH_PAGES_DIR}" ]]; then
  echo "javadocs directory exists locally, remove first."
  exit 1
fi

if [[ "$(git rev-list master...origin/master --count)" -ne 0 ]]; then
  echo "Origin and master are not up to date"
  git rev-list master...origin/master --pretty
  exit 1
fi
if [[ "$(git rev-list gh-pages...origin/gh-pages --count)" -ne 0 ]]; then
  echo "Origin and gh-pages are not up to date"
  git rev-list gh-pages...origin/gh-pages --pretty
  exit 1
fi

TEMP_DIR="$(mktemp -d)"

git checkout master
GIT_COMMIT_SHA="$(git rev-parse HEAD)"
./gradlew :dokkaGeneratePublicationHtml
if [[ ! -d "build/dokka/html" ]]; then
  echo "Expected Dokka output directory build/dokka/html does not exist." >&2
  exit 1
fi
cp -r -- build/dokka/html "${TEMP_DIR}/html"

git checkout gh-pages
mkdir -p -- "${JAVADOC_GH_PAGES_DIR}"
if [[ -z "${JAVADOC_GH_PAGES_DIR}" || ! "${version}" =~ ^[0-9]+$ ]]; then
  echo "Refusing to remove invalid javadocs target: '${JAVADOC_GH_PAGES_DIR}/${version}'." >&2
  exit 1
fi
rm -rf -- "${JAVADOC_GH_PAGES_DIR}/${version}"
cp -r -- "${TEMP_DIR}/html" "${JAVADOC_GH_PAGES_DIR}/${version}"
rm -rf -- "${TEMP_DIR}"
git add -- "${JAVADOC_GH_PAGES_DIR}/${version}"
git commit -m "Update javadocs for version ${version}" -m "Generated from commit on master branch: ${GIT_COMMIT_SHA}"
echo "Copied javadoc into ${JAVADOC_GH_PAGES_DIR}/${version} and committed"
git log -1 --pretty=%B
echo "Ready to push"
