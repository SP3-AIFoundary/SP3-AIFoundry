# SP3 on Google Cloud: deployment assets (EPIC-12, Phase 4)

**Status: written, NOT executed.** No GCP project, Docker daemon or GitHub was available to the author. Read the list of unverified
assumptions at the end, run the validate commands, and send the output back before anything is called "deployed".

## What is here
| Path | Purpose |
|---|---|
| `database/` | Roles, extensions and the database check for Cloud SQL (Phase 2) |
| `terraform/` | Network, Cloud SQL (private IP), documents bucket, Artifact Registry, Secret Manager containers, service accounts, 4 Cloud Run services, alerts, budget |
| `../../.github/workflows/ci.yml` | Build, test, dependency and secret checks on every pull request |
| `../../.github/workflows/deploy.yml` | Image build, scan, publish, staged rollout, rollback |
| `../../sp3-platform-service/Dockerfile` | API and worker image (same image, different settings) |
| `../../sp3-admin-ui/Dockerfile`, `../../sp3-customer-studio-ui/Dockerfile` | nginx images that also forward `/api/` to the API, so the browser sees one origin |

## Architecture in one picture
Browser to UI service (nginx) to API service (Cloud Run) to Cloud SQL (private IP). The worker service (same image, background work only,
internal ingress, always one instance) reads the same database and the documents bucket. Secrets live in Secret Manager; Cloud Run injects
them as environment variables or a mounted file. Nothing secret is in an image, in Terraform state, or in a workflow file.

## Order of work (per environment; staging first)
1. **Project.** Create a separate GCP project per environment, link billing. Install Terraform 1.6 or newer and gcloud.
2. **Terraform.** In `terraform/`: copy `terraform.tfvars.example` to `staging.tfvars`, fill it in (region is your decision G-04), then
   `terraform init`, `terraform validate`, `terraform plan -var-file=staging.tfvars`, review, `terraform apply -var-file=staging.tfvars`.
   The first apply can take 15 to 30 minutes (Cloud SQL). Use a remote state bucket (see `versions.tf`).
3. **Secrets.** Terraform creates three EMPTY secrets (`terraform output secret_names_to_fill`). Generate values and add versions by hand:
   random passwords for `sp3_app` and `sp3_migrator`, and a new RSA private key (PEM, PKCS#8) for token signing. Never reuse local values.
   ```
   openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 | gcloud secrets versions add <prefix>-jwt-private-key --data-file=-
   ```
4. **Database.** Set the `postgres` password, then run `database/01-roles-and-extensions.sql` through the Cloud SQL Auth Proxy (commands in
   that file). Use the SAME two passwords as in step 3.
5. **GitHub.** In the repository settings create the environments `staging` and `production`; on `production` add required reviewers.
   In each environment add these variables (not secrets): `GCP_PROJECT_ID`, `GCP_REGION`, `GCP_WORKLOAD_IDENTITY_PROVIDER`
   (`terraform output workload_identity_provider`), `GCP_DEPLOYER_SERVICE_ACCOUNT` (`terraform output deployer_service_account`),
   optionally `SP3_NAME_PREFIX`.
6. **First deploy.** Run the `deploy` workflow for staging (or push to main). The API starts, runs the Flyway migrations, and must become ready.
7. **Check.** Run `database/02-validate-deployment.sql`; open the Admin UI address from `terraform output`; create the first platform
   administrator as described in the setup notes; send me the outputs.
8. **Production** the same way, in its own project, then `workflow_dispatch` with environment `production` and approve.

## Settings that differ from local development
See `sp3-platform-service/src/main/resources/application-cloud.properties` and `sp3-documentation/EPIC-12-backend-notes.md`.
The service refuses to start with the `cloud` profile if a developer shortcut is still switched on.

## Unverified assumptions (each is a possible first-apply failure; tell me the error text and I fix it)
1. Terraform: I could not run `terraform validate`; argument names follow provider version 6 from memory. Braces and quotes were only checked structurally.
2. Cloud Run addresses: `https://<service>-<project number>.<region>.run.app` is assumed for the UIs' forwarding target and the invitation
   link. Compare `terraform output expected_api_host_used_by_the_uis` with `api_url`; if they differ set `api_host_override`.
3. Database connection: the API connects to the private IP with `sslmode=require` (encrypted, server certificate not verified). The Cloud SQL
   connector library would verify the server and is not included because I could not download it here. Hardening for later.
4. nginx forwards `/api/` with a public DNS resolver (`DNS_RESOLVER`, default 8.8.8.8). If your network blocks it, set another resolver.
5. The metrics export needs an OpenTelemetry collector that receives `SP3_OTLP_METRICS_URL`; none is provisioned. Without it, use the
   built-in Cloud Run and Cloud SQL alerts (defined) and the logs.
6. The API container holds BOTH database passwords (it runs the migrations at start-up). A separate migration job with only the schema-owner
   password is the better design and needs a small code change; listed as a known limitation.
7. GitHub workflows: `npm test -- --no-watch`, the Trivy image and the action versions are untested. Pin actions to commit SHAs after the first green run.
8. An organisation policy that forbids `allUsers` on Cloud Run will block the public services; a load balancer with identity-aware access would be needed (not built).
9. Docker builds were never run here (no Docker daemon): run `docker build` for each image once locally.

## Validate commands to run first
```
terraform -chdir=sp3-deployment/gcp/terraform init -backend=false
terraform -chdir=sp3-deployment/gcp/terraform validate
docker build -t sp3-api:test sp3-platform-service
docker build -t sp3-admin:test sp3-admin-ui
docker build -t sp3-studio:test sp3-customer-studio-ui
```
