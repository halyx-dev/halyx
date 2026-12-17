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

# Keys made for one run (TEMP_KEYS=1), sourced by aws-real-cloud.sh, gcp-real-cloud.sh and cross-cloud-keys.sh.
# The caller sets ROOT and RUN, and defines log(); AWS also needs AWS_REGION, and Google Cloud PROJECT, REGION and
# GCLOUD (a gcloud command array). Each make_ function records its stack's state file, and its destroy_ function
# removes the keys and reports whether that worked.

AWS_RUN_KEYS=""   # the state file of the AWS keys made for this run
GCP_RUN_KEYS=""   # the state file of the Google Cloud keys made for this run

# --- AWS: infra/aws/keys with run_id, tagged halyx-test=<run id> -----------------------------------------------------

# IAM conditions on a new key's tag and on its aliases take up to 5 minutes to apply, and until then a request can be
# refused even after an earlier one was allowed (the run of 2026-12-17 had SSM and S3 refused tck-server-side for 4
# minutes). So the aliases are retried, and the keys are ready 5 minutes after the aliases were made, once every key
# answers by alias.
aws_make_run_keys() {
  log "Creating KMS keys for this run (TEMP_KEYS=1)"
  local dir="$ROOT/cloud-testing/infra/aws/keys" attempt alias
  AWS_RUN_KEYS="$(mktemp -d -t "halyx-$RUN-aws-keys")/terraform.tfstate"
  local vars=(-state="$AWS_RUN_KEYS" -var "region=$AWS_REGION" -var "run_id=$RUN")
  terraform -chdir="$dir" init -input=false >/dev/null || return 1
  terraform -chdir="$dir" apply -auto-approve -input=false "${vars[@]}" -target=aws_kms_key.this \
      >/dev/null 2>"$AWS_RUN_KEYS.err" || { sed 's/^/  /' "$AWS_RUN_KEYS.err"; return 1; }
  for attempt in $(seq 1 8); do
    terraform -chdir="$dir" apply -auto-approve -input=false "${vars[@]}" >/dev/null 2>"$AWS_RUN_KEYS.err" && break
    [[ $attempt == 8 ]] && { sed 's/^/  /' "$AWS_RUN_KEYS.err"; return 1; }
    echo "  aliases refused while the keys' tag takes effect in IAM; trying again in 45s"
    sleep 45
  done
  echo "  waiting 5 minutes for permissions by alias to take effect"
  sleep 300
  for alias in $(terraform -chdir="$dir" output -state="$AWS_RUN_KEYS" -json aliases \
      | python3 -c 'import json,sys; print(" ".join(json.load(sys.stdin)))'); do
    for attempt in $(seq 1 12); do
      aws_key_answers "alias/$alias" && break
      [[ $attempt == 12 ]] && { echo "  alias/$alias still refuses the test user"; return 1; }
      sleep 15
    done
  done
  echo "  keys ready"
}

# One call each key allows the test user: by its usage, as the alias names it.
aws_key_answers() {
  case "$1" in
    alias/tck-rsa|alias/tck-p256|alias/tck-p384)
      aws kms get-public-key --key-id "$1" --query KeyId --output text >/dev/null 2>&1 ;;
    alias/tck-mac)
      aws kms generate-mac --key-id "$1" --mac-algorithm HMAC_SHA_256 --message aGFseXg= \
          --query KeyId --output text >/dev/null 2>&1 ;;
    *)
      aws kms encrypt --key-id "$1" --plaintext aGFseXg= --query KeyId --output text >/dev/null 2>&1 ;;
  esac
}

# Deletes the aliases and schedules the keys for deletion (7 days; KMS doesn't charge for keys pending deletion).
aws_destroy_run_keys() {
  [[ -n "$AWS_RUN_KEYS" && -f "$AWS_RUN_KEYS" ]] || return 0
  local dir="$ROOT/cloud-testing/infra/aws/keys"
  log "Deleting the run's KMS keys"
  if terraform -chdir="$dir" destroy -auto-approve -input=false -state="$AWS_RUN_KEYS" \
      -var "region=$AWS_REGION" -var "run_id=$RUN" >/dev/null; then
    echo "  aliases deleted, keys scheduled for deletion"
    rm -rf "$(dirname "$AWS_RUN_KEYS")"
  else
    echo "  KEYS DESTROY FAILED: terraform -chdir=$dir destroy -state=$AWS_RUN_KEYS -var region=$AWS_REGION -var run_id=$RUN"
    return 1
  fi
}

# Keys pending deletion stay in the tagging index for their 7 days; they are gone for the final check.
aws_not_pending_deletion() {
  local arn
  while read -r arn; do
    [[ -z "$arn" ]] && continue
    if [[ "$arn" == *:key/* && "$(aws kms describe-key --key-id "$arn" --query KeyMetadata.KeyState \
        --output text 2>/dev/null)" == PendingDeletion ]]; then
      continue
    fi
    echo "$arn"
  done
}

# The tck- aliases left in the region: none once the run's keys are gone.
aws_run_key_aliases() {
  aws kms list-aliases --query "Aliases[?starts_with(AliasName, 'alias/tck-')].AliasName" --output text
}

# --- Google Cloud: infra/gcp/run-keys, key rings named halyx-tck-<run id> -----------------------------------------

# Sets GCP_KEY_RING (the global key ring) and GCP_REGIONAL_KEY_RING.
gcp_make_run_keys() {
  log "Creating Cloud KMS keys for this run (TEMP_KEYS=1)"
  local dir="$ROOT/cloud-testing/infra/gcp/run-keys" regional_key
  GCP_RUN_KEYS="$(mktemp -d -t "halyx-$RUN-gcp-keys")/terraform.tfstate"
  terraform -chdir="$dir" init -input=false >/dev/null || return 1
  terraform -chdir="$dir" apply -auto-approve -input=false -state="$GCP_RUN_KEYS" \
      -var "project=$PROJECT" -var "region=$REGION" -var "run_id=$RUN" \
      >/dev/null 2>"$GCP_RUN_KEYS.err" || { sed 's/^/  /' "$GCP_RUN_KEYS.err"; return 1; }
  GCP_KEY_RING="$(terraform -chdir="$dir" output -state="$GCP_RUN_KEYS" -raw global_key_ring)"
  regional_key="$(terraform -chdir="$dir" output -state="$GCP_RUN_KEYS" -raw regional_server_side_key)"
  GCP_REGIONAL_KEY_RING="${regional_key%/cryptoKeys/*}"
  echo "  key rings $GCP_KEY_RING and $GCP_REGIONAL_KEY_RING"
}

# Key rings and keys can't be deleted: destroying the stack destroys every key version, after a day.
gcp_destroy_run_keys() {
  [[ -n "$GCP_RUN_KEYS" && -f "$GCP_RUN_KEYS" ]] || return 0
  local dir="$ROOT/cloud-testing/infra/gcp/run-keys"
  log "Destroying the run's Cloud KMS key versions"
  if terraform -chdir="$dir" destroy -auto-approve -input=false -state="$GCP_RUN_KEYS" \
      -var "project=$PROJECT" -var "region=$REGION" -var "run_id=$RUN" >/dev/null; then
    echo "  every version scheduled for destruction (in a day); the empty key rings stay"
    rm -rf "$(dirname "$GCP_RUN_KEYS")"
  else
    echo "  KEYS DESTROY FAILED: terraform -chdir=$dir destroy -state=$GCP_RUN_KEYS -var project=$PROJECT -var region=$REGION -var run_id=$RUN"
    return 1
  fi
}

# The key versions of the run's keys that are still billed: enabled, disabled or scheduled for destruction count
# until they are destroyed, so only enabled and disabled ones are left behind by mistake.
gcp_live_key_versions() {
  local location key
  for location in global "$REGION"; do
    for key in $("${GCLOUD[@]}" kms keys list --keyring "halyx-tck-$RUN" --location "$location" \
        --format='value(name)' 2>/dev/null); do
      "${GCLOUD[@]}" kms keys versions list --key "$key" --filter='state=ENABLED OR state=DISABLED' \
          --format='value(name)' || return 1
    done
  done
}
