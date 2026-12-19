# Adopting to your needs

How to adapt Technolinator to your organization: private artifact repositories, additional JDKs and SDKs, environment variables for repository configurations, and the GitHub app settings. For operators running their own Technolinator instance.

For using Technolinator inside your organization with private artifact repositories, we recommend creating a derived container image that contains the needed configuration, like Maven or Gradle settings files, and ENV.

This could look like the following example:

![GitHub release (latest SemVer)](https://img.shields.io/github/v/release/MediaMarktSaturn/technolinator?label=latest%20version&sort=semver&style=flat-square)

```dockerfile
FROM ghcr.io/mediamarktsaturn/technolinator:VERSION
# or FROM ghcr.io/mediamarktsaturn/technolinator:fat-VERSION for the full-blown image

# app runs as user 201 in group 101, files should be read-only to it
COPY --chown=root:root --chmod=a-w assets/settings.xml ${MAVEN_HOME}/conf/settings.xml
# if you like to have a global config for grype. repository local `.grype.yaml` are respected as well, if not set via GRYPE_CONFIG env
COPY --chown=root:root --chmod=a-w assets/grype.yml $APP_DIR/grype.yml

ENV SENSITIVE_ENV_VARS="${SENSITIVE_ENV_VARS},ARTIFACTORY_USER,ARTIFACTORY_PASSWORD" \
    ALLOWED_ENV_SUBSTITUTIONS="ARTIFACTORY_USER,ARTIFACTORY_PASSWORD,ARTIFACTORY_URL" \
    ARTIFACTORY_URL="https://cloud.artifactory.com/artifactory" \
    DTRACK_URL="https://dependency-track.awesome.org" \
    GRYPE_CONFIG="$APP_DIR/grype.yml"
```

## Config of `jdk.version`

Different JDK installations can be provided to Technolinator by its own env.
Env vars of the pattern `JAVA\d+_HOME` are detected, and the `\d+` values can be used for `jdk.version` in the [repository configuration](Repository_Config.md).

## Flutter and Android SDKs

The base image includes:

| Component   | Version / location                                                                                              |
|-------------|-----------------------------------------------------------------------------------------------------------------|
| Flutter     | 3.50.1 in `$SDK_DIR/flutter/3.50.1`                                                                             |
| Android SDK | At `$ANDROID_HOME` (also `$ANDROID_SDK_ROOT`): platform 36, build-tools 36.0.0 and NDK 28.2.13676358            |

Repositories use them in their `prepare` script via the helper `technolinator-flutter`, which is on the `PATH` (`$APP_DIR/bin`). See [repository configuration](Repository_Config.md#flutter-projects).

### Providing further versions

Operators can add other stable Flutter SDK versions as complete, pre-cached SDKs at `$SDK_DIR/flutter/<version>` in a derived image, and install the Android SDK packages their projects require. Packages not preinstalled in the read-only image must be added by an operator, they are not downloaded into the SDK during analysis.

Requirements for the SDK templates:

* They must be owned by root and not writable by the application user.
* The pub cache the Flutter tool was built with has to be readable and live inside the SDK (see the [Dockerfile](/src/main/docker/Dockerfile) for how that is checked). The tool refers to it by absolute paths and would try to rebuild itself, i.e. write to the SDK, if it couldn't read it.

### How the SDKs are shared between analyses

Flutter updates its SDK on each invocation, so analyses don't use the installed SDK directly. Each analysis gets an overlay in its scratch directory (below `java.io.tmpdir`): symbolic links to the installed SDK, apart from the few folders written to. That takes a few megabytes (the compiled Gradle plugin of Flutter) instead of several gigabytes.

> [!TIP]
> Where `/tmp` is memory backed, as in many Kubernetes setups, the scratch directories of concurrent analyses count against the memory of the container, together with the checkouts. For large setups, mount a disk backed volume at the temp directory (or set `java.io.tmpdir`).

### Limitations

* SDK and public dependency downloads require network access.
* The selected JDK must be compatible with the project's Android Gradle plugin.
* The Linux image prepares Flutter packages and Android builds. It does not provide Xcode or macOS/iOS build tooling, so dependencies that require those tools may not be resolvable.
* Installation and use of the Android SDK are subject to its licenses.

> [!WARNING]
> `prepare` scripts of repositories are not sandboxed, see [Roadmap](Roadmap.md#sandboxing-of-prepare-scripts).

## Config of env vars available for use in repository configuration

Any environment variable baked into the runtime can be referred to from the repository configuration, if it is listed in `ALLOWED_ENV_SUBSTITUTIONS`.

> [!IMPORTANT]
> Add sensitive env names (like the GitHub token or artifact repository secrets) to `SENSITIVE_ENV_VARS`, so they don't show up in the log. See the [Dockerfile](/src/main/docker/Dockerfile) for the defaults.

## GitHub app requirements

Technolinator needs to read repository contents on push and pull-request events. The following settings are required for the GitHub app installation.

### Permissions

| Permission          | Access     | Used for                                                                                                                                                                                                                                                                                                                  |
|---------------------|------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Checks              | Read and write | Check run of pull-requests, usable as a quality gate, see [check run](Analysis.md#check-run). Can be switched off by `APP_CHECK_RUN_WRITE_ENABLED=false`, then the permission isn't needed. Pull-requests get a commit status instead, which is also the case as long as the permission isn't granted |
| Commit statuses     | Read and write | Commit status of analyses                                                                                                                                                                                                                                                                                                 |
| Contents            | Read only  | Checkout of the repository                                                                                                                                                                                                                                                                                                |
| Issues              | Read and write | Status issue about failing analyses, see [failure reporting](Analysis.md#failure-reporting)                                                                                                                                                                                                                               |
| Metadata            | Read only  | Mandatory for every GitHub app                                                                                                                                                                                                                                                                                            |
| Pull requests       | Read and write | Comments and reviews on pull-requests                                                                                                                                                                                                                                                                                     |

### Event subscriptions

* Pull Request
* Push
* Repository
* Release (adds released tags to the Dependency-Track project)

For a step by step guide on registering and installing the app, see [Getting started](Getting_Started.md#2-register-the-github-app).
