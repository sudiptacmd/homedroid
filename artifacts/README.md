# PR 334 debug APK

This arm64 APK was built from the PR branch for device verification. It is signed with a local Android debug key, not Homedroid's release key. It cannot update a release-signed installation in place; uninstalling an existing release app may erase its private data. CI produces the release-signed APK artifact separately.

Verify the APK with the adjacent SHA-256 file before installing it.
