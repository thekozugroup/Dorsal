# Dorsal releases

Dorsal is distributed as a signed APK. The **Updates** page reads [the latest release](https://github.com/thekozugroup/Dorsal/releases/latest) only after the user chooses to check. It does not download an update until the user asks.

## First upgrade from 0.7.4 or earlier

Open the **Download Dorsal 0.7.5 for Android** link in the [release notes](https://github.com/thekozugroup/Dorsal/releases/tag/v0.7.5). Open the downloaded APK and confirm the update in Android. Keep the previous version installed to preserve your chats, settings and blueprints.

Earlier versions cannot find a download linked in the release notes. After this one-time manual upgrade, use **Settings → Updates → Check for updates**. Version 0.7.5 supports both release attachments and APKs linked to a specific commit in the Dorsal repository.

## Publishing a compatible release

1. Increase `versionCode` and `versionName` for the `dorsal` Android flavor. Use three decimal version components, such as `0.7.5`. Run the tests and release build in the [README](../README.md).
2. Sign the release APK with the same private key used by the installed copy. Store the key and all passwords outside the source repository. Verify the result with `apksigner verify --verbose --print-certs` and `zipalign -c -P 16 -v 4`.
3. Name the signed file `Dorsal-0.7.5.apk` for version 0.7.5. Run the [local release check](../tools/README.md) with a trusted previous APK. It compares versions and certificates, checks the filename and prints the size and SHA-256. It never uploads a file.
4. Tag the matching source on `main`, for example `v0.7.5`. Publish a stable public release at [thekozugroup/Dorsal](https://github.com/thekozugroup/Dorsal/releases) using one of the two formats below. Include source and notices under the project license. Describe user-facing changes and testing limitations in the notes.
5. Confirm GitHub marks the release as latest. Download the published APK and compare its size and checksum with the signed file. Test the upgrade from the previous signed version. Verify Android asks for confirmation and preserves settings and history.

### Release attachment

Attach the signed APK to the GitHub release. The download URL must match `https://github.com/thekozugroup/Dorsal/releases/download/{tag}/Dorsal-{version}.apk` with the exact release tag and the numeric version. Dorsal accepts differences in ASCII capitalization of the owner and repository. It allows one HTTPS redirect to GitHub’s release storage and checks the SHA-256 digest when GitHub supplies it.

### Repository download

If the release has **no uploaded assets**, commit the signed APK at the root of the separate `downloads` branch in `thekozugroup/Dorsal`. Keep the release tag on the source commit in `main`. Include exactly one metadata line and one matching download link in the release notes, each on its own line. Use the following template without the code fences.

```markdown
<!-- dorsal-apk-v1 {commit} {size} {digest} -->
[Download Dorsal {version} for Android](https://raw.githubusercontent.com/thekozugroup/Dorsal/{commit}/Dorsal-{version}.apk)
```

Replace the placeholders, including the braces. Preserve the spacing, capitalization and link text.

* `{commit}` is the full 40-character lowercase hexadecimal Git commit ID for the APK on `downloads`. Use the same ID in both lines.
* `{size}` is the signed APK’s byte count from `1` through `134217728`, in decimal without separators or leading zeros.
* `{digest}` is the signed APK’s SHA-256 checksum in 64 lowercase hexadecimal characters. It is required and must match the downloaded bytes.
* `{version}` is the release version without the leading `v`, such as `0.7.5`.

Dorsal rejects redirects for repository downloads. Adding any release asset disables this format, even a separate checksum file. GitHub’s automatic source archives do not count as uploaded assets.

## How the check works

The client compares the three numeric parts of the tag. It skips drafts, prereleases and versions at or below the installed one. Only the expected APK from the official repository is eligible. Source archives, checksums and other release files cannot become the install target.

For both formats Dorsal downloads the APK to its private cache and checks the advertised size. It never hands Android a partial file. Dorsal uses Android’s package manager to verify the app ID `dev.dorsal`, the exact release version name, a higher version code and the same set of signing certificates as the installed copy. The installer receives temporary read access to the specific file. Android verifies the package and requires user confirmation.

Dorsal records the local SHA-256 as it downloads the file, even when GitHub omits the digest. Returning from Android settings or tapping **Install** triggers a fresh comparison with the verified download. A missing or modified file requires another download, even if its size is unchanged. Changing the install permission does not launch the installer. Return to Dorsal and tap **Install**.

Cancelling a recheck restores the verified file if the bytes still match. A completed check can reuse that file only when the release details and a nonempty published digest match as well.

If the repository has no stable release, check again after one is published. For a GitHub rate limit or a lost connection, wait and retry. A signing mismatch means this file cannot update the installed copy. Obtain a matching build from the maintainer. Uninstalling erases the app’s local data.
