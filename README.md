# Technolinator

**The GitHub app for pull-request vulnerability analysis as well as SBOM creation and upload to Dependency-Track.**

![dependencies](https://dtrack.mmst.eu/api/v1/badge/vulns/project/technolinator/main)

🚢 Container image: ![GitHub Release](https://img.shields.io/github/v/release/MediaMarktSaturn/technolinator?sort=semver&style=flat-square&label=ghcr.io%2Fmediamarktsaturn%2Ftechnolinator%3AVERSION) - `VERSION` is the release without the leading `v`. The `fat-VERSION` image contains even more SDKs (like Swift).

## What it does

* **Pull-requests:** every pull-request is analyzed for vulnerable dependencies. The result is commented on the pull-request, and a commit status and check run can act as a quality gate.
* **Default branch:** every push creates an SBOM with [cdxgen](https://github.com/CycloneDX/cdxgen) and uploads it to [Dependency-Track](https://dependencytrack.org/), where it's monitored continuously.
* **Housekeeping:** projects of archived or deleted repositories, removed modules and deleted branches are cleaned up in Dependency-Track.

## Under the hood

Technolinator wraps around
* [![](https://img.shields.io/badge/dynamic/yaml?url=https%3A%2F%2Fraw.githubusercontent.com%2FMediaMarktSaturn%2Ftechnolinator%2Fmain%2F.github%2Fworkflows%2Fci.yml&query=%24.env.CDXGEN_VERSION&style=flat-square&label=cdxgen)](https://github.com/CycloneDX/cdxgen) which covers many programming languages and build systems for SBOM creation
* [![](https://img.shields.io/badge/dynamic/yaml?url=https%3A%2F%2Fraw.githubusercontent.com%2FMediaMarktSaturn%2Ftechnolinator%2Fmain%2F.github%2Fworkflows%2Fci.yml&query=%24.env.SBOMQS_VERSION&style=flat-square&label=sbomqs)](https://github.com/interlynk-io/sbomqs) for rating the quality of an SBOM
* [![](https://img.shields.io/badge/dynamic/yaml?url=https%3A%2F%2Fraw.githubusercontent.com%2FMediaMarktSaturn%2Ftechnolinator%2Fmain%2F.github%2Fworkflows%2Fci.yml&query=%24.env.DEPSCAN_VERSION&style=flat-square&label=depscan)](https://github.com/owasp-dep-scan/dep-scan) for creation of vulnerability reports in pull-requests
* or optional [![](https://img.shields.io/badge/dynamic/yaml?url=https%3A%2F%2Fraw.githubusercontent.com%2FMediaMarktSaturn%2Ftechnolinator%2Fmain%2F.github%2Fworkflows%2Fci.yml&query=%24.env.GRYPE_VERSION&style=flat-square&label=grype)](https://github.com/anchore/grype) as an alternative to depscan

It's built with [![](https://img.shields.io/badge/dynamic/xml?url=https%3A%2F%2Fraw.githubusercontent.com%2FMediaMarktSaturn%2Ftechnolinator%2Fmain%2Fpom.xml&query=%2F%2F*%5Blocal-name()%20%3D%20'quarkus.platform.version'%5D%2Ftext()&style=flat-square&label=Quarkus)](https://quarkus.io/) with GitHub integration handled by [![](https://img.shields.io/badge/dynamic/xml?url=https%3A%2F%2Fraw.githubusercontent.com%2FMediaMarktSaturn%2Ftechnolinator%2Fmain%2Fpom.xml&query=%2F%2F*%5Blocal-name()%20%3D%20'quarkus-github-app.version'%5D%2Ftext()&style=flat-square&label=Quarkiverse%20GitHub%20App)](https://quarkiverse.github.io/quarkiverse-docs/quarkus-github-app/dev/index.html).

## Overview

![Technolinator overview](docs/img/overview.png)

## Documentation

New here? Start with **[Getting started](docs/Getting_Started.md)**.

* **[Getting started](docs/Getting_Started.md)**: from zero to the first analyzed repository
* Using Technolinator
  * [Repository specific configuration](docs/Repository_Config.md): tune or disable the analysis per repository with `.github/technolinator.yml`
* Operating Technolinator
  * [Runtime configuration](docs/Runtime_Config.md): all parameters of the application and its observability
  * [Analysis](docs/Analysis.md): trigger an analysis manually and how failed analyses are reported to the repositories
  * [Deployment configuration](docs/Deployment_Config.md): Helm release and ingress examples for running it on Kubernetes
  * [Dependency-Track access](docs/Dependency-Track_Access.md): API key, team permissions and what each of them is needed for
  * [Housekeeping](docs/Housekeeping.md): automatic and manual cleanup of Dependency-Track projects
  * [Adopting to your needs](docs/Adoption.md): derived container images for private artifact repositories and other customization
* Maintaining Technolinator
  * [Roadmap](docs/Roadmap.md): planned work that is blocked or not started yet, e.g. sandboxing of `prepare` scripts
  * [Project structure](docs/Project_Structure.md): how the processing of events works internally
  * [Contribution](docs/Contribution.md): requirements and tools for developing Technolinator

---

_This repository is published under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)._

**_Get to know us 👉 [https://mms.tech](https://mms.tech) 👈_**
