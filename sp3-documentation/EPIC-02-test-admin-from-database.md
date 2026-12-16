# Creating a platform administrator from the database (local testing)

Script: `sp3-deployment/local/create-platform-admin.sql`. Local development and test databases only.

It stores **no password and no password hash**. It creates the operator as `INVITED` with role `PLATFORM_ADMIN` and one 7-day invitation (only the SHA-256 hash of the
one-time token is stored), and prints the invitation link once. You open the link, choose your own password (12+ characters) and sign in.

```
psql -h localhost -U sp3_migrator -d SP3AIFoundry -v admin_email="you@yourcompany.com" -v admin_name="Your Name" -f sp3-deployment/local/create-platform-admin.sql
```

- Run it as `sp3_migrator` (the schema owner). It also writes one audit row `PLATFORM_ADMIN_CREATED_BY_SQL`.
- Re-running does nothing if a platform operator exists. `-v reissue=1` replaces a lost or expired link while the account has not accepted yet.
- `-v base_url=...` if the portal is not at `http://localhost:4200/accept-invitation`.
- Prerequisite for signing in afterwards: the service runs with `SP3_JWT_PRIVATE_KEY_FILE` set (see `EPIC-01-setup.md`).
- Alternative without SQL: the bootstrap environment variables (`SP3_BOOTSTRAP_ADMIN_*`) in the same setup guide.

Tested on PostgreSQL 16 against migrations V1 to V10: create, re-run, reissue (old link revoked), missing e-mail, e-mail normalised, token hash identical to the application's `TokenHasher`.
Not run through the real accept page, because the authoring environment cannot start the service.
