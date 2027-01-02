# One Terraform root per environment. Run it once per environment with its own variable file (see terraform.tfvars.example).
# Staging and production live in SEPARATE projects (requirement R-05): nothing is shared between them.

variable "project_id" {
  description = "GCP project of this environment"
  type        = string
}

variable "region" {
  description = "Region for every regional resource. Choose it for your customers' data residency (decision G-04)."
  type        = string
}

variable "environment" {
  description = "staging or production"
  type        = string
  validation {
    condition     = contains(["dev", "test", "staging", "production"], var.environment)
    error_message = "environment must be dev, test, staging or production."
  }
}

variable "name_prefix" {
  type    = string
  default = "sp3"
}

variable "github_repository" {
  description = "owner/repo allowed to deploy through workload identity federation"
  type        = string
}

# ---- images (first apply uses Google's sample image; the pipeline then deploys the real ones) ----
variable "api_image" {
  type    = string
  default = "us-docker.pkg.dev/cloudrun/container/hello"
}
variable "admin_ui_image" {
  type    = string
  default = "us-docker.pkg.dev/cloudrun/container/hello"
}
variable "studio_ui_image" {
  type    = string
  default = "us-docker.pkg.dev/cloudrun/container/hello"
}

# ---- database ----
variable "db_tier" {
  type    = string
  default = "db-custom-2-7680"
}
variable "db_availability_type" {
  description = "REGIONAL (high availability) for production, ZONAL is acceptable for staging"
  type        = string
  default     = "ZONAL"
}
variable "db_deletion_protection" {
  type    = bool
  default = true
}
variable "db_backup_retention_days" {
  type    = number
  default = 14
}
variable "db_pitr_days" {
  description = "Days of point-in-time recovery logs (1 to 7)"
  type        = number
  default     = 7
}

# ---- documents bucket ----
variable "documents_noncurrent_days" {
  description = "Days after which OLD object versions in the documents bucket are removed. null = keep them (no lifecycle rule). A retention period is a legal decision; it is never defaulted."
  type        = number
  default     = null
}

# ---- scaling ----
variable "api_min_instances" {
  type    = number
  default = 0
}
variable "api_max_instances" {
  type    = number
  default = 5
}
variable "worker_instances" {
  description = "Worker service instances (kept running; it polls the database). 1 is enough to start."
  type        = number
  default     = 1
}
variable "ui_max_instances" {
  type    = number
  default = 3
}
variable "db_pool_size" {
  description = "Connections each API or worker instance may open. Total must stay well below the database max_connections."
  type        = number
  default     = 10
}

# ---- behaviour switches ----
variable "retention_job_enabled" {
  description = "Turn the daily retention purge on in the worker. Only after tenants' retention periods are decided; it deletes nothing for a tenant without a period."
  type        = bool
  default     = false
}
variable "otlp_metrics_enabled" {
  description = "Push metrics to an OpenTelemetry collector. Needs otlp_metrics_url."
  type        = bool
  default     = false
}
variable "otlp_metrics_url" {
  type    = string
  default = ""
}

# ---- custom domains (optional). Without them the services use their run.app addresses. ----
variable "studio_public_url_override" {
  description = "Public https address of the Studio, if a custom domain is mapped (used in invitation links)"
  type        = string
  default     = null
}
variable "api_host_override" {
  description = "Host name the UIs forward /api/ to, if it differs from the run.app address"
  type        = string
  default     = null
}

# ---- cost and alerting (mechanism only; you give the numbers, decision G-12) ----
variable "budget_amount" {
  description = "Monthly budget in budget_currency. null = no budget resource."
  type        = number
  default     = null
}
variable "budget_currency" {
  type    = string
  default = "USD"
}
variable "billing_account_id" {
  description = "Needed only when budget_amount is set"
  type        = string
  default     = null
}
variable "alert_email" {
  description = "Where alert notifications go. null = alert policies are created without a notification channel."
  type        = string
  default     = null
}
variable "alert_latency_p95_ms" {
  type    = number
  default = 5000
}

variable "invitation_ui" {
  description = "Which UI the e-mailed invitation link opens: studio or admin. The platform has ONE invitation base address today (open decision C-14: one link per user type)."
  type        = string
  default     = "studio"
  validation {
    condition     = contains(["studio", "admin"], var.invitation_ui)
    error_message = "invitation_ui must be studio or admin."
  }
}
