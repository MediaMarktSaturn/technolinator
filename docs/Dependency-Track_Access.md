# Dependency-Track access

Technolinator talks to the [Dependency-Track](https://dependencytrack.org) REST API with a **single API key** (`DTRACK_APIKEY`), sent as `X-API-Key` header. It uses no other credential and has no access to Dependency-Track's database.
This page is for Dependency-Track administrators: it lists what that key needs to be allowed to do, and why.

## TL;DR

Create a **team** (e.g. `technolinator`) with the following permissions and use its API key:

| Permission                | Needed for                                                                             |
|---------------------------|----------------------------------------------------------------------------------------|
| `BOM_UPLOAD`              | uploading SBOMs, polling their processing state                                        |
| `PROJECT_CREATION_UPLOAD` | creating the project on the fly with the upload (`autoCreate=true`)                    |
| `VIEW_PORTFOLIO`          | looking up and listing projects, reading their children and metrics                    |
| `PORTFOLIO_MANAGEMENT`    | parent projects, project metadata (tags, references, description), archiving, renaming |

All four are always required. Nothing else is, in particular **not** `ACCESS_MANAGEMENT`, `SYSTEM_CONFIGURATION`, `VULNERABILITY_MANAGEMENT`, `POLICY_MANAGEMENT` or `VIEW_VULNERABILITY`.

> [!IMPORTANT]
> Don't use an administrator key. Grant the team only the permissions above.

## Setup

1. In Dependency-Track, go to *Administration* → *Access Management* → *Teams* and create a team, e.g. `technolinator`.
2. Under *Permissions* of the team, add `BOM_UPLOAD`, `PROJECT_CREATION_UPLOAD`, `VIEW_PORTFOLIO` and `PORTFOLIO_MANAGEMENT`.
3. Under *API Keys* of the team, create a key and configure it as `DTRACK_APIKEY`. Keep it secret: it is listed in `SENSITIVE_ENV_VARS`, so it is not handed to cdxgen and the build tools of analyzed repositories.
4. If Dependency-Track runs with **portfolio access control**, see [Portfolio access control](#portfolio-access-control).

The permission names above are those of Dependency-Track 4.x. Technolinator logs a warning once per endpoint if Dependency-Track flags it as deprecated (`X-API-Deprecated`).

## API calls and the permissions they need

All paths are relative to `DTRACK_API_URL` (default `${DTRACK_URL}/api/v1`).

| Call                                                   | Used for                                                                                                                                  | Permission                                                         |
|--------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------|
| `POST /bom`                                            | SBOM upload of every analysis of the default branch (and of branches and pull-requests, if enabled), with `autoCreate=true`               | `BOM_UPLOAD`, `PROJECT_CREATION_UPLOAD` (for creating the project) |
| `GET /event/token/{uuid}`                              | waiting until Dependency-Track has processed the uploaded BOM, before the metadata is written                                             | `BOM_UPLOAD`                                                       |
| `GET /project/lookup`                                  | finding a project by name and version (parent projects, uploads of branches)                                                              | `VIEW_PORTFOLIO`                                                   |
| `GET /project`, `GET /project/concise`                 | finding the projects of a repository (renames, archiving, releases), listing all projects for the housekeeping                            | `VIEW_PORTFOLIO`                                                   |
| `GET /project/{uuid}`, `GET /project/{uuid}/children`  | reading a project and its hierarchy, and the uploaded projects for the commit status metrics                                              | `VIEW_PORTFOLIO`                                                   |
| `GET /metrics/project/{uuid}/current`                  | risk score and vulnerability counts for the commit status of the default branch (`APP_COMMIT_STATUS_DTRACK_METRICS_ENABLED`)              | `VIEW_PORTFOLIO`                                                   |
| `PUT /project`                                         | creating the parent project of multi-module repositories                                                                                  | `PORTFOLIO_MANAGEMENT`                                             |
| `PATCH /project/{uuid}`                                | description (commit), tags, external references, parent, latest version, `active` (archiving and reactivating), renaming                  | `PORTFOLIO_MANAGEMENT`                                             |

Technolinator never deletes projects or components, and doesn't change policies, notifications, analyzers or any other configuration. It doesn't read findings or components either: the vulnerabilities shown in pull-request comments come from the analysis tool (depscan/grype), not from Dependency-Track.

## Which features need what

| Feature                                                                                       | Permissions                              |
|-----------------------------------------------------------------------------------------------|------------------------------------------|
| SBOM upload of the default branch                                                             | `BOM_UPLOAD`, `PROJECT_CREATION_UPLOAD`  |
| Project description, tags, repository references; parent projects of multi-module repositories | + `PORTFOLIO_MANAGEMENT`, `VIEW_PORTFOLIO` |
| Links to the projects in commit statuses and pull-request comments                            | none, built from `DTRACK_URL`            |
| Risk score and vulnerabilities in the commit status of the default branch                     | `VIEW_PORTFOLIO`                         |
| Versions of branches and pull-requests ([Branches](Analysis.md#branches))                     | like the default branch                  |
| Release tags on projects (`release` event)                                                    | `VIEW_PORTFOLIO`, `PORTFOLIO_MANAGEMENT` |
| Renaming and archiving of projects with the repository (`repository` events)                  | `VIEW_PORTFOLIO`, `PORTFOLIO_MANAGEMENT` |
| [Housekeeping](Housekeeping.md)                                                               | `VIEW_PORTFOLIO`, `PORTFOLIO_MANAGEMENT` |

## Portfolio access control

If *Portfolio Access Control* is enabled in Dependency-Track (*Administration* → *General* → *Access Control*), a team only sees and changes the projects assigned to it:

* Projects **created by Technolinator** with its key belong to its team. Dependency-Track assigns the creating team, but verify this for your version.
* Projects that already exist, e.g. created by a CI job with another team's key or by a person, are **invisible** to Technolinator until its team is added to them (*Project* → *Access*). Otherwise, expect failing uploads and projects missing from lookups and the housekeeping.
* Parent projects, and the children Technolinator should group below them, need to be accessible to its team as well.

If you don't need access control, leave it disabled. If you do, assign the team of Technolinator to every project it should maintain.

> [!WARNING]
> Dependency-Track leaves inaccessible projects out of listings instead of answering with an error. The typical symptom is therefore projects missing from lookups and the housekeeping, see [troubleshooting](#verifying-and-troubleshooting).

## Network access

Technolinator needs to reach `DTRACK_API_URL` via HTTP(S). Dependency-Track doesn't need to connect to Technolinator.

`DTRACK_API_URL` can be an internal address, e.g. `http://dtrack-apiserver:8080/api/v1`, while `DTRACK_URL` stays the address your users reach Dependency-Track at, as GitHub comments and statuses link to it.
cdxgen, which creates the SBOM, doesn't talk to Dependency-Track: the upload is done by Technolinator itself.

## Verifying and troubleshooting

Check the key with a read call:

```shell
curl -sS -o /dev/null -w '%{http_code}\n' -H "X-API-Key: $DTRACK_APIKEY" "$DTRACK_API_URL/project?pageSize=1"
```

| Response / symptom                                                                                                          | Meaning                                                                                                                    |
|-----------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------|
| `401`                                                                                                                       | API key unknown, revoked, or with stray whitespace or quotes                                                               |
| `403` on `GET /project...`                                                                                                  | `VIEW_PORTFOLIO` is missing, or the project isn't accessible to the team, see [access control](#portfolio-access-control)  |
| `403` on `POST /bom`                                                                                                        | `BOM_UPLOAD` is missing, or `PROJECT_CREATION_UPLOAD` is missing while the project doesn't exist yet                       |
| Upload works, but projects have no tags, references or parent, and the log shows failures of `PATCH /project/...` or `PUT /project` | `PORTFOLIO_MANAGEMENT` is missing                                                                                  |
| Housekeeping fails to list projects, the run is aborted                                                                     | `VIEW_PORTFOLIO` is missing, or the team can't see all projects (access control)                                           |

Failed uploads are logged by Technolinator, and reported to the repository if it can fix the cause, see [Failure reporting](Analysis.md#failure-reporting).

### What is logged

Every failing Dependency-Track call is logged with the HTTP status and the response body of Dependency-Track (`ERROR`/`WARN`, e.g. `Failed to get metrics of project ..., status: 403, message: ...`), so a missing permission shows as a `401`/`403` there. The log doesn't name the missing permission, so check the call against the [table above](#api-calls-and-the-permissions-they-need).

With [portfolio access control](#portfolio-access-control), Dependency-Track doesn't answer with an error for projects the team can't access, it just leaves them out of listings. Fetching a single inaccessible project fails with `403` instead. That is how the update of the commit status (below) gets its projects, so a lack of access shows up there as `Failed to get project ..., status: 403`.

The update of the commit status with the Dependency-Track metrics (`APP_COMMIT_STATUS_DTRACK_METRICS_*`, see [Commit status](Analysis.md#commit-status)) logs the following, per default-branch analysis:

| Log message (`com.mediamarktsaturn.technolinator.status.CommitStatusMetricsUpdater`)                  | Level | Meaning                                                                                        |
|-------------------------------------------------------------------------------------------------------|-------|------------------------------------------------------------------------------------------------|
| `Will add the Dependency-Track metrics to the commit status ...`                                      | INFO  | the update is scheduled, the first attempt follows after `..._INITIAL_DELAY` (5 minutes)       |
| `Attempt n ...: m of the n uploaded project(s) [...] don't exist anymore or are archived, giving up`  | WARN  | the projects uploaded by the analysis were deleted or archived meanwhile                       |
| `Attempt n ...: metrics of its n uploaded project(s) are not current yet`                             | INFO  | Dependency-Track hasn't calculated its metrics after processing the last BOM yet, retried later |
| `Failed to get project ..., status: ...` (`DependencyTrackClient`)                                    | ERROR | an uploaded project can't be fetched, e.g. `403` for lack of `VIEW_PORTFOLIO` or access        |
| `Could not add the Dependency-Track metrics ..., will try again`                                      | WARN  | a request to GitHub or Dependency-Track failed, with the cause, e.g. the `403` of the latter   |
| `Adding the Dependency-Track metrics to the commit status ...`                                        | INFO  | success                                                                                        |
| `Giving up on adding the Dependency-Track metrics ...`                                                | INFO  | `..._MAX_AGE` passed without success                                                           |

If none of these messages shows up after an analysis of the default branch, the update wasn't scheduled. It needs `APP_COMMIT_STATUS_DTRACK_METRICS_ENABLED`, commit status writing enabled, and a successful *SBOM available* status. The scheduled update is kept in memory only, so a restart of Technolinator ends it.
