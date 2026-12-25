# Dorsal releases

Dorsal is distributed as a signed APK. The **Updates** page reads [the latest release](https://github.com/thekozugroup/dorsal/releases/latest) only after the user chooses to check. It does not download an update until the user asks.

**First upgrade from 0.6.1 or earlier**

Download and open the latest signed APK on your phone. Keep the previous version installed so Android can preserve your chats, pairing and settings. The Updates page first appears in 0.7.0.

## Publishing a compatible release

1. Increase `versionCode` and `versionName` for the `dorsal` Android flavor. Use three decimal version components, such as `0.7.0`. Run the tests and release build in the [README](../README.md).
2. Sign the release APK with the same private key used by the installed copy. Store the key and all passwords outside the source repository. Verify the result with `apksigner verify --verbose --print-certs` and `zipalign -c -P 16 -v 4`.
3. Tag the matching source, for example `v0.7.0`. Attach the signed file under the exact name `Dorsal-0.7.0.apk` to a public stable release at [thekozugroup/dorsal](https://github.com/thekozugroup/dorsal/releases). Include the matching source and notices under the project license. Mention the version, user-facing changes and testing limitations in the notes.
4. Confirm that GitHub marks the release as latest and the APK is uploaded. For versions after 0.7.0, test the check from the previous signed version. Verify Android shows the replacement prompt and preserves local settings and history.

## How the check works

The client compares the three numeric parts of the tag. It skips drafts, prereleases and versions at or below the installed one. Only the expected APK URL at the public repository is eligible. Its download may follow one HTTPS redirect to GitHub’s release storage. Source archives, checksums and other release files cannot become the install target.

The APK goes into the app’s private cache. A partial download cannot be handed to Android. Dorsal compares the advertised size and, when supplied, the GitHub SHA-256 digest. Android reads the package identity, version name, version code and current signing certificates. The application ID must be `dev.dorsal`, the code must increase and the signer set must match. The installer receives temporary read access to the specific file. Android verifies the package and requires user confirmation.

Cancelling a recheck restores a verified file if it is still available. A completed check can reuse that file when the release details and a nonempty digest match. If Android clears the cache, the app offers another download. Changing the install permission does not launch the installer. Return to Dorsal and tap **Install**.

If the repository has no stable release, check again after one is published. For a GitHub rate limit or a lost connection, wait and retry. A signing mismatch means this file cannot update the installed copy. Obtain a matching build from the maintainer. Uninstalling erases the app’s local data.
