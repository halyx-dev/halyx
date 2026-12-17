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

# Cloud KMS keys for one tier 1 run, as `TEMP_KEYS=1 cloud-testing/scripts/gcp-real-cloud.sh` makes them when the
# long-lived keys (../keys) aren't there. The same keys, in key rings named after the run. The script applies this
# as the test service account, with a state file of the run's own, and destroys it at the run's end.
#
# Key rings and keys can never be deleted: destroying this destroys every key version, and leaves the empty key rings
# and keys behind, which cost nothing. Versions are destroyed after a day, the shortest Cloud KMS allows, and billed
# until then.
#
# The test service account needs Cloud KMS Admin and Cloud KMS CryptoKey Operator on the project; see
# docs/cloud-testing/gcp.md. The Secret Manager and Parameter Manager service agents must exist: a project Owner
# creates them once, with `gcloud beta services identity create --service=<service>`.

terraform {
  required_version = ">= 1.5"
  required_providers {
    google = {
      source  = "hashicorp/google"
      version = "~> 6.0"
    }
  }
}

variable "project" {
  type = string
}

variable "region" {
  type = string
}

variable "run_id" {
  type = string
}

provider "google" {
  project = var.project
  region  = var.region
}

locals {
  # As in ../keys: the tests use a key store with the prefix tck-, so the kits' own names find these.
  keys = {
    "tck-data"        = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-other"       = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-disposable"  = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-server-side" = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-blobs"       = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-fields"      = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-parameters"  = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-tenant-a"    = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-tenant-b"    = { purpose = "ENCRYPT_DECRYPT", algorithm = "GOOGLE_SYMMETRIC_ENCRYPTION" }
    "tck-rsa"         = { purpose = "ASYMMETRIC_SIGN", algorithm = "RSA_SIGN_PKCS1_2048_SHA256" }
    "tck-rsa-pss"     = { purpose = "ASYMMETRIC_SIGN", algorithm = "RSA_SIGN_PSS_2048_SHA256" }
    "tck-p256"        = { purpose = "ASYMMETRIC_SIGN", algorithm = "EC_SIGN_P256_SHA256" }
    "tck-p384"        = { purpose = "ASYMMETRIC_SIGN", algorithm = "EC_SIGN_P384_SHA384" }
    "tck-mac"         = { purpose = "MAC", algorithm = "HMAC_SHA256" }
  }
  ring = "halyx-tck-${var.run_id}"
}

resource "google_kms_key_ring" "global" {
  name     = local.ring
  location = "global"
}

resource "google_kms_key_ring" "regional" {
  name     = local.ring
  location = var.region
}

resource "google_kms_crypto_key" "this" {
  for_each                   = local.keys
  name                       = each.key
  key_ring                   = google_kms_key_ring.global.id
  purpose                    = each.value.purpose
  destroy_scheduled_duration = "86400s"
  labels                     = { halyx-test = var.run_id }
  version_template {
    algorithm = each.value.algorithm
  }
}

resource "google_kms_crypto_key" "regional_server_side" {
  name                       = "tck-server-side"
  key_ring                   = google_kms_key_ring.regional.id
  purpose                    = "ENCRYPT_DECRYPT"
  destroy_scheduled_duration = "86400s"
  labels                     = { halyx-test = var.run_id }
}

# --- the services that encrypt with tck-server-side -----------------------------------------------------------------

data "google_project" "this" {}

data "google_storage_project_service_account" "gcs" {}

locals {
  secretmanager    = "serviceAccount:service-${data.google_project.this.number}@gcp-sa-secretmanager.iam.gserviceaccount.com"
  parametermanager = "serviceAccount:service-${data.google_project.this.number}@gcp-sa-pm.iam.gserviceaccount.com"
}

resource "google_kms_crypto_key_iam_member" "global_server_side" {
  for_each      = { secretmanager = local.secretmanager, parametermanager = local.parametermanager }
  crypto_key_id = google_kms_crypto_key.this["tck-server-side"].id
  role          = "roles/cloudkms.cryptoKeyEncrypterDecrypter"
  member        = each.value
}

resource "google_kms_crypto_key_iam_member" "regional_server_side" {
  for_each      = { gcs = data.google_storage_project_service_account.gcs.member, parametermanager = local.parametermanager }
  crypto_key_id = google_kms_crypto_key.regional_server_side.id
  role          = "roles/cloudkms.cryptoKeyEncrypterDecrypter"
  member        = each.value
}

output "global_key_ring" {
  description = "The key store location for the key tests"
  value       = google_kms_key_ring.global.id
}

output "server_side_key" {
  description = "For Secret Manager and global parameters"
  value       = google_kms_crypto_key.this["tck-server-side"].id
}

output "regional_server_side_key" {
  description = "For the run's bucket and regional parameters"
  value       = google_kms_crypto_key.regional_server_side.id
}
