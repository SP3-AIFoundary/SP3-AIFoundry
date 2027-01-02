output "api_url" {
  value = google_cloud_run_v2_service.api.uri
}
output "admin_ui_url" {
  value = google_cloud_run_v2_service.admin_ui.uri
}
output "studio_ui_url" {
  value = google_cloud_run_v2_service.studio_ui.uri
}
output "expected_api_host_used_by_the_uis" {
  description = "Must equal the host of api_url; if not, set api_host_override"
  value       = local.api_host
}
output "artifact_registry" {
  value = "${var.region}-docker.pkg.dev/${var.project_id}/${google_artifact_registry_repository.images.repository_id}"
}
output "documents_bucket" {
  value = google_storage_bucket.documents.name
}
output "database_instance" {
  value = google_sql_database_instance.main.name
}
output "database_private_ip" {
  value = google_sql_database_instance.main.private_ip_address
}
output "deployer_service_account" {
  value = google_service_account.deployer.email
}
output "workload_identity_provider" {
  description = "Value for the GitHub variable GCP_WORKLOAD_IDENTITY_PROVIDER"
  value       = google_iam_workload_identity_pool_provider.github.name
}
output "secret_names_to_fill" {
  description = "Add a version to each of these by hand (never through Terraform)"
  value       = [for s in google_secret_manager_secret.platform : s.secret_id]
}
