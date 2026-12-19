# Runtime configuration

Reference of all parameters that configure a running Technolinator, for operators deploying the container image. The [getting started guide](Getting_Started.md) walks you through the minimal setup step by step.

## Container image

Technolinator is available as container image `ghcr.io/mediamarktsaturn/technolinator:VERSION` ![GitHub release (latest SemVer)](https://img.shields.io/github/v/release/MediaMarktSaturn/technolinator?label=latest%20version&sort=semver&style=flat-square)

There is also an image tagged `fat-VERSION`, which contains even more SDKs (like Swift). See the [adoption doc](./Adoption.md) for fine-tuning the image to your needs.

## Configuration

Technolinator is configured via the parameters below, provided either as environment variables or in a `.env` file in the app's working directory. As a Quarkus application, it also accepts any other [Quarkus configuration source](https://quarkus.io/guides/config-reference), see [Getting started](Getting_Started.md#where-to-put-the-configuration).

Only the GitHub app credentials and the Dependency-Track settings are required, everything else has a default. The parameters of the scheduled [housekeeping](Housekeeping.md#configuration) are described on its own page.

### GitHub app and server

| Parameter                         | Default | Description                                                                                          |
|-----------------------------------|---------|------------------------------------------------------------------------------------------------------|
| `PORT`                            | 8080    | HTTP port to listen on for GitHub webhook events                                                     |
| `QUARKUS_GITHUB_APP_APP_ID`       |         | Created during app creation on GitHub                                                                |
| `QUARKUS_GITHUB_APP_WEBHOOK_SECRET` |       | Created during app creation on GitHub                                                                |
| `QUARKUS_GITHUB_APP_PRIVATE_KEY`  |         | Created during app creation on GitHub                                                                |
| `GITHUB_TOKEN`                    |         | Optional. Raises the GitHub API quota for cdxgen and enables `go mod` projects                       |
| `APP_ENABLED_REPOS`               |         | Comma-separated list of repository names to analyze; all if empty                                    |

### Dependency-Track

| Parameter                                    | Default                | Description                                                                                                                                                                                  |
|----------------------------------------------|------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `DTRACK_APIKEY`                              |                        | API key to access Dependency-Track, its team needs specific [permissions](Dependency-Track_Access.md)                                                                                        |
| `DTRACK_URL`                                 |                        | Base URL of Dependency-Track. Should be the external URL available to Dependency-Track users, as it is also used for links in GitHub commit statuses and comments                            |
| `DTRACK_API_URL`                             | `${DTRACK_URL}/api/v1` | URL to access the Dependency-Track API. Can be overridden, e.g. to use an internal endpoint instead of the public one of `DTRACK_URL`                                                        |
| `DTRACK_BOM_PROCESSING_TIMEOUT_SECONDS`      | 300                    | Maximum time to wait for Dependency-Track to finish processing an uploaded BOM before project metadata (tags, external references) is written. Dependency-Track overwrites metadata while processing |
| `DTRACK_BOM_PROCESSING_POLL_INTERVAL_MILLIS` | 2000                   | Polling interval for the BOM processing state, also base delay for retrying failed project metadata updates                                                                                  |
| `APP_ALWAYS_USE_VERSION_OR_COMMIT_HASH`      | false                  | Always populate the `version` field in Dependency-Track with either a tag name or commit hash instead of the branch. :warning: Very noisy!                                                   |
| `APP_REPO_BACKSTAGE_ANNOTATION_REGEX`        |                        | Set to a non-empty value to read the [`catalog-info.yaml`](https://backstage.io/docs/features/software-catalog/descriptor-format/#annotations-optional) of a repository and add matching annotations as labels to Dependency-Track |
| `APP_ARCHIVE_PROJECTS_ENABLED`               | true                   | Archive all Dependency-Track projects (in all versions) of a repository when the GitHub repository gets archived or deleted                                                                  |
| `APP_RENAME_PROJECTS_ENABLED`                | true                   | Rename all Dependency-Track projects (in all versions) of a repository when the GitHub repository gets renamed. Projects that can't be renamed are archived instead                         |

### SBOM creation

| Parameter                                 | Default                                       | Description                                                                                                                                                                                                                         |
|-------------------------------------------|-----------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `APP_ANALYSIS_TIMEOUT`                    | 60M                                           | Maximum duration of an analysis before it is aborted                                                                                                                                                                                |
| `ANALYSIS_RECURSIVE_DEFAULT`              | true                                          | Default value for the `analysis.recursive` repository config                                                                                                                                                                        |
| `APP_ANALYSIS_CDXGEN_FETCH_LICENSES`      | true                                          | Whether license information is included in the SBOM of the default-branch analysis                                                                                                                                                  |
| `APP_PULL_REQUESTS_CDXGEN_FETCH_LICENSES` | false                                         | Whether license information is included in the SBOM of pull-requests                                                                                                                                                                |
| `APP_CLEAN_WRAPPER_SCRIPTS`               | false                                         | Remove wrapper scripts like `gradlew` or `mvnw`, so these tools are not downloaded                                                                                                                                                  |
| `APP_PREPARE_ENABLED`                     | true                                          | Run the `prepare` scripts of repositories ahead of cdxgen, see [repository config](Repository_Config.md#prepare). The scripts are not sandboxed and never run for pull-requests of forks. If `false`, they are skipped              |
| `CDXGEN_USE_GOSUM`                        | false                                         | Passed to cdxgen, see its [environment variables](https://github.com/CycloneDX/cdxgen#environment-variables)                                                                                                                        |
| `CDXGEN_GO_FLAGS`                         | -e                                            | Passed as `GOFLAGS` to cdxgen (and thus to all `go` calls). `-e` lets `go list` tolerate unresolvable packages, e.g. generated sources that are not committed. Can be overridden per repository via `env: GOFLAGS`                 |
| `CDXGEN_REQUIRED_SCOPE_ONLY_DEFAULT`      | false                                         | Only include the _required_ scope in the created BOM (excludes test scope)                                                                                                                                                          |
| `CDXGEN_EVIDENCE_DEFAULT`                 | false                                         | Create the SBOM with evidence (slows down the process)                                                                                                                                                                              |
| `CDXGEN_FORMULATION_DEFAULT`              | false                                         | Generate the formulation section using git metadata                                                                                                                                                                                 |
| `SENSITIVE_ENV_VARS`                      | see [Dockerfile](/src/main/docker/Dockerfile) | Comma-separated list of env var names that must not be logged                                                                                                                                                                       |
| `ALLOWED_ENV_SUBSTITUTIONS`               | see [Dockerfile](/src/main/docker/Dockerfile) | Comma-separated list of env var names that can be used in the repository config                                                                                                                                                     |
| `APP_CDXGEN_INHERITED_ENV`                |                                               | Comma-separated list of env var names (or prefixes with trailing `*`) handed down from Technolinator's environment to cdxgen and its build tools, in addition to the built-in minimal set, see [Analysis](Analysis.md#environment-of-cdxgen) |

### Pull-requests and branches

| Parameter                                    | Default                                       | Description                                                                                                                                                                                                                         |
|----------------------------------------------|-----------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `APP_PULL_REQUESTS_ENABLED`                  | true                                          | Whether pull-request commenting is enabled                                                                                                                                                                                          |
| `APP_PULL_REQUESTS_IGNORE_BOTS`              | true                                          | Whether pull-requests created by bots are ignored                                                                                                                                                                                   |
| `APP_PULL_REQUESTS_ANALYZER`                 | `depscan`                                     | Which analyzer and report creator to use for pull-requests. Options: `grype`, `depscan`                                                                                                                                             |
| `GRYPE_TEMPLATE`                             | see [Dockerfile](/src/main/docker/Dockerfile) | Template used by grype for vulnerability reports in pull-requests                                                                                                                                                                   |
| `DEPSCAN_TEMPLATE`                           | see [Dockerfile](/src/main/docker/Dockerfile) | Template used by depscan for vulnerability reports in pull-requests                                                                                                                                                                 |
| `GRYPE_CONFIG`                               |                                               | Path to a [grype configuration](https://github.com/anchore/grype#configuration) file used in pull-request analysis                                                                                                                  |
| `APP_PULL_REQUESTS_REQUEST_CHANGES_ENABLED`  | true                                          | Whether pull-requests with vulnerabilities at or above `APP_COMMIT_STATUS_VULNERABILITY_THRESHOLD` get a review requesting changes, dismissed once the vulnerabilities are gone. See [Requesting changes](Analysis.md#requesting-changes) |
| `APP_PULL_REQUESTS_UPLOAD_TO_DTRACK_ENABLED` | false                                         | Whether the SBOM of pull-requests against the default branch (not of forks) is uploaded to Dependency-Track as another version of the project, named like the head branch. See [Branches](Analysis.md#branches)                       |
| `APP_BRANCHES_ANALYZE_PATTERN`               |                                               | Regular expression of the names of the branches besides the default one that are analyzed and uploaded to Dependency-Track on push as another version of the project, e.g. `release/.*\|develop`. See [Branches](Analysis.md#branches) |

### Commit status and check run

| Parameter                                        | Default | Description                                                                                                                                                                                                                                                                                                                   |
|--------------------------------------------------|---------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `APP_COMMIT_STATUS_WRITE_ENABLED`                | true    | Whether the commit status in the repository is updated (the app requires the commit write permission in this case)                                                                                                                                                                                                            |
| `APP_USE_PENDING_COMMIT_STATUS`                  | false   | Whether a `PENDING` commit status is announced when analyzing the default branch                                                                                                                                                                                                                                              |
| `APP_CHECK_RUN_WRITE_ENABLED`                    | true    | Whether pull-requests get a check run *Supply Chain Security Gate* instead of a commit status, with the same rules and threshold. If `false`, or GitHub denies the check run for lack of the permission *Checks: Read and write*, pull-requests get the commit status instead (see `APP_COMMIT_STATUS_WRITE_ENABLED`). Usable as a quality gate, see [Check run](Analysis.md#check-run) |
| `APP_COMMIT_STATUS_VULNERABILITY_THRESHOLD`      | high    | Lowest severity of vulnerabilities, as published by the analyzer (`APP_PULL_REQUESTS_ANALYZER`), that makes the status of a **pull-request** (check run, or commit status if check runs are switched off or not permitted) `failure`, stating the number of vulnerabilities per severity. Options: `critical`, `high`, `medium`, `low`, `none`. `none` writes no commit status and no check run for pull-requests and requests no changes. See [Commit status](Analysis.md#commit-status) |
| `APP_COMMIT_STATUS_DTRACK_METRICS_ENABLED`       | true    | Whether the Dependency-Track risk score and number of vulnerabilities per severity are added to the commit status of the **default branch** once Dependency-Track has them, which is asked for repeatedly after the analysis. Not persistent, a restart ends the attempts, see [Commit status](Analysis.md#commit-status) |
| `APP_COMMIT_STATUS_DTRACK_METRICS_INITIAL_DELAY` | 5M      | Time until Dependency-Track is asked for the metrics the first time after the analysis, doubled for every further attempt                                                                                                                                                                                                     |
| `APP_COMMIT_STATUS_DTRACK_METRICS_MAX_DELAY`     | 4H      | Longest time between two attempts to ask Dependency-Track for the metrics                                                                                                                                                                                                                                                     |
| `APP_COMMIT_STATUS_DTRACK_METRICS_MAX_AGE`       | 24H     | Time after the analysis after which Dependency-Track isn't asked for the metrics anymore                                                                                                                                                                                                                                      |

### Failure reporting

How failed analyses are reported to the repositories is described under [Failure reporting](Analysis.md#failure-reporting).

| Parameter                                       | Default | Description                                                                                                                  |
|-------------------------------------------------|---------|------------------------------------------------------------------------------------------------------------------------------|
| `APP_FAILURE_REPORTING_MODE`                    | on      | Reporting of failed analyses to the repositories. `on`: report, `dry-run`: only log what would be reported, `off`: nothing   |
| `APP_FAILURE_REPORTING_REPOS`                   |         | Comma-separated list of repository names (`name` or `owner/name`) to report failures for; all if empty                       |
| `APP_FAILURE_REPORTING_INCLUDE_LOG_ON_FORK_PRS` | false   | Include the tool log in the status comment of pull-requests from forks. Off by default, as the log is produced by running tools on untrusted code |
| `APP_FAILURE_REPORTING_TIMEOUTS_BEFORE_REPORT`  | 2       | Number of consecutive timeouts of a branch before they are reported as a problem of the repository                           |
| `APP_FAILURE_REPORTING_BOT_LOGIN`               |         | Login of the GitHub app, used to find its own issues and comments. Defaults to the app slug plus `[bot]`                     |

### Logging and metrics

| Parameter                  | Default | Description                                                                                                                                                       |
|----------------------------|---------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `APP_PROCESS_LOGLEVEL`     | INFO    | Log level for OS commands like `cdxgen`. Set to `DEBUG` to see the output of every process. The complete output of failed processes is always logged as a warning |
| `CDXGEN_DEBUG`             | false   | Set to `true` for debug output of the cdxgen command (sets `CDXGEN_DEBUG_MODE=debug` for cdxgen; a `CDXGEN_DEBUG_MODE` in Technolinator's own environment is not handed down) |
| `APP_PUBLISH_REPO_METRICS` | true    | Publish metrics about the analyzed repositories, like contained languages (according to the GitHub API)                                                           |

## Observability

Technolinator's activity is best followed using its log: every push event received is noted, and the output of cdxgen is logged as well.

In addition, Technolinator provides Prometheus metrics about push events and analysis results at `/q/metrics`, and health probes at `/q/health/live` and `/q/health/ready`. The metrics of the scheduled run are listed under [Housekeeping](Housekeeping.md#observability).

A Grafana dashboard that visualizes the metrics is available [here](/_dashboards).
