# Local Development

Implementation plans and migration design notes live in [docs/plans](docs/plans). Check that directory before starting larger feature, migration, or refactor work.

* Maven: use the wrapper, `./mvnw`. It downloads the correct version.
* Java 25
* Dropwizard Docs: http://www.dropwizard.io/

## Check out the repository

```bash
git clone git@github.com:DataBiosphere/consent.git
```

## Build and test

```bash
cd consent
./mvnw clean test package 
```

Tests require docker or another OCI runtime to spin up postgres and http servers that run against
localhost. Ensure that your test environment supports that.  Command line docker, podman, and 
Docker Desktop have all worked to run these tests.  Podman was observed to perform better when running tests,
however docker is the tool of choice for other developers and the CI/CD environment.

The Maven, Coverage, and image packaging workflows use `.github/actions/setup-maven` as the sole
owner of both Maven caches; `setup-java` only caches the JDK. The shared action caches
`~/.m2/wrapper/dists` separately from Maven dependencies. The distribution is saved immediately
after setup, so a later build or test failure does not prevent caching. Cache keys rotate daily
(UTC) and include the runner OS, architecture, and `maven-wrapper.properties` hash. A previous
day's cache is reused when the wrapper properties match; changing Maven's version or checksum
creates a new cache. Changes to `pom.xml` do not force another Maven distribution download.
Dependencies in `~/.m2/repository` retain setup-java's existing cache key and path. Maven and
Coverage save dependencies after successful jobs; image packaging only restores them. Its
`dependency-cache-read-only` input does not prevent saving the wrapper distribution.

### Docker

CI pushes Consent docker images to Artifact Registry:
`us-central1-docker.pkg.dev/dsp-artifact-registry/consent/consent`

```
# build the docker image
docker build . -t consent
```

This image can then be run with the proper configuration files provided.

This command builds the jar with Maven inside Docker. CI builds the jar on the runner, where it has
a cache of the Maven repository, and gives it to Docker (`.github/workflows/build.yaml`). To do the
same locally:

```
./mvnw clean package -Dmaven.test.skip=true
mkdir -p /tmp/consent-jar && cp target/consent.jar /tmp/consent-jar/
docker build --build-context jar=/tmp/consent-jar . -t consent
```

## Dev Container

If you use Visual Studio Code (VSCode) and Docker, you can use the Dev Container configuration. The
container makes the local config files for you, the same way as the `duos-ui` Dev Container. When
the container is created, it runs [setup-devcontainer.sh](scripts/setup-devcontainer.sh), which
installs `gcloud`, asks for a `gcloud` login, and runs [render-configs.sh](scripts/render-configs.sh)
with `--all true`.

1. Connect the host to the non-split Broad VPN. Make sure that the host's git credentials can read
   `broadinstitute/terra-helmfile`. VSCode shares them with the container.

2. Open the project in VSCode. When the notification in the bottom right corner asks about the Dev
   Container, click "Reopen in container".

3. The setup script asks for two `gcloud` logins on each run: `gcloud auth login`, then
   `gcloud auth application-default login`. The app needs the second one. Complete each login
   in the browser that opens. If no browser opens, open the URL that `gcloud` prints, and paste
   the code back into the terminal.

4. If the setup fails (for example, the VPN is down), fix the issue. Then rebuild the container,
   or run the script again. Every 3 months the certs rotate. Run the script again to make the
   files again. It does not make a new database dump when `config/.env` names one that exists.

   ```sh
   ./scripts/setup-devcontainer.sh
   ```

You can run the stack in the container (Docker-in-Docker) or on the host. Both use the same
`config/` files. Run only one stack at a time, because both use ports 27443, 7777 and 9200. When
the stack runs in the container, VSCode detects these ports and offers to forward them to the
host. Choose the ports to forward in the Ports view. Run `./scripts/index-es.sh` where
the stack runs.

If you do not use the Dev Container, run `render-configs.sh` yourself. See the next section.

## Render Configs

[render-configs.sh](scripts/render-configs.sh) makes the files in `config/` (git-ignored) that the
local stack needs. Do not edit these files by hand. The next render replaces them.

| File | Source | Option |
|---|---|---|
| `server.crt`, `server.key`, `ca-bundle.crt` | The `local-dev-cert` secret in the dev cluster | Always |
| `consent.yaml`, `site.conf`, `oauth2.conf` | The consent chart in `terra-helmfile`, with the dev values and [local-values.yaml](scripts/templates/local-values.yaml) | `--write_chart_configs true` |
| `docker-compose.yaml`, `.env` | [docker-compose.yaml](scripts/templates/docker-compose.yaml) in this repo, and values from the dev cluster | `--write_compose true` |
| `consentdb-dev.sql.gz` | The dev Cloud SQL database, through [export-db.sh](scripts/export-db.sh) | `--export_db true` |

You need `gcloud`, `gke-gcloud-auth-plugin`, `kubectl`, `helm`, `git`, `docker`, `jq`, `openssl`
and `gzip`, and the non-split Broad VPN for the cluster steps. The chart configs need read access to
`broadinstitute/terra-helmfile`, with git HTTPS credentials or a GitHub SSH key. The script tries
HTTPS first, then SSH. The script stops at the first step that fails, and that step leaves the old
files as they were. The first time, run:

```bash
./scripts/render-configs.sh --all true
./mvnw clean compile
docker compose -f config/docker-compose.yaml -f config/docker-compose.override.yaml up -d
./scripts/index-es.sh
```

* After a cert rotation, run `./scripts/render-configs.sh` with no options.
* To test a `terra-helmfile` branch, run `./scripts/render-configs.sh --write_chart_configs true
  --helmfile_ref my-branch`. For changes that are not pushed, use `--helmfile_dir
  ~/develop/terra-helmfile`. To render the chart configs without the VPN, run
  [render-chart-configs.sh](scripts/render-chart-configs.sh) on its own.
* `--fetch_sendgrid true` puts the dev SendGrid key in `config/.env`, so the local app sends real
  email. A dump of the dev database holds the email addresses of real dev users, so a local action
  can send them email. Use the key only to test email. To stop, set
  `SENDGRID_API_KEY='placeholder'` in `config/.env`. The next render keeps the value in `.env`.

The rendered files are the same as the files that dev runs. The only local changes are in
`local-values.yaml` and in the `-Ddw.*` flags of the compose template. See
[the plan](docs/plans/render-local-configs-plan.md#all-local-changes). The scripts copy each old
file that changes to a backup with the time in its name, such as
`consent.yaml.20261028-153000.bak`, before they replace it. They keep the old backups. Put changes
for your own machine in `config/docker-compose.override.yaml`. The script never changes that file. Name both
compose files in each `docker compose` command: Compose does not load the override file on its own
when a command has `-f`.

`config/.env` holds the local secrets, with mode 600. Do not put a secret in a tracked file. The
script keeps each value in an old `.env`, and it copies the lines that it does not manage with no
change. The local database uses the dev database user and password from `consent-secrets`, the
same values that `duos-ui` writes to its `.env.local`. So the `duos-ui` compose mode against a
local consent stack (`docker-compose.consent.yaml`) connects with no change.

### Database dump

`./scripts/render-configs.sh --export_db true` (or [export-db.sh](scripts/export-db.sh)) writes a
new dump of the dev database. Use `--db_env staging` (or `./scripts/export-db.sh staging`) for
staging. The script never exports prod. A new dump replaces the old dump of the same environment,
and the script sets `CONSENT_DB_DUMP` in `config/.env`.

A dump holds real user data. Do not copy, share or upload it. Make a new one with the script.

You can use a dump from another source. Put it in `config/`, and set its file name in
`config/.env` in single quotes, such as `CONSENT_DB_DUMP='my-dump.sql.gz'`. The scripts warn about
a value with no quotes. The name must end in `.sql` or `.sql.gz`. The Postgres image ignores other
files, and the database is then empty.

The database is in the `consent_pgdata` volume, so it stays after `docker compose down`. The image
loads the dump only into an empty volume. To load a new dump, or to try again after a load that
failed, remove the volume, start the stack again, and run `./scripts/index-es.sh`:

```bash
docker compose -f config/docker-compose.yaml -f config/docker-compose.override.yaml rm -sf sqlproxy
docker volume rm consent_pgdata
docker compose -f config/docker-compose.yaml -f config/docker-compose.override.yaml up -d
./scripts/index-es.sh
```

If the load fails, `docker logs localdb` shows the error.

The database image is Postgres 18. A `consent_pgdata` volume from the Postgres 16 image has its
data in a different directory, and the Postgres 18 image stops when it finds it. If `localdb` does
not start after you update, do the same steps to remove the volume and load the dump again.

### Elasticsearch index

[index-es.sh](scripts/index-es.sh) fills the local `dataset` index from the local database, with
the admin endpoint `POST /api/dataset/index`. It uses a `gcloud auth print-identity-token` token, so
your gcloud account must have the Admin role in the loaded database. Run it after the stack starts,
and after each new dump. The script waits up to 5 minutes for Consent to answer on `/liveness`
(set `INDEX_ES_WAIT_SECONDS` to change this). It then deletes the old index, and it fails if a
dataset does not index.

For each local call through the proxy (port 27443), use `gcloud auth print-identity-token`. The
proxy fails on opaque access tokens when it runs under Rosetta.

### Data Showcase fixture

[seed-showcase-fixture.sh](scripts/seed-showcase-fixture.sh) loads synthetic datasets into the local
database for testing showcase request flows (DT-4358): the showcase lookup, the dataset page and a
data access request, all in your local stack. Showcase configs list production identifiers, which
name other datasets locally, so these tests need records that belong to this database.

| Alias | Access | Returned by the showcase lookup |
| ----- | ------ | ------------------------------- |
| `DUOS-990001` | controlled, DAC-approved | Yes |
| `DUOS-990002` | open, with a URL | Yes |
| `DUOS-990003` | external, with a URL | Yes |
| `DUOS-990004` | controlled, not approved | No |
| `DUOS-990005` | controlled, approved, private study | No |

They belong to "Showcase Fixture DAC", two synthetic studies and a synthetic user, all with IDs from
990001, far above the dump's sequences. The script does what the app does when it registers a
dataset: it adds any missing dictionary key, gives each dataset an asset catalog entry (when the
database has the catalog), and moves the alias sequence past 990005. A dataset you register
locally afterwards gets alias 990006 or higher. Running the script again restores the fixture's
rows and keeps any request you made against them. Afterwards, run
[index-es.sh](scripts/index-es.sh), because the dataset page finds datasets through Elasticsearch.
To review a request, add your user to the DAC as its chair. The lookup answers only when the
rendered `consent.yaml` has this block (a dotted `showcase.publicLookupEnabled` key is ignored):

```yaml
showcase:
  publicLookupEnabled: true
```

The script runs `psql` inside the `localdb` container and has no host or credential arguments. It
stops unless `DOCKER_HOST`, `DOCKER_CONTEXT` and the active context all name a local Unix socket. The
SQL ([showcase-fixture.sql](scripts/sql/showcase-fixture.sql)) also refuses to run unless the session
sets `duos.showcase_fixture_target=localdb`, which only the script does. Pasting it into a session
on a shared or production database aborts before any write. Neither file is a Liquibase changeset,
and the image ships only the jar, so no deployment runs them.

### Liquibase

`liquibase.runOnStartup` is an optional flag. The application runs the Liquibase changesets at
startup only when the flag is `true`. If a config omits the flag or the whole `liquibase` block,
the flag is `false`. Environments that run the Liquibase migration Job omit it. In
`terra-helmfile`, that Job is a separate Kubernetes Job that Argo CD runs before the deployment
(sync-wave `-1`). A local database restored from an older dump needs the newer changesets. So
`local-values.yaml` sets the chart value `liquibaseRunOnStartup: true`, and the rendered
`consent.yaml` has this block:

```yaml
liquibase:
  runOnStartup: true
```

A `terra-helmfile` ref from before 2026-10-27 does not have this chart value. With such a ref, the
script shows a warning, and the rendered `consent.yaml` has no `liquibase` block. Then pass
`-Ddw.liquibase.runOnStartup=true` when you start the app.

## Google Cloud Storage credentials

Local development does **not** use a service account key file. Leave `googleStore.password`
unset (or blank) and `GCSService` falls back to
[Application Default Credentials](https://cloud.google.com/docs/authentication/application-default-credentials),
which you obtain once with your own Google account:

```bash
# Act as the dev service account (matches what the deployed dev environment can do):
gcloud auth application-default login \
  --impersonate-service-account consent-dev@broad-dsde-dev.iam.gserviceaccount.com

# Or act as yourself; dsde-engineering already has object access to the dev bucket:
gcloud auth application-default login
```

The access tokens are short-lived, but Application Default Credentials may store a refresh token locally. To remove the local ADC credential, run `gcloud auth application-default revoke`. Do not create or request a JSON key for `consent-dev`: keys on that account are managed by Yale, which disables keys it did not create.

The compose template sets `-Ddw.googleStore.password=` (blank), so the app uses these
credentials. The bucket is `broad-dsde-dev-consent`, which the deployed dev environment also uses.

If GCS calls fail with a quota-project warning when running as yourself, set one:

```bash
gcloud auth application-default set-quota-project broad-dsde-dev
```

Deployed environments are unchanged: the Helm chart mounts a Yale-managed key at
`/etc/service-account.json` and sets `googleStore.password` to that path.

### Running in Docker Compose

The app container has no `gcloud` login of its own. The compose template mounts
`~/.config/gcloud/application_default_credentials.json` read-only, and sets
`GOOGLE_APPLICATION_CREDENTIALS`. If the file does not exist, compose stops with an error. Run
`gcloud auth application-default login` first.

## Spin up application

Make the config first (see "Render Configs"), then:

```bash
./mvnw clean compile
docker compose -f config/docker-compose.yaml -f config/docker-compose.override.yaml up -d
./scripts/index-es.sh
```

The compose template starts the app from `target/classes`, so run `./mvnw clean compile` after each
code change, and restart the `app` service.

Visit the local swagger page at the URL configured for your setup (the compose setup used at
Broad serves https://local.dsde-dev.broadinstitute.org:27443).

## Debugging

Port 7777 is open in the configured docker compose, on `127.0.0.1` only.
Set up a remote debug configuration pointing to `local.dsde-dev.broadinstitute.org`
and the defaults should be correct.

## Developing with a local Elastic Search instance
### Running with X-Pack Security enabled

The `elastic` service in the [compose template](scripts/templates/docker-compose.yaml) turns
security **on**, which is what the security work (`GET /api/elasticSearch/capabilities` and native
DLS/FLS) needs, and keeps a `${ES_SECURITY_ENABLED:-true}` gate so you can drop back to an
unauthenticated cluster for a single run. Two things make it work, and they have to agree:

* `ELASTIC_PASSWORD` in `config/.env` bootstraps the `elastic` superuser.
* The `-Ddw.elasticSearch.authUser` and `-Ddw.elasticSearch.authPassword` flags on the app are the
  credentials Consent sends. They use the same `ELASTIC_PASSWORD`. They are harmless when security
  is off — the ES client only sends credentials in response to a 401 challenge, which a
  security-disabled cluster never issues.

DLS and FLS are Platinum features, so the service self-generates a 30-day **trial** license via
`xpack.license.self_generated.type`. That setting only applies the first time a cluster forms. If
your `elastic` data volume predates it, the cluster keeps its `basic` license and DLS/FLS come back
`LICENSE_BLOCKED`. Activating the trial is a separate, deliberate step — never something a
capability probe does on your behalf — and Consent exposes it as an admin endpoint, so it works the
same way here as it does against a deployed cluster:

```bash
# What tier is this cluster on, and does it still have a trial to spend?
curl -s -H "Authorization: Bearer $(gcloud auth print-identity-token)" \
  'https://local.dsde-dev.broadinstitute.org:27443/api/elasticSearch/license'
# Start it. acknowledge=true is required: one trial per cluster, and it cannot be reverted.
curl -s -X POST -H "Authorization: Bearer $(gcloud auth print-identity-token)" \
  'https://local.dsde-dev.broadinstitute.org:27443/api/elasticSearch/license/trial?acknowledge=true'
```

Both go through the local proxy, and your gcloud account needs the Admin role. Straight at the
cluster works too, and is the quicker path when Consent is not running:

```bash
curl -u elastic:devpassword -XPOST 'localhost:9200/_license/start_trial?acknowledge=true'
curl -s -u elastic:devpassword localhost:9200/_license   # expect "type": "trial"
```

Note that transport SSL stays disabled. ES logs a bootstrap warning about it, which is expected and
correct here — transport SSL is only required for multi-node clusters.

To get an unauthenticated cluster back for a run, without editing your compose file again:

```bash
ES_SECURITY_ENABLED=false docker compose -f config/docker-compose.yaml -f config/docker-compose.override.yaml up -d
```

### Which work actually needs security enabled

Only the capability endpoint and native Elasticsearch document- and field-level security (DLS/FLS)
require it. Application-layer authorization work does not — it never touches Elasticsearch security —
so if you are not working on those, running with `ES_SECURITY_ENABLED=false` is fine.

### Enabling DLS/FLS locally (trial license required)

Enabling security is necessary but **not sufficient** for DLS/FLS. The Docker image self-generates
a **basic** license, and DLS/FLS is a Platinum/Enterprise feature. With a basic license, creating a
role or API key that carries a DLS `query` or an FLS `field_security` grant fails closed with
HTTP 403 `current license is non-compliant for [field and document level security]`. Note that
`POST /_security/api_key` *accepts* such a role descriptor at creation time — the rejection happens
later, on the search request.

Activate the 30-day trial license once the secured cluster is up, either through Consent's admin
endpoint or against the cluster directly:

```bash
# Through Consent (Admin bearer token required); reports what it changed, and refuses without
# acknowledge=true because the trial can be started once per major version per cluster.
curl -s -X POST -H "Authorization: Bearer $(gcloud auth print-identity-token)" \
  'https://local.dsde-dev.broadinstitute.org:27443/api/elasticSearch/license/trial?acknowledge=true'

# Or straight at the cluster.
curl -u elastic:devpassword -XPOST 'localhost:9200/_license/start_trial?acknowledge=true'
curl -u elastic:devpassword 'localhost:9200/_license'   # => "type": "trial"
```

Either way it is a step you take, not one that happens while you are asking a different question:
`GET`/`POST /api/elasticSearch/capabilities` reports the license tier and never changes it, and the
container tests activate the trial from the `@BeforeAll` of the classes that need it rather than from
their shared harness.

Caveats:

- A trial can be started **once per major version per cluster** (`GET /api/elasticSearch/license` reports eligibility
  as `trial_available`, as does `GET /_license/trial_status` on the cluster).
  After 30 days the license reverts to basic and DLS/FLS stops working. For another trial on
  the same major version, wipe the cluster's data volume; after a major-version upgrade, check
  trial_available because the cluster may be eligible again: `docker compose -f config/docker-compose.yaml -f config/docker-compose.override.yaml down` then
  `docker volume rm consent_elastic` (this deletes local indices — they must be re-indexed).
- Authentication, role-based access control, and API keys all work fine on the basic license. Only
  the DLS/FLS grants require trial/Platinum.

### Upgrading the local Elastic Search version

Everything described above — the two security modes, the license gating, and that an unenforceable
DLS/FLS grant fails closed instead of returning unrestricted data — is asserted by tests, so an
upgrade does not need to be re-verified by hand:

```bash
# 1. bump ElasticSearchTestCluster.IMAGE (the only version pin in the test tree)
./mvnw test -Dgroups=elasticsearch
# 2. then match it here: scripts/templates/docker-compose.yaml, pom.xml (elasticsearch-rest-client)
```

The `ElasticSearch*` classes carry the JUnit tag `elasticsearch` and are **not** run by CI — see
"How they run in CI" below. Running them is a deliberate step when changing the Elasticsearch
version or the Epic D security work, not something a build does for you.

See "Qualifying a new Elasticsearch version" in
[the integration test README](src/test/java/org/broadinstitute/consent/integration/README.md).

## How To...

### How to add a new email

DUOS uses SendGrid for sending emails and FreeMarker for expanding email templates before 
passing them to SendGrid. To add a new email, follow these steps:

1. Create the HTML template and add it to [src/main/resources/freemarker](src/main/resources/freemarker).
2. Add a new entry to [EmailType](src/main/java/org/broadinstitute/consent/http/enumeration/EmailType.java) that references that file.
3. Add a new [MailMessage](src/main/java/org/broadinstitute/consent/http/mail/message/MailMessage.java) subclass that references this EmailType and implements methods to provide data for the freemarker template and database operation
4. Add a method to [EmailService](src/main/java/org/broadinstitute/consent/http/service/EmailService.java) that creates this message and passes it to sendMessage().


### How to scan with OWASP
Consent code includes a maven plugin for the OWASP dependency check tool.  Three environment
variables are needed to use this.  You will need the dotNet 8 SDK to generate a report.

Install the dotNet 8 SDK with:

```bash
brew install --cask dotnet-sdk@8
```

Register at the National Vulnerability Database for an API key here:
https://nvd.nist.gov/developers/request-an-api-key

Assign the key value they issue you as environment variable NVD_API_KEY

e.g.

```bash
export NVD_API_KEY=<your api key here>
```

Register at the OSS Index for an API key:
https://ossindex.sonatype.org/

Assign the username you used (email address) to the environment variable OSS_INDEX_USERNAME

e.g.

```bash
export OSS_INDEX_USERNAME=<your username>
```

Assign the API Token (visible on the User Settings page) to the environment variable OSS_INDEX_PASSWORD

e.g.

```bash
export OSS_INDEX_PASSWORD=<your API token>
```

Run the dependency checker:
```bash
./mvnw org.owasp:dependency-check-maven:check
```

### How to check infrastructure dependencies

Dependabot covers the Java, Docker and GitHub Actions dependencies, but not the infrastructure
that deploys Consent and DUOS: Terraform and its modules, Cloud SQL Postgres, the Cloud SQL
Proxy, ArgoCD, External Secrets, and the helm/helmfile/kubectl that Thelma pins. To see how far
those lag behind upstream, run:

```bash
scripts/check-infra-deps.sh
```

This script requires `git`, `curl`, and `jq`; install any missing tools before running it.

It shallow-clones `terra-helmfile` and `terraform-ap-deployments` with your git credentials (both
are private) and prints a Markdown table of current vs. latest versions and end-of-life dates.
Pass `--helmfile-dir` and `--tf-dir` to read existing checkouts instead. It only reports; the
upgrades themselves are PRs to those repos. To track a new pin, add a `check_*` function to `CHECKS`
in the script.

## Integration Testing

Integration tests live in `src/test/java/**/integration/` and are run as part
of the standard `./mvnw test` lifecycle — no special profile, external server, or
manual Postgres setup is required.

### How they work

Each test class extends `ContainerTests`, which uses a JUnit 5
`DropwizardAppExtension` to boot the full application in-process against the
config at `src/test/resources/consent-ci.yaml`. A WireMock server on a free port
stands in for all external services (Sam, ECM, GCS, etc.); `ContainerTests`
overrides the service URLs in the config to point at it.

Database seeding is performed programmatically in `ContainerTests.seedDatabase()`
via typed DAO calls (`@BeforeAll`). The seed data is fully synthetic and
idempotent. To add new baseline rows, extend the relevant `seed*` helper method
inside `ContainerTests`.

### Database

`ContainerTests` starts its own [Testcontainers](https://www.testcontainers.org/)
`PostgreSQLContainer` in a static initializer and passes the container's
coordinates directly to `DropwizardAppExtension` via `ConfigOverride`. The
hardcoded coordinates in `consent-ci.yaml` are never reached at runtime. No
local Postgres is needed in any environment.

### How they run in CI

The GitHub Actions workflow at `.github/workflows/coverage.yaml` runs
`./mvnw clean jacoco:prepare-agent test jacoco:report` on every push/PR to `develop`, which
exercises unit and integration tests together via Testcontainers — no additional CI configuration
is needed. It passes `-DforkCount=2`, so the test classes run in two JVMs at once. Each JVM starts
its own Postgres, application and WireMock instances for the DAO tests, and a second set when it
runs integration tests.

The exception is the Elasticsearch container tests. They are tagged
`elasticsearch`, and the `ci` profile in `pom.xml` — activated by the `CI=true`
that GitHub Actions sets in every job — feeds that tag to surefire's
`excludedGroups`, so they do not run in CI. They start up to three Elasticsearch
containers and exist to qualify a local Elasticsearch version rather than to
gate the build; see "Upgrading the local Elastic Search version" above.
The profile also excludes the `large-search-corpus` tag: the tests that load the
large and extra large search corpus presets into Postgres, which take tens of
seconds. CI still loads the small preset.

To run them in CI anyway (a workflow edit, or a `workflow_dispatch` job), pass an
empty value on the command line, which overrides the profile:

```bash
./mvnw clean jacoco:prepare-agent test jacoco:report -DexcludedTestGroups=
```

### Running integration tests locally

**Integration tests only:**

```bash
./mvnw clean test -Dtest="org.broadinstitute.consent.integration.**"
```

**All tests** (unit + integration together, as CI does):

```bash
./mvnw clean test
```

Note that locally this *also* runs the Elasticsearch container tests and the
large search corpus loads, which CI skips. To match CI exactly, add
`-DexcludedTestGroups=elasticsearch,large-search-corpus`.

To use more cores, add `-DforkCount=<n>` (for example `-DforkCount=4`). Each fork is a JVM with
up to 1 GB of heap, plus up to two Postgres containers. A fork that runs Elasticsearch tests also
starts its own Elasticsearch containers, so add `-DexcludedTestGroups=elasticsearch` unless you
need them.

**From the IDE:** run or debug any test class in the `integration` package
directly — `DAOTestHelper` activates automatically and provides the database.
