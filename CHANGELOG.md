# Changelog

All notable changes are documented here. The project follows
[Semantic Versioning](https://semver.org/) and the format of
[Keep a Changelog](https://keepachangelog.com/).

## [1.1.0]

- Use Android PackageInstaller sessions for self-updates and handle system confirmation when required.
- Check the APK package name, current signing certificates, version and staged SHA-256 before commit.
- Add `installUpdateAsync` to stage the APK off the UI thread.

## [1.0.0]

### Added
- First implementation: `UpdateManager` (check / download / install), `UpdateConfig`,
  `UpdateInfo`, `UpdateState`, `UpdateError`, `DownloadProgress`.
- GitHub Releases client (no token), SemVer-aware version comparison, ABI-aware APK selection.
- Download to the private cache with progress, size and SHA-256 verification.
- Installation through a `content://` URI (dedicated FileProvider) and "Install unknown apps"
  detection.
