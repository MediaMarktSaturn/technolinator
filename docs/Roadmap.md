# Roadmap

Planned work that is blocked or not started yet. This page is for contributors and operators who want to know what is coming and why it hasn't happened yet.

| Topic                                                                                   | Status                                                    |
|-----------------------------------------------------------------------------------------|-----------------------------------------------------------|
| [Quarkus 4 based `quarkus-github-app`](#switch-to-a-quarkus-4-based-quarkus-github-app) | Blocked: no release for Quarkus 4 yet                     |
| [Sandboxing of `prepare` scripts](#sandboxing-of-prepare-scripts)                       | Blocked: Landlock isn't available on GKE yet              |

## Switch to a Quarkus 4 based `quarkus-github-app`

Technolinator runs on Quarkus 4, but still uses `quarkus-github-app` `3.0.0.CR1`, which is built against Quarkus 3.36 and Jackson 2.
The first release based on Quarkus 4 is expected to use Jackson 3 (`tools.jackson`), as the `main` branch of [quarkus-github-app](https://github.com/quarkiverse/quarkus-github-app) already does.

### Blocked: no release of `quarkus-github-app` for Quarkus 4 yet

As soon as a release is available, the following has to be done:

1. Update `quarkus-github-app.version` in the `pom.xml` and check the `quarkus-github-api` and `org.kohsuke.github` API changes that come with it.
2. Remove `config/JacksonCompatConfig`, the temporary Jackson 2 `ObjectMapper` producer that satisfies the injection of `quarkus-github-app` `3.0.0.CR1`. Quarkus 4 only provides a Jackson 3 mapper.
3. Migrate the code using the extension's YAML mapper (`@UtilsProducer.Yaml`) to Jackson 3, as its type changes from `com.fasterxml.jackson.databind.ObjectMapper` to `tools.jackson.dataformat.yaml.YAMLMapper`:
   * `AnalysisProcessHandler` (injection of the mapper)
   * `TechnolinatorConfigTest`, `CdxgenClientMultiProjectTest`, `LocalRepositoryAnalysis` (`new UtilsProducer().yamlObjectMapper()`)
4. Check the config model classes read through that mapper (`TechnolinatorConfig` and friends) for Jackson 2 annotations or behavior that differs in Jackson 3. `com.fasterxml.jackson.annotation` stays, the rest moves to `tools.jackson`.
   Also check exceptions: `JsonProcessingException` is gone in Jackson 3, which affects `FailureClassifier` and its tests.
5. Decide on the remaining, extension-independent Jackson 2 usage (`SbomqsClient`, `FakeGitHubServer`, `GitHubReportingTestSupport`, and `cyclonedx-core-java`, which is Jackson 2 based): either keep it on Jackson 2 (needs an explicit `com.fasterxml.jackson.core:jackson-databind` dependency) or migrate it to Jackson 3.
6. Verify with the full test suite, including the native build and its reflection config.

## Sandboxing of `prepare` scripts

The [`prepare` scripts](Repository_Config.md#prepare) of repositories run with the permissions of Technolinator and are **not sandboxed**. They are expected to work in their own checkout, but nothing enforces that.

> [!WARNING]
> Today, the only protections are: not running `prepare` scripts for pull-requests of forks, filtering their environment and checking what they leave behind.

The plan is to confine the scripts with [Landlock](https://landlock.io), a Linux kernel feature that lets an unprivileged process restrict its own file access, using the small wrapper [`landrun`](https://github.com/Zouuup/landrun).
Container sandboxes like bubblewrap or nsjail need user namespaces or `CAP_SYS_ADMIN`, which the default seccomp profile of containers doesn't grant. The system calls of Landlock, in contrast, are allowed by the default profiles of Docker and containerd.

### Blocked: Landlock isn't available on GKE

Technolinator runs on Google Kubernetes Engine (GKE), whose default node OS is Container-Optimized OS (COS), and the only one of Autopilot clusters. As of November 2026:

| Node image                        | Kernel | Landlock                                                      |
|-----------------------------------|--------|---------------------------------------------------------------|
| COS 121 LTS                       | 6.6    | no (inferred)                                                 |
| COS 125 LTS, COS 129 LTS          | 6.12   | no, `# CONFIG_SECURITY_LANDLOCK is not set`                   |
| COS 133 LTS                       | 6.18   | no, `# CONFIG_SECURITY_LANDLOCK is not set`                   |
| COS 138 (development)             | 6.18   | yes, `CONFIG_SECURITY_LANDLOCK=y`, `landlock` in `CONFIG_LSM` |
| Ubuntu node pools (Standard only) | Ubuntu | very likely, not verified                                     |
| GKE Sandbox (gVisor)              | gVisor | only the first version of Landlock, which is too limited      |

Source: the [COS kernel configurations](https://cos.googlesource.com/third_party/kernel/+refs).

To check whether a node supports Landlock, look for `landlock` in the output of this command on the node:

```shell
cat /sys/kernel/security/lsm
```

The work starts as soon as a COS LTS with Landlock is rolled out to the GKE release channel in use.

### Planned rework

* **Setting:** `APP_PREPARE_SANDBOXING` (`landlock` by default, or `disabled`).
* **Startup check:** Technolinator checks the kernel at startup. If Landlock is selected but not available, preparations fail with an explanatory error. Technolinator never runs scripts unsandboxed silently.
* **Image:** contains `landrun`, pinned and checksum-verified.
* **Network:** access stays unrestricted, as package repositories have to be reachable. Isolation is up to the runtime environment (e.g. network policies). Restricting outgoing connections to certain ports is possible with Linux 6.7 and newer.
* **Signals:** Linux 6.12 and newer additionally keep the script from sending signals to Technolinator.
* **File access** of the script:

  | Access               | Paths                                                                 |
  |----------------------|-----------------------------------------------------------------------|
  | read, write, execute | the checkout and the scratch directory of the analysis                |
  | read, execute        | `/usr`, `/bin`, `/lib*`, `/etc`, `/app` (tools and SDKs)              |
  | read                 | `/proc`                                                               |
  | read, write          | `/dev/null`, `/dev/zero`, `/dev/urandom`                              |
  | none                 | `/data` and the rest of `/tmp` (other checkouts, caches, credentials) |

#### Secrets in `/proc/<pid>/environ`

Landlock's checks on process access would also keep sandboxed processes from reading `/proc/<pid>/environ` of Technolinator, which holds its secrets.

> [!IMPORTANT]
> Today, processes started by Technolinator (cdxgen and the build tools as well as the scripts) run as the same user and might be able to read that file. This should be verified inside of a container (`cat /proc/1/environ`), and is a reason to sandbox cdxgen as well.
