# Analysis

How to start an analysis on demand, which statuses and reports Technolinator writes for the commits and pull-requests it analyzes, and how it reports failures. For operators and repository owners who want to understand or tune what happens after a push or pull-request.

The parameters mentioned here are described in [Runtime configuration](Runtime_Config.md).

## Manual analysis

An analysis can be triggered on demand, e.g. to analyze a repository for the first time without waiting for a push, or to retry after a failure:

```shell
curl -X POST 'http://localhost:8080/analyze?repository=my-org/my-repo'
```

The analysis runs in the background on the head of the **default branch** and behaves exactly like the one of a push to it:

* The repository configuration (`.github/technolinator.yml`) is read from the default branch.
* `APP_ENABLED_REPOS` and `enable: false` of the repository configuration apply.
* The outcome is reported via commit status, status issue and metrics (`kind="push"`).
* The GitHub app must be installed for the repository.

The parameter `repository` (`owner/repo`) is required exactly once. The response is immediate. A `202` carries the analyzed `commit` and the `traceId` to find the analysis in the log:

| Status | Meaning                                                                                                                              |
|--------|--------------------------------------------------------------------------------------------------------------------------------------|
| `202`  | Analysis started                                                                                                                     |
| `400`  | `repository` missing, given more than once, or not given as `owner/repo`                                                             |
| `404`  | Repository or its default branch not found, or the GitHub app isn't installed for it                                                 |
| `409`  | Repository excluded or disabled by configuration, archived, or an analysis of it (or of the same commit by a push) is in progress    |
| `422`  | The configuration file of the repository can't be read                                                                               |
| `502`  | GitHub couldn't be asked about the repository                                                                                        |

> [!WARNING]
> The endpoint is not protected. Anyone who can reach it can make Technolinator analyze (i.e. build) any repository it has access to. Don't expose it beyond the trusted network, e.g. by not routing `/analyze` through the ingress.

## Branches

By default, only the **default branch** is uploaded to Dependency-Track, as the latest version of the repository's project. Pull-requests get a vulnerability report, but are not uploaded.

Two settings add other branches. Their SBOMs are uploaded to the **same projects** as further versions, named like the branch (`release/1.0`), without any parent project. For repositories with several modules, every module gets such a version.

| Environment variable                         | Description                                                                                                                                                      |
|----------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `APP_BRANCHES_ANALYZE_PATTERN`               | Regular expression matching the **whole** name of branches that are analyzed and uploaded on **push**, e.g. `release/.*\|develop`. Empty: only the default branch |
| `APP_PULL_REQUESTS_UPLOAD_TO_DTRACK_ENABLED` | Uploads the SBOM of **pull-requests against the default branch** as the version named like their head branch. Pull-requests of forks are never uploaded         |

> [!IMPORTANT]
> Enable the scheduled housekeeping (`APP_HOUSEKEEPING_ENABLED`) along with the analysis of branches. Otherwise the versions of deleted branches stay active, which Technolinator warns about on startup. See [housekeeping](Housekeeping.md#rule-archive-deleted-branches).

What happens for such versions:

* **Versions:** They're not the *latest* version of the project, and their upload doesn't archive any other version, neither the default branch's nor other branches'. With one of the settings on, the upload of the default branch doesn't archive other versions either. Versions of deleted branches (and other outdated versions, e.g. the one of a renamed default branch) are archived by the [housekeeping](Housekeeping.md#rule-archive-deleted-branches) instead.
* **Reactivation:** An archived version becomes active again with the next upload of its branch.
* **One upload per commit:** If the version already has the commit (e.g. the branch was pushed and then a pull-request opened for it, or the other way round), the upload is skipped. An upload in progress for the same commit is awaited.
* **Pull-requests and pushes:** Pull-requests are analyzed by their own event (with vulnerability report, check run or commit status, and review), independent of the push. The push of a branch is analyzed and uploaded only, without the vulnerability report. Pull-requests of a pushed branch are therefore not commented on by the push.
* **Not covered:** Tags and deleted branches are never analyzed. Branches of forks are not covered by pushes to the repository, and pull-requests of forks are never uploaded, not even if their head branch is named like the default branch.
* **Incompatible setting:** Can't be combined with `APP_ALWAYS_USE_VERSION_OR_COMMIT_HASH`. Technolinator doesn't start then, as the versions have to be the names of the branches.
* **Commit status of the pushed commit:** The status *Supply Chain Security* tells that the SBOM is available, or that its creation failed or timed out, like for the default branch (and *running* if `APP_USE_PENDING_COMMIT_STATUS` is set).
  * If the commit is the head of a pull-request, which tells about its vulnerabilities by its [check run](#check-run) already, the push writes no commit status, so the pull-request shows a single status. A *running* status written by the push before is completed nevertheless, so it doesn't stay.
  * If check runs are switched off (or not permitted), the pull-request analysis writes the commit status, which overwrites the one of the push.
  * Once the pull-request analysis has written its verdict about the vulnerabilities, the push doesn't overwrite it anymore, as it might be required for merging.
  * The Dependency-Track risk score and vulnerabilities are only added to the status of the default branch, and the status issue is for the default branch only.

## Commit status

Technolinator tells about its analyses by a [commit status](https://docs.github.com/en/rest/commits/statuses) named *Supply Chain Security*. GitHub knows the states `pending`, `success`, `failure` and `error`. Technolinator uses `error` for failed analyses of the default branch (as before), and `failure` for pull-requests.

Writing commit statuses can be switched off with `APP_COMMIT_STATUS_WRITE_ENABLED`.

### Default branch

The status of the head commit tells about the SBOM only: `success` (*SBOM available*, or *no SBOM available* if there is nothing to analyze) or `error` if the analysis failed or timed out. A `pending` status (*SBOM creation running*) is written before, if `APP_USE_PENDING_COMMIT_STATUS` is set.

The *Details* of the status link to:

* the Dependency-Track project of the repository, if an SBOM is available, regardless of its vulnerabilities. For multi-module repositories, that's the parent project grouping the projects of the modules (or the search for the repository's projects, if the parent project couldn't be created).
* the [status issue](#failure-reporting) telling about the failure, if the analysis failed or timed out. There's no link if there is no status issue, e.g. because the failure isn't one the repository owners can act on, or failure reporting is switched off. If one module of a multi-module repository fails, the analysis fails as a whole.
* nowhere, if there is nothing to analyze, or while the analysis runs.

Dependency-Track analyzes the SBOM after the upload, so it doesn't know the vulnerabilities by then. After a successful analysis, Technolinator therefore asks it in the background for the metrics of the uploaded projects. Once they are there, it writes the status again, adding the **risk score** and the **number of vulnerabilities per severity** as Dependency-Track calculated them. For multi-module repositories they are summed up over the modules; the parent project has no SBOM of its own and doesn't count.

```text
SBOM available, risk score 42, vulnerabilities: 1 critical, 2 high, 3 medium, 4 low
```

The state stays `success`: Dependency-Track's findings don't fail the status of the default branch.

How the metrics update works:

* **Schedule:** The first attempt is made after 5 minutes (`APP_COMMIT_STATUS_DTRACK_METRICS_INITIAL_DELAY`). Every further attempt comes after twice the time of the one before, but never later than after 4 hours (`..._MAX_DELAY`): 5, 10, 20, 40, 80, 160, 240, 240, ... minutes. After 24 hours (`..._MAX_AGE`) the attempts end.
* **When metrics count:** They are used as soon as Dependency-Track calculated them after it processed the last BOM of every uploaded project. That is when it has analyzed the vulnerabilities of the new SBOM (or any time later, if its metrics were refreshed meanwhile).
* **Which projects count:** Other projects of the repository don't, e.g. ones of modules that don't exist anymore, or versions of other branches. If one of the uploaded projects is deleted or archived meanwhile, the attempts end without updating the status.
* **Restarts and newer analyses:** A newer analysis of the repository replaces the attempts of the one before. The attempts are kept in memory only, so they end with a restart of Technolinator. The [housekeeping](Housekeeping.md#action-update-commit-status) catches up on those, and on metrics changed since.
* **Switch off:** `APP_COMMIT_STATUS_DTRACK_METRICS_ENABLED=false`.

### Pull-requests

The head commit of a pull-request gets a status telling about the vulnerabilities the analysis found, which are determined anyway for the pull-request comment:

| State     | Description                                                                            | When                                                   | Details link to      |
|-----------|----------------------------------------------------------------------------------------|--------------------------------------------------------|----------------------|
| `pending` | `SBOM creation running, vulnerability status unknown`                                  | The analysis starts                                    | Dependency-Track     |
| `success` | `No vulnerabilities of severity high or above (0 critical, 0 high, 3 medium, 4 low)`   | There are no vulnerabilities at or above the threshold | Dependency-Track     |
| `failure` | `Vulnerabilities of severity high or above found: 1 critical, 2 high, 0 medium, 3 low` | There are vulnerabilities at or above the threshold    | Pull-request comment |
| `failure` | `Analysis failed, vulnerability status unknown`                                         | The SBOM creation or the vulnerability analysis failed | Pull-request comment |
| `failure` | `Analysis timed out, vulnerability status unknown`                                     | The analysis took longer than `APP_ANALYSIS_TIMEOUT`   | Pull-request comment |

*Pull-request comment* is the comment of Technolinator on the pull-request with the vulnerability report (and the cause of a failure, see [failure reporting](#failure-reporting)). If there is none, e.g. because there was nothing to report, the details link to the repository's projects in Dependency-Track as well.

This is the commit status of pull-requests only if check runs are switched off (`APP_CHECK_RUN_WRITE_ENABLED=false`) or not permitted (see [check run](#check-run)). Otherwise pull-requests get no commit status but the very same as a [check run](#check-run), so there is a single status on the pull-request.

The threshold is set globally via `APP_COMMIT_STATUS_VULNERABILITY_THRESHOLD` (`app.commit_status.vulnerability_threshold`). It is the lowest severity making the status fail:

| Value               | Effect                                                                                                                                                              |
|---------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `critical`          | Fail on critical vulnerabilities                                                                                                                                    |
| `high` (default)    | Fail on high and critical vulnerabilities                                                                                                                           |
| `medium`            | Fail on medium and above                                                                                                                                            |
| `low`               | Fail on any vulnerability with a severity                                                                                                                           |
| `none`              | Pull-requests get neither a commit status nor a check run nor a review requesting changes                                                                           |

Pull-requests don't get them either if pull-requests aren't analyzed (`APP_PULL_REQUESTS_ENABLED`). `APP_COMMIT_STATUS_WRITE_ENABLED` switches off the commit status, which is the status of pull-requests only if check runs are switched off or not permitted.

### Check run

Instead of the commit status, the head commit of a pull-request gets a [check run](https://docs.github.com/en/rest/checks/runs) named *Supply Chain Security Gate*, so there is a single status on the pull-request. It follows the very same rules as described [above](#pull-requests): it is written at the same points in time, for the same reasons and with the same threshold (see the [quality gate](#quality-gate) for the cases it isn't written). If check runs are switched off or not permitted, the commit status is written for pull-requests instead.

| Status        | Conclusion | Title (the same as the description of the commit status)                               | When                                                                                               |
|---------------|------------|----------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|
| `in_progress` |            | `SBOM creation running, vulnerability status unknown`                                  | The analysis starts                                                                                |
| `completed`   | `success`  | `No vulnerabilities of severity high or above (0 critical, 0 high, 3 medium, 4 low)`   | There are no vulnerabilities at or above the threshold                                             |
| `completed`   | `failure`  | `Vulnerabilities of severity high or above found: 1 critical, 2 high, 0 medium, 3 low` | There are vulnerabilities at or above the threshold                                                |
| `completed`   | `failure`  | `Analysis failed, vulnerability status unknown`, `Analysis timed out, ...`             | The SBOM creation or the vulnerability analysis failed, or took longer than `APP_ANALYSIS_TIMEOUT` |

* **Links:** Its details link to the same as described for the commit status, and the text links to the repository's projects in Dependency-Track.
* **Text:** It refers to the comment of Technolinator on the pull-request only if there is one. A failed vulnerability analysis (e.g. of `depscan`) is a failure of Technolinator, not of the repository, so it isn't commented on: the text tells so instead.
* **History:** Every state is written as a new check run of the same name on the commit, GitHub takes the latest one into account.
* **Name:** It differs from the context of the commit status (of the default branch) on purpose, so a branch protection can require exactly one of them.
* **Permission:** It needs the GitHub app permission **Checks: Read and write**, see [Adoption](Adoption.md#github-app-requirements). Installations of the app have to accept that permission.
  * As long as GitHub denies the check run for lack of the permission, the commit status is written instead (logged as a warning), so the pull-request still gets its status.
  * Other failures writing the check run are logged and don't affect the analysis and the review.
  * Set `APP_CHECK_RUN_WRITE_ENABLED=false` to always write the commit status for pull-requests, without trying check runs.

### Quality gate

The check run of pull-requests (or their commit status, if check runs are switched off) can be used as a quality gate in a branch protection rule or ruleset. Enable *Require status checks to pass*, then add:

* **Supply Chain Security Gate** (check run, source: the GitHub app), or
* **Supply Chain Security** (commit status, only if check runs are switched off or not permitted).

Pull-requests can't be merged then until the SBOM was created and no vulnerability at or above `APP_COMMIT_STATUS_VULNERABILITY_THRESHOLD` was found. A failed or timed out analysis blocks as well.

> [!TIP]
> Select the GitHub app as the source of the required check run, so no other app can satisfy it. GitHub offers a check in the rule only after it has been reported on any commit of the repository.

> [!WARNING]
> Make sure the gate doesn't wait forever. **Neither the check run nor the commit status is written** if:
>
> * the pull-request is by a bot, which is ignored by default (`APP_PULL_REQUESTS_IGNORE_BOTS=true`; set it to `false` to analyze e.g. Renovate or Dependabot pull-requests),
> * pull-requests are not analyzed at all (`APP_PULL_REQUESTS_ENABLED=false`),
> * the repository is excluded (`APP_ENABLED_REPOS`, `enable: false` or `enablePullRequestReport: false` in its [repository configuration](Repository_Config.md)),
> * the threshold is `none`.
>
> A required check that is never reported stays *Expected — Waiting for status to be reported*. Don't require the check for repositories that are not to be gated.

### Requesting changes

If the analysis of a pull-request finds vulnerabilities at or above the same threshold, Technolinator reviews the pull-request with *Request changes*, stating the number of vulnerabilities per severity, pinned to the analyzed commit. The commit status or check run fail alongside, so a branch protection can require it.

* **Updates:** The review is kept while the analysis states the same numbers, and replaced (the old one is dismissed) if they change.
* **Resolution:** Once the analysis doesn't find vulnerabilities at or above the threshold anymore, the review is dismissed, so it doesn't block the merge. If the vulnerabilities can't be determined (the analysis failed or timed out), an existing review stays as it is.
* **History:** The text of the review tells the progress of the pull-request: with every change of the status, the previous status is struck through and the new one is appended, either the new numbers of vulnerabilities or that they are resolved. The history is carried over to a replacing review, and the text of the dismissed review is updated with the resolution (the last 20 statuses are kept).
* **Hiding:** As the latest review tells the whole history, earlier reviews of Technolinator are hidden as *outdated* (like *Hide* in the GitHub UI does), so the pull-request shows just one of them expanded. Hiding is best effort: if it fails, it is logged, and the reviews stay visible.
* **Scope:** Only reviews written by the GitHub app, requesting changes (or having done so before being dismissed) and carrying Technolinator's marker are touched. Reviews of people never are.
* **Permission:** It needs the permission *Pull requests: Read and write* of the GitHub app, which commenting needs, too. A review failing to be written is logged and doesn't affect the analysis.
* **Switch off:** `APP_PULL_REQUESTS_REQUEST_CHANGES_ENABLED=false`.

The vulnerabilities are those the analyzer of `APP_PULL_REQUESTS_ANALYZER` (`depscan` by default) publishes, so they are the ones shown in the pull-request comment. Dependency-Track may know more or other ones. They are counted per severity (critical, high, medium, low), and findings without a severity (*unspecified*) never reach the threshold.

For that, the report templates (`depscan.j2`, `grype.tmpl`) state the numbers in an invisible comment at the start of the report of each project:

```html
<!-- technolinator-severities critical=1 high=2 medium=3 low=4 unspecified=5 -->
```

> [!IMPORTANT]
> Custom report templates need to state the severities this way as well. Otherwise the vulnerability status is *unknown* as soon as there are findings.

## Tools

Technolinator itself creates no SBOMs, it runs other tools on a checkout of the repository. Knowing them helps to understand why an analysis fails:

| Tool | Purpose |
|------|---------|
| **[cdxgen](https://github.com/CycloneDX/cdxgen)** | Creates the SBOM, see below |
| **Build tools and SDKs** | Those of the container image, see below |
| **[sbomqs](https://github.com/interlynk-io/sbomqs)** | Rates the quality of the SBOM |
| **[depscan](https://github.com/owasp-dep-scan/dep-scan)** (or alternatively **[grype](https://github.com/anchore/grype)**) | Creates the vulnerability reports of pull-requests |
| **[Dependency-Track](https://dependencytrack.org/)** | Receives the SBOMs |

**cdxgen** detects the languages and build systems of the repository and, for most of them, runs the build tool of the repository itself to get the dependencies: Maven (`mvn`), Gradle (`gradle`, or the wrapper if the repository has one), `npm`/`yarn`/`pnpm`, `go`, `pip`, `cargo`, `dotnet`, Flutter/`pub`, ... That is why a failing analysis is nearly always a failing build of the repository, and why the log of a failure is the output of those tools, relayed by cdxgen.

Technolinator runs `cdxgen --spec-version 1.7 -o sbom.json ...` in the analyzed folder of the checkout. The options follow the [repository configuration](Repository_Config.md) (`analysis`, `jdk`, `maven`, `gradle`, `env`, ...). The [environment](#environment-of-cdxgen) is limited, and there are no credentials for private package repositories unless the repository configuration or the operator provides them.

**Build tools and SDKs** are those of the container image, see its [Dockerfile](../src/main/docker/Dockerfile): several JDKs (selectable by `jdk.version`), Maven, Gradle, sbt, Node.js with npm and yarn, Go, Python, PHP with Composer, Ruby and, in the `fat-` images, further ones like Swift. Repositories needing others can use a [derived image](Adoption.md).

The versions of the tools are defined in the [workflow](../.github/workflows/ci.yml) and the [Dockerfile](../src/main/docker/Dockerfile) of the release. To run cdxgen on your machine like Technolinator does, install it (and the build tools of your project) as described in [Contribution](Contribution.md#installing-the-required-tools). Failure reports contain the exact steps to reproduce a failure, see [Failure reporting](#failure-reporting).

## Environment of cdxgen

cdxgen and the build tools it starts (Maven, Gradle, npm, ...) run on the code of the analyzed repository, so they don't get Technolinator's whole environment: secrets like the GitHub app key or the Dependency-Track API key are not handed down.

They get:

* the variables Technolinator sets for cdxgen itself (`GITHUB_TOKEN`, `MVN_ARGS`, `GRADLE_ARGS`, `JAVA_HOME`, ...),
* the `env` entries of the [repository configuration](Repository_Config.md), with `${VAR}` substitutions resolved from the variables allowed by `ALLOWED_ENV_SUBSTITUTIONS`,
* a minimal set of inherited variables the tools need to work:
  * `PATH`, `HOME`, `USER`, `LANG`/`LC_*`, `TZ` and temp dirs,
  * the tool locations (`JAVA*_HOME`, `MAVEN_*`, `GRADLE_*`, `NODE_HOME`, `GO*`, `SDK_DIR`, ...),
  * proxy and CA settings (`HTTP(S)_PROXY`, `NO_PROXY`, `SSL_CERT_*`),
  * `GIT_ASKPASS` and `CDXGEN_*`,
* everything listed in `APP_CDXGEN_INHERITED_ENV` (comma separated names, a trailing `*` makes a prefix), e.g. `GITHUB_USER` if a build reads it.

Builds needing further values should get them via the `env` of the repository configuration.

The `prepare` script of a repository (see [repository configuration](Repository_Config.md#prepare)) gets the same environment, except for:

* the `GITHUB_TOKEN`,
* the variables listed in `SENSITIVE_ENV_VARS`,
* inherited variables whose names look like secrets (containing `TOKEN`, `SECRET`, `PASSWORD`, `PASSWD`, `PASSPHRASE`, `APIKEY`, `API_KEY`, `PRIVATE_KEY`, `ACCESS_KEY` or `CREDENTIAL`, case-insensitive).

Variables explicitly configured by the repository via `env` are kept. `HOME`, `TMPDIR` and the XDG directories point to a private scratch directory of the analysis.

> [!WARNING]
> The `prepare` script runs without a sandbox, with the permissions of Technolinator.

## Failure reporting

If an analysis fails for a reason the repository owners can act on (e.g. a broken build the SBOM generator can't cope with, an unresolvable dependency, a repeated timeout), Technolinator tells them on GitHub. Where depends on what was analyzed:

| Analyzed        | Reported in                                      | *Details* of the status or check run link to |
|-----------------|--------------------------------------------------|----------------------------------------------|
| Default branch  | A [status issue](#status-issue-default-branch)   | The issue                                    |
| Pull-request    | The [Technolinator comment](#pull-request-comment) | The comment                                |

### Status issue (default branch)

A single issue labelled `technolinator` acts as status dashboard. Its description contains:

* the failing command and the (secret-redacted) tool log, e.g. of cdxgen. The log is shown as it is, Technolinator doesn't try to interpret it.
* a *Reproduce locally* section with
  * how to make a clean checkout of the analyzed commit,
  * which files Technolinator removes beforehand (`analysis.excludes` of the repository configuration, the `.github` folder and wrapper scripts, depending on the settings of the instance),
  * which environment to set: what Technolinator passes to cdxgen on purpose, like the JDK of the repository configuration, with the values of secrets masked as `***`. What is merely inherited from the container, like `PATH` or the locations of the [tools](#tools), is left out.
  * the `prepare` script of the repository configuration if there is one (run ahead of cdxgen, as Technolinator does),
  * the exact cdxgen command to run.

Lifecycle of the issue:

* Only one status issue is open per repository. While the analysis keeps failing, the issue is updated instead of creating new ones.
* Once the analysis of the default branch succeeds again, the issue is commented and closed. The next failure creates a new issue.
* Closing the issue manually **mutes** the reporting for the repository until the next successful analysis of the default branch.
* The issue is assigned to the users listed in the repository's `CODEOWNERS` (individual users only, teams can't be assigned).
* Repositories with disabled issues are skipped.
* The commit status of the failed analysis links to the issue (*Details*).

### Pull-request comment

The status is put into the one Technolinator comment of the pull-request, which is updated with every attempt. It is merged with the vulnerability report, so there is still only one comment. If the analysis succeeds later on, the comment is updated with a short note and stays.

The comment contains the same information as the status issue. For pull-requests from forks, neither the log nor the instructions to reproduce are shown, unless `APP_FAILURE_REPORTING_INCLUDE_LOG_ON_FORK_PRS` is set. The check run (or the commit status, if check runs are switched off) of the failed analysis links to the comment (*Details*).

### Several projects and condensed logs

Repositories analyzed as several projects (see `projects` in the [repository configuration](Repository_Config.md)) fail partially: the report names each failing project and its folder (`Module`), and states how many of the projects were analyzed successfully. Only the failing projects are affected and shown in detail.

The tool log is condensed before it is shown: cdxgen's environment audit tables and long dependency trees (printed by build tools in debug mode) are cut out, so the actual error stays visible.

### Failures that are not reported

Failures the repository can't fix (checkout failures, Dependency-Track unavailable, unexpected errors) are not reported but only logged and counted in the metrics `analysis_failures`, `failure_report_actions` and `failure_report_errors`.

### Configuration

The feature is `on` by default and requires the GitHub App permissions *Issues: Read and write* and *Pull requests: Read and write*, see [Adoption](Adoption.md#github-app-requirements).

| Setting                                     | Effect                                                                                                              |
|---------------------------------------------|---------------------------------------------------------------------------------------------------------------------|
| `APP_FAILURE_REPORTING_MODE=dry-run`        | Only log what would be reported                                                                                     |
| `APP_FAILURE_REPORTING_MODE=off`            | Disable failure reporting                                                                                           |
| `reporting` in the [repository configuration](Repository_Config.md) | Repositories can opt out                                                                    |

Without the issue permission, status issues can't be written: the errors are logged and counted in `failure_report_errors`.
