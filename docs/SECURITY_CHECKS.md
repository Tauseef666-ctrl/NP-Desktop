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
  --format HTML --out dependency-check-report --failOnCVSS 7

# Trivy on the same jars
trivy fs --scanners vuln --severity HIGH,CRITICAL \
  desktopApp/build/compose/binaries/main-release/app/*/lib/app

# SBOM
syft desktopApp/build/compose/binaries/main-release/app -o cyclonedx-json=sbom.cyclonedx.json
```

`NVD_API_KEY` is optional. Without it Dependency-Check uses the public NVD feed, which is slower and
rate limited; the workflow caches the NVD data between runs.

## Notes

- The build job runs without a bundled libVLC runtime. Packaging and playback are covered by the
  release workflows, not by the security workflow.
- Gitleaks excludes test fixtures and binary assets through `.gitleaks.toml`; source files are
  still scanned with the default rules.
- Dependabot opens weekly pull requests for Gradle, GitHub Actions and Docker updates. Review and
  merge them through the normal CI.
