#!/usr/bin/env bash
#
# Copyright 2026 Kamran Zafar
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

# Runs the cross-cloud key tests: one envelope sealed for the tck-data keys on two or three clouds at once, on Spring
# Boot 3 and 4.
#
#   cloud-testing/scripts/cross-cloud-keys.sh                             # AWS, Azure and Google Cloud, long-lived keys
#   CLOUDS=aws,gcp TEMP_KEYS=1 cloud-testing/scripts/cross-cloud-keys.sh  # AWS and Google Cloud, keys made for the run
#   AWS_REGION=ap-southeast-2 GCP_PROJECT=my-project GCP_REGION=australia-southeast1 cloud-testing/scripts/cross-cloud-keys.sh
#
# The tests act as each cloud's test identity, all in one JVM, as the per-cloud scripts set them up:
#   AWS:          the AWS_PROFILE (default "default") profile, the test user, in AWS_REGION (default ap-southeast-2)
#   Azure:        the service principal in AZURE_CREDENTIALS_FILE (default ~/.azure/halyx-test.env)
#   Google Cloud: Application Default Credentials impersonating the test service account (GCP_IMPERSONATE)
#
# The keys are the long-lived ones in cloud-testing/infra/<cloud>/keys, applied once by an admin; the Azure vault and
# the Google Cloud key ring are read from those stacks' Terraform state on this machine. With TEMP_KEYS=1 the script
# makes the keys for the run instead, as the tier 1 scripts do (AWS and Google Cloud only), and removes them at the
# end, even if the tests fail or the script is interrupted. RealSpringCrossCloudKeysIT seals data for every cloud's
# key and opens it on each cloud alone, and adds, moves and removes keys without touching the encrypted body.
# Sealing and opening create nothing in any cloud; the cost is a few dozen key operations, plus the keys themselves
# with TEMP_KEYS=1 (a few cents).
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
CLOUDS="${CLOUDS:-aws,azure,gcp}"
TEMP_KEYS="${TEMP_KEYS:-}"
RUN="r$(date +%y%m%d%H%M)$(openssl rand -hex 2)"
log() { printf '\n== %s\n' "$*"; }
has() { [[ ",$CLOUDS," == *",$1,"* ]]; }
IFS=, read -r -a LIST <<< "$CLOUDS"
(( ${#LIST[@]} >= 2 )) || { echo "CLOUDS needs two clouds at least, from aws, azure and gcp (got $CLOUDS)"; exit 1; }
for cloud in "${LIST[@]}"; do
  [[ "$cloud" == aws || "$cloud" == azure || "$cloud" == gcp ]] || { echo "Unknown cloud $cloud in CLOUDS"; exit 1; }
done
if [[ "$TEMP_KEYS" == 1 ]] && has azure; then
  echo "TEMP_KEYS=1 makes keys on AWS and Google Cloud only: leave azure out of CLOUDS, or apply its long-lived keys"
  exit 1
fi
PROPS=(-Dhalyx.real.spring.cross-cloud-clouds="$CLOUDS")
# shellcheck source=run-keys.sh
source "$ROOT/cloud-testing/scripts/run-keys.sh"

teardown() {
  local status=$?
  trap - EXIT INT TERM
  [[ "$TEMP_KEYS" == 1 ]] || exit $status
  aws_destroy_run_keys || status=1
  gcp_destroy_run_keys || status=1
  log "Checking nothing of run $RUN remains"
  local left=""
  [[ -n "$AWS_RUN_KEYS" ]] && left+=$(aws_run_key_aliases)
  [[ -n "$GCP_RUN_KEYS" ]] && { left+=$(gcp_live_key_versions) || left+=" CHECK FAILED (key versions)"; }
  if [[ -z "${left//[[:space:]]/}" ]]; then
    echo "  nothing left"
  else
    echo "  STILL PRESENT:"; echo "$left" | tr '\t' '\n' | sed 's/^/    /'
    status=1
  fi
  exit $status
}
trap teardown EXIT INT TERM

if has aws; then
  export AWS_PROFILE="${AWS_PROFILE:-default}"
  export AWS_REGION="${AWS_REGION:-ap-southeast-2}"
  export AWS_PAGER=""
  if [[ "$TEMP_KEYS" == 1 ]]; then
    if aws kms describe-key --key-id alias/tck-data >/dev/null 2>&1; then
      echo "alias/tck-data already exists in $AWS_REGION: the long-lived keys are there, so run without TEMP_KEYS"
      exit 1
    fi
  else
    aws kms describe-key --key-id alias/tck-data --query KeyMetadata.KeyId --output text >/dev/null 2>&1 || {
      echo "alias/tck-data isn't in $AWS_REGION for profile $AWS_PROFILE: apply cloud-testing/infra/aws/keys first,"
      echo "or run with TEMP_KEYS=1 (see docs/cloud-testing/aws.md)"; exit 1; }
  fi
  PROPS+=(-Dhalyx.real.spring.aws-region="$AWS_REGION")
fi
if has azure; then
  # The service principal's variables are exported for the JVM's default credential chain.
  CREDS="${AZURE_CREDENTIALS_FILE:-$HOME/.azure/halyx-test.env}"
  [[ -r "$CREDS" ]] || { echo "No service principal credentials at $CREDS (see docs/cloud-testing/azure.md)"; exit 1; }
  set -a
  # shellcheck source=/dev/null
  source "$CREDS"
  set +a
  for v in AZURE_CLIENT_ID AZURE_CLIENT_SECRET AZURE_TENANT_ID; do
    [[ -n "${!v:-}" ]] || { echo "$v is missing from $CREDS"; exit 1; }
  done
  VAULT_URL="$(terraform -chdir="$ROOT/cloud-testing/infra/azure/keys" output -raw vault_url 2>/dev/null)"
  [[ "$VAULT_URL" == https://* ]] || {
    echo "No state in cloud-testing/infra/azure/keys: apply it first (see docs/cloud-testing/azure.md)"; exit 1; }
  PROPS+=(-Dhalyx.real.spring.azure-vault-url="$VAULT_URL")
fi
if has gcp; then
  PROJECT="${GCP_PROJECT:-$(gcloud config get-value project 2>/dev/null)}"
  [[ -n "$PROJECT" ]] || { echo "Set GCP_PROJECT or a gcloud default project"; exit 1; }
  REGION="${GCP_REGION:-australia-southeast1}"
  IMPERSONATE="${GCP_IMPERSONATE:-halyx-test@$PROJECT.iam.gserviceaccount.com}"
  GCLOUD=(gcloud --project "$PROJECT" --quiet)
  export GOOGLE_CLOUD_PROJECT="$PROJECT"
  gcloud auth application-default print-access-token >/dev/null 2>&1 || {
    echo "Application Default Credentials can't get a token; run:"
    echo "  gcloud auth application-default login --impersonate-service-account=$IMPERSONATE"; exit 1; }
  if [[ "$TEMP_KEYS" != 1 ]]; then
    KEY_RING="$(terraform -chdir="$ROOT/cloud-testing/infra/gcp/keys" output -raw global_key_ring 2>/dev/null)"
    [[ "$KEY_RING" == projects/* ]] || {
      echo "No state in cloud-testing/infra/gcp/keys: apply it first, or run with TEMP_KEYS=1"
      echo "(see docs/cloud-testing/gcp.md)"; exit 1; }
  fi
fi

log "Cross-cloud keys on $CLOUDS, run $RUN"
if [[ "$TEMP_KEYS" == 1 ]]; then
  if has gcp; then
    gcp_make_run_keys || exit 1
    KEY_RING="$GCP_KEY_RING"
  fi
  if has aws; then
    aws_make_run_keys || exit 1
  fi
fi
has gcp && PROPS+=(-Dhalyx.real.spring.gcp-project="$PROJECT" -Dhalyx.real.spring.gcp-key-ring="$KEY_RING")

cd "$ROOT" || exit 1
mvn -o -q install -DskipTests -pl halyx-spring-boot-autoconfigure -am || exit 1
status=0
for module in halyx-spring-boot-autoconfigure halyx-spring-boot4-tests; do
  log "Running the cross-cloud key tests ($module) on $CLOUDS"
  mvn -o verify -pl "$module" -Dit.test=RealSpringCrossCloudKeysIT -Dtest=none \
      -Dsurefire.failIfNoSpecifiedTests=false -Dhalyx.real.spring.cross-cloud-keys=true "${PROPS[@]}" || status=1
done
exit $status
