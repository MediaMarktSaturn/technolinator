# Inside Technolinator

How Technolinator processes events, derived from the code flows.

GitHub tells Technolinator about what happens in the repositories by webhooks, which the [quarkus-github-app](https://docs.quarkiverse.io/quarkus-github-app/dev/index.html) extension hands to the dispatchers of the `events` package. A dispatcher decides whether an event is relevant, and hands it to the `AnalysisProcessHandler`, which orchestrates the tools and Dependency-Track and tells the dispatcher what to report to GitHub.
Everything is built on Mutiny `Uni`s: blocking calls to GitHub run on the worker pool, and outcomes are modelled as [`Result`](../src/main/java/com/mediamarktsaturn/technolinator/Result.java) (success or failure) and [`Project`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/Project.java) (available, list or none), rather than by exceptions.

How to find your way from the diagrams to the code:

* the nodes of the building blocks are links to the classes
* the participants of the sequence diagrams have a *source code* menu linking to their classes, if the renderer supports it
* the tables below each diagram link to the functions doing the steps. As the links point to lines, they might lag behind a bit after the code changed.

## Building blocks

```mermaid
flowchart TD
    GitHub([GitHub])
    User([User])
    DTrack([Dependency-Track])

    Push[OnPushDispatcher]
    PullRequest[OnPullRequestDispatcher]
    Release[OnReleaseDispatcher]
    Repository[OnRepositoryDispatcher]
    Endpoint[AnalysisEndpoint]
    Trigger[AnalysisTrigger]

    Handler[AnalysisProcessHandler]

    RepositoryService[RepositoryService]
    Cdxgen[CdxgenClient]
    Reporting["VulnerabilityReporting (Grype or Depscan)"]
    Sbomqs[SbomqsClient]
    DTrackClient[DependencyTrackClient]
    Failure[FailureReporter]
    Reviewer[PullRequestReviewer]
    Metrics[CommitStatusMetricsUpdater]

    GitHub -->|push| Push
    GitHub -->|pull_request| PullRequest
    GitHub -->|release| Release
    GitHub -->|repository| Repository
    User -->|"POST /analyze"| Endpoint
    Endpoint --> Trigger
    Trigger --> Push

    Push --> Handler
    PullRequest --> Handler
    Release --> Handler
    Repository --> Handler

    Handler --> RepositoryService
    Handler --> Cdxgen
    Handler --> Reporting
    Handler --> Sbomqs
    Handler --> DTrackClient
    Handler --> Failure
    PullRequest --> Reviewer
    Push --> Metrics
    Metrics --> DTrackClient

    DTrackClient --> DTrack

    click Push "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java"
    click PullRequest "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java"
    click Release "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnReleaseDispatcher.java"
    click Repository "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnRepositoryDispatcher.java"
    click Endpoint "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/AnalysisEndpoint.java"
    click Trigger "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/AnalysisTrigger.java"
    click Handler "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java"
    click RepositoryService "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/git/RepositoryService.java"
    click Cdxgen "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/CdxgenClient.java"
    click Reporting "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/VulnerabilityReporting.java"
    click Sbomqs "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/SbomqsClient.java"
    click DTrackClient "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java"
    click Failure "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/report/FailureReporter.java"
    click Reviewer "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/report/PullRequestReviewer.java"
    click Metrics "https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/status/CommitStatusMetricsUpdater.java"
```

| Package                                                                    | Responsibility                                                                                                                                                                                           |
|----------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| [`events`](../src/main/java/com/mediamarktsaturn/technolinator/events)           | Receive GitHub events and requests of the `/analyze` endpoint, decide about their relevance, write commit statuses and check runs, publish metrics                                                         |
| [`handler`](../src/main/java/com/mediamarktsaturn/technolinator/handler)         | `AnalysisProcessHandler`: the analysis pipeline shared by all kinds of events, and the operations on Dependency-Track projects triggered by events                                                          |
| [`git`](../src/main/java/com/mediamarktsaturn/technolinator/git)                 | Checkout of a repository ref, the repository's `technolinator.yml` ([`TechnolinatorConfig`](../src/main/java/com/mediamarktsaturn/technolinator/git/TechnolinatorConfig.java)), which branches are analyzed |
| [`sbom`](../src/main/java/com/mediamarktsaturn/technolinator/sbom)               | Wrappers around cdxgen, grype, depscan and sbomqs, and the client of the Dependency-Track API                                                                                                              |
| [`report`](../src/main/java/com/mediamarktsaturn/technolinator/report)           | Tell about analyses to the repositories: pull-request comments and reviews, status issues, see [Analysis](Analysis.md)                                                                                    |
| [`status`](../src/main/java/com/mediamarktsaturn/technolinator/status)           | Commit status helpers, and the later addition of Dependency-Track metrics to the commit status                                                                                                            |
| [`housekeeping`](../src/main/java/com/mediamarktsaturn/technolinator/housekeeping) | Scheduled cleanup of Dependency-Track projects, independent of events, see [Housekeeping](Housekeeping.md)                                                                                               |
| [`os`](../src/main/java/com/mediamarktsaturn/technolinator/os)                   | Running external processes, with a restricted environment                                                                                                                                                 |

## Process overview

### Push events

A push is analyzed if it's on the default branch of an enabled repository, or on a branch matching `app.branches.analyze.pattern`.
Pushes deleting a ref are ignored, as the Dependency-Track projects of deleted branches are archived by the [housekeeping](Housekeeping.md).
The analysis itself is described [below](#analysis-pipeline), the dispatcher is about the reporting of its outcome.

```mermaid
sequenceDiagram
    participant GitHub
    participant OnPushDispatcher
    participant AnalysisProcessHandler
    participant FailureReporter
    participant CommitStatusMetricsUpdater
    participant DependencyTrackClient
    participant DTrack as Dependency-Track

    link OnPushDispatcher: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java
    link AnalysisProcessHandler: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java
    link FailureReporter: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/report/FailureReporter.java
    link CommitStatusMetricsUpdater: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/status/CommitStatusMetricsUpdater.java
    link DependencyTrackClient: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java

    GitHub -->> OnPushDispatcher: Send push event
    OnPushDispatcher ->> OnPushDispatcher: onPush() ignores deleted refs, eligibility() checks relevance

    opt Push on default branch, or on branch matching app.branches.analyze.pattern

        opt app.use_pending_commit_status
            OnPushDispatcher -->> GitHub: Commit status 'Pending'
        end
        Note over OnPushDispatcher,GitHub: Other branches than the default one write no status if a pull-request tells about the commit already

        OnPushDispatcher ->>+ AnalysisProcessHandler: analyze() starts onPush(), limited by app.analysis_timeout
        Note right of AnalysisProcessHandler: Analysis pipeline, see below
        AnalysisProcessHandler -->>- OnPushDispatcher: AnalysisOutcome with Project

        alt Process succeeded
            OnPushDispatcher -->> GitHub: Commit status 'OK'
            opt Default branch with uploaded SBOM
                OnPushDispatcher -->> CommitStatusMetricsUpdater: Track commit status
            end
        else Process failed
            OnPushDispatcher -->> GitHub: Commit status 'Error', linking to the status issue
        else Process timed out or failed unexpectedly
            OnPushDispatcher ->> FailureReporter: onDefaultBranchTimeout() for the default branch
            OnPushDispatcher -->> GitHub: Commit status 'Failure', linking to the status issue
        end

    end

    loop Backoff of 5 minutes, doubled up to 4 hours, until current, for 24 hours at most
        CommitStatusMetricsUpdater ->> DependencyTrackClient: getCurrentMetrics()
        DependencyTrackClient ->> DTrack: Fetch metrics of the projects
    end
    CommitStatusMetricsUpdater -->> GitHub: Commit status 'OK' with risk score and vulnerabilities
```

| Step                                       | Code                                                                                                                                                                                                                                                              |
|--------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Receive the event                          | [`OnPushDispatcher.onPush()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L57)                                                                                                                                                |
| Check relevance                            | [`OnPushDispatcher.eligibility()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L88), [`isNonDefaultBranchEligibleForAnalysis()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L370), [`BranchAnalysisConfig`](../src/main/java/com/mediamarktsaturn/technolinator/git/BranchAnalysisConfig.java) |
| Analyze and report, shared with the manual analysis | [`OnPushDispatcher.analyze()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L109)                                                                                                                                      |
| Skip the status if a pull-request tells    | [`OnPushDispatcher.statusCommit()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L209)                                                                                                                                         |
| Commit status of the outcome               | [`OnPushDispatcher.reportAnalysisResult()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L284), [`reportFailure()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L192), [`reportTimeout()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L182) |
| Add Dependency-Track metrics later on      | [`CommitStatusMetricsUpdater.track()`](../src/main/java/com/mediamarktsaturn/technolinator/status/CommitStatusMetricsUpdater.java#L95), [`scheduleAttempt()`](../src/main/java/com/mediamarktsaturn/technolinator/status/CommitStatusMetricsUpdater.java#L122), [`attempt()`](../src/main/java/com/mediamarktsaturn/technolinator/status/CommitStatusMetricsUpdater.java#L154), [`DependencyTrackClient.getCurrentMetrics()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L728) |

The delays of the metrics are configurable, see [Runtime configuration](Runtime_Config.md). The attempts are kept in memory only, so a restart ends them, which the housekeeping action `update-commit-status` catches up on.

### Analysis pipeline

`AnalysisProcessHandler.handleAnalysis()` is the very same for pushes, pull-requests and the [manual analysis](#manual-analysis). What differs is decided by the type of the event: whether it is a fork, on the default branch, or on a branch that is uploaded.

```mermaid
sequenceDiagram
    participant AnalysisProcessHandler
    participant RepositoryService
    participant GitHub
    participant CdxgenClient
    participant VulnerabilityReporting
    participant FailureReporter
    participant SbomqsClient
    participant DependencyTrackClient
    participant DTrack as Dependency-Track

    link AnalysisProcessHandler: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java
    link RepositoryService: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/git/RepositoryService.java
    link CdxgenClient: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/CdxgenClient.java
    link VulnerabilityReporting: VulnerabilityReporting @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/VulnerabilityReporting.java
    link VulnerabilityReporting: GrypeClient @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/GrypeClient.java
    link VulnerabilityReporting: DepscanClient @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/DepscanClient.java
    link FailureReporter: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/report/FailureReporter.java
    link SbomqsClient: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/SbomqsClient.java
    link DependencyTrackClient: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java

    Note over AnalysisProcessHandler: handleAnalysis()

    AnalysisProcessHandler ->>+ RepositoryService: getRepositoryDetails()
    RepositoryService -->>- AnalysisProcessHandler: RepositoryDetails with name, version and topics

    AnalysisProcessHandler ->>+ RepositoryService: createCheckoutCommand() and execute()
    RepositoryService ->> GitHub: Download the ref as zip
    RepositoryService -->>- AnalysisProcessHandler: LocalRepository

    AnalysisProcessHandler ->> CdxgenClient: createCommands() for the modules of the repository config
    loop Every module, in parallel unless prepare scripts are configured
        AnalysisProcessHandler ->>+ CdxgenClient: SbomCreationCommand.execute()
        CdxgenClient ->> CdxgenClient: Remove excluded files, run prepare script, run cdxgen isolated, parse the SBOM
        CdxgenClient -->>- AnalysisProcessHandler: SBOMGenerationResult
    end

    opt Pull-requests are open with the analyzed branch as head
        AnalysisProcessHandler ->> VulnerabilityReporting: createVulnerabilityReport() of every SBOM
        AnalysisProcessHandler ->> FailureReporter: updatePullRequest()
        FailureReporter ->> GitHub: Create or update the comment of each pull-request
    end

    alt Fork, or branch that is not uploaded
        Note over AnalysisProcessHandler,DTrack: Nothing is uploaded
    else Default branch, or branch to be uploaded
        opt Multiple modules on the default branch
            AnalysisProcessHandler ->> DependencyTrackClient: createOrUpdateParentProject()
            DependencyTrackClient ->> DTrack: Upsert parent project
        end
        loop Every SBOM
            AnalysisProcessHandler ->> SbomqsClient: calculateQualityScore()
            AnalysisProcessHandler ->>+ DependencyTrackClient: uploadSBOM() or uploadBranchSBOM()
            DependencyTrackClient ->> DTrack: Upload SBOM
            opt Default branch while no other branches are analyzed
                DependencyTrackClient ->> DTrack: Deactivate other versions of the project
            end
            DependencyTrackClient ->> DTrack: Wait until the SBOM is processed
            DependencyTrackClient ->> DTrack: Patch project metadata
            DependencyTrackClient -->>- AnalysisProcessHandler: Project
        end
    end

    opt Push on default branch
        AnalysisProcessHandler ->> FailureReporter: onDefaultBranchAnalysis()
        FailureReporter ->> GitHub: Open, update or close the status issue
        FailureReporter -->> AnalysisProcessHandler: Link to the status issue if failed
    end

    Note over AnalysisProcessHandler: The checkout is removed when done
```

| Step                                           | Code                                                                                                                                                                                                                                                                  |
|------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Entry points                                   | [`AnalysisProcessHandler.onPush()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L147), [`onPullRequest()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L133), the pipeline is [`handleAnalysis()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L199) |
| Repository details                             | [`RepositoryService.getRepositoryDetails()`](../src/main/java/com/mediamarktsaturn/technolinator/git/RepositoryService.java#L123), plus the annotations of a `catalog-info.yaml` by [`addBackstageManifestTags()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L307) |
| Checkout                                       | [`checkoutAndGenerateSBOMs()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L529), [`RepositoryService.createCheckoutCommand()`](../src/main/java/com/mediamarktsaturn/technolinator/git/RepositoryService.java#L52), [`downloadReference()`](../src/main/java/com/mediamarktsaturn/technolinator/git/RepositoryService.java#L59) |
| SBOM creation                                  | [`generateSboms()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L535), [`executeCommands()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L558), [`CdxgenClient.createCommands()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/CdxgenClient.java#L240), [`SbomCreationCommand.execute()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/CdxgenClient.java#L206), [`Preparation.prepare()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/Preparation.java#L52), [`CdxgenClient.generateSbom()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/CdxgenClient.java#L351), [`parseSbom()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/CdxgenClient.java#L389) |
| Vulnerability reports, pull-request comments   | [`handlePullRequests()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L346), [`createReports()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L415), [`GrypeClient.createVulnerabilityReport()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/GrypeClient.java#L59) or [`DepscanClient.createVulnerabilityReport()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DepscanClient.java#L50) as chosen by [`VulnerabilityReportingConfig`](../src/main/java/com/mediamarktsaturn/technolinator/config/VulnerabilityReportingConfig.java), [`FailureReporter.updatePullRequest()`](../src/main/java/com/mediamarktsaturn/technolinator/report/FailureReporter.java#L434) |
| Decide what is uploaded                        | [`handleDependencyTrack()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L333)                                                                                                                                              |
| Score and upload                               | [`scoreAndUploadSbomIfApplicable()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L458), [`doScoreAndUploadSbom()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L514), [`SbomqsClient.calculateQualityScore()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/SbomqsClient.java#L33) |
| Dependency-Track projects                      | [`DependencyTrackClient.createOrUpdateParentProject()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L296), [`uploadSBOM()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L83), [`uploadBranchSBOM()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L93), [`upload()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L140), [`deactivatePreviousVersion()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L386), [`awaitBomProcessing()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L226), [`updateProjectMetaData()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L901) |
| Status issue of the default branch             | [`reportDefaultBranchAnalysis()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L297), [`FailureReporter.onDefaultBranchAnalysis()`](../src/main/java/com/mediamarktsaturn/technolinator/report/FailureReporter.java#L381) |

Some details worth knowing:

* Dependency-Track processes the BOM asynchronously and overwrites the metadata of the project while doing so, which is why the metadata is patched after the processing is done.
* Branches other than the default one are uploaded as other versions of the project (`uploadBranchSBOM()`): they are neither the latest version, nor do they deactivate any other. Nothing is uploaded if the version has the commit already, e.g. because the push of a branch was analyzed before its pull-request.
* The SBOMs of forks are never uploaded, and their `prepare` scripts are not run, as their code and branch names can't be trusted.
* If several modules were analyzed, their projects are grouped by a parent project, and the commit status links to it.
* Only one analysis of a repository, ref and commit runs at a time: a pull-request event for a commit that is being analyzed by a push is ignored.

### Pull-requests

The commit status of **pull-requests** tells about the vulnerabilities the analysis found, see [Commit status](Analysis.md#commit-status).
The `OnPullRequestDispatcher` writes `pending` before the analysis, and `success` or `failure` after it, from the `AnalysisOutcome` of the analysis handler, which sums up the numbers per severity stated by the vulnerability reports of the SBOMs.
Pull-requests get a check run instead of a commit status, as long as `app.check_run_write.enabled` is set and GitHub doesn't deny it for lack of the permission.

```mermaid
sequenceDiagram
    participant GitHub
    participant OnPullRequestDispatcher
    participant AnalysisProcessHandler
    participant FailureReporter
    participant PullRequestReviewer

    link OnPullRequestDispatcher: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java
    link AnalysisProcessHandler: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java
    link FailureReporter: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/report/FailureReporter.java
    link PullRequestReviewer: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/report/PullRequestReviewer.java

    GitHub -->> OnPullRequestDispatcher: Send pull-request event
    OnPullRequestDispatcher ->> OnPullRequestDispatcher: Check action opened, synchronize or reopened
    OnPullRequestDispatcher ->> GitHub: headConfig() reads technolinator.yml of the head commit
    OnPullRequestDispatcher ->> OnPullRequestDispatcher: Check relevance, ignoring disabled repositories and bots

    opt Eligible for analysis
        OnPullRequestDispatcher -->> GitHub: Check run, or commit status, 'Pending'

        OnPullRequestDispatcher ->>+ AnalysisProcessHandler: onPullRequest(), limited by app.analysis_timeout
        Note right of AnalysisProcessHandler: Analysis pipeline, see above
        AnalysisProcessHandler ->> FailureReporter: updatePullRequest()
        FailureReporter ->> GitHub: Create or update the comment of the pull-request
        AnalysisProcessHandler -->>- OnPullRequestDispatcher: AnalysisOutcome with vulnerabilities

        alt Process succeeded
            OnPullRequestDispatcher -->> GitHub: Check run, or commit status, 'Success' or 'Failure' by the vulnerability threshold
            opt app.pull_requests.request_changes.enabled
                OnPullRequestDispatcher ->> PullRequestReviewer: review()
                PullRequestReviewer -->> GitHub: Review requesting changes, or dismissing it once the vulnerabilities are gone
            end
        else Process failed or timed out
            OnPullRequestDispatcher ->> FailureReporter: onPullRequestTimeout() if timed out
            OnPullRequestDispatcher -->> GitHub: Check run, or commit status, 'Failure'
        end
    end
```

| Step                                        | Code                                                                                                                                                                                                                                                                                                  |
|---------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Receive the event, check relevance          | [`OnPullRequestDispatcher.onPullRequest()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L70), [`headConfig()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L181)                                                |
| Analyze                                     | [`AnalysisProcessHandler.onPullRequest()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L133), [`handleVulnerabilities()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L228) summing up the vulnerabilities, [`VulnerabilitySummary`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/VulnerabilitySummary.java) |
| Check run and commit status                 | [`writeStatus()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L230), [`writeCheckRun()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L276), [`writeCommitStatus()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L320), [`detailsLink()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L255), [`VulnerabilityCommitStatus`](../src/main/java/com/mediamarktsaturn/technolinator/events/VulnerabilityCommitStatus.java) |
| Report the vulnerabilities, request changes | [`reportVulnerabilities()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L194), [`review()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L207), [`PullRequestReviewer.review()`](../src/main/java/com/mediamarktsaturn/technolinator/report/PullRequestReviewer.java#L107)                                |
| Timeout                                     | [`reportTimeout()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPullRequestDispatcher.java#L333), [`FailureReporter.onPullRequestTimeout()`](../src/main/java/com/mediamarktsaturn/technolinator/report/FailureReporter.java#L475)                                                      |

The head branch of a pull-request is uploaded to Dependency-Track as another version, if `app.pull_requests.upload_to_dtrack.enabled` is set, see [`BranchAnalysisConfig`](../src/main/java/com/mediamarktsaturn/technolinator/git/BranchAnalysisConfig.java).

### Releases

A release does not analyze anything, it only tells the Dependency-Track project of the branch the release targets (usually the default branch) which version it was released as, if the commit of the project is the one the release tag points to.

```mermaid
sequenceDiagram
    participant GitHub
    participant OnReleaseDispatcher
    participant AnalysisProcessHandler
    participant RepositoryService
    participant DependencyTrackClient
    participant DTrack as Dependency-Track

    link OnReleaseDispatcher: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnReleaseDispatcher.java
    link AnalysisProcessHandler: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java
    link RepositoryService: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/git/RepositoryService.java
    link DependencyTrackClient: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java

    GitHub -->> OnReleaseDispatcher: Send release event
    OnReleaseDispatcher ->> OnReleaseDispatcher: Check action released and relevance
    OnReleaseDispatcher ->> GitHub: getTaggedCommit() lists the tags

    OnReleaseDispatcher ->>+ AnalysisProcessHandler: onRelease()
    AnalysisProcessHandler ->> RepositoryService: getRepositoryDetails()
    AnalysisProcessHandler ->>+ DependencyTrackClient: appendVersionInfo()
    DependencyTrackClient ->> DTrack: Lookup project
    opt The commit of the project is the one of the release tag
        DependencyTrackClient ->> DTrack: Patch project with the released version
    end
    DependencyTrackClient -->>- AnalysisProcessHandler: Project
    AnalysisProcessHandler -->>- OnReleaseDispatcher: Project
```

| Step                      | Code                                                                                                                                                                                                                                                      |
|---------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Receive the event         | [`OnReleaseDispatcher.onPush()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnReleaseDispatcher.java#L24), [`getTaggedCommit()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnReleaseDispatcher.java#L79)                  |
| Tell the project          | [`AnalysisProcessHandler.onRelease()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L162), [`DependencyTrackClient.appendVersionInfo()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L342) |

### Manual analysis

Besides push events, an analysis can be started on demand with `POST /analyze?repository=owner/repo`, see [Analysis](Analysis.md#manual-analysis).
`AnalysisEndpoint` hands the request to `AnalysisTrigger`, which looks up the repository with the installation of the GitHub app, reads its `technolinator.yml` and the head of the default branch, and then runs the very same steps as for a push event by calling `OnPushDispatcher` (`eligibility()` and `analyze()`), so everything from the [analysis pipeline](#analysis-pipeline) on is shared.
A request with a missing or malformed `repository` parameter is answered with `400` by the endpoint right away.

```mermaid
sequenceDiagram
    participant User
    participant AnalysisEndpoint
    participant AnalysisTrigger
    participant GitHub
    participant OnPushDispatcher
    participant AnalysisProcessHandler

    link AnalysisEndpoint: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/AnalysisEndpoint.java
    link AnalysisTrigger: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/AnalysisTrigger.java
    link OnPushDispatcher: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java
    link AnalysisProcessHandler: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java

    User ->> AnalysisEndpoint: POST /analyze?repository=owner/repo
    AnalysisEndpoint ->> AnalysisTrigger: trigger()

    AnalysisTrigger ->> GitHub: Find installation, fetch repository, default branch head and technolinator.yml
    AnalysisTrigger ->> OnPushDispatcher: eligibility()
    AnalysisTrigger ->> AnalysisProcessHandler: isPushAnalysisRunning()

    alt Repository not found, disabled, archived or analysis in progress
        AnalysisTrigger -->> AnalysisEndpoint: Rejected
        AnalysisEndpoint -->> User: 404, 409, 422 or 502
    else Eligible
        AnalysisTrigger -->> OnPushDispatcher: analyze() in background
        AnalysisTrigger -->> AnalysisEndpoint: Started
        AnalysisEndpoint -->> User: 202 Accepted

        OnPushDispatcher -->> GitHub: Commit status 'Pending'
        OnPushDispatcher ->> AnalysisProcessHandler: onPush() as for a push event
        OnPushDispatcher -->> GitHub: Commit status 'OK' or 'Error'
    end
```

| Step                    | Code                                                                                                                                                                                                                                                                                                                |
|-------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Route and validation    | [`AnalysisEndpoint.register()`](../src/main/java/com/mediamarktsaturn/technolinator/events/AnalysisEndpoint.java#L42), [`AnalysisEndpoint.trigger()`](../src/main/java/com/mediamarktsaturn/technolinator/events/AnalysisEndpoint.java#L47)                                                                          |
| Look up and start       | [`AnalysisTrigger.trigger()`](../src/main/java/com/mediamarktsaturn/technolinator/events/AnalysisTrigger.java#L100), [`lookupAndStart()`](../src/main/java/com/mediamarktsaturn/technolinator/events/AnalysisTrigger.java#L117)                                                                                       |
| Same as for a push      | [`OnPushDispatcher.eligibility()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L88), [`analyze()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnPushDispatcher.java#L109), [`AnalysisProcessHandler.isPushAnalysisRunning()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L158) |

### Archiving

When a repository gets archived or deleted on GitHub, all of its Dependency-Track projects are archived (deactivated) as well, if `app.archive_projects.enabled` is set.
A deleted repository can't be asked for its `technolinator.yml` anymore, so `enable: false` is not honoured in that case; `APP_ENABLED_REPOS` still applies.
Projects are matched by name and by the repositories VCS or website URL; children of multi-module projects are archived before their parents.
Projects lacking external references (e.g. not created by Technolinator) are matched by their exact name, and their multi-module children via the parent relation. Projects referencing a different repository are never archived.
The `repository` event requires the GitHub App to be subscribed to the *Repository* event.

```mermaid
sequenceDiagram
    participant GitHub
    participant OnRepositoryDispatcher
    participant AnalysisProcessHandler
    participant DependencyTrackClient
    participant DTrack as Dependency-Track

    link OnRepositoryDispatcher: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnRepositoryDispatcher.java
    link AnalysisProcessHandler: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java
    link DependencyTrackClient: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java

    GitHub -->> OnRepositoryDispatcher: Send repository event
    OnRepositoryDispatcher ->> OnRepositoryDispatcher: Check action archived or deleted and relevance

    OnRepositoryDispatcher ->>+ AnalysisProcessHandler: Archive projects
    AnalysisProcessHandler ->>+ DependencyTrackClient: Archive projects of repository

    DependencyTrackClient ->> DTrack: List projects by name (paged)
    DependencyTrackClient ->> DTrack: Patch child projects inactive
    DependencyTrackClient ->> DTrack: Patch parent projects inactive

    DependencyTrackClient -->>- AnalysisProcessHandler: Number of archived projects
    AnalysisProcessHandler -->>- OnRepositoryDispatcher: Number of archived projects
```

| Step                      | Code                                                                                                                                                                                                                                                                                                                                                                                                                              |
|---------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Receive the event         | [`OnRepositoryDispatcher.onRepositoryArchived()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnRepositoryDispatcher.java#L26), [`onRepositoryDeleted()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnRepositoryDispatcher.java#L37), [`archiveProjects()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnRepositoryDispatcher.java#L42)                                              |
| Archive the projects      | [`AnalysisProcessHandler.onRepositoryArchived()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L170), [`DependencyTrackClient.archiveProjectsOfRepository()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L420), [`selectProjectsOfRepository()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L836), [`RepositoryProjectMatcher`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/RepositoryProjectMatcher.java) |

### Renaming

When a repository gets renamed, the Dependency-Track projects follow, if `app.rename_projects.enabled` is set: their names (the repository name is their prefix) and their references to the repository are updated, for all versions, active or not.
Projects that can't be renamed, e.g. because the new name is taken in the same version already, are archived instead.
The new name of the repository doesn't tell where the projects are, so they are matched by the *old* name and URLs, which GitHub tells in the event.

```mermaid
sequenceDiagram
    participant GitHub
    participant OnRepositoryDispatcher
    participant AnalysisProcessHandler
    participant DependencyTrackClient
    participant DTrack as Dependency-Track

    link OnRepositoryDispatcher: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/events/OnRepositoryDispatcher.java
    link AnalysisProcessHandler: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java
    link DependencyTrackClient: Source code @ https://github.com/MediaMarktSaturn/technolinator/blob/main/src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java

    GitHub -->> OnRepositoryDispatcher: Send repository event
    OnRepositoryDispatcher ->> OnRepositoryDispatcher: Check action renamed, the previous name and relevance

    OnRepositoryDispatcher ->>+ AnalysisProcessHandler: Rename projects
    AnalysisProcessHandler ->>+ DependencyTrackClient: Rename projects of repository

    DependencyTrackClient ->> DTrack: List projects by old name (paged, including inactive ones)
    DependencyTrackClient ->> DTrack: Patch name and references of every project
    opt Name taken, or patch failed
        DependencyTrackClient ->> DTrack: Patch children and then parents inactive
    end

    DependencyTrackClient -->>- AnalysisProcessHandler: Numbers of renamed, archived and failed projects
    AnalysisProcessHandler -->>- OnRepositoryDispatcher: Numbers of renamed, archived and failed projects
```

| Step                      | Code                                                                                                                                                                                                                                                                                       |
|---------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Receive the event         | [`OnRepositoryDispatcher.onRepositoryRenamed()`](../src/main/java/com/mediamarktsaturn/technolinator/events/OnRepositoryDispatcher.java#L76)                                                                                                                                                |
| Rename the projects       | [`AnalysisProcessHandler.onRepositoryRenamed()`](../src/main/java/com/mediamarktsaturn/technolinator/handler/AnalysisProcessHandler.java#L179), [`DependencyTrackClient.renameProjectsOfRepository()`](../src/main/java/com/mediamarktsaturn/technolinator/sbom/DependencyTrackClient.java#L465) |

### Housekeeping

The scheduled cleanup of Dependency-Track projects doesn't depend on events, and is described in [Housekeeping](Housekeeping.md). Its entry points are [`HousekeepingScheduler`](../src/main/java/com/mediamarktsaturn/technolinator/housekeeping/HousekeepingScheduler.java) and [`HousekeepingEndpoint`](../src/main/java/com/mediamarktsaturn/technolinator/housekeeping/HousekeepingEndpoint.java), both starting the [`HousekeepingService`](../src/main/java/com/mediamarktsaturn/technolinator/housekeeping/HousekeepingService.java), which hands the units of repositories and projects to the [`HousekeepingWorker`](../src/main/java/com/mediamarktsaturn/technolinator/housekeeping/HousekeepingWorker.java).
