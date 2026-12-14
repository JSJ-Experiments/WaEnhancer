# WaEnhancer signing for the JSJ fork

Use the same persistent Android key for local packages, GitHub Actions artifacts,
and GitHub Releases from `JSJ-Experiments/WaEnhancer`. WhatsApp and Business have
different application IDs, but both use this key for debug and release builds.
Gradle checks the public signing certificate before packaging and refuses to
fall back to a temporary debug key.

Expected certificate SHA-256:

```text
de0de897d6c739175237c1a66c3d2f540a56db993da251f9771e5789c91f38bc
```

For local builds, put these properties in
`${XDG_CONFIG_HOME:-$HOME/.config}/waenhancer/signing.properties`.
Restrict the file to your account (`chmod 600`). Set
`WAENHANCER_SIGNING_PROPERTIES` to use a different file.

```properties
androidStoreFile=/absolute/path/to/the/persistent-keystore.jks
androidStorePassword=...
androidKeyAlias=...
androidKeyPassword=...
```

Run `./gradlew :app:verifyPersistentSigningKey` to check the configuration.
Use `apksigner verify --print-certs path/to/your.apk` to check a finished APK.
Code-only jobs can run unit tests without access to the signing key.

GitHub Actions uses the repository secrets `KEY_STORE` (base64), `KEY_STORE_PASSWORD`,
`ALIAS`, and `KEY_PASSWORD` from the same keystore. Never commit the keystore or
passwords. Keep an encrypted backup of both somewhere recoverable outside the
build machine: GitHub write-only secrets are not a backup.

Update in place. Do not uninstall to troubleshoot an update: first check the
signing certificate and version code. Old temporary-key artifacts and official
upstream releases are not interchangeable with this fork. Changing the key
does not migrate existing installations signed with a different key. Export
your settings before switching an existing installation to this signing line.
