# BFF Session Purge Jobs Runbook

## Status

[DT-4558](https://broadworkbench.atlassian.net/browse/DT-4558). The purge functions are in the
changeset `changelog-consent-2026-11-30-bff-session-purge.xml`. No environment has the jobs yet.
Record each environment in [Results](#results).

Do this procedure in each environment before the BFF is enabled there. Do it again after a restore
of an instance from a backup that was taken before the jobs existed, and for a new instance.

## Summary

The BFF keeps its sessions in `user_sessions`. Triggers write one `user_session_audit` row for each
session. Two `pg_cron` jobs keep the tables small:

| Job name | Schedule (GMT) | Command | Effect |
| --- | --- | --- | --- |
| `consent-purge-expired-user-sessions` | `0 * * * *` (each hour, at minute 0) | `SELECT purge_expired_user_sessions()` | Deletes the `user_sessions` rows where `expire < NOW()`. |
| `consent-purge-user-session-audit` | `30 3 * * 0` (Sunday, 03:30) | `SELECT purge_user_session_audit()` | Deletes the `user_session_audit` rows that ended more than 24 months ago. |

The two functions are in the `consent` database. Liquibase makes them, so every environment has
them, BEEs and local databases included. Each function returns the number of rows that it deleted.

The jobs themselves are not in Liquibase. `pg_cron` installs in one database only. On these
instances, that database is `postgres`, because the Terraform does not set `cron.database_name`.
Liquibase connects to `consent`, where the `cron` schema does not exist. Thus you make the jobs from
the `postgres` database with `cron.schedule_in_database`, which runs the command in `consent`.

### Behavior of the jobs

- A purge `DELETE` on `user_sessions` fires the `audit_session_end` trigger. The trigger sets
  `ended_at` and sets `end_reason` to `'expired'` when no other reason is set. A `'logout'` reason
  stays.
- The BFF writes `expire` as `NOW() + <max age>` and reads with `expire > NOW()`. The purge compares
  with the same database `NOW()`, so it deletes only rows that the BFF already ignores. The column
  is `timestamp` without a time zone. The comparison is correct while all sessions use the server
  default time zone. [DT-4462](https://broadworkbench.atlassian.net/browse/DT-4462) changes the
  column type.
- The audit purge keeps open rows (`ended_at IS NULL`) of any age. The hourly purge closes the row
  of each expired session, so open rows do not collect.
- The retention period is 24 months, from the `ended_at` value. To change it, replace
  `purge_user_session_audit()` in a new changeset. The jobs do not change.

### Role

The `consent` role owns the jobs, and the jobs run as `consent`. That role owns the two tables, so
it can delete from them. The `cron.job` table has row-level security: a role sees only its own
jobs. Thus do all `cron` queries in this runbook as `consent`.

## What You Need

- `gcloud`, with `gcloud auth application-default login` done, and the Cloud SQL Client role on the
  project
- `docker`, for the Cloud SQL Auth Proxy
- `psql`
- a Consent release that includes `changelog-consent-2026-11-30-bff-session-purge`, deployed to the
  environment

This runbook uses placeholders: `<env>` (dev, staging or prod), `<project>` (GCP project) and
`<instance>` (Cloud SQL instance of the consent database). The secret `consent-postgres-creds` holds
the user and the password of the `consent` role.

## Procedure

Do one environment at a time: dev, then staging, then prod.

1. **Start the proxy** on your laptop, bound to loopback only:

   ```shell
   CONNECTION_NAME=$(gcloud sql instances describe <instance> --project <project> --format='value(connectionName)')
   docker run -d --name purge-proxy -p 127.0.0.1:5434:5432 \
     -e GOOGLE_APPLICATION_CREDENTIALS=/secrets/adc.json \
     -v "$HOME/.config/gcloud/application_default_credentials.json:/secrets/adc.json:ro" \
     gcr.io/cloud-sql-connectors/cloud-sql-proxy:2.14.0-alpine \
     --address 0.0.0.0 --port 5432 "$CONNECTION_NAME"
   ```

   If your application-default credentials have no Cloud SQL access to the project, mount the file
   of an account that has it: `$HOME/.config/gcloud/legacy_credentials/<account>/adc.json`. If the
   proxy log shows `invalid_rapt`, run `gcloud auth login <account>` and start the proxy again.

2. **Load the password** and set the two connection strings:

   ```shell
   export PGPASSWORD="$(gcloud --project <project> secrets versions access latest --secret=consent-postgres-creds | jq -r .password)"
   CONSENT="host=127.0.0.1 port=5434 dbname=consent user=consent sslmode=disable"
   CRON="host=127.0.0.1 port=5434 dbname=postgres user=consent sslmode=disable"
   ```

3. **Check that the functions exist.** Expect two rows:

   ```shell
   psql -X "$CONSENT" -c "SELECT proname FROM pg_proc WHERE proname IN ('purge_expired_user_sessions', 'purge_user_session_audit')"
   ```

   If a row is missing, the release with the changeset is not deployed. Stop.

4. **Check `pg_cron`.** [DT-3626](https://broadworkbench.atlassian.net/browse/DT-3626) enabled it on
   PostgreSQL 16. The upgrade to 18 kept it (`postgres-18-upgrade-plan.md`). Check again:

   ```shell
   gcloud sql instances describe <instance> --project <project> \
     --format='value(settings.databaseFlags)' | tr ';' '\n' | grep cron
   psql -X "$CRON" -c "SELECT extname, extversion FROM pg_extension WHERE extname = 'pg_cron'"
   psql -X "$CRON" -c "SHOW cron.database_name"
   ```

   Expect `cloudsql.enable_pg_cron` with the value `on`, one `pg_cron` row, and `postgres`. If the
   flag is off or the extension is missing, stop. Turning on the flag restarts the instance.

5. **Check that `consent` can use the `cron` schema.** Expect `t`:

   ```shell
   psql -X "$CRON" -tAc "SELECT has_schema_privilege('consent', 'cron', 'USAGE')"
   ```

   If the result is `f`, a member of `cloudsqlsuperuser` (for example the `postgres` user) must
   connect to the `postgres` database and run:

   ```sql
   GRANT USAGE ON SCHEMA cron TO consent;
   ```

   Then do this step again.

6. **Look for existing jobs.** Expect no rows:

   ```shell
   psql -X "$CRON" -c "SELECT jobid, jobname, schedule, command, database, active FROM cron.job"
   ```

   If a job with one of the two names exists, compare it with the table in the
   [Summary](#summary). If it is different, remove it with `SELECT cron.unschedule('<job name>');`.
   If it is the same, skip that job in the next step.

7. **Make the two jobs:**

   ```shell
   psql -X "$CRON" -v ON_ERROR_STOP=1 <<'SQL'
   SELECT cron.schedule_in_database(
     'consent-purge-expired-user-sessions',
     '0 * * * *',
     'SELECT purge_expired_user_sessions()',
     'consent');
   SELECT cron.schedule_in_database(
     'consent-purge-user-session-audit',
     '30 3 * * 0',
     'SELECT purge_user_session_audit()',
     'consent');
   SQL
   ```

   Each call prints the new job ID.

8. **Check the jobs.** Expect two rows, each with `database` = `consent`, `username` = `consent`
   and `active` = `t`:

   ```shell
   psql -X "$CRON" -c "SELECT jobid, jobname, schedule, command, database, username, active FROM cron.job ORDER BY jobid"
   ```

9. **Check the hourly run.** Wait for the next full hour. Then:

   ```shell
   psql -X "$CRON" -c "SELECT j.jobname, d.status, d.return_message, d.start_time, d.end_time
     FROM cron.job_run_details d JOIN cron.job j USING (jobid)
     ORDER BY d.start_time DESC LIMIT 5"
   ```

   Expect a `consent-purge-expired-user-sessions` row with `status` = `succeeded`. The
   `return_message` is `SELECT 1`. The function result (the number of rows that it deleted) is not
   in the message.

10. **Check the weekly run** on the Monday after the procedure, with the same query. Expect a
    `consent-purge-user-session-audit` row with `status` = `succeeded`.

11. **Stop the proxy:**

    ```shell
    docker rm -f purge-proxy
    ```

If a run fails, `return_message` gives the error. A common cause is a missing function (step 3).

## Rollback

Remove the jobs as `consent`, connected to the `postgres` database:

```sql
SELECT cron.unschedule('consent-purge-expired-user-sessions');
SELECT cron.unschedule('consent-purge-user-session-audit');
```

Each call returns `t` when it removed the job. Remove the jobs before a Liquibase rollback of
`changelog-consent-2026-11-30-bff-session-purge`, or each run fails.

## BEEs and Local Databases

BEEs and local databases have the functions but no `pg_cron`. To purge by hand, connect to the
`consent` database and run `SELECT purge_expired_user_sessions();` or
`SELECT purge_user_session_audit();`.

## Maintenance

`pg_cron` does not delete old `cron.job_run_details` rows. The two jobs add about 8,800 rows each
year, so no cleanup job is necessary now.

## Results

| Check | Dev | Staging | Prod |
| --- | --- | --- | --- |
| 3. Functions | | | |
| 4. `pg_cron` flag, extension, database | | | |
| 5. `cron` schema usage | | | |
| 6. Existing jobs | | | |
| 7–8. Jobs made | | | |
| 9. Hourly run succeeded | | | |
| 10. Weekly run succeeded | | | |
