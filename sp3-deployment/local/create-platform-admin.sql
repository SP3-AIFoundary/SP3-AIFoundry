-- LOCAL DEVELOPMENT / TEST ONLY. Creates the first platform administrator directly in the database.
--
-- No password and no password hash is stored in this file or in the database by this script. It creates the account in
-- state INVITED with a one-time invitation, exactly like the portal's own "Invite an operator" does, and prints the
-- invitation link ONCE to your terminal. Open the link, choose your own password (12+ characters), then sign in.
-- (Nothing is written to the local-invitations folder: only the SHA-256 hash of the token is stored.)
--
-- Run as the schema owner (the application role cannot do this), for example:
--
--   psql -h localhost -U sp3_migrator -d SP3AIFoundry -v admin_email="you@yourcompany.com" -v admin_name="Your Name" -f create-platform-admin.sql
--
-- psql asks for the password (or use the PGPASSWORD environment variable). Safe to re-run: it does nothing if a platform
-- operator already exists. If the printed link expires (7 days) or is lost, re-run the script with
-- -v reissue=1 to replace it (only while the account has not accepted its invitation yet).
-- Optional: -v base_url="http://localhost:4200/accept-invitation" if the portal runs elsewhere.

\set ON_ERROR_STOP on
\if :{?admin_email}
\else
  \echo 'Missing -v admin_email=... (see the header of this file)'
  \quit
\endif
\if :{?admin_name}
\else
  \set admin_name 'Platform administrator'
\endif
\if :{?base_url}
\else
  \set base_url 'http://localhost:4200/accept-invitation'
\endif
\if :{?reissue}
\else
  \set reissue 0
\endif

SELECT lower(btrim(:'admin_email')) AS email_n,
       replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', '') AS tok,
       EXISTS (SELECT 1 FROM identity.users WHERE user_type = 'PLATFORM') AS has_operator,
       EXISTS (SELECT 1 FROM identity.users WHERE user_type = 'PLATFORM' AND status = 'INVITED'
                 AND email = lower(btrim(:'admin_email'))) AS pending_same \gset

\if :has_operator
  \if :reissue
    \if :pending_same
      BEGIN;
      UPDATE identity.invitations i SET status = 'REVOKED', revoked_at = now()
        FROM identity.users u
       WHERE i.user_id = u.user_id AND u.email = :'email_n' AND i.status = 'PENDING';
      INSERT INTO identity.invitations (user_id, tenant_id, token_hash, expires_at)
      SELECT user_id, NULL, encode(sha256(convert_to(:'tok', 'UTF8')), 'hex'), now() + interval '7 days'
        FROM identity.users WHERE email = :'email_n';
      COMMIT;
      \echo
      \echo 'New invitation link (shown once, valid 7 days; the earlier link no longer works):'
      \echo :base_url?token=:tok
    \else
      \echo 'Nothing changed: no not-yet-accepted platform operator with that e-mail exists.'
    \endif
  \else
    \echo 'Nothing changed: a platform operator already exists. Use the portal to invite more operators.'
  \endif
\else
  BEGIN;
  INSERT INTO identity.users (email, display_name, user_type, status)
  VALUES (:'email_n', btrim(:'admin_name'), 'PLATFORM', 'INVITED');

  INSERT INTO identity.platform_user_roles (user_id, role_id)
  SELECT u.user_id, r.role_id
    FROM identity.users u, identity.roles r
   WHERE u.email = :'email_n' AND r.code = 'PLATFORM_ADMIN' AND r.scope = 'PLATFORM' AND r.tenant_id IS NULL;

  INSERT INTO identity.invitations (user_id, tenant_id, token_hash, expires_at)
  SELECT user_id, NULL, encode(sha256(convert_to(:'tok', 'UTF8')), 'hex'), now() + interval '7 days'
    FROM identity.users WHERE email = :'email_n';

  INSERT INTO governance.audit_logs (actor_user_id, action, resource_type, resource_id, outcome, details_json)
  SELECT NULL, 'PLATFORM_ADMIN_CREATED_BY_SQL', 'USER', user_id::text, 'SUCCESS', '{"source":"create-platform-admin.sql"}'::jsonb
    FROM identity.users WHERE email = :'email_n';
  COMMIT;
  \echo
  \echo 'Platform administrator created (status INVITED). Open this link ONCE and choose a password:'
  \echo :base_url?token=:tok
  \echo
  \echo 'The link is shown only here and is valid for 7 days. Clear your terminal when done.'
\endif
