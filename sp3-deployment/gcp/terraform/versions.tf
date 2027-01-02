terraform {
  required_version = ">= 1.6"
  required_providers {
    google = {
      source  = "hashicorp/google"
      version = "~> 6.0"
    }
  }
  # State holds resource ids, never secret values (no secret version and no database password is managed here).
  # Use a remote backend for real environments, for example a private bucket created once by hand:
  #   backend "gcs" { bucket = "<state bucket>" prefix = "sp3/<environment>" }
}

provider "google" {
  project = var.project_id
  region  = var.region
}
