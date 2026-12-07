# BFF Session Role Runbook

## Status

[DT-4507](https://broadworkbench.atlassian.net/browse/DT-4507). In progress. Dev has the role and its
grants since 2026-12-04. Record each environment in [Results](#results).

Do this procedure in each environment before the search table of
[`elasticsearch-to-postgresql-plan.md`](elasticsearch-to-postgresql-plan.md) goes to production. Do it
again after a restore of an instance from a backup that was taken before the role existed, and for a
new instance. Roles, grants and password hashes are part of the instance data.

## Summary

The DUOS BFF (the Node server in duos-ui) keeps its sessions in the consent database. It signs in
with the `consent` role, which owns all the tables. Thus the BFF connection can read all the consent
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

Two facts are not obvious:

- **`search_path`.** The BFF and the trigger functions use table names without a schema. For the
  `consent` role, the default `search_path` (`"$user", public`) finds the schema `consent`. For
  `duos_bff` it does not, so the procedure sets `search_path` on the role.
- **Make the role with SQL.** Do not add the user on the instance's **Users** page or with
  `gcloud sql users create`. That method can make the role a member of `cloudsqlsuperuser`.

The password is set with `psql`'s `\password` command, as in
[`consent-role-scram-password-plan.md`](consent-role-scram-password-plan.md). The `psql` client makes
the SCRAM hash, and only the hash goes to the server. The password is never part of a statement.

The purge jobs of [`bff-session-purge-jobs-runbook.md`](bff-session-purge-jobs-runbook.md) run as
`consent`. This runbook does not change them.

## What You Need

- `gcloud`, with permission to create Secret Manager secrets in the project
- The tools of [`consent-role-scram-password-plan.md`](consent-role-scram-password-plan.md):
  `docker` for the Cloud SQL Auth Proxy, and `psql` with libpq 16 or later
- The password of the `consent` role, from the secret `consent-postgres-creds`

This runbook uses placeholders: `<env>` (dev, staging or prod), `<project>` (GCP project) and
`<instance>` (Cloud SQL instance of the consent database).

The proxy is the method for all three environments. The SCRAM plan records a prod run through the
proxy on 2026-10-14. The purge jobs runbook (2026-12-01) says that the network rules for prod block
the proxy, but nobody confirmed that statement for this runbook. Record the result of step 1 in
[Results](#results). If the proxy cannot connect, use [Without the Proxy](#without-the-proxy).

## Procedure

Do one environment at a time: dev, then staging, then prod. Dev already has steps 3 to 5. Before
you start staging, do [Check the BFF operations](#check-the-bff-operations) on dev. If it finds an
absent grant, add the grant to step 5 first.

1. **Start the proxy.** Do step 2 of the SCRAM plan. It gives you a proxy on `127.0.0.1:5434`.

2. **Open a session as `consent`.** In terminal A:

   ```shell
   export PGPASSWORD="$(gcloud --project <project> secrets versions access latest --secret=consent-postgres-creds | jq -r .password)"
   CONN="host=127.0.0.1 port=5434 dbname=consent sslmode=disable"
   psql -X "$CONN user=consent"
   ```

   Do steps 3 to 5, 7 and 9 in this session.

3. **Check the schema of the tables.** Expect two rows with `consent` in `schemaname` and in
   `tableowner`:

   ```sql
   SELECT schemaname, tablename, tableowner FROM pg_tables
    WHERE tablename IN ('user_sessions', 'user_session_audit');
   ```

   If `schemaname` is different, use that schema name in step 5. If `tableowner` is not `consent`,
   stop: find the owner before you continue.

4. **Make the role, with no password.** A role with no password cannot log in, so the sequence is
   safe.

   ```sql
   CREATE ROLE duos_bff LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
   ```

5. **Give the privileges.**

   ```sql
   GRANT CONNECT ON DATABASE consent TO duos_bff;
   GRANT USAGE ON SCHEMA consent TO duos_bff;
   ALTER ROLE duos_bff IN DATABASE consent SET search_path = consent, public;
   GRANT SELECT, INSERT, UPDATE, DELETE ON user_sessions TO duos_bff;
   GRANT SELECT, INSERT, UPDATE ON user_session_audit TO duos_bff;
   ```

6. **Make the secret.** First look at the settings of the secret that exists, and use the same
   replication policy and access for the new one:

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

   If the secret already exists (for example after a restore of the instance), skip this command:
   step 7 reads the password from the secret.

   Use a different password in each environment. The DUOS chart reads the keys `username` and
   `password` only. The instance name is not necessary: the chart has it in its values.

7. **Set the password.** Copy the password from the secret to the clipboard, for example on macOS:
   `gcloud --project <project> secrets versions access latest --secret=duos-bff-postgres-creds | jq -j .password | pbcopy`.
   In the session of terminal A, run the command below and paste the password at both prompts:

   ```sql
   \password duos_bff
   ```

8. **Check the login and the limits of the role.** In terminal B:

   ```shell
   export PGPASSWORD="$(gcloud --project <project> secrets versions access latest --secret=duos-bff-postgres-creds | jq -r .password)"
   CONN="host=127.0.0.1 port=5434 dbname=consent sslmode=disable"
   psql -X "$CONN user=duos_bff require_auth=scram-sha-256" -tAc "SELECT current_user, count(*) FROM user_sessions"
   psql -X "$CONN user=duos_bff" -tAc "SELECT count(*) FROM users"
   ```

   The first command must print `duos_bff` and a number. It shows that the password in the secret
   is correct, that the hash is SCRAM, and that `search_path` finds the table. The second command
   must fail with `permission denied for table users`.

   Then check the writes. This transaction runs the statements of the session store and of logout,
   with their triggers, and then removes its changes:

   ```shell
   psql -X "$CONN user=duos_bff" <<'SQL'
   BEGIN;
   INSERT INTO user_sessions (sid, sess, expire)
     VALUES ('runbook-check', '{"cookie":{}}', NOW() + interval '1 minute');
   UPDATE user_sessions SET sess = '{"cookie":{},"idp":"google"}' WHERE sid = 'runbook-check';
   UPDATE user_session_audit SET end_reason = 'logout'
    WHERE sid_hash = encode(sha256('runbook-check'::bytea), 'hex') AND ended_at IS NULL;
   DELETE FROM user_sessions WHERE sid = 'runbook-check';
   ROLLBACK;
   SQL
   ```

   Expect `INSERT 0 1`, `UPDATE 1`, `UPDATE 1`, `DELETE 1` and `ROLLBACK`, with no error. An error
   that names `user_session_audit` means that a grant of step 5 is absent.

9. **Check the effective grants.** In the session of terminal A, run the query. Expect two rows
   only: `consent.user_sessions` and `consent.user_session_audit`.

   ```sql
   SELECT n.nspname, c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname NOT IN ('pg_catalog', 'information_schema') AND c.relkind IN ('r','v','m','p')
      AND has_table_privilege('duos_bff', c.oid, 'SELECT');
   ```

   More rows mean that `PUBLIC` or a different grant gives too much access. Then run this query.
   Expect `true`, `true`, `false`:

   ```sql
   SELECT has_schema_privilege('duos_bff', 'consent', 'USAGE') AS schema_usage,
          has_table_privilege('duos_bff', 'consent.user_sessions', 'UPDATE') AS sessions_update,
          pg_has_role('duos_bff', 'cloudsqlsuperuser', 'MEMBER') AS is_admin;
   ```

   Also record if the role can make objects. `false` is the best result for each column. `true`
   comes from a grant to `PUBLIC` on the schema, which this runbook does not change:

   ```sql
   SELECT has_schema_privilege('duos_bff', 'consent', 'CREATE') AS create_in_consent,
          has_schema_privilege('duos_bff', 'public', 'CREATE') AS create_in_public;
   ```

10. **Check the logs.** The instances log no statements, so no log holds the SQL of this runbook.
    This command must print no statement text. A `password authentication failed` line from a
    wrong login is not a problem.

    ```shell
    gcloud logging read 'resource.type="cloudsql_database"
      AND resource.labels.database_id="<project>:<instance>"
      AND textPayload:"duos_bff" AND textPayload:"PASSWORD"' \
      --project <project> --freshness=3h --format='value(textPayload)'
    ```

11. **Clean up:** close the two sessions, `docker rm -f scram-proxy`, `unset PGPASSWORD`, and clear
    the clipboard.

### Dev only: the remaining steps

Dev got steps 3 to 5 on 2026-12-04, before this runbook existed. For dev, do steps 1, 2 and 6 to
11. Step 7 sets the password of the role from the secret.

The first statement set on dev also gave the role `USAGE` on the schema `public`. It gives no access
to consent data. Remove it, so that dev agrees with the other environments:

```sql
REVOKE USAGE ON SCHEMA public FROM duos_bff;
```

### Without the Proxy

Use this method when the proxy cannot connect to the instance. Cloud SQL Studio replaces `psql`,
and a local Postgres makes the hash.

Nobody tried this method yet. Step 5 assumes that Cloud SQL Studio lets a role with these few
privileges sign in. If it does not, the DUOS pod test in [Deployment](#deployment) is the login
check.

1. Do steps 3 to 5 and step 9 in Cloud SQL Studio, on the `consent` database as `consent`. Run each
   statement alone and read its message. Do step 6 on your laptop.
2. Start a local Postgres of the same major version as the instance, and connect to it:

   ```shell
   docker run -d --name hash-pg -e POSTGRES_PASSWORD=local -p 127.0.0.1:5435:5432 postgres:<major version>
   PGPASSWORD=local psql -X "host=127.0.0.1 port=5435 user=postgres"
   ```

3. In that local session, make the hash of the password from the secret. Paste the password at
   both prompts of `\password`:

   ```sql
   CREATE ROLE duos_bff LOGIN;
   \password duos_bff
   SELECT rolpassword FROM pg_authid WHERE rolname = 'duos_bff';
   ```

   The result starts with `SCRAM-SHA-256$`.
4. In Cloud SQL Studio, set that hash on the role. The server stores a value in this format as it
   is. The statement holds the hash only.

   ```sql
   ALTER ROLE duos_bff PASSWORD '<the SCRAM-SHA-256$… value>';
   ```

5. Sign out of Cloud SQL Studio. Sign in again on the `consent` database as `duos_bff`, with the
   password from the secret. Run the two `SELECT` statements and the transaction of step 8.
   Expect the same results.
6. Clean up: `docker rm -f hash-pg`, and clear the clipboard.

## Deployment

terra-helmfile gives the BFF its credential. In `values/app/duos/live.yaml.gotmpl`, the entries
`db_user` and `db_password` must read the secret `duos-bff-postgres-creds`. That file applies to dev,
staging and prod together. Merge the change only after the role and the secret exist in all three
environments.

The cluster must also be able to read the new secret. After each environment deploys, check the
`ExternalSecret` of DUOS. Its `READY` column must show `True`. An error there means that the secret
store has no access to `duos-bff-postgres-creds`: give it the access that step 6 showed for
`consent-postgres-creds`.

```shell
kubectl -n <namespace> get externalsecret
```

Then run the DUOS pod test from step 7 of the SCRAM plan. It must print `OK` with
`current_user` = `duos_bff`.

### Check the BFF operations

Do this one time, on dev, after the dev procedure and before the staging procedure. It does not
need the deployment. The deployed environments have `bffEnabled` = `false`, so their sign-in
routes are off. Run the BFF on your laptop against the dev database, as the header of
`docker-compose.cloudsql.yaml` in duos-ui tells you. Set `DUOS_DB_USER` and `DUOS_DB_PASSWORD` in
`.env.local` to the values of `duos-bff-postgres-creds`. Then:

1. Sign in. A failure here that names `user_session_audit` means that a grant of step 5 is absent.
2. Use the application until the session rotates, or sign in a second time.
3. Log out.
4. As `consent`, read the newest audit rows. Expect the row of your session with
   `end_reason` = `logout`. The value `expired` means that the logout update failed.

   ```sql
   SELECT user_email, idp, created_at, ended_at, end_reason FROM user_session_audit
    ORDER BY id DESC LIMIT 5;
   ```

### Check the search table

When the search table exists in dev or staging, connect as `duos_bff` (step 8) and run a `SELECT` on
it. It must fail with `permission denied`. Do this before the search table goes to production, and
record the result.

## Rollback

Point `db_user` and `db_password` in terra-helmfile back at `consent-postgres-creds`, and deploy. The
sessions stay valid, because the table does not change.

To remove the role, run as `consent` on the `consent` database:

```sql
REVOKE ALL ON user_sessions, user_session_audit FROM duos_bff;
REVOKE ALL ON SCHEMA consent, public FROM duos_bff;
REVOKE ALL ON DATABASE consent FROM duos_bff;
DROP ROLE duos_bff;
```

Then delete the secret: `gcloud secrets delete duos-bff-postgres-creds --project <project>`.

## BEEs and Local Databases

BEEs and local databases keep the `consent` credential. The postgres chart of a BEE makes one user
only, and these databases hold no production data.

## Maintenance

**To rotate the password:** add a version to the secret with `gcloud secrets versions add`, then do
steps 1, 2, 7, 8, 10 and 11. The cluster copies the new version at the refresh interval of the
`ExternalSecret` (`externalSecrets.refreshInterval` in the DUOS chart). Wait for that copy, then
restart the DUOS deployment. The BFF cannot make new connections between step 7 and the restart, so
do the rotation in a quiet period.

**When the BFF needs a new table:** add the grant to step 5 and to the table in the
[Summary](#summary), and run it in each environment before the BFF change deploys.

## Results

| Check | Dev | Staging | Prod |
| --- | --- | --- | --- |
| 1. Proxy connects | | | |
| 3. Schema of the tables | `consent` (2026-12-04) | | |
| 4, 5. Role and privileges | Done (2026-12-04) | | |
| 6. Secret | | | |
| 7. Password with `\password` | | | |
| 8. Login, denied read of `users`, and the write transaction | | | |
| 9. Effective grants, and `is_admin` = `false` | Passed (2026-12-04) | | |
| 10. Logs | | | |
| DUOS pod test after the deploy | | | |
| BFF operations (dev only) | | Not applicable | Not applicable |
| Denied read of the search table | | | |
