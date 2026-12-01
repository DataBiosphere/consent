# BFF Session Purge Jobs Runbook

## Status

[DT-4558](https://broadworkbench.atlassian.net/browse/DT-4558). Dev has the jobs since 2026-12-01.
Staging and prod do not have them yet. Record each environment in [Results](#results).

Do this procedure in each environment before the BFF is enabled there. Do it again after a restore
of an instance from a backup that was taken before the jobs existed, and for a new instance.

On 2026-11-30 and 2026-12-01, the SQL in this runbook was rehearsed on a local PostgreSQL 18
container with `pg_cron` 1.6 in the `postgres` database. See [Rehearsal](#rehearsal).

## Summary

The BFF keeps its sessions in `user_sessions`. Triggers write one `user_session_audit` row for each
session ID, and one more row each time the BFF rotates the session. Two `pg_cron` jobs keep the
tables small:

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
- The retention period is 24 months, from the `ended_at` value. To change it, do steps 4 to 8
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

[DT-3626](https://broadworkbench.atlassian.net/browse/DT-3626) made the `pg_cron` extension as
`consent`, so `consent` owns it. As the owner, `consent` has all the privileges on the `cron`
schema and its functions, and it needs no grant. Step 5 confirms the owner in each environment.

Consent and DUOS both use the `consent` login at runtime. An attacker who gets SQL access as
`consent` can schedule jobs that run any SQL. Those jobs continue after a redeploy or a password
change. The owner of an object can always grant its privileges to itself again, so a `REVOKE`
cannot remove this ability. On dev, `consent` is also a member of `cloudsqlsuperuser` (step 5), so
a change of the owner of `pg_cron` alone does not remove it. To remove it, the apps must use a
runtime role that is not an admin and does not own `pg_cron`. That change is not part of this
runbook. Instead, look for unknown jobs after
each rotation of the `consent` password and after a security incident (see
[Maintenance](#maintenance)).

If a different role owns `pg_cron` in an environment, use the
[appendix](#appendix-another-role-owns-pg_cron) for that environment.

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
   with database `postgres`, user `consent`, and the same password. Do all the next steps on the
   `postgres` database: the `cron` schema exists only there. Run the query. Expect one row:

   ```sql
   SELECT extname, extversion FROM pg_extension WHERE extname = 'pg_cron';
   ```

   The extension can only be made in the database that `cron.database_name` names, so this row
   also proves that setting. (`SHOW cron.database_name` fails for `consent`: it needs
   `pg_read_all_settings`.) If the row is missing, stop.

5. **Check the owner of `pg_cron`.** Run the query:

   ```sql
   SELECT e.extowner::regrole AS extension_owner,
          n.nspowner::regrole AS schema_owner,
          pg_has_role('consent', 'cloudsqlsuperuser', 'MEMBER') AS consent_is_admin
   FROM pg_extension e, pg_namespace n
   WHERE e.extname = 'pg_cron' AND n.nspname = 'cron';
   ```

   Expect `consent` in `extension_owner` and `schema_owner`. Record the three values in
   [Results](#results).

   If `extension_owner` is not `consent`, stop. Use the
   [appendix](#appendix-another-role-owns-pg_cron) for this environment.

6. **Look for existing jobs.** Run the query. Expect no rows:

   ```sql
   SELECT jobid, jobname, schedule, command, database, username, active FROM cron.job;
   ```

   An active job with one of the two names is not a problem. In the next step, a call with the
   same name and owner updates that job and keeps its job ID.

   If a job with one of the two names has `active` = `false`, remove it with
   `SELECT cron.unschedule(<jobid>);`. A repeat call in step 7 does not make a disabled job active.
   Step 7 then makes the job again.

   Remove only a job that you do not expect, with `SELECT cron.unschedule(<jobid>);`.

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

9. **Check the hourly run.** After the next full hour, do the [run check](#run-check). Expect a
   `consent-purge-expired-user-sessions` row with `status` = `succeeded`. The `return_message` is
   `DELETE <n>`, where `<n>` is the number of rows that the job deleted. Before the first Sunday
   run, the weekly job has an empty `status`.

10. **Check the weekly run** on the Monday after the procedure. Do the [run check](#run-check)
    again. Expect a `consent-purge-user-session-audit` row with `status` = `succeeded` and a
    `start_time` on the Sunday at 03:30 GMT.

### Run check

The run check shows the last run of each job. Sign in to Cloud SQL Studio on the `postgres`
database as `consent`, and run:

```sql
SELECT DISTINCT ON (j.jobname) j.jobname, j.database, j.command, j.active,
       d.status, d.return_message, d.start_time, d.end_time
FROM cron.job j LEFT JOIN cron.job_run_details d USING (jobid)
ORDER BY j.jobname, d.start_time DESC NULLS LAST;
```

Expect two rows, each with `database` = `consent` and `active` = `true`. Compare each `command` with
the [Summary](#summary). If a value is different, or if there is a third row, someone changed the
jobs: do steps 6 to 8 again, and tell the team.

If a run failed, `return_message` gives the error.

## Rollback

Sign in to Cloud SQL Studio on the `postgres` database as `consent`, and run:

```sql
SELECT cron.unschedule('consent-purge-expired-user-sessions');
SELECT cron.unschedule('consent-purge-user-session-audit');
```

Each call returns `true` when it removed the job. The jobs change no schema, so nothing else needs
a rollback.

## BEEs and Local Databases

BEEs and local databases have no `pg_cron`, so they have no jobs. To purge by hand, connect to the
`consent` database and run the commands from the [Summary](#summary).

## Maintenance

**After each rotation of the `consent` password, and after a security incident:** a job that an
attacker made as `consent` continues to run after the rotation. Sign in to Cloud SQL Studio on the
`postgres` database as `consent`, and run:

```sql
SELECT jobid, jobname, schedule, command, database, username, active FROM cron.job ORDER BY jobid;
```

Expect only the two jobs from the [Summary](#summary), with the same commands. Remove each other
job with `SELECT cron.unschedule(<jobid>);`, and tell the team. If a purge job has a different
command or database, do steps 6 to 8 again.

`pg_cron` does not delete old `cron.job_run_details` rows. The two jobs add about 8,800 rows each
year, so no cleanup job is necessary now.

`user_session_audit` has no index on `ended_at`, so the weekly job reads the full table. This was
true before DT-4558. Nobody measured the cost. If the table becomes large, add an index on
`ended_at` in a changeset.

## Appendix: Another Role Owns pg_cron

Use this appendix only if step 5 shows an `extension_owner` other than `consent`. Each `GRANT` and
`REVOKE` here needs a login for the owner of the extension, or for the role that made the grant. A
`REVOKE` by another `cloudsqlsuperuser` member gives only `WARNING: no privileges could be revoked`.

In this case, `consent` needs `USAGE` on the `cron` schema and `EXECUTE` on
`cron.schedule_in_database` to make the jobs. The extension revokes that function from `PUBLIC`.
Give the grants only for the procedure:

1. **Before step 6:** As the owner, run:

   ```sql
   GRANT USAGE ON SCHEMA cron TO consent;
   GRANT EXECUTE ON FUNCTION cron.schedule_in_database(text, text, text, text, text, boolean) TO consent;
   ```

2. **Immediately after step 8:** As the owner, run the statements. Expect `false` and `false`:

   ```sql
   REVOKE EXECUTE ON FUNCTION cron.schedule_in_database(text, text, text, text, text, boolean) FROM consent;
   REVOKE USAGE ON SCHEMA cron FROM consent;
   SELECT has_function_privilege('consent', 'cron.schedule_in_database(text,text,text,text,text,boolean)', 'EXECUTE') AS schedule,
          has_schema_privilege('consent', 'cron', 'USAGE') AS usage;
   ```

   Both revokes are necessary. With `USAGE` only, `consent` can still call `cron.schedule`, because
   `pg_cron` does not revoke it from `PUBLIC`. A call with the name of a purge job replaces that job
   with a job in the `postgres` database, so the purge stops with no error.

3. **For each run check, the Maintenance check and the Rollback:** As the owner, run
   `GRANT USAGE ON SCHEMA cron TO consent;`. Do the check or the Rollback as `consent`. Then, as the
   owner, run `REVOKE USAGE ON SCHEMA cron FROM consent;` and check that
   `has_schema_privilege('consent', 'cron', 'USAGE')` is `false`.

`cron.job` has row-level security, so `consent` sees only its own jobs. A job with the same name
that another role owns does not show in step 6, and step 7 does not replace it.

## Rehearsal

A local container ran `postgres:18` with `postgresql-18-cron` (`pg_cron` 1.6),
`shared_preload_libraries=pg_cron` and `cron.database_name=postgres`. Liquibase applied all
changesets to `consent` as the `consent` role, which is not a superuser. In the rehearsal, a
superuser owned `pg_cron`, so the rehearsal also tested the appendix. The rehearsal used `psql`,
not Cloud SQL Studio. The steps gave these results:

| Step | Result |
| --- | --- |
| 4 | `SHOW cron.database_name` failed for `consent` with `permission denied`. This runbook does not use it. |
| 6 | A disabled job stayed disabled after a repeat call in step 7. `cron.unschedule` removed it as `consent`. |
| 7 | Job IDs 1 and 2. A second call with the name of a job and a new schedule updated that job and returned the same job ID. |
| 8 | Two rows, `database` = `consent`, `username` = `consent`, `active` = `true`. |
| 9–10 | With a schedule of each minute: two `succeeded` runs, each with `return_message` = `DELETE 1`. The expired `user_sessions` row was deleted, and its audit row had `end_reason` = `expired`. The live session stayed. The audit row that ended 25 months ago was deleted, and the row that ended 1 month ago stayed. |
| Run check | Both jobs showed `database` = `consent` and `active` = `true`. The weekly job, with no run yet, had an empty `status`. |
| Appendix 1 | Before the grants: no `USAGE` on `cron`, and `permission denied for function schedule_in_database`. After the two grants: `true` for each check. |
| Appendix 2 | After the `REVOKE` of `EXECUTE`, a new `cron.schedule_in_database` call failed. With `USAGE` only, a `cron.schedule` call with the name of a purge job changed that job to `database` = `postgres`. After the `REVOKE` of `USAGE`, `cron.schedule` and `cron.unschedule` failed with `permission denied for schema cron`. The existing job continued to run and succeed. |
| Appendix 3 | After a new `GRANT USAGE`, `consent` read its runs and removed its jobs. The `REVOKE` after it gave `false`. |

## Results

| Check | Dev | Staging | Prod |
| --- | --- | --- | --- |
| 2. Table privileges | Passed | Passed | Passed |
| 3. `pg_cron` flag | Passed | Passed | Passed |
| 4. `pg_cron` extension | Passed | Passed (1.6.7) | Passed (1.6.7) |
| 5. Owner of `pg_cron`, and `consent_is_admin` | Owner `consent`, schema owner `consent`, `consent_is_admin` = `true` (2026-12-01) | Owner `consent`, schema owner `consent`, `consent_is_admin` = `true` (2026-12-01) | Owner `consent`, schema owner `consent`, `consent_is_admin` = `true` (2026-12-01) |
| 6. Existing jobs | No rows | No rows | No rows |
| 7–8. Jobs made | Job IDs 1 and 2, both `active`, `database` = `consent` | Two jobs, both `active`, `database` = `consent` | Job IDs 1 and 2, both `active`, `database` = `consent` |
| 9. Hourly run succeeded | `succeeded`, `DELETE 4`, 2026-12-01 19:00 UTC | | |
| 10. Weekly run succeeded | Due 2026-12-06 03:30 UTC | Due 2026-12-06 03:30 UTC | Due 2026-12-06 03:30 UTC |
