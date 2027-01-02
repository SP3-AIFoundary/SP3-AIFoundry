# Alerts and budget (requirements R-09 and R-10). Thresholds are starting points; the business decides the real ones (G-12).
resource "google_monitoring_notification_channel" "email" {
  count        = var.alert_email == null ? 0 : 1
  display_name = "SP3 ${var.environment} alerts"
  type         = "email"
  labels       = { email_address = var.alert_email }
  depends_on   = [google_project_service.apis]
}

locals {
  channels = [for c in google_monitoring_notification_channel.email : c.id]
}

resource "google_monitoring_alert_policy" "api_5xx" {
  display_name          = "SP3 ${var.environment}: API server errors"
  combiner              = "OR"
  notification_channels = local.channels
  conditions {
    display_name = "5xx responses above 0.1 per second for 5 minutes"
    condition_threshold {
      filter          = "resource.type=\"cloud_run_revision\" AND resource.labels.service_name=\"${local.api_name}\" AND metric.type=\"run.googleapis.com/request_count\" AND metric.labels.response_code_class=\"5xx\""
      comparison      = "COMPARISON_GT"
      threshold_value = 0.1
      duration        = "300s"
      aggregations {
        alignment_period     = "60s"
        per_series_aligner   = "ALIGN_RATE"
        cross_series_reducer = "REDUCE_SUM"
      }
    }
  }
  depends_on = [google_project_service.apis]
}

resource "google_monitoring_alert_policy" "api_latency" {
  display_name          = "SP3 ${var.environment}: API slow responses"
  combiner              = "OR"
  notification_channels = local.channels
  conditions {
    display_name = "95th percentile latency above ${var.alert_latency_p95_ms} ms for 10 minutes"
    condition_threshold {
      filter          = "resource.type=\"cloud_run_revision\" AND resource.labels.service_name=\"${local.api_name}\" AND metric.type=\"run.googleapis.com/request_latencies\""
      comparison      = "COMPARISON_GT"
      threshold_value = var.alert_latency_p95_ms
      duration        = "600s"
      aggregations {
        alignment_period     = "60s"
        per_series_aligner   = "ALIGN_PERCENTILE_95"
        cross_series_reducer = "REDUCE_MAX"
      }
    }
  }
  depends_on = [google_project_service.apis]
}

resource "google_monitoring_alert_policy" "database_cpu" {
  display_name          = "SP3 ${var.environment}: database CPU"
  combiner              = "OR"
  notification_channels = local.channels
  conditions {
    display_name = "CPU above 80% for 10 minutes"
    condition_threshold {
      filter          = "resource.type=\"cloudsql_database\" AND resource.labels.database_id=\"${var.project_id}:${google_sql_database_instance.main.name}\" AND metric.type=\"cloudsql.googleapis.com/database/cpu/utilization\""
      comparison      = "COMPARISON_GT"
      threshold_value = 0.8
      duration        = "600s"
      aggregations {
        alignment_period   = "60s"
        per_series_aligner = "ALIGN_MEAN"
      }
    }
  }
  depends_on = [google_project_service.apis]
}

resource "google_monitoring_alert_policy" "database_disk" {
  display_name          = "SP3 ${var.environment}: database disk"
  combiner              = "OR"
  notification_channels = local.channels
  conditions {
    display_name = "Disk above 80%"
    condition_threshold {
      filter          = "resource.type=\"cloudsql_database\" AND resource.labels.database_id=\"${var.project_id}:${google_sql_database_instance.main.name}\" AND metric.type=\"cloudsql.googleapis.com/database/disk/utilization\""
      comparison      = "COMPARISON_GT"
      threshold_value = 0.8
      duration        = "300s"
      aggregations {
        alignment_period   = "60s"
        per_series_aligner = "ALIGN_MEAN"
      }
    }
  }
  depends_on = [google_project_service.apis]
}

resource "google_monitoring_alert_policy" "worker_down" {
  display_name          = "SP3 ${var.environment}: worker not running"
  combiner              = "OR"
  notification_channels = local.channels
  conditions {
    display_name = "No worker instance for 5 minutes"
    condition_absent {
      filter   = "resource.type=\"cloud_run_revision\" AND resource.labels.service_name=\"${local.worker_name}\" AND metric.type=\"run.googleapis.com/container/instance_count\""
      duration = "300s"
      aggregations {
        alignment_period   = "60s"
        per_series_aligner = "ALIGN_MEAN"
      }
    }
  }
  depends_on = [google_project_service.apis]
}

# Alerts on the service's own queue metrics (sp3.ingestion.jobs.oldest.due.seconds, sp3.*.failed.last.hour ...) are NOT defined here:
# they need the OpenTelemetry collector that receives SP3_OTLP_METRICS_URL, and the exact metric names Google shows for it.
# Add them after the first metrics arrive (Monitoring > Metrics explorer); docs: sp3-documentation/EPIC-12-monitoring-and-cost.md.

resource "google_billing_budget" "monthly" {
  count           = var.budget_amount == null ? 0 : 1
  billing_account = var.billing_account_id
  display_name    = "SP3 ${var.environment} monthly budget"

  budget_filter {
    projects = ["projects/${local.project_number}"]
  }
  amount {
    specified_amount {
      currency_code = var.budget_currency
      units         = tostring(floor(var.budget_amount))
    }
  }
  threshold_rules {
    threshold_percent = 0.5
  }
  threshold_rules {
    threshold_percent = 0.9
  }
  threshold_rules {
    threshold_percent = 1.0
  }
  all_updates_rule {
    monitoring_notification_channels = local.channels
    disable_default_iam_recipients   = false
  }
  depends_on = [google_project_service.apis]
}
