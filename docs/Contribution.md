# Contribution

This page lists what you need to build, run and test Technolinator on your machine. It is for anyone who wants to contribute; contributions are very welcome.

## Requirements

| Requirement                                                   | Notes                                |
|---------------------------------------------------------------|--------------------------------------|
| JDK 25+                                                       | Used to build and run with Maven     |
| [cdxgen](https://github.com/CycloneDX/cdxgen)                 | Must be available in `$PATH`         |
| [grype](https://github.com/anchore/grype)                     | Must be available in `$PATH`         |
| [sbomqs](https://github.com/interlynk-io/sbomqs)              | Must be available in `$PATH`         |
| [depscan](https://github.com/owasp-dep-scan/dep-scan)         | Must be available in `$PATH`         |

The next section shows how to install the analysis tools in one go.

### Installing the required tools

[install-requirements.sh](install-requirements.sh) installs the latest versions of cdxgen (including plugins), grype, sbomqs, depscan and [nydus](https://github.com/dragonflyoss/nydus) for Linux and macOS. It mirrors the preparation steps of the GitHub Actions workflows.

The script needs `curl`, `tar`, `node`/`npm` and `python3`. By default it places the binaries (or links to them) into `~/.local/bin`; npm packages and the depscan virtualenv are kept in `~/.local/share/technolinator`.

Afterwards, make the tools available in your current shell by sourcing [update-path.sh](update-path.sh). It adds the install directory to your `$PATH` (use the same `BIN_DIR` as for the installation, if set):

```shell
./docs/install-requirements.sh
source docs/update-path.sh
```

To make this permanent, source `update-path.sh` from your shell profile (e.g. `~/.bashrc`) or add the install directory to `$PATH` yourself.

To pin versions, choose another target directory or skip tools:

```shell
BIN_DIR=~/bin GRYPE_VERSION=v0.121.3 SKIP="nydus" ./docs/install-requirements.sh
BIN_DIR=~/bin source docs/update-path.sh
```

See the header of the script for all available options. The versions used by the CI are defined in [.github/workflows/ci.yml](../.github/workflows/ci.yml).

> [!TIP]
> To analyze a project on your machine, the build tools of that project must be installed as well, as cdxgen runs them. See [Analysis](Analysis.md#tools) for the tools involved.

## Building and running

Build and test with Maven, as the CI does:

```shell
mvn clean verify
```

Run Technolinator in dev mode, for example together with [smee.io](https://smee.io) for receiving GitHub webhooks locally (see [Getting started](Getting_Started.md#local-setup-without-inbound-connections)):

```shell
mvn quarkus:dev
```

For an overview of how events are processed in the code, see [Inside Technolinator](Project_Structure.md).
