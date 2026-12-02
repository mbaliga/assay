# Assay on a Linux host

This is the same engine and the same artifacts as the hosted runner, on a machine you control (the "v2" runner in
`docs/RUNNER-DECISION.md`). It needs Java 17 or newer and Git. Podman or Docker is needed only for MobSF.

1. Verify the download: `sha256sum -c assay-<version>-linux.tar.gz.sha256`, then extract it.
2. Install: `sudo ./install.sh --with-systemd --create-user` (defaults to `/opt/assay`; `--prefix` changes it; `--dry-run` shows what would happen and writes nothing; `--uninstall` removes it).
3. Install the scanners at their pinned versions: `sudo /opt/assay/scripts/install-tools.sh`. Gitleaks and OSV-Scanner are checked against pinned SHA-256 values before anything is installed, and the CLI later refuses a scanner that does not match the tool lock. `--offline-dir` takes already downloaded release files for hosts without internet.
4. Check the host: `sudo -u assay /opt/assay/bin/runner-preflight.sh`, or start `assay-runner-preflight.service`. Follow `docs/RUNNER-OPERATIONS.md`.
5. Audit: `/opt/assay/bin/assay audit --help`.

What this does not do: it does not register a GitHub Actions runner, hold any token, or send anything anywhere. The installer downloads nothing. Only `install-tools.sh` uses the network, for the scanner releases it verifies.
