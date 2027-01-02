data "google_project" "this" {}

locals {
  prefix          = "${var.name_prefix}-${var.environment}"
  project_number  = data.google_project.this.number
  api_name        = "${local.prefix}-api"
  worker_name     = "${local.prefix}-worker"
  admin_name      = "${local.prefix}-admin-ui"
  studio_name     = "${local.prefix}-studio-ui"
  run_domain      = "${var.region}.run.app"
  # ASSUMPTION (check after the first apply with `terraform output`): Cloud Run gives every service the stable address
  # https://<service>-<project number>.<region>.run.app. Custom domains override it with the two *_override variables.
  api_host        = coalesce(var.api_host_override, "${local.api_name}-${local.project_number}.${local.run_domain}")
  studio_url      = coalesce(var.studio_public_url_override, "https://${local.studio_name}-${local.project_number}.${local.run_domain}")
  admin_url       = "https://${local.admin_name}-${local.project_number}.${local.run_domain}"
  invitation_base = "${var.invitation_ui == "studio" ? local.studio_url : local.admin_url}/accept-invitation"
  database_name   = "SP3AIFoundry"
  labels          = { application = "sp3", environment = var.environment }
}

resource "google_project_service" "apis" {
  for_each = toset([
    "run.googleapis.com",
    "sqladmin.googleapis.com",
    "secretmanager.googleapis.com",
    "artifactregistry.googleapis.com",
    "compute.googleapis.com",
    "servicenetworking.googleapis.com",
    "iam.googleapis.com",
    "iamcredentials.googleapis.com",
    "monitoring.googleapis.com",
    "logging.googleapis.com",
    "billingbudgets.googleapis.com",
    "cloudresourcemanager.googleapis.com",
  ])
  service            = each.value
  disable_on_destroy = false
}

# ---------------------------------------------------------------- network: private database access
resource "google_compute_network" "main" {
  name                    = "${local.prefix}-network"
  auto_create_subnetworks = false
  depends_on              = [google_project_service.apis]
}

resource "google_compute_subnetwork" "run" {
  name                     = "${local.prefix}-run"
  network                  = google_compute_network.main.id
  region                   = var.region
  ip_cidr_range            = "10.20.0.0/24"
  private_ip_google_access = true
}

resource "google_compute_global_address" "private_services" {
  name          = "${local.prefix}-private-services"
  purpose       = "VPC_PEERING"
  address_type  = "INTERNAL"
  prefix_length = 20
  network       = google_compute_network.main.id
}

resource "google_service_networking_connection" "private_services" {
  network                 = google_compute_network.main.id
  service                 = "servicenetworking.googleapis.com"
  reserved_peering_ranges = [google_compute_global_address.private_services.name]
}

# ---------------------------------------------------------------- database (Cloud SQL, private IP only)
resource "google_sql_database_instance" "main" {
  name                = "${local.prefix}-db"
  region              = var.region
  database_version    = "POSTGRES_16"
  deletion_protection = var.db_deletion_protection

  settings {
    tier              = var.db_tier
    availability_type = var.db_availability_type
    disk_autoresize   = true
    user_labels       = local.labels

    ip_configuration {
      ipv4_enabled    = false
      private_network = google_compute_network.main.id
      ssl_mode        = "ENCRYPTED_ONLY"
    }
    backup_configuration {
      enabled                        = true
      point_in_time_recovery_enabled = true
      transaction_log_retention_days = var.db_pitr_days
      backup_retention_settings {
        retained_backups = var.db_backup_retention_days
      }
    }
    maintenance_window {
      day  = 7
      hour = 3
    }
    insights_config {
      query_insights_enabled = true
    }
    database_flags {
      name  = "log_min_duration_statement"
      value = "1000"
    }
  }
  depends_on = [google_service_networking_connection.private_services, google_project_service.apis]
}
# The database, the roles sp3_app and sp3_migrator, and the extensions are created by sp3-deployment/gcp/database/01-roles-and-extensions.sql,
# run once by an administrator. Terraform does not manage database users, so no database password ever enters the Terraform state.

# ---------------------------------------------------------------- documents bucket
resource "google_storage_bucket" "documents" {
  name                        = "${var.project_id}-${local.prefix}-documents"
  location                    = var.region
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"
  force_destroy               = false
  labels                      = local.labels

  versioning {
    enabled = true
  }

  dynamic "lifecycle_rule" {
    for_each = var.documents_noncurrent_days == null ? [] : [var.documents_noncurrent_days]
    content {
      condition {
        days_since_noncurrent_time = lifecycle_rule.value
        with_state                 = "ARCHIVED"
      }
      action {
        type = "Delete"
      }
    }
  }
  depends_on = [google_project_service.apis]
}

# ---------------------------------------------------------------- images
resource "google_artifact_registry_repository" "images" {
  repository_id = "${local.prefix}-images"
  location      = var.region
  format        = "DOCKER"
  labels        = local.labels
  depends_on    = [google_project_service.apis]
}

# ---------------------------------------------------------------- secrets (containers only: values are added by hand, never by Terraform)
locals {
  secret_ids = {
    db_app_password      = "${local.prefix}-db-app-password"
    db_migrator_password = "${local.prefix}-db-migrator-password"
    jwt_private_key      = "${local.prefix}-jwt-private-key"
  }
}

resource "google_secret_manager_secret" "platform" {
  for_each  = local.secret_ids
  secret_id = each.value
  labels    = local.labels
  replication {
    auto {}
  }
  depends_on = [google_project_service.apis]
}
# Model provider keys are ALSO Secret Manager secrets, created by hand and named  <prefix>-provider-<anything>  (for example
# sp3-production-provider-openai). A tenant's model configuration refers to them as projects/<project>/secrets/<name>.
