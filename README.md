# Nitom Android builder

This public repository contains the native Android host, generated Java/JNI interfaces, a privately compiled
production Hermes bundle, assets and dependency metadata. Original app JavaScript/TypeScript, source maps,
backend source, private product documents and signing keys are excluded. Compiled code can still be inspected
or reverse engineered; bytecode is not a secrecy guarantee.

Use **Actions → Build Android test app → Run workflow**. The workflow runs the native JVM tests and builds an
arm64 Release APK on a hosted Linux runner. Public API/OAuth inputs default to the isolated staging service;
client IDs are public identifiers, never client secrets. An empty configuration is recorded explicitly.

With `sign_test_apk` enabled, the workflow requires four encrypted Actions secrets:
`NITOM_ANDROID_TEST_KEYSTORE_BASE64`, `NITOM_ANDROID_TEST_KEYSTORE_PASSWORD`, `NITOM_ANDROID_TEST_KEY_ALIAS`,
and `NITOM_ANDROID_TEST_KEY_PASSWORD`. This is a test key, separate from future store signing. The key is decoded
only into the ephemeral runner cache, removed after the command and never uploaded. Dispatch only reviewed,
trusted master-branch code when these secrets are available; no pull-request or push event runs this workflow.

Download the `Nitom-android-…` artifact. A test-signed APK can be installed on a physical Android device without
Metro; Android Google OAuth must register its actual package and signing-certificate SHA-1. Unsigned mode
produces an APK that needs local signing before installation; signing with another certificate changes that
fingerprint. Neither compilation nor signing establishes on-device sign-in or media-playback acceptance.

The package is `app.nitom.mobile`. Native source and build configuration are intentionally visible here.
The private app prepares JS/Hermes and generated interfaces locally with at most two Metro workers, audits an
allowlist and complete SHA-256 manifest, then sends only this export for review and publication. Native
compilation and native tests run in this public workflow. Private-repository Actions are disabled. No raw
private React Native source is downloaded by this builder.

The build pins Node 22.22.2, Temurin 17.0.21.1+2, Gradle 9.3.1 with distribution/wrapper checksums, Android API
37.0, command-line tools 24.0, build tools 36.0.0, NDK 27.1.12297006 and CMake 3.22.1. npm uses `npm ci`; direct native dependencies use
their exported version declarations. Gradle project parallelism is disabled, Gradle workers are capped at two,
and Ninja compile/link pools are capped at two/one. Hosted images and upstream repositories can still change.

Build results, hashes, package, public configuration, native-test counts, signing certificate and APK inspection
are written to `build-info.json` and `apk-verification.json`. The
[collection baseline](https://github.com/ppegu/nitom-android-builder-repo/actions/runs/48501864028) passed 15 native
tests and produced an inspected, test-signed Release APK. Subsequent source changes require their own successful
run and artifact verification. The current inputs add native sleep-timer tests; the build requires at least 30
native tests. Physical-device acceptance remains pending.
