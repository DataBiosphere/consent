# BFF Session Role Runbook

## Status

[DT-4507](https://broadworkbench.atlassian.net/browse/DT-4507). In progress. Dev, staging and
prod have the role and the secret (2026-12-07), and the role cannot make objects in `public`
(2026-12-08). The checks after the deployment are not done.
Record each environment in [Results](#results).

Do this procedure in each environment before the search table of
[`elasticsearch-to-postgresql-plan.md`](elasticsearch-to-postgresql-plan.md) goes to production. Do it
again after a restore of an instance from a backup that was taken before the role existed, and for a
new instance. Roles, grants and password hashes are part of the instance data.

## Summary

The DUOS BFF (the Node server in duos-ui) keeps its sessions in the consent database. It signs in
with the `consent` role, which owns the consent tables. Thus the BFF connection can read the consent
data, and it will have full rights on the search table.

This runbook makes a role for the BFF only, `duos_bff`, with these privileges:

| Object | Privileges | Why |
| --- | --- | --- |
| Database `consent` | `CONNECT` | Login |
| Schema `consent` | `USAGE` | The tables are in this schema on the Cloud SQL instances |
| `user_sessions` | `SELECT`, `INSERT`, `UPDATE`, `DELETE` | The session store |
| `user_session_audit` | `SELECT`, `INSERT`, `UPDATE` | The triggers on `user_sessions` run with the rights of the caller, and logout sets `end_reason` directly |

The role has no access to the other tables. A new table gives it no access, because no default
privileges name the role.

Three facts are not obvious:

- **`search_path`.** The BFF and the trigger functions use table names without a schema. For the
  `consent` role, the default `search_path` (`"$user", public`) finds the schema `consent`. For
  `duos_bff` it does not, so the procedure sets `search_path` on the role. The path holds `consent`
  and `pg_temp` only. A name on the path is trusted, so step 9 checks that the role cannot make
  objects in `consent`.
- **Make the role with SQL.** Do not add the user on the instance's **Users** page or with
  `gcloud sql users create`. That method can make the role a member of `cloudsqlsuperuser`.
- **The grants are for full tables, not for columns.** The SQL of the BFF needs fewer columns:
  `INSERT (sid, sess, expire)` and `UPDATE (sess, expire)` on `user_sessions`, and three inserted
  and four updated columns on `user_session_audit`. Column grants are a possible later change. They
  do not protect the audit rows, because the triggers need `UPDATE` on them with the rights of the
  BFF.

The password is set with `psql`'s `\password` command, as in
[`consent-role-scram-password-plan.md`](consent-role-scram-password-plan.md). The `psql` client makes
the SCRAM hash, and only the hash goes to the server. The password is never part of a statement.

The purge jobs of [`bff-session-purge-jobs-runbook.md`](bff-session-purge-jobs-runbook.md) run as
`consent`. This runbook does not change them.

## What You Need

- `gcloud`, with permission to create Secret Manager secrets and to read the logs in the project
- `jq` and `openssl`
- The tools of [`consent-role-scram-password-plan.md`](consent-role-scram-password-plan.md):
  `docker` for the Cloud SQL Auth Proxy, and `psql` with libpq 16 or later
- `kubectl` and the VPN, for the checks in [Deployment](#deployment)
- The password of the `consent` role, from the secret `consent-postgres-creds`

This runbook uses placeholders: `<env>` (dev, staging or prod), `<project>` (GCP project),
`<instance>` (Cloud SQL instance of the consent database) and `<namespace>` (Kubernetes namespace).

The proxy is the method for all three environments. It connected to dev and to prod from a laptop
on 2026-12-07, and the SCRAM plan records a prod run on 2026-10-14. If the proxy cannot connect,
stop. Find the cause in the proxy logs, as the note in step 1 tells you.

Do not copy the output of a command into a ticket, a pull request or the Results table. Record the
result and the date only.

## Procedure

Do one environment at a time: dev, then staging, then prod. Dev already has steps 4 and 5: see
[Dev only](#dev-only-the-correction-of-steps-4-and-5). Before you start staging, do
[Check the BFF operations](#check-the-bff-operations) on dev. If it finds an absent grant, add the
grant to step 5 first.

1. **Start the proxy.** Do step 2 of the SCRAM plan. It gives you a proxy on `127.0.0.1:5434`.

   A container ID from `docker run` does not show that the proxy can connect. If `psql` in step 2
   fails with `server closed the connection unexpectedly`, read the cause with
   `docker logs --tail 10 scram-proxy`. The SCRAM plan gives the correction for `403` (the mounted
   credentials file belongs to a different account) and for `invalid_rapt`. For `invalid_rapt`,
   `gcloud auth login <account>` can use the stored credentials again: add `--force`.

2. **Open a session as `consent`.** In terminal A:

   ```shell
   export PGPASSWORD="$(gcloud --project <project> secrets versions access latest --secret=consent-postgres-creds | jq -r .password)"
   CONN="host=127.0.0.1 port=5434 dbname=consent sslmode=disable"
   psql -X "$CONN user=consent"
   ```

   A prompt of `psql` shows that the proxy connects. Do steps 3 to 5, 7 and 9 in this session.

3. **Check the schema and the settings.** Expect two rows with `consent` in `schemaname` and in
   `tableowner`:

   ```sql
   SELECT schemaname, tablename, tableowner FROM pg_tables
    WHERE tablename IN ('user_sessions', 'user_session_audit');
   ```

   If `schemaname` is different, use that schema name in steps 5 and 9 and in
   [Rollback](#rollback). If `tableowner` is not `consent`, stop: find the owner before you continue.

   Then run the two commands. Expect `scram-sha-256` and `none`:

   ```sql
   SHOW password_encryption;
   SHOW log_statement;
   ```

   `psql` uses `password_encryption` when it makes the hash in step 7. If it is not `scram-sha-256`,
   run `SET password_encryption = 'scram-sha-256';` in this session. If `log_statement` is not
   `none`, the server log gets the statements of this runbook. They hold no password, but tell the
   team.

4. **Make the role, with no password.** A role with no password cannot log in with a password.

   ```sql
   CREATE ROLE duos_bff LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
   ```

5. **Give the privileges.** The table names have the schema from step 3.

   ```sql
   GRANT CONNECT ON DATABASE consent TO duos_bff;
   GRANT USAGE ON SCHEMA consent TO duos_bff;
   ALTER ROLE duos_bff IN DATABASE consent SET search_path = consent, pg_temp;
   GRANT SELECT, INSERT, UPDATE, DELETE ON consent.user_sessions TO duos_bff;
   GRANT SELECT, INSERT, UPDATE ON consent.user_session_audit TO duos_bff;
   ```

6. **Make the secret.** First look at the settings of the secret that exists:

   ```shell
   gcloud secrets describe consent-postgres-creds --project <project>
   gcloud secrets get-iam-policy consent-postgres-creds --project <project>
   ```

   Then, in terminal B, make the secret with a new random password. The password goes from `openssl`
   to the secret, and it is not shown:

   ```shell
   printf '{"username":"duos_bff","password":"%s"}' "$(openssl rand -hex 32)" \
     | gcloud secrets create duos-bff-postgres-creds --project <project> --data-file=-
   ```

   If `describe` showed a replication policy that is not automatic, add the same
   `--replication-policy` and `--locations` flags to the command. If `get-iam-policy` showed
   bindings, give the new secret the same bindings. No bindings mean that the access comes from the
   project.

   If the secret already exists (for example after a restore of the instance), do not make it
   again.

   Then check the content of the secret. This command shows no password. It must print `true`:

   ```shell
   gcloud --project <project> secrets versions access latest --secret=duos-bff-postgres-creds \
     | jq -e '.username == "duos_bff" and (.password | type == "string" and length >= 32)'
   ```

   Use a different password in each environment. The DUOS chart reads the keys `username` and
   `password` only. The instance name is not necessary: the chart has it in its values.

7. **Set the password.** Do this only after the check of step 6 printed `true`. Copy the password
   from the secret to the clipboard, for example on macOS:
   `gcloud --project <project> secrets versions access latest --secret=duos-bff-postgres-creds | jq -j .password | pbcopy`.
   In the session of terminal A, run the command below and paste the password at both prompts:

   ```sql
   \password duos_bff
   ```

8. **Check the login, the limits and the writes of the role.** In terminal B:

   ```shell
   export PGPASSWORD="$(gcloud --project <project> secrets versions access latest --secret=duos-bff-postgres-creds | jq -r .password)"
   CONN="host=127.0.0.1 port=5434 dbname=consent sslmode=disable"
   psql -X -w "$CONN user=duos_bff require_auth=scram-sha-256" -tAc "SELECT current_user, count(*) FROM user_sessions"
   psql -X -w "$CONN user=duos_bff" -tAc "SELECT count(*) FROM users"
   ```

   The first command must print `duos_bff` and a number. It shows that the password in the secret
   is correct, that the hash is SCRAM, and that `search_path` finds the table. The second command
   must fail with `permission denied for table users`.

   Then check the writes. This transaction runs the statements of the session store and of logout,
   with their triggers, and then removes its changes:

   ```shell
   psql -X -w -v ON_ERROR_STOP=1 "$CONN user=duos_bff" <<'SQL'
   BEGIN;
   INSERT INTO user_sessions (sid, sess, expire)
     VALUES ('runbook-check', '{"cookie":{}}', NOW() + interval '1 minute');
   UPDATE user_sessions
      SET sess = '{"cookie":{},"__fastifySessionMetadata":{"generation":"runbook-check-2"}}'
    WHERE sid = 'runbook-check';
   UPDATE user_session_audit SET end_reason = 'logout'
    WHERE sid_hash = encode(sha256('runbook-check'::bytea), 'hex') AND ended_at IS NULL;
   DELETE FROM user_sessions WHERE sid = 'runbook-check';
   SELECT end_reason, ended_at IS NOT NULL AS ended FROM user_session_audit
    WHERE sid_hash = encode(sha256('runbook-check'::bytea), 'hex') ORDER BY id;
   ROLLBACK;
   SQL
   ```

   Expect `INSERT 0 1`, `UPDATE 1`, `UPDATE 1`, `DELETE 1`, then two rows, then `ROLLBACK`. The two
   rows must be `rotated | t` and `logout | t`. They show that the rotation trigger closed the first
   audit row, and that the delete trigger closed the second one and kept the logout reason. An
   error stops the command. An error that names `user_session_audit` means that a grant of step 5
   is absent.

9. **Check the effective access.** In the session of terminal A, run the query. It finds each
   table, view and foreign table on which the role has a table privilege or a column privilege.
   Expect two rows only: `consent.user_sessions` and `consent.user_session_audit`.

   ```sql
   SELECT n.nspname, c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname NOT IN ('pg_catalog', 'information_schema') AND c.relkind IN ('r','v','m','p','f')
      AND (has_table_privilege('duos_bff', c.oid, 'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER')
           OR has_any_column_privilege('duos_bff', c.oid, 'SELECT, INSERT, UPDATE, REFERENCES'));
   ```

   Each other row is a grant to `duos_bff` or to `PUBLIC`. Read each one. If it gives access to
   consent data, stop. A view of an extension is not a problem: record its name.

   Then check the attributes and the memberships of the role. Expect one row with `f` in each
   column, and then no rows:

   ```sql
   SELECT rolsuper, rolcreaterole, rolcreatedb, rolinherit, rolreplication, rolbypassrls
     FROM pg_roles WHERE rolname = 'duos_bff';
   SELECT r.rolname FROM pg_auth_members m JOIN pg_roles r ON r.oid = m.roleid
    WHERE m.member = 'duos_bff'::regrole;
   ```

   Then check the schemas. Expect `true`, `false`, `false`:

   ```sql
   SELECT has_schema_privilege('duos_bff', 'consent', 'USAGE') AS schema_usage,
          has_schema_privilege('duos_bff', 'consent', 'CREATE') AS create_in_consent,
          has_schema_privilege('duos_bff', 'public', 'CREATE') AS create_in_public;
   ```

   If `create_in_consent` is `true`, stop. The role can then put an object in front of a table
   name that the BFF trusts.

   If `create_in_public` is `true`, the cause is an old default: each role (`PUBLIC`) can make
   objects in the schema `public`. A database that started before PostgreSQL 15 keeps that
   default through an upgrade. The `consent` role has `public` on its `search_path`. Thus a
   function that `duos_bff` makes in `public` can run with the rights of `consent`, when its name
   and argument types agree with a call in a Consent query. Remove the privilege, then run the
   query above again and expect `false`:

   ```sql
   REVOKE CREATE ON SCHEMA public FROM PUBLIC;
   ```

   The statement removes the privilege from each role that has it only through `PUBLIC`. The
   Consent tables are in the schema `consent`, so Consent does not need it. If `REVOKE` gives a
   warning that no privileges were removed, the session is not the owner of the schema. Stop
   and find the owner with `\dn+ public`.

   Last, look for functions that run with the rights of their owner. Each role can call them.
   Expect no rows. If there are rows, read each function before you continue:

   ```sql
   SELECT n.nspname, p.proname FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
    WHERE p.prosecdef AND n.nspname NOT IN ('pg_catalog', 'information_schema');
   ```

10. **Check the logs.** `\password` sends only the hash, so no log can hold the password. This
    command counts the log entries that hold a password statement for the role. Expect `0`. It
    counts only, because an entry can hold the hash.

    ```shell
    gcloud logging read 'resource.type="cloudsql_database"
      AND resource.labels.database_id="<project>:<instance>"
      AND textPayload:"duos_bff" AND textPayload:"PASSWORD '"'"'"' \
      --project <project> --freshness=3h --format='value(insertId)' | wc -l
    ```

    If the count is not `0`, the instance logs statements. Read the entries in the Logs Explorer,
    and tell the team.

11. **Clean up:** close the two sessions, `docker rm -f scram-proxy`, `unset PGPASSWORD` in the two
    terminals, and clear the clipboard.

### Dev only: the correction of steps 4 and 5

Dev got an older form of steps 4 and 5 on 2026-12-04, before this runbook existed. The older form
put `public` on the `search_path`, and it gave the role `USAGE` on the schema `public`. On
2026-12-07, these statements made dev agree with step 5:

```sql
ALTER ROLE duos_bff IN DATABASE consent SET search_path = consent, pg_temp;
REVOKE USAGE ON SCHEMA public FROM duos_bff;
```

Dev then got steps 6 to 11 on 2026-12-07. Step 7 set the password of the role from the secret.

## Deployment

terra-helmfile gives the BFF its credential. In `values/app/duos/live.yaml.gotmpl`, the entries
`db_user` and `db_password` must read the secret `duos-bff-postgres-creds`. That file applies to dev,
staging and prod together. Merge the change only after the role and the secret exist in all three
environments.

The cluster must also be able to read the new secret. After each environment deploys, check the
`ExternalSecret` of DUOS, then the rollout:

```shell
kubectl -n <namespace> get externalsecret duos-env-secrets
kubectl -n <namespace> rollout status deployment/<duos deployment> --timeout=540s
```

The `READY` column must show `True`. If it does not, read the condition with `kubectl describe`.
The cause can be an absent secret, an absent key, or no access of the secret store to
`duos-bff-postgres-creds`.

Then run the DUOS pod test from step 7 of the SCRAM plan. It must print `OK` with
`current_user` = `duos_bff`. That test uses one pod. The deployment has three, so run it for each
pod (`kubectl -n <namespace> get pods`, then `kubectl exec <pod>` in place of `deploy/…`).

### Check the BFF operations

Do this one time, on dev, after the dev procedure and before the staging procedure. It does not
need the deployment. The deployed environments have `bffEnabled` = `false`, so their sign-in
routes are off. Run the BFF on your laptop against the dev database. `DEVNOTES.md` in duos-ui
gives the full procedure, in "Method 1", step 3, row "Remote dev database". Two settings are
necessary:

- `DUOS_DB_USER` and `DUOS_DB_PASSWORD` in `.env.local` hold the values of
  `duos-bff-postgres-creds`.
- `bffEnabled` is `true` in the local `public/config.json`. With `false`, the server does not make
  the sign-in routes, and the test shows nothing.

Start the proxy and the BFF from the duos-ui directory. Do the one-time prerequisites of
"Method 4" in `DEVNOTES.md` first. The proxy of the compose file uses host port 5432, so stop a
local Consent stack that holds that port.

```shell
docker compose --env-file .env.local -f docker-compose.yaml -f docker-compose.cloudsql.yaml up -d cloudsql-proxy
docker compose --env-file .env.local -f docker-compose.yaml -f docker-compose.cloudsql.yaml ps cloudsql-proxy
pnpm run start:bff
```

The `ps` command must show `healthy` before you start the BFF. After the check, stop the proxy
with the first command, with `stop cloudsql-proxy` in place of `up -d cloudsql-proxy`.

Then:

1. Sign in. A failure here that names `user_session_audit` means that a grant of step 5 is absent.
2. Use the application until the session rotates, or sign in a second time.
3. Log out.
4. As `consent`, read your newest audit rows. Expect the newest row with `end_reason` = `logout`.
   The value `expired` in a row that ended at your logout means that the logout update failed.

   ```sql
   SELECT created_at, ended_at, end_reason FROM consent.user_session_audit
    WHERE user_email = '<your email>' ORDER BY id DESC LIMIT 3;
   ```

5. Put the `consent` values back into `.env.local`.

### Check the search table

When the search table exists in dev or staging, connect as `duos_bff` (step 8) and run a `SELECT` on
it. It must fail with `permission denied`. Do this before the search table goes to production, and
record the result.

## Rollback

Point `db_user` and `db_password` in terra-helmfile back at `consent-postgres-creds`, and deploy. The
sessions stay valid, because the table does not change. Run the DUOS pod test for each pod. It must
print `OK` with `current_user` = `consent`.

Remove the role only after that test. Run as `consent` on the `consent` database:

```sql
BEGIN;
REVOKE ALL ON consent.user_sessions, consent.user_session_audit FROM duos_bff;
REVOKE ALL ON SCHEMA consent, public FROM duos_bff;
REVOKE ALL ON DATABASE consent FROM duos_bff;
DROP ROLE duos_bff;
COMMIT;
```

If `DROP ROLE` fails, its message names the objects that still depend on the role. Run `ROLLBACK`,
remove each dependency, and start again.

Then delete the secret: `gcloud secrets delete duos-bff-postgres-creds --project <project>`.

## BEEs and Local Databases

BEEs and local databases keep the `consent` credential. The postgres chart of a BEE makes one login
only.

## Maintenance

**To rotate the password:** the DUOS deployment restarts when its Kubernetes secret changes, and
the cluster copies a new secret version at the refresh interval of the `ExternalSecret` (1 hour). A
pod that starts with the new password before step 7 cannot log in.

**A rotation causes a short outage of the session operations.** PostgreSQL holds one password for
a role. The connection pool of the BFF closes an idle connection after 10 seconds, and it uses the
password from the start of the pod for each new connection. Thus, from step 3 below, the pods that
run cannot open new connections. Sign-in, session reads and logout fail on a pod until the rollout
of step 4 replaces it. The rollout replaces the pods in sequence, and each new pod needs
1 minute or more to become ready, so the outage can continue for some minutes. While `bffEnabled`
is `false` in an environment, its BFF does not connect to the database, and there is no outage.

To make the outage short, do these steps without a pause, in a quiet period. Do step 4
immediately after step 3. A rotation with no outage needs a second role with the same grants, and
a change of the secret from one role to the other. This runbook does not give that procedure.

1. Do steps 1 and 2.
2. Add a version to the secret with `gcloud secrets versions add`, in the format of step 6. Do the
   check of step 6. Do not disable the old version yet.
3. Do step 7. The outage starts here.
4. Make the cluster copy the secret now. The deployment then restarts:

   ```shell
   kubectl -n <namespace> annotate externalsecret duos-env-secrets force-sync=$(date +%s) --overwrite
   ```

5. Make sure that the rollout is complete. The outage ends here:

   ```shell
   kubectl -n <namespace> rollout status deployment/<duos deployment> --timeout=540s
   ```

6. Do step 8 and the checks of [Deployment](#deployment), then steps 10 and 11.
7. Disable the old version of the secret.

**When the BFF needs a new table:** add the grant to step 5 and to the table in the
[Summary](#summary), and run it in each environment before the BFF change deploys.

## Results

Record the result and the date only, with no command output.

| Check | Dev | Staging | Prod |
| --- | --- | --- | --- |
| 2. Proxy connects | Passed (2026-12-07) | Passed (2026-12-07) | Passed (2026-12-07) |
| 3. Schema of the tables, and the settings | Schema `consent` (2026-12-04) | Schema `consent` (2026-12-07) | Schema `consent` (2026-12-07) |
| 4, 5. Role and privileges | Done (2026-12-04), `search_path` corrected (2026-12-07) | Done (2026-12-07) | Done (2026-12-07) |
| 6. Secret, and its content check | Done (2026-12-07) | Done (2026-12-07) | Done (2026-12-07) |
| 7. Password with `\password` | Done (2026-12-07) | Done (2026-12-07) | Done (2026-12-07) |
| 8. Login, denied read of `users`, and the write transaction | Passed (2026-12-07) | Passed (2026-12-07) | Passed (2026-12-07) |
| 9. Effective access | Passed (2026-12-07) | Passed (2026-12-07) | Passed (2026-12-07) |
| 9. `create_in_public` is `false` (check added 2026-12-08) | Passed after the `REVOKE` (2026-12-08) | Passed after the `REVOKE` (2026-12-08) | Passed after the `REVOKE` (2026-12-08) |
| 10. Logs | Passed, count 0 (2026-12-07) | Passed, count 0 (2026-12-07) | Passed, count 0 (2026-12-07) |
| `ExternalSecret`, and the DUOS pod test for each pod | | | |
| BFF operations (dev only) | Passed, audit row shows `logout` (2026-12-07) | Not applicable | Not applicable |
| Denied read of the search table | | | |
