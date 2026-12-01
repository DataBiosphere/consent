# BFF Session Purge Jobs Runbook

## Status

[DT-4558](https://broadworkbench.atlassian.net/browse/DT-4558). No environment has the jobs yet.
Record each environment in [Results](#results).

Do this procedure in each environment before the BFF is enabled there. Do it again after a restore
of an instance from a backup that was taken before the jobs existed, and for a new instance.

On 2026-11-30, the SQL in this runbook was rehearsed on a local PostgreSQL 18 container with
`pg_cron` 1.6 in the `postgres` database and a `consent` role that is not a superuser. See
[Rehearsal](#rehearsal). The rehearsal does not prove the privileges on Cloud SQL, so do the
privilege checks in each environment.

## Summary

The BFF keeps its sessions in `user_sessions`. Triggers write one `user_session_audit` row for each
session ID, and one more row each time the BFF rotates the session. Two `pg_cron` jobs keep the tables
small:

| Job name | Schedule (GMT) | Command |
| --- | --- | --- |
| `consent-purge-expired-user-sessions` | `0 * * * *` (each hour, at minute 0) | `DELETE FROM user_sessions WHERE expire < NOW()` |
| `consent-purge-user-session-audit` | `30 3 * * 0` (Sunday, 03:30) | `DELETE FROM user_session_audit WHERE ended_at < NOW() - INTERVAL '24 months'` |

`pg_cron` installs in one database only. On these instances, that database is `postgres`, because
the Terraform does not set `cron.database_name`. Thus you make the jobs from the `postgres` database
with `cron.schedule_in_database`, which runs each command in the `consent` database. No Liquibase
changeset makes or changes the jobs.

`UserSessionTest` runs the two commands from this runbook against the Consent schema. If you
change a command here, the test reads the new text.

### Behavior of the jobs

- A purge `DELETE` on `user_sessions` fires the `audit_session_end` trigger. The trigger sets
  `ended_at` and sets `end_reason` to `'expired'` when no other reason is set. A `'logout'` reason
  stays.
- The BFF writes `expire` as `NOW() + <max age>` and reads with `expire > NOW()`. The purge compares
  with the same database `NOW()`, so it deletes only rows that the BFF already ignores.
  [DT-4462](https://broadworkbench.atlassian.net/browse/DT-4462) changes `expire`, `created_at` and
  `ended_at` to `timestamptz`, so the session time zone does not change the comparison.
- The audit purge keeps open rows (`ended_at IS NULL`) of any age. The hourly purge closes the row
  of each expired session, so open rows do not collect.
- The retention period is 24 months, from the `ended_at` value. To change it, do steps 5 to 9
  again, with the new command in step 7. A call with the same job name updates the job.
- `user_session_audit` has no index on `ended_at`, so the weekly job reads the full table. See
  [Maintenance](#maintenance).

### Role

The `consent` role owns the jobs, and the jobs run as `consent`. The `audit_session_end` trigger
runs with the rights of the role that deletes. Thus `consent` needs these table privileges (step 2):

| Table | Privileges |
| --- | --- |
| `user_sessions` | `SELECT`, `DELETE` |
| `user_session_audit` | `SELECT`, `UPDATE`, `DELETE` |

To make the jobs, `consent` also needs `USAGE` on the `cron` schema and `EXECUTE` on
`cron.schedule_in_database`, because the extension revokes that function from `PUBLIC` (step 5).

Consent and DUOS both use the `consent` login at runtime. An attacker who gets SQL access as
`consent` can use these grants to schedule jobs that run any SQL. Those jobs continue after a
redeploy or a password change. Thus the procedure removes the grants after the jobs exist. The jobs
continue to run without them.

Step 9 revokes both grants immediately after step 8. Both are necessary:

- Without `EXECUTE` on `cron.schedule_in_database`, `consent` cannot make jobs in the `consent`
  database.
- With `USAGE` only, `consent` can still call `cron.schedule`, because `pg_cron` does not revoke it
  from `PUBLIC`. A call with the name of a purge job replaces that job with a job in the `postgres`
  database, so the purge stops with no error.

After step 9, `consent` cannot make, see or remove jobs. For each run check (steps 10 and 11),
`consent` gets `USAGE` for some minutes only. The run check shows the `database` and `command` of
each job, so it finds a job that someone changed.

The role that made a grant, or the owner of the extension, must revoke it. A `REVOKE` by another
`cloudsqlsuperuser` member gives only `WARNING: no privileges could be revoked`. Thus record in
[Results](#results) which role made each grant in step 5.

### If consent owns pg_cron

On dev, on 2026-12-01, `cron.schedule_in_database` and `cron.alter_job` had the ACL
`{consent=X/consent}`, and the `cron` schema had the default ACL. This shows that `consent` owns
`pg_cron`. Thus it already had `USAGE` and `EXECUTE` before step 5.

The owner of an object can always grant its privileges to itself again. Thus a `REVOKE` does not
stop `consent` from making jobs. In this case:

- Step 5 needs no grant.
- Skip step 9.
- In the [run check](#run-check), do sub-step 2 only.
- In the [Rollback](#rollback), do step 2 only.
- Record the owner in [Results](#results), and tell the team.

To remove the risk, an admin role must own `pg_cron`. That change needs a `cloudsqlsuperuser`
login, such as the `postgres` user, and it is not part of this runbook.

The `cron.job` table has row-level security: a role sees only its own jobs. Thus do all `cron`
queries in this runbook as `consent`.

## What You Need

- Access to the Google Cloud console for the project, with permission to use Cloud SQL Studio on
  the instance
- The password of the `consent` role. It is the `password` field of the Secret Manager secret
  `consent-postgres-creds`.

Use Cloud SQL Studio in the console for all SQL in this runbook. The Cloud SQL Auth Proxy works
from a laptop for dev and staging, but the network rules for prod block it.

This runbook uses placeholders: `<env>` (dev, staging or prod), `<project>` (GCP project) and
`<instance>` (Cloud SQL instance of the consent database).

## Procedure

Do one environment at a time: dev, then staging, then prod.

1. **Open Cloud SQL Studio on the `consent` database.** In the console, go to **SQL**, select
   `<instance>`, and select **Cloud SQL Studio**. Sign in with these values:

   - Database: `consent`
   - User: `consent`
   - Authentication: built-in database authentication, with the password from the secret

2. **Check the table privileges of `consent`.** In a new editor tab, run the query. Expect `true`
   in each column:

   ```sql
   SELECT has_table_privilege('consent', 'user_sessions', 'SELECT') AS sessions_select,
          has_table_privilege('consent', 'user_sessions', 'DELETE') AS sessions_delete,
          has_table_privilege('consent', 'user_session_audit', 'SELECT') AS audit_select,
          has_table_privilege('consent', 'user_session_audit', 'UPDATE') AS audit_update,
          has_table_privilege('consent', 'user_session_audit', 'DELETE') AS audit_delete;
   ```

   If a value is `false`, stop: find the owner of the table before you continue.

3. **Check the flag.** On the **Overview** page of `<instance>`, find **Database flags** in the
   **Configuration** section. Expect `cloudsql.enable_pg_cron` with the value `on`. If the flag is
   missing or off, stop. A change to the flag restarts the instance.

4. **Open Cloud SQL Studio on the `postgres` database.** Sign out of Studio, then sign in again
   with database `postgres`, user `consent`, and the same password. Run the query. Expect one row:

   ```sql
   SELECT extname, extversion FROM pg_extension WHERE extname = 'pg_cron';
   ```

   The extension can only be made in the database that `cron.database_name` names, so this row
   also proves that setting. (`SHOW cron.database_name` fails for `consent`: it needs
   `pg_read_all_settings`.) If the row is missing, stop.

5. **Check the `cron` privileges of `consent`.** Stay on the `postgres` database. The `cron`
   schema exists only there, so these queries fail on the `consent` database. Run the query.
   Expect `true`:

   ```sql
   SELECT has_schema_privilege('consent', 'cron', 'USAGE');
   ```

   If the result is `true`, also run this query. Expect `true` and `true`:

   ```sql
   SELECT has_function_privilege('consent', 'cron.schedule_in_database(text,text,text,text,text,boolean)', 'EXECUTE') AS schedule,
          has_function_privilege('consent', 'cron.unschedule(text)', 'EXECUTE') AS unschedule;
   ```

   If each result is `true`, `consent` needs no grant. Go to the record below.

   If a result is `false`, a member of `cloudsqlsuperuser` (for example the `postgres` user) must
   sign in to Cloud SQL Studio on the `postgres` database and run:

   ```sql
   GRANT USAGE ON SCHEMA cron TO consent;
   GRANT EXECUTE ON FUNCTION cron.schedule_in_database(text, text, text, text, text, boolean) TO consent;
   ```

   Then sign in again as the `consent` user on the `postgres` database, and do the checks again.
   If a `GRANT` fails with `permission denied`, stop. The
   owner of the extension must make the grant.

   Then run the query to find the owner of `pg_cron`:

   ```sql
   SELECT e.extowner::regrole AS extension_owner,
          n.nspowner::regrole AS schema_owner,
          pg_has_role('consent', 'cloudsqlsuperuser', 'MEMBER') AS consent_is_admin
   FROM pg_extension e, pg_namespace n
   WHERE e.extname = 'pg_cron' AND n.nspname = 'cron';
   ```

   If `extension_owner` is `consent`, read [If consent owns pg_cron](#if-consent-owns-pg_cron).

   In [Results](#results), record the result of each check before the grants, the owner of
   `pg_cron`, and the role that made the grants. Step 9, the [run check](#run-check) and the [Rollback](#rollback) use this record.

6. **Look for existing jobs.** Run the query. Expect no rows:

   ```sql
   SELECT jobid, jobname, schedule, command, database, active FROM cron.job;
   ```

   An active job with one of the two names is not a problem. In the next step, a call with the
   same name and owner updates that job and keeps its job ID.

   If a job with one of the two names has `active` = `false`, remove it with
   `SELECT cron.unschedule(<jobid>);`. A repeat call in step 7 does not make a disabled job active,
   and `consent` cannot use `cron.alter_job`. Step 7 then makes the job again.

   Remove only a job that you do not expect, with `SELECT cron.unschedule(<jobid>);`.

   This query shows only the jobs of `consent`. A job with the same name that another role owns
   does not show, and step 7 does not replace it. If you think that another role made these jobs
   before, ask the owner of the `pg_cron` extension (usually `postgres`) to examine `cron.job`.

7. **Make the two jobs.** Still as `consent` on the `postgres` database, run:

   ```sql
   SELECT cron.schedule_in_database(
     'consent-purge-expired-user-sessions',
     '0 * * * *',
     $$DELETE FROM user_sessions WHERE expire < NOW()$$,
     'consent');
   SELECT cron.schedule_in_database(
     'consent-purge-user-session-audit',
     '30 3 * * 0',
     $$DELETE FROM user_session_audit WHERE ended_at < NOW() - INTERVAL '24 months'$$,
     'consent');
   ```

   Each call returns a job ID.

8. **Check the jobs.** Run the query. Expect two rows, each with `database` = `consent`,
   `username` = `consent` and `active` = `true`. Compare each `command` with the
   [Summary](#summary):

   ```sql
   SELECT jobid, jobname, schedule, command, database, username, active FROM cron.job ORDER BY jobid;
   ```

9. **Remove the grants.** If `consent` owns `pg_cron` (step 5), skip this step. Otherwise, do this
   step immediately after step 8. The role that made the grants in
   step 5 must sign in to Cloud SQL Studio on the `postgres` database and run the statements. If
   `consent` had `USAGE` on `cron` before step 5, leave out the `REVOKE USAGE`, and tell the team:

   ```sql
   REVOKE EXECUTE ON FUNCTION cron.schedule_in_database(text, text, text, text, text, boolean) FROM consent;
   REVOKE USAGE ON SCHEMA cron FROM consent;
   ```

   Then run the query. Expect `false` and `false`:

   ```sql
   SELECT has_function_privilege('consent', 'cron.schedule_in_database(text,text,text,text,text,boolean)', 'EXECUTE') AS schedule,
          has_schema_privilege('consent', 'cron', 'USAGE') AS usage;
   ```

   If a value is `true`, ask the owner of the extension (usually `postgres`) to run the same
   `REVOKE`, then do the check again. If a value is still `true`, `consent` gets the privilege from
   `PUBLIC` or from another role. Record this in [Results](#results) and tell the team.

   Revoke `EXECUTE` even if the grant existed before step 5.

10. **Check the hourly run.** After the next full hour, do the [run check](#run-check). Expect a
    `consent-purge-expired-user-sessions` row with `status` = `succeeded`. The `return_message` is
    `DELETE <n>`, where `<n>` is the number of rows that the job deleted. Before the first Sunday
    run, the weekly job has an empty `status`.

11. **Check the weekly run** on the Monday after the procedure. Do the [run check](#run-check)
    again. Expect a `consent-purge-user-session-audit` row with `status` = `succeeded` and a
    `start_time` on the Sunday at 03:30 GMT.

### Run check

The run check shows the last run of each job. `consent` gets `USAGE` on `cron` for the check only.
Use the role that made the grants in step 5 for the `GRANT` and the `REVOKE`. Do not stop between
the sub-steps. If `consent` owns `pg_cron`, do sub-step 2 only.

1. Sign in to Cloud SQL Studio on the `postgres` database as that role, and run:

   ```sql
   GRANT USAGE ON SCHEMA cron TO consent;
   ```

2. Sign in to Cloud SQL Studio on the `postgres` database as `consent`, and run:

   ```sql
   SELECT DISTINCT ON (j.jobname) j.jobname, j.database, j.command, j.active,
          d.status, d.return_message, d.start_time, d.end_time
   FROM cron.job j LEFT JOIN cron.job_run_details d USING (jobid)
   ORDER BY j.jobname, d.start_time DESC NULLS LAST;
   ```

   Expect two rows, each with `database` = `consent` and `active` = `true`. Compare each `command`
   with the [Summary](#summary). If a value is different, someone changed the job: do steps 5 to 9
   again, and tell the team.

   If a run failed, `return_message` gives the error.

3. Sign in again as the role that made the grants, and run:

   ```sql
   REVOKE USAGE ON SCHEMA cron FROM consent;
   SELECT has_schema_privilege('consent', 'cron', 'USAGE');
   ```

   Expect `false`.

To examine the job runs at a later time, do the run check again.

## Rollback

To remove its jobs, `consent` needs `USAGE` on `cron`. Use the role that made the grants in step 5
for each `GRANT` and `REVOKE` in this section. If `consent` owns `pg_cron`, do step 2 only.

1. If step 9 is complete, sign in to Cloud SQL Studio on the `postgres` database as that role, and
   run:

   ```sql
   GRANT USAGE ON SCHEMA cron TO consent;
   ```

2. Sign in to Cloud SQL Studio on the `postgres` database as `consent`, and run:

   ```sql
   SELECT cron.unschedule('consent-purge-expired-user-sessions');
   SELECT cron.unschedule('consent-purge-user-session-audit');
   ```

   Each call returns `true` when it removed the job.

3. Sign in again as the role that made the grants, and run the statements. The `EXECUTE` grant is
   already gone if step 9 is complete. If `consent` had `USAGE` before step 5, leave out the
   `REVOKE USAGE`:

   ```sql
   REVOKE EXECUTE ON FUNCTION cron.schedule_in_database(text, text, text, text, text, boolean) FROM consent;
   REVOKE USAGE ON SCHEMA cron FROM consent;
   ```

4. Run the query. Expect `false` and `false`, or `false` and `true` if `consent` had `USAGE` before
   step 5:

   ```sql
   SELECT has_function_privilege('consent', 'cron.schedule_in_database(text,text,text,text,text,boolean)', 'EXECUTE') AS schedule,
          has_schema_privilege('consent', 'cron', 'USAGE') AS usage;
   ```

   If a value is `true` that you expect to be `false`, ask the owner of the extension to run the
   `REVOKE`.

The jobs change no schema, so nothing else needs a rollback.

## BEEs and Local Databases

BEEs and local databases have no `pg_cron`, so they have no jobs. To purge by hand, connect to the
`consent` database and run the commands from the [Summary](#summary).

## Maintenance

`pg_cron` does not delete old `cron.job_run_details` rows. The two jobs add about 8,800 rows each
year, so no cleanup job is necessary now.

`user_session_audit` has no index on `ended_at`, so the weekly job reads the full table. This was
true before DT-4558. Nobody measured the cost. If the table becomes large, add an index on
`ended_at` in a changeset.

## Rehearsal

On 2026-11-30, a local container ran `postgres:18` with `postgresql-18-cron` (`pg_cron` 1.6),
`shared_preload_libraries=pg_cron` and `cron.database_name=postgres`. Liquibase applied all
changesets to `consent` as the `consent` role, which is not a superuser. The rehearsal used `psql`,
not Cloud SQL Studio. The steps gave these results:

| Step | Result |
| --- | --- |
| 4 | `SHOW cron.database_name` failed for `consent` with `permission denied`. This runbook does not use it. |
| 5 | Before the grants: no `USAGE` on `cron`, and `permission denied for function schedule_in_database`. After the two grants: `true` for each check. `cron.unschedule(text)` needs no grant. |
| 6 | On 2026-12-01: a disabled job stayed disabled after a repeat call in step 7. `cron.unschedule` removed it as `consent`. |
| 7 | Job IDs 1 and 2. A second call with the name of a job and a new schedule updated that job and returned the same job ID. |
| 8 | Two rows, `database` = `consent`, `username` = `consent`, `active` = `true`. |
| 9 | On 2026-12-01: after the `REVOKE` of `EXECUTE`, a new `cron.schedule_in_database` call as `consent` failed with `permission denied`. With `USAGE` only, `consent` made a job in `postgres` with `cron.schedule`. A `cron.schedule` call with the name of a purge job changed that job to `database` = `postgres` and `command` = `SELECT 1`. After the `REVOKE` of `USAGE`, `cron.schedule` and `cron.unschedule` failed with `permission denied for schema cron`. The existing job continued to run and succeed. |
| 10–11 | With a schedule of each minute: two `succeeded` runs, each with `return_message` = `DELETE 1`. The expired `user_sessions` row was deleted, and its audit row had `end_reason` = `expired`. The live session stayed. The audit row that ended 25 months ago was deleted, and the row that ended 1 month ago stayed. |
| Run check | On 2026-12-01, after step 9: the run check showed both jobs with `database` = `consent` and `active` = `true`. The hourly job had `status` = `succeeded` and `return_message` = `DELETE 1`. The weekly job, with no run yet, had an empty `status`. After the `REVOKE`, the check returned `false`. |
| Rollback | Each `cron.unschedule` returned `true` after the `REVOKE` of `EXECUTE`. After step 9, a new `GRANT USAGE` let `consent` remove its job, and the `REVOKE` after it gave `false`. |

## Results

| Check | Dev | Staging | Prod |
| --- | --- | --- | --- |
| 2. Table privileges | | | |
| 3. `pg_cron` flag | | | |
| 4. `pg_cron` extension | | | |
| 5. `cron` privileges of `consent` before the grants, and the role that made the grants | | | |
| 6. Existing jobs | | | |
| 7–8. Jobs made | | | |
| 9. Grants removed | | | |
| 10. Hourly run succeeded | | | |
| 11. Weekly run succeeded | | | |
