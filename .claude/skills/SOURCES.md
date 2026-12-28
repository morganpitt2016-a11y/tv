# Where these skills came from

Written for this app: `tv-os-build-deploy`, `tv-10ft-ui-guidelines`, `tv-media-pipeline`.

From Google's Android team, unchanged (Apache-2.0, licence in each folder): `android-profiler`, `anr-audit-and-fix`,
`bitmap-memory-analyzer`, `android-intent-security`, `android-permissions-security`.
Source: https://github.com/android/skills at commit c3391a1fd07434c7d4e4b34838cbca26e5f569d0 (28 December 2026).

Looked at and left out: `android-cli` (installs itself with `curl | bash`), Google's Leanback-to-Compose migration (this app
uses plain Views on purpose), `sunnat629/android-media-pack` (pins Media3 1.10.1 and Compose; this app needs 1.3.1 to match
its FFmpeg decoder), `Kotlin/kotlin-agent-skills` (migrations and iOS), embedded Linux skills (this isn't an OS image).
