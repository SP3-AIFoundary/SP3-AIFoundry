# One service account per deployable (requirement R-06), each with only what it needs.
resource "google_service_account" "api" {
  account_id   = "${local.prefix}-api"
  display_name = "SP3 API (${var.environment})"
  depends_on   = [google_project_service.apis]
}
resource "google_service_account" "worker" {
  account_id   = "${local.prefix}-worker"
  display_name = "SP3 worker (${var.environment})"
  depends_on   = [google_project_service.apis]
}
resource "google_service_account" "admin_ui" {
  account_id   = "${local.prefix}-admin-ui"
  display_name = "SP3 Admin UI (${var.environment})"
  depends_on   = [google_project_service.apis]
}
resource "google_service_account" "studio_ui" {
  account_id   = "${local.prefix}-studio-ui"
  display_name = "SP3 Studio UI (${var.environment})"
  depends_on   = [google_project_service.apis]
}
resource "google_service_account" "deployer" {
  account_id   = "${local.prefix}-deployer"
  display_name = "SP3 deployer for GitHub Actions (${var.environment})"
  depends_on   = [google_project_service.apis]
}

locals {
  backend_accounts = {
    api    = google_service_account.api.email
    worker = google_service_account.worker.email
  }
}

# Documents: only the API (uploads, downloads, permanent deletion) and the worker (reads files to extract text).
resource "google_storage_bucket_iam_member" "documents" {
  for_each = local.backend_accounts
  bucket   = google_storage_bucket.documents.name
  role     = "roles/storage.objectAdmin"
  member   = "serviceAccount:${each.value}"
}

# The three platform secrets, read by API and worker only.
resource "google_secret_manager_secret_iam_member" "platform" {
  for_each = {
    for pair in setproduct(keys(local.backend_accounts), keys(local.secret_ids)) : "${pair[0]}-${pair[1]}" => pair
  }
  secret_id = google_secret_manager_secret.platform[each.value[1]].id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${local.backend_accounts[each.value[0]]}"
}

# Model provider keys: only secrets named <prefix>-provider-* (condition on the secret name).
resource "google_project_iam_member" "provider_secrets" {
  for_each = local.backend_accounts
  project  = var.project_id
  role     = "roles/secretmanager.secretAccessor"
  member   = "serviceAccount:${each.value}"
  condition {
    title       = "provider-secrets-only"
    description = "Only secrets named ${local.prefix}-provider-*"
    expression  = "resource.name.startsWith(\"projects/${local.project_number}/secrets/${local.prefix}-provider-\")"
  }
}

# ---- GitHub Actions deploys without any stored key (workload identity federation) ----
resource "google_iam_workload_identity_pool" "github" {
  workload_identity_pool_id = "${local.prefix}-github"
  display_name              = "GitHub Actions"
  depends_on                = [google_project_service.apis]
}

resource "google_iam_workload_identity_pool_provider" "github" {
  workload_identity_pool_id          = google_iam_workload_identity_pool.github.workload_identity_pool_id
  workload_identity_pool_provider_id = "github"
  display_name                       = "GitHub"
  attribute_mapping = {
    "google.subject"       = "assertion.sub"
    "attribute.repository" = "assertion.repository"
  }
  attribute_condition = "assertion.repository == \"${var.github_repository}\""
  oidc {
    issuer_uri = "https://token.actions.githubusercontent.com"
  }
}

resource "google_service_account_iam_member" "github_can_use_deployer" {
  service_account_id = google_service_account.deployer.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.github.name}/attribute.repository/${var.github_repository}"
}

resource "google_project_iam_member" "deployer_run" {
  project = var.project_id
  role    = "roles/run.developer"
  member  = "serviceAccount:${google_service_account.deployer.email}"
}

resource "google_artifact_registry_repository_iam_member" "deployer_push" {
  repository = google_artifact_registry_repository.images.name
  location   = var.region
  role       = "roles/artifactregistry.writer"
  member     = "serviceAccount:${google_service_account.deployer.email}"
}

# The deployer may start services AS the runtime accounts, and nothing else.
resource "google_service_account_iam_member" "deployer_acts_as" {
  for_each = {
    api       = google_service_account.api.name
    worker    = google_service_account.worker.name
    admin_ui  = google_service_account.admin_ui.name
    studio_ui = google_service_account.studio_ui.name
  }
  service_account_id = each.value
  role               = "roles/iam.serviceAccountUser"
  member             = "serviceAccount:${google_service_account.deployer.email}"
}
