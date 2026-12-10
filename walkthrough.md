# Security Summary

All critical security boundaries across PupTracker's decentralized P2P mesh synchronization, private GitHub release distribution, local media/proof storage, and deep-link/QR pairing flows were audited, hardened, and verified with automated JVM tests (`./gradlew --no-daemon :app:testDebugUnitTest`).

- **Authenticated P2P Mesh & Relay Verification**: Incoming `OP|` and `ENV|` frames require paired peer identity lookup and cryptographic signature verification against pinned `(peerId, publicKey)` records before applying operations or forwarding store-and-forward envelopes, eliminating key-substitution spoofing and nested relay recursion.
- **QUIC/NAT Frame & Threading Resilience**: Replaced unbounded worker thread pools with a bounded `ThreadPoolExecutor`, ignored unsolicited `NAT_PROBE_RESP` packets lacking an active request key, and validated reflected `host:port` endpoints before persistence or peer probing.
- **Fail-Closed Release & APK Verification**: Enforced strict exact-host HTTPS download validation (rejecting userinfo URLs, non-443 ports, and arbitrary subdomains), canonical output file confinement, mandatory SHA-256 and signed manifest validation when configured, and APK version anti-downgrade checks before installation.
- **Media Storage & Pairing Input Validation**: Constrained proof/audio media IDs and `CaptureProvider` file modes to strict allowlists with canonical directory confinement, bounded QR URI parsing (`<= 4096` bytes) with role/device ID validation, and gated external `pupqr1://` / `puptracker://` pairing links behind explicit user confirmation.

## PoC Verification

All checks were verified via automated JUnit tests in `app/src/test/java/com/puptracker/app/SecurityHardeningTest.kt`, `:app:lintDebug`, and APK compilation.

### 1. Unauthenticated Mesh Operation Injection & Relay Key Substitution
- **Root Cause**: Incoming `OP|` and `ENV|` frames previously accepted self-contained sender public keys without binding `(authorPeerId, authorPubKeyB64)` to locally paired peers, allowed nested `ENV|` recursion inside decrypted payloads, and lacked strict `relayHelperEnabled` / hop-budget gating.
- **Fix Locations**:
  - `app/src/main/java/com/puptracker/app/mesh/MeshCoordinator.kt` (`processIncomingFramePayload`, lines 348 and 507–575)
- **Verification (`meshRejectsUnpairedOpInjectionAndKeySubstitutedEnvelopes`)**:
  - Forged self-signed `OP|` frame targeting a paired relationship ID is rejected and leaves local op log count at `0`.
  - Attacker-sealed `ENV|` envelope claiming the paired relationship is rejected; legitimate partner `OP|` is accepted (`totalOps == 1`).
  - Relay forwarding returns `false` when `relayHelperEnabled = false` or `hopsRemaining = 0`, and returns `true` only when `relayHelperEnabled = true` and `hopsRemaining > 0`.

### 2. Unsolicited NAT Probe Reflection & Unbounded Thread Creation
- **Root Cause**: Unsolicited `TYPE_NAT_PROBE_RESP` datagrams could overwrite `externalEndpoint` without an active probe waiter, malformed `host:port` values could propagate, and packet dispatch used an unbounded cached thread pool.
- **Fix Locations**:
  - `app/src/main/java/com/puptracker/app/mesh/QuicAndNatEngine.kt` (bounded `workerExec` at line 36, shutdown handling at lines 254–257, probe response correlation and strict IP/port validation around lines 208–225)
- **Verification (`quicIgnoresUnsolicitedNatProbeRespAndRejectsBadHostPorts`)**:
  - Sending an unrequested `TYPE_NAT_PROBE_RESP` frame with `203.0.113.55:47392` leaves `externalEndpoint == ""` and `natStatus == NatStatus.UNKNOWN`.
  - `parseNumericHostPort` rejects non-IPs and out-of-range ports (`70000`), and `parseHostPort` rejects `user@host` and whitespace hostnames.

### 3. Update Downgrades, Fail-Open Checksums, & Untrusted Redirect Hosts
- **Root Cause**: Release verification could pass with empty expected checksums or absent manifests even when a signing key was configured, installed version downgrade protection was missing on downloaded APKs, and CDN subdomain matching was overly broad.
- **Fix Locations**:
  - `app/src/main/java/com/puptracker/app/updates/ReleaseVerifier.kt` (`verifyPackageMetadata` line 191; `isAllowedVersionUpgrade` lines 232 & 261)
  - `app/src/main/java/com/puptracker/app/updates/UpdateManager.kt` (lines 395+)
  - `app/src/main/java/com/puptracker/app/updates/GitHubReleaseClient.kt` (`isTrustedDownloadUrl` lines 188, 222, 266)
- **Verification (`releaseVerificationFailsClosedOnMissingManifestChecksumOrDowngrade`, `githubDownloadUrlAllowsOnlyExactGitHubAndAssetCdnHosts`)**:
  - `verifyPackageMetadata` returns `signaturePassed == false` when manifest is `null` alongside a configured signing public key, returns `checksumPassed == false` when expected SHA-256 is empty and `requireChecksum = true`, and rejects a validly signed manifest whose `versionCode` (30) is older than the installed version (34).
  - `isAllowedVersionUpgrade` rejects `33L` and `0L` against `34L`.
  - `isTrustedDownloadUrl` accepts exact GitHub and S3 production asset hosts over HTTPS and rejects HTTP, `https://github.com@evil.com/...`, arbitrary `*.githubusercontent.com` / `*.amazonaws.com` hosts, and non-443 ports (`:8443`).

### 4. Media Path Traversal & Provider Mode Restrictions
- **Root Cause**: Missing validation across every file lookup/prune helper and unconstrained `mode` strings in `ContentProvider.openFile` could expose files outside intended directories or allow unsafe write flags.
- **Fix Locations**:
  - `app/src/main/java/com/puptracker/app/sync/ProofFiles.kt` (`validId` and canonical parent enforcement across lines 17–168)
  - `app/src/main/java/com/puptracker/app/system/CaptureProvider.kt` (`ALLOWED_MODES` check lines 29 & 65)
- **Verification (`proofFilesRejectPathTraversalOutsideRootDirectory`)**:
  - `ProofFiles` rejects `../evil` on `has`, `adopt`, `file`, and `scratch` (`IllegalArgumentException`), and verifies valid IDs resolve strictly inside `tempDir.canonicalFile`.

### 5. Malformed QR Pairing Payloads & Auto-Triggered External Links
- **Root Cause**: Unbounded QR URI strings, unvalidated device IDs/roles, and auto-pairing from external intents could inject malformed peer records without confirmation.
- **Fix Locations**:
  - `app/src/main/java/com/puptracker/app/mesh/QrKeyExchange.kt` (4096-byte cap, `PupConstants.ID_RE`, `PupConstants.ROLES`, sanitized display names)
  - `app/src/main/java/com/puptracker/app/ui/PupViewModel.kt` (`inspectSharedOrClipboardText` confirmation prompt line 794, tightened `openGitHubReleaseInBrowser` line 982)
- **Verification (`qrParserRejectsOversizedPayloadsInvalidDeviceIdsAndInvalidRoles`)**:
  - `parseAndVerifyUri` returns `ParseResult.Invalid` for `deviceId = "../escape"`, `role = "admin"`, and 5000+ byte payloads.
