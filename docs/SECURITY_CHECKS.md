# Security Checks

The `Security` workflow runs on every push and pull request to `main`, weekly on a schedule, and
on demand. It complements, but does not replace, reviewing changes before they are merged.

## What runs

| Job | Tool | Scope | Fails the build when |
| --- | --- | --- | --- |
| `codeql` | GitHub CodeQL (`java-kotlin`, `security-and-quality`) | `shared/`, `desktopApp/` and the rest of the Kotlin sources, compiled with `:shared:compileKotlinJvm :desktopApp:compileKotlin` | CodeQL reports a security alert at the configured severity for the query pack |
| `dependency-check` | OWASP Dependency-Check 13 | The jars in the packaged app image (`app/lib/app`) | Any dependency has a CVSS score of 7.0 or higher |
| `dependency-check` | Trivy | The same packaged jars | A HIGH or CRITICAL vulnerability with an available fix is found |
| `dependency-check` | Anchore Syft (`sbom-action`) | The packaged app image | Never; it produces `sbom-linux.cyclonedx.json` as an artifact |
| `gitleaks` | Gitleaks 8.30 CLI | Full git history | A secret matching the rules in `.gitleaks.toml` is found |

The dependency report, JSON result and SBOM are uploaded as the `security-reports` artifact even
when a scan fails, so failures can be triaged.

## Running locally

```bash
# Secret scan (requires the gitleaks binary)
gitleaks detect --source . --config .gitleaks.toml --redact --verbose

# Dependency check against a local app image
./gradlew :desktopApp:createReleaseDistributable
mkdir -p dependency-check-report
dependency-check.sh \
  --project "NP Desktop" \
  --scan desktopApp/build/compose/binaries/main-release/app/*/lib/app \
  --format HTML --out dependency-check-report --failOnCVSS 7 \
  --suppression security/dependency-check-suppressions.xml \
  --disableCentral \
  --nvdDatafeed "https://dependency-check.github.io/DependencyCheck_Builder/nvd_cache/nvdcve-{0}.json.gz"

# Trivy on the same jars
trivy fs --scanners vuln --severity HIGH,CRITICAL \
  desktopApp/build/compose/binaries/main-release/app/*/lib/app

# SBOM
syft desktopApp/build/compose/binaries/main-release/app -o cyclonedx-json=sbom.cyclonedx.json
```

Dependency-Check uses the Dependency-Check project's NVD 2.0 datafeed mirror instead of the NVD
API, so no NVD API key is required. The workflow caches the vulnerability database between runs.
The Maven Central analyzer is disabled: it only adds identifying evidence, and a timeout on
`search.maven.org` aborts the entire scan with exit code 14.

## Suppressions

False positives are documented in `security/dependency-check-suppressions.xml`. A rule has to name
the exact artifact version and list the individual CVEs it covers, so an upgrade makes the rule
stop matching and the new artifact is scanned normally. Rules are only acceptable when the CVE
cannot apply to the shipped code (for example, a Python-only advisory matched against the Java
protobuf runtime) or when Dependency-Check matched the wrong product entirely. Real vulnerabilities
are fixed by upgrading or removing the dependency instead of being suppressed.

The app bundles only the ffmpeg binary for the platform it is built on. JAVE's
`jave-nativebin-*` packages are selected at configuration time, so Windows and macOS binaries are
not shipped in, or scanned from, a Linux build.

## Notes

- The build job runs without a bundled libVLC runtime. Packaging and playback are covered by the
  release workflows, not by the security workflow.
- Gitleaks excludes test fixtures and binary assets through `.gitleaks.toml`; source files are
  still scanned with the default rules.
- Dependabot opens weekly pull requests for Gradle, GitHub Actions and Docker updates. Review and
  merge them through the normal CI.
