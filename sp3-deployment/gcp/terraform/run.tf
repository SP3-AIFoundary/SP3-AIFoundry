# Four Cloud Run services (decisions G-07 and G-11): the API, the worker (same image, background work only), and the two UIs.
# The pipeline updates the image of each service; Terraform ignores image changes so the two do not fight.

locals {
  db_url = "jdbc:postgresql://${google_sql_database_instance.main.private_ip_address}:5432/${local.database_name}?sslmode=require"

  backend_env = {
    SPRING_PROFILES_ACTIVE                     = "cloud"
    SP3_DB_URL                                 = local.db_url
    SP3_DB_USER                                = "sp3_app"
    SP3_MIGRATOR_USER                          = "sp3_migrator"
    SP3_APP_ROLE                               = "sp3_app"
    SP3_DOCUMENTS_GCS_BUCKET                   = google_storage_bucket.documents.name
    SP3_INVITATION_BASE_URL                    = local.invitation_base
    SP3_ENVIRONMENT                            = var.environment
    SP3_OTLP_METRICS_ENABLED                   = tostring(var.otlp_metrics_enabled)
    SP3_OTLP_METRICS_URL                       = var.otlp_metrics_url
    SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE = tostring(var.db_pool_size)
    SP3_JWT_PRIVATE_KEY_FILE                   = "/secrets/jwt/key.pem"
  }

  backend_secret_env = {
    SP3_DB_PASSWORD       = "db_app_password"
    SP3_MIGRATOR_PASSWORD = "db_migrator_password"
  }
}

resource "google_cloud_run_v2_service" "api" {
  name                = local.api_name
  location            = var.region
  ingress             = "INGRESS_TRAFFIC_ALL"
  deletion_protection = var.db_deletion_protection
  labels              = local.labels

  template {
    service_account                  = google_service_account.api.email
    max_instance_request_concurrency = 40
    timeout                          = "120s"
    scaling {
      min_instance_count = var.api_min_instances
      max_instance_count = var.api_max_instances
    }
    vpc_access {
      egress = "PRIVATE_RANGES_ONLY"
      network_interfaces {
        network    = google_compute_network.main.id
        subnetwork = google_compute_subnetwork.run.id
      }
    }
    volumes {
      name = "jwt"
      secret {
        secret = google_secret_manager_secret.platform["jwt_private_key"].secret_id
        items {
          version = "latest"
          path    = "key.pem"
        }
      }
    }
    containers {
      image = var.api_image
      ports {
        container_port = 8080
      }
      resources {
        limits = {
          cpu    = "1"
          memory = "1Gi"
        }
        cpu_idle          = true
        startup_cpu_boost = true
      }
      dynamic "env" {
        for_each = merge(local.backend_env, { SP3_WORKER_ENABLED = "false", SP3_RETENTION_JOB_ENABLED = "false" })
        content {
          name  = env.key
          value = env.value
        }
      }
      dynamic "env" {
        for_each = local.backend_secret_env
        content {
          name = env.key
          value_source {
            secret_key_ref {
              secret  = google_secret_manager_secret.platform[env.value].secret_id
              version = "latest"
            }
          }
        }
      }
      volume_mounts {
        name       = "jwt"
        mount_path = "/secrets/jwt"
      }
      startup_probe {
        http_get {
          path = "/actuator/health/liveness"
        }
        initial_delay_seconds = 10
        period_seconds        = 5
        failure_threshold     = 36 # up to 3 minutes: the first start runs the database migrations
      }
      liveness_probe {
        http_get {
          path = "/actuator/health/liveness"
        }
        period_seconds = 30
      }
    }
  }

  lifecycle {
    ignore_changes = [template[0].containers[0].image, client, client_version]
  }
  depends_on = [google_secret_manager_secret_iam_member.platform, google_storage_bucket_iam_member.documents]
}

resource "google_cloud_run_v2_service" "worker" {
  name                = local.worker_name
  location            = var.region
  ingress             = "INGRESS_TRAFFIC_INTERNAL_ONLY" # nothing calls it; it only polls the database
  deletion_protection = var.db_deletion_protection
  labels              = local.labels

  template {
    service_account = google_service_account.worker.email
    scaling {
      min_instance_count = var.worker_instances
      max_instance_count = var.worker_instances
    }
    vpc_access {
      egress = "PRIVATE_RANGES_ONLY" # only the database goes through the VPC; model providers and Google APIs use the normal internet path
      network_interfaces {
        network    = google_compute_network.main.id
        subnetwork = google_compute_subnetwork.run.id
      }
    }
    volumes {
      name = "jwt"
      secret {
        secret = google_secret_manager_secret.platform["jwt_private_key"].secret_id
        items {
          version = "latest"
          path    = "key.pem"
        }
      }
    }
    containers {
      image = var.api_image
      ports {
        container_port = 8080
      }
      resources {
        limits = {
          cpu    = "1"
          memory = "1Gi"
        }
        cpu_idle = false # CPU stays allocated: the worker polls with no incoming requests
      }
      dynamic "env" {
        for_each = merge(local.backend_env, { SP3_WORKER_ENABLED = "true", SP3_RETENTION_JOB_ENABLED = tostring(var.retention_job_enabled) })
        content {
          name  = env.key
          value = env.value
        }
      }
      dynamic "env" {
        for_each = local.backend_secret_env
        content {
          name = env.key
          value_source {
            secret_key_ref {
              secret  = google_secret_manager_secret.platform[env.value].secret_id
              version = "latest"
            }
          }
        }
      }
      volume_mounts {
        name       = "jwt"
        mount_path = "/secrets/jwt"
      }
      startup_probe {
        http_get {
          path = "/actuator/health/liveness"
        }
        initial_delay_seconds = 10
        period_seconds        = 5
        failure_threshold     = 36
      }
      liveness_probe {
        http_get {
          path = "/actuator/health/liveness"
        }
        period_seconds = 30
      }
    }
  }

  lifecycle {
    ignore_changes = [template[0].containers[0].image, client, client_version]
  }
  depends_on = [google_secret_manager_secret_iam_member.platform, google_storage_bucket_iam_member.documents]
}

resource "google_cloud_run_v2_service" "admin_ui" {
  name                = local.admin_name
  location            = var.region
  ingress             = "INGRESS_TRAFFIC_ALL"
  deletion_protection = var.db_deletion_protection
  labels              = local.labels

  template {
    service_account = google_service_account.admin_ui.email
    scaling {
      min_instance_count = 0
      max_instance_count = var.ui_max_instances
    }
    containers {
      image = var.admin_ui_image
      ports {
        container_port = 8080
      }
      env {
        name  = "API_HOST"
        value = local.api_host
      }
      resources {
        limits = {
          cpu    = "1"
          memory = "256Mi"
        }
      }
      startup_probe {
        http_get {
          path = "/healthz"
        }
      }
    }
  }
  lifecycle {
    ignore_changes = [template[0].containers[0].image, client, client_version]
  }
}

resource "google_cloud_run_v2_service" "studio_ui" {
  name                = local.studio_name
  location            = var.region
  ingress             = "INGRESS_TRAFFIC_ALL"
  deletion_protection = var.db_deletion_protection
  labels              = local.labels

  template {
    service_account = google_service_account.studio_ui.email
    scaling {
      min_instance_count = 0
      max_instance_count = var.ui_max_instances
    }
    containers {
      image = var.studio_ui_image
      ports {
        container_port = 8080
      }
      env {
        name  = "API_HOST"
        value = local.api_host
      }
      resources {
        limits = {
          cpu    = "1"
          memory = "256Mi"
        }
      }
      startup_probe {
        http_get {
          path = "/healthz"
        }
      }
    }
  }
  lifecycle {
    ignore_changes = [template[0].containers[0].image, client, client_version]
  }
}

# The API and both UIs are reachable from the internet: people sign in with the platform's own tokens, and every API call is checked
# server-side. (If an organisation policy forbids public services, put a load balancer with identity-aware access in front; not built.)
resource "google_cloud_run_v2_service_iam_member" "public" {
  for_each = {
    api       = google_cloud_run_v2_service.api.name
    admin_ui  = google_cloud_run_v2_service.admin_ui.name
    studio_ui = google_cloud_run_v2_service.studio_ui.name
  }
  location = var.region
  name     = each.value
  role     = "roles/run.invoker"
  member   = "allUsers"
}
