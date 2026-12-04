#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

# Reporting only the first violation cost more than it saved: a run that failed one check hid the
# state of the other 285, so each fix needed another full CI run just to learn what was next.
# A failure is now recorded and the scan continues; the exit code is decided at the end.
failures=0
fail() { echo "FAIL: $1" >&2; failures=$((failures + 1)); }
pass() { echo "PASS: $1"; }

[ "$(grep -c 'android:allowBackup="false"' app/src/main/AndroidManifest.xml)" -eq 1 ] || fail "application backup is not disabled"
pass "application-level backup disabled"

cloud_backup_block="$(sed -n '/<cloud-backup>/,/<\/cloud-backup>/p' app/src/main/res/xml/data_extraction_rules.xml)"
device_transfer_block="$(sed -n '/<device-transfer>/,/<\/device-transfer>/p' app/src/main/res/xml/data_extraction_rules.xml)"
grep -q '<exclude domain="database" path="\."' <<<"$cloud_backup_block" || fail "database cloud-backup exclusion missing"
grep -q '<exclude domain="file" path="\."' <<<"$cloud_backup_block" || fail "file cloud-backup exclusion missing"
grep -q '<exclude domain="database" path="\."' <<<"$device_transfer_block" || fail "database device-transfer exclusion missing"
grep -q '<exclude domain="file" path="\."' <<<"$device_transfer_block" || fail "file device-transfer exclusion missing"
pass "database and file backup/transfer exclusions present"

grep -q 'context.noBackupFilesDir' app/src/main/kotlin/com/shieldra/storage/LocalStorageFactory.kt || fail "evidence directory is not under noBackupFilesDir"
pass "evidence factory uses noBackupFilesDir"

# §15 production-wiring gate: local storage may attach to the running app only
# behind the runtime approval flag. The owner flipped it to true in a visible
# commit (amendment A-5, §14) after the first detector's device verification
# passed (Q-C2 option 1). Reverting it to false is itself a policy change and
# must arrive as another recorded amendment, so the gate here enforces true.
# Opening must go through openOrRecovery so a failed open becomes
# RecoveryRequired, never a destructive recreate (§4.2-§4.4).
GATE=app/src/main/kotlin/com/shieldra/storage/StorageRuntimeApproval.kt
APP=app/src/main/kotlin/com/shieldra/app/ShieldraApp.kt
[ -s "$GATE" ] || fail "storage runtime approval gate is missing"
grep -Eq 'const val approved:[[:space:]]*Boolean[[:space:]]*=[[:space:]]*true' "$GATE" \
  || fail "storage runtime approval was flipped back to false without a recorded owner amendment (sec 14/15, A-5)"
pass "storage install gate is the owner-flipped true (A-5)"

grep -q 'StorageRuntimeApproval.approved' "$APP" \
  || fail "ShieldraApp does not consult the storage runtime approval gate"
grep -q 'decideStorageInstall' "$APP" \
  || fail "ShieldraApp does not route the storage install through decideStorageInstall"
grep -q 'LocalShieldraStorage.openOrRecovery' "$APP" \
  || fail "ShieldraApp must open storage through openOrRecovery, not the raw factory"
grep -q 'storageDecision' "$APP" \
  || fail "ShieldraApp must retain the install decision (RecoveryRequired) as state, not crash"
pass "ShieldraApp install is gated and uses openOrRecovery"

# The raw factory must never be reachable from the app graph: that path skips
# the approval gate and the RecoveryRequired handling. grep (not rg, which is
# absent on the CI runner) so the check actually runs instead of a silent no-op.
if grep -rn 'LocalShieldraStorage\.create' app/src/main/kotlin/com/shieldra/app app/src/main/kotlin/com/shieldra/navigation >/dev/null 2>&1; then
  fail "local storage raw factory is wired into application/navigation, bypassing the approval gate"
fi
pass "local storage raw factory is not reachable from the app graph"

# Honest guard projection (§15/phase-5 boundary): the runtime UI must never
# render a fabricated "Protected" dashboard. DemoData may still back @Preview
# files, but the NavHost production path must go through LockGuardDecision,
# which cannot claim protection because no detector exists yet.
NAVHOST=app/src/main/kotlin/com/shieldra/app/navigation/ShieldraNavHost.kt
if grep -Eq 'DemoData\.(dashboard|recentEvents|eventDetail)[[:space:]]*\(' "$NAVHOST"; then
  fail "NavHost renders a fabricated protection dashboard/event from DemoData at runtime"
fi
grep -q 'lockGuardDashboard(' "$NAVHOST" || fail "NavHost does not use the honest lockGuardDashboard projection"
grep -q 'LockGuardDecision.decide' "$NAVHOST" || fail "NavHost does not derive the guard state from LockGuardDecision"
GUARD=app/src/main/kotlin/com/shieldra/app/presentation/guard/LockGuardDecision.kt
[ -s "$GUARD" ] || fail "honest guard projection (LockGuardDecision) is missing"
grep -q 'GuardStatus.Disabled' "$GUARD" || fail "guards must not be projected as active without detection"
grep -q 'ProtectionVisualState.Disabled' "$GUARD" || fail "the not-active state must map to Disabled, never Protected"
pass "runtime guard projection is honest (no fabricated protection)"

# Q-K-1 (owner answer 2026-10-02): the Premium tab and its route leave this
# release. The screen showed a price, "Buy Lifetime" and five feature claims that
# no code implements, while §30 bars the billing SDK that would make any of it
# real — a reachable false advertisement (§31). Forbidden, not discouraged: the
# tab must be gone, the NavHost must not reference it, and no price string may
# come back without a purchase flow behind it.
ROUTES=app/src/main/kotlin/com/shieldra/app/navigation/ShieldraRoutes.kt
if grep -Eq 'PremiumScreen\(|DemoData\.premium\(|ShieldraRoutes\.PREMIUM' "$NAVHOST"; then
  fail "NavHost renders the Premium screen the owner removed from this release (Q-K-1)"
fi
if grep -qi 'premium' "$ROUTES"; then
  fail "the released bottom tab bar still carries a Premium destination (Q-K-1)"
fi
if grep -q 'demo_premium_price' app/src/main/res/values/strings.xml; then
  fail "a Premium price string is shipped with no purchase flow behind it (Q-K-1)"
fi
pass "no purchasable-looking Premium surface is reachable in this release"

# A-40 (2026-10-27, owner-approved): a REAL Pro subscription now exists behind Google Play Billing, so
# the Pro screen is allowed — the Q-K-1 rules above (no Premium screen, route or demo price) stay. What
# makes it honest instead of a false advertisement: every price on it comes from Play, and it reaches
# billing only through ProStore.
PRO_SCREEN=app/src/main/kotlin/com/shieldra/app/presentation/screen/pro/ProScreen.kt
[ -s "$PRO_SCREEN" ] || fail "the Pro screen is missing (A-40)"
if grep -Eq '[$€£][0-9]|USD|EUR|DZD' "$PRO_SCREEN"; then
  fail "the Pro screen hard-codes a price or currency; every price must come from Google Play (A-40)"
fi
grep -q 'recurringPrice' "$PRO_SCREEN" || fail "the Pro screen no longer shows Play's own price text (A-40)"
grep -q 'ProStore' app/src/main/kotlin/com/shieldra/billing/ProModels.kt || fail "the ProStore seam is missing (A-40)"
pass "the Pro screen shows only Google Play's prices and reaches billing through ProStore (A-40)"

# Q-K-3 (owner answer 2026-10-02): raise to API 36 now rather than ask Play for
# an extension. Google Play requires new apps and updates to target Android 16
# (API 36) or higher, in force since 2026-08-31
# (developer.android.com/google-play/requirements/target-sdk, quoted with its
# line number in the Batch K report §6, per §25). The compile target and the CI
# image must move together: a build that compiles against 35 cannot be
# submitted, and a CI image without platform 36 cannot build against 36.
grep -q 'compileSdk = 36' app/build.gradle.kts || fail "compileSdk is not 36 (Q-K-3)"
grep -q 'targetSdk = 36' app/build.gradle.kts || fail "targetSdk is not 36, so Play refuses the submission (Q-K-3)"
grep -q 'platforms;android-36' .github/workflows/group-a-diagnostics.yml || fail "CI does not install the platform the release compiles against (Q-K-3)"
pass "the release compiles and targets API 36 and CI installs that platform"

# Persisted events must reach the UI through the pure reader, and the Room
# read must be dispatched off the main thread (Room throws if queried there).
READER=app/src/main/kotlin/com/shieldra/app/presentation/guard/PersistedEventReader.kt
[ -s "$READER" ] || fail "persisted event reader is missing"
grep -q 'storageInstalled' "$READER" || fail "the reader must stay inert when storage is not installed"
grep -Eq 'if \(!storageInstalled\)[[:space:]]+return' "$READER" ||
  fail "the reader must return nothing when storage is not installed"
grep -q 'Dispatchers.IO' "$NAVHOST" || fail "persisted event reads must be dispatched off the main thread"
grep -q 'eventReader.readRecent' "$NAVHOST" || fail "NavHost does not read real persisted events"
grep -q 'eventReader.readOne' "$NAVHOST" || fail "NavHost does not resolve event detail from real persisted events"
pass "persisted events are read off the main thread and only when storage is installed"

grep -q '^room = ' gradle/libs.versions.toml || fail "Room version is not declared"
grep -q '^androidx-room-runtime' gradle/libs.versions.toml || fail "Room runtime catalog entry is missing"
grep -q '^androidx-room-compiler' gradle/libs.versions.toml || fail "Room compiler catalog entry is missing"
[ -s app/schemas/com.shieldra.storage.room.ShieldraDatabase/1.json ] || fail "Room schema export missing"
grep -q '"foreignKeys"' app/schemas/com.shieldra.storage.room.ShieldraDatabase/1.json || fail "Room schema foreign-key evidence missing"
pass "Room schema export and foreign-key evidence present"

[ -s app/schemas/com.shieldra.storage.room.ShieldraDatabase/2.json ] || fail "Room schema v2 export missing"
grep -q '"key_version"' app/schemas/com.shieldra.storage.room.ShieldraDatabase/2.json || fail "rotation key_version column missing from schema v2"
grep -q '"aad_version"' app/schemas/com.shieldra.storage.room.ShieldraDatabase/2.json || fail "rotation aad_version column missing from schema v2"
grep -q 'MIGRATION_1_2' app/src/main/kotlin/com/shieldra/storage/room/ShieldraDatabaseMigrations.kt || fail "explicit Migration(1, 2) missing"
grep -q 'addMigrations' app/src/main/kotlin/com/shieldra/storage/LocalStorageFactory.kt || fail "explicit migrations are not wired into the Room builder"
pass "schema v2 rotation columns and explicit migration wiring present"

grep -q 'FEATURE_STRONGBOX_KEYSTORE' app/src/main/kotlin/com/shieldra/storage/AndroidKeystoreEncryptor.kt || fail "StrongBox capability must be detected from the system feature, not the SDK level"
pass "StrongBox detection queries the runtime system feature"

grep -q 'no software fallback' app/src/main/kotlin/com/shieldra/storage/AndroidKeystoreEncryptor.kt || fail "Keystore fallback boundary not documented"
grep -rn '\.fallbackToDestructiveMigration[[:space:]]*(' app/src/main/kotlin app/src/main/res >/dev/null 2>&1 && fail "destructive migration fallback found in production source"
pass "Keystore fallback and destructive migration boundaries pass"

grep -q 'StorageRecoveryReason.UNREADABLE_STATE' app/src/main/kotlin/com/shieldra/storage/StorageRecovery.kt || fail "fail-closed recovery reason is missing"
grep -q 'openOrRecovery' app/src/main/kotlin/com/shieldra/storage/LocalStorageFactory.kt || fail "storage open is not wrapped in the recovery guard"
[ -s app/src/test/kotlin/com/shieldra/storage/StorageRecoveryTest.kt ] || fail "recovery decision tests are missing"
pass "RecoveryRequired open path is guarded and tested"

ROTATION_TEST=app/src/androidTest/kotlin/com/shieldra/storage/EvidenceKeyRotationInstrumentedTest.kt
[ -s "$ROTATION_TEST" ] || fail "instrumented Keystore rotation test (§3 runtime) is missing"
grep -q 'KeystoreRotationCipherFactory' "$ROTATION_TEST" || fail "rotation test must use the real Keystore cipher factory, not a fake"
grep -q 'KEY_VERSION_V1' "$ROTATION_TEST" && grep -q 'KEY_VERSION_V2' "$ROTATION_TEST" || fail "rotation test must exercise both v1 and v2 key aliases"
pass "Keystore runtime rotation is covered by an instrumented test"

RESET_TEST=app/src/androidTest/kotlin/com/shieldra/storage/EvidenceKeyResetInstrumentedTest.kt
[ -s "$RESET_TEST" ] || fail "instrumented factory-reset Keystore test (§5.7 runtime) is missing"
grep -q 'deleteEvidenceKeyIrreversibly' "$RESET_TEST" || fail "reset test must use the real Keystore key deletion, not a fake"
grep -q 'KeyMaterialUnavailableException' "$RESET_TEST" || fail "reset test must prove the deleted key never decrypts again (no fallback)"
pass "on-device factory-reset Keystore key destruction is covered by an instrumented test"

# §5.4 centralized retention policy (owner amendment A-1)
[ -s app/src/main/kotlin/com/shieldra/storage/EvidenceRetentionPolicy.kt ] || fail "centralized retention policy layer (§5.4) is missing"
grep -qE 'QUARANTINE_RETENTION_DAYS[^=]*= 30L' app/src/main/kotlin/com/shieldra/storage/EvidenceRetentionPolicy.kt || fail "A-1: quarantine retention must be 30 days"
pass "retention policy layer is centralized with the A-1 30-day quarantine window"

# §5.7 confirmed factory reset (owner amendments A-2, A-3)
[ -s app/src/main/kotlin/com/shieldra/storage/FactoryReset.kt ] || fail "confirmed factory reset (§5.7) is missing"
grep -q 'explicit destructive confirmation' app/src/main/kotlin/com/shieldra/storage/FactoryReset.kt || fail "A-2: reset must require an explicit destructive confirmation"
grep -q 'deleteEvidenceKeyIrreversibly' app/src/main/kotlin/com/shieldra/storage/AndroidKeystoreEncryptor.kt || fail "A-2: evidence key deletion entrypoint is missing"
pass "factory reset requires destructive confirmation and deletes the evidence key (A-2/A-3)"

# §5.5 evidence export is disabled by default. The "no hidden bypass" half of §5.5 is
# enforced by the F-K3 rules below, which scan the whole production tree.
[ -s app/src/main/kotlin/com/shieldra/storage/EvidenceExportPolicy.kt ] || fail "evidence export policy (§5.5) is missing"
grep -q 'val enabled: Boolean = false' app/src/main/kotlin/com/shieldra/storage/EvidenceExportPolicy.kt || fail "§5.5: export must be disabled by default"
pass "evidence export is disabled by default (§5.5)"

# §5.5 / F-K3: the policy must be the only door, not merely the only door looked at.
# Batch K recorded that EvidenceExportPolicy has no production consumer: the export
# affordance is honest today only because it is wired to a deferred snackbar, and the
# scan above watched only the storage package. The owner ruled closing that ordinary
# engineering, not an owner question, so the gate now covers the whole production tree
# and the wiring itself:
#   (a) no evidence-egress primitive may appear anywhere under app/src/main — a share
#       intent or its stream extra, a FileProvider, a clipboard write, SAF document
#       creation, direct MediaStore access, or an HTTP/multipart uploader;
#   (b) every production wiring of the export affordance must stay deferred, forward an
#       existing callback, or name the policy in the same file, so a real exporter can
#       only arrive as a deliberate change that also changes this gate.
EGRESS_PATTERN='ACTION_SEND|ACTION_CREATE_DOCUMENT|EXTRA_STREAM|FileProvider|ClipboardManager|CreateDocument|MediaStore|Retrofit|OkHttp|MultipartBody|UploadManager'
# Owner order 2026-11-29: Settings carries a copyable Play link. A clipboard write of that one
# constant is not evidence egress, so this single file is admitted only while it copies StoreLink.URL
# and no other egress primitive appears in it. Any other clipboard use still fails the gate.
STORE_CARD_FILE=app/src/main/kotlin/com/shieldra/app/presentation/screen/settings/SettingsScreen.kt
egress_hits=""
for egress_file in $(grep -rEl "$EGRESS_PATTERN" app/src/main || true); do
  if [ "$egress_file" = "$STORE_CARD_FILE" ]; then
    grep -q 'StoreLink.URL' "$egress_file" || egress_hits="$egress_hits $egress_file (no store link)"
    other_egress=$(grep -oE 'ACTION_SEND|ACTION_CREATE_DOCUMENT|EXTRA_STREAM|FileProvider|CreateDocument|MediaStore|Retrofit|OkHttp|MultipartBody|UploadManager' "$egress_file" || true)
    [ -z "$other_egress" ] || egress_hits="$egress_hits $egress_file ($other_egress)"
    continue
  fi
  grep -q 'EvidenceExportPolicy' "$egress_file" || egress_hits="$egress_hits $egress_file"
done
[ -z "$egress_hits" ] || fail "F-K3: an evidence-egress path exists outside the export policy:$egress_hits"
pass "no evidence-egress primitive exists outside the policy-named export flow (§5.5, F-K3, A-37)"

EXPORT_FLOW=app/src/main/kotlin/com/shieldra/app/presentation/export/EvidenceExportFlow.kt
[ -s "$EXPORT_FLOW" ] || fail "A-37: the export flow file is missing"
grep -q 'EvidenceExporter(' "$EXPORT_FLOW" || fail "A-37: the export flow must run through EvidenceExporter"
grep -q 'OwnerCheck.request' "$EXPORT_FLOW" || fail "A-37: the export flow must confirm the owner first (AUTHENTICATION gate)"
grep -q 'EvidenceExportPolicy' "$EXPORT_FLOW" || fail "A-37: the export flow must name EvidenceExportPolicy"
grep -q 'explicitAction = true' "$EXPORT_FLOW" || fail "A-37: the export flow must pass an explicit user action"
pass "the export flow goes through the exporter, the policy and the owner check (A-37)"

export_wiring="$(grep -rn 'onExport = ' app/src/main/kotlin || true)"
if [ -n "$export_wiring" ]; then
  while IFS= read -r hit; do
    wiring_file="${hit%%:*}"
    wiring_text="${hit#*:}"
    grep -qE 'defer\(|EvidenceExportPolicy|callbacks\.onExport|= onExport|exportFlow\.begin' <<<"$wiring_text" && continue
    grep -q 'EvidenceExportPolicy' "$wiring_file" \
      || fail "F-K3: an export affordance is wired without the policy: $hit"
  done <<< "$export_wiring"
fi
pass "the export affordance is wired only through the deferred path or the A-37 export flow (F-K3)"

# §6 security failure semantics
SEMANTICS=app/src/main/kotlin/com/shieldra/storage/SecurityFailureSemantics.kt
[ -s "$SEMANTICS" ] || fail "security failure semantics table (§6) is missing"
for c in CORRUPTION MISSING_EVIDENCE MISSING_KEY AAD_MISMATCH MIGRATION_ERROR UNSUPPORTED_DB UNKNOWN_STATE; do
  grep -q "$c" "$SEMANTICS" || fail "§6 condition $c is not represented in the semantics table"
done
grep -q 'FAIL_CLOSED' "$SEMANTICS" || fail "§6 unknown-state fail-closed outcome is missing"
# §6 forbids turning a failure into a silent continuation: the outcome enum must
# have no ALLOW/SUCCESS/CONTINUE/RETRY value.
if grep -qE '^\s*(ALLOW|ALLOWED|SUCCESS|CONTINUE|CONTINU|RESUME_OK|RETRY)\b' "$SEMANTICS"; then
  fail "§6: a non-blocking failure outcome was found (silent continuation is forbidden)"
fi
[ -s app/src/test/kotlin/com/shieldra/storage/SecurityFailureSemanticsTest.kt ] || fail "§6 failure semantics tests are missing"
pass "§6 failure semantics table is exhaustive, fail-closed, and has no silent-continuation outcome"

# §6 / amendment A-4: a missing key on read is RECOVERY_REQUIRED, never laundered
# into "unavailable". The recovery exception must exist, the cipher must classify
# a missing Keystore key as recovery, and the store read path must not swallow it.
CIPHER=app/src/main/kotlin/com/shieldra/storage/KeystoreEvidenceCipherWithAad.kt
STORE=app/src/main/kotlin/com/shieldra/storage/EncryptedEvidenceFileStore.kt
grep -q 'class EvidenceKeyRecoveryRequiredException' "$STORE" || fail "A-4: recovery-required exception is missing"
grep -q 'catch (error: KeyMaterialUnavailableException)' "$CIPHER" || fail "A-4: the cipher must classify a missing key as recovery-required"
grep -q 'throw EvidenceKeyRecoveryRequiredException' "$CIPHER" || fail "A-4: the cipher must raise EvidenceKeyRecoveryRequiredException on a missing key"
grep -q 'catch (error: EvidenceKeyRecoveryRequiredException)' "$STORE" || fail "A-4: the store read must rethrow recovery-required, not launder it"
# Ordering guard: the recovery catch must precede the generic Exception catch that
# would otherwise swallow it into EvidenceUnavailableException. Scope to the read
# path by locating the first generic catch AFTER the recovery catch.
recovery_catch_line="$(grep -n 'catch (error: EvidenceKeyRecoveryRequiredException)' "$STORE" | head -1 | cut -d: -f1)"
generic_catch_line="$(grep -n 'catch (error: Exception)' "$STORE" | awk -F: -v r="$recovery_catch_line" '$1 > r { print $1; exit }')"
[ -n "$recovery_catch_line" ] && [ -n "$generic_catch_line" ] \
  || fail "A-4: recovery-required and generic catches must both be present in the read path"
[ -s app/src/test/kotlin/com/shieldra/storage/EvidenceAccessFailureSemanticsTest.kt ] || fail "A-4 read-path failure semantics tests are missing"
pass "§6/A-4: missing key surfaces as recovery-required and is never laundered into unavailable"

# Protocol §9/§10 rotation trigger and retirement gates. grep, never rg: the CI
# runner has no rg, and `rg … && fail` under set -e silently evaluates false.
ROTATION_LIFECYCLE=app/src/main/kotlin/com/shieldra/storage/EvidenceKeyLifecycle.kt
DURABLE_LIFECYCLE=app/src/main/kotlin/com/shieldra/storage/FileBackedKeyLifecycle.kt
ROTATOR=app/src/main/kotlin/com/shieldra/storage/EvidenceKeyRotator.kt
ROOM_METADATA=app/src/main/kotlin/com/shieldra/storage/room/RoomRotationMetadata.kt
for rotation_file in "$ROTATION_LIFECYCLE" "$DURABLE_LIFECYCLE" "$ROTATOR" "$ROOM_METADATA"; do
  [ -s "$rotation_file" ] || fail "rotation/lifecycle source is missing: $rotation_file"
done

# §10 retirement is a state transition. Nothing on the rotation path may destroy
# Keystore material: the temporary-file cleanup in FileSystemRotationGateway
# deletes evidence temps, never a key, so the gate names key-destruction verbs.
if grep -Eq 'deleteKey|destroyKey|removeKey|deleteAlias|deleteEntries|unloadKey' \
  "$ROTATION_LIFECYCLE" "$DURABLE_LIFECYCLE" "$ROTATOR" "$ROOM_METADATA"; then
  fail "§10: the rotation/retirement path must never destroy a key (destruction is open decision Q-C8)"
fi
pass "§10: retirement marks a version and never destroys a key"

# The trigger policy is exactly the approved one: 90 days OR an explicit manual
# request, and the interval comes from the approved constant, not a literal.
grep -q 'EvidenceKeyPolicy.rotationDue' "$ROTATION_LIFECYCLE" \
  || fail "§3.1: the rotation trigger must use the approved 90-day policy"
grep -q 'RotationTrigger.MANUAL' "$ROTATION_LIFECYCLE" \
  || fail "§3.1: the explicit manual trigger must be a first-class trigger"
pass "§3.1: rotation triggers are the approved interval or an explicit manual request"

# §10 ordering: retirement may only happen after the references have been
# re-scanned. The re-scan must therefore come before lifecycle.completeRotation.
first_scan_line="$(grep -n 'scope.all()' "$ROTATION_LIFECYCLE" | head -1 | cut -d: -f1)"
rescan_line="$(grep -n 'scope.all()' "$ROTATION_LIFECYCLE" | awk -F: -v f="$first_scan_line" '$1 > f { print $1; exit }')"
retire_line="$(grep -n 'lifecycle.completeRotation' "$ROTATION_LIFECYCLE" | head -1 | cut -d: -f1)"
[ -n "$rescan_line" ] && [ -n "$retire_line" ] && [ "$rescan_line" -lt "$retire_line" ] \
  || fail "§10: a key version may only be retired after a surviving-reference re-scan"
pass "§10: retirement is gated behind a surviving-reference re-scan"

# A damaged key lifecycle record must not be papered over: the durable record
# fails closed and the app keeps the failure instead of guessing a version.
grep -q 'check(lines.firstOrNull() == SCHEMA)' "$DURABLE_LIFECYCLE" \
  || fail "the key lifecycle record must reject an unknown schema instead of assuming v1"
grep -q 'rotationFailure' "$APP" \
  || fail "ShieldraApp must retain a failed rotation check, not swallow it (§6)"
grep -q 'rotateEvidenceIfNeeded' "$APP" \
  || fail "§9: the approved rotation trigger is not wired into the running app"
grep -q 'checkEvidenceRotation' "$APP" \
  || fail "§9: the rotation check must run from the installed-storage branch only"
pass "§9: the rotation trigger is wired behind the §15 install gate and keeps its failures"

# Batch C (owner directive 2026-09-29): the event pipeline may never assume a
# stage succeeded, and panic must become one persisted event per incident.
PIPELINE=app/src/main/kotlin/com/shieldra/domain/InMemoryEventPipeline.kt
CONTRACTS=app/src/main/kotlin/com/shieldra/domain/EventPipelineContracts.kt
ROOM_REPO=app/src/main/kotlin/com/shieldra/storage/room/RoomEventRepository.kt
PANIC=app/src/main/kotlin/com/shieldra/domain/PanicIncidentCoordinator.kt

# 1. No fabricated success: stages are required constructor arguments, so no
#    caller can run the pipeline with a stage that completes by default.
if grep -Eq '(evidence|delivery): (EvidenceStage|DeliveryStage) = ' "$PIPELINE"; then
  fail "the pipeline still has an always-completing default stage (phantom success)"
fi
grep -Eq 'private val evidence: EvidenceStage,' "$PIPELINE" || fail "the evidence stage must be a required dependency"
grep -Eq 'private val delivery: DeliveryStage,' "$PIPELINE" || fail "the delivery stage must be a required dependency"
pass "pipeline has no default success-producing stages"

# 2. A stage is believed only when its artifact is really in the repository.
grep -q 'stored.evidenceReferences.isEmpty()' "$PIPELINE" ||
  fail "evidence completion is not verified against a persisted evidence reference"
grep -q 'stored.deliveryInformation.none { it.status == DeliveryStatus.SUCCESS }' "$PIPELINE" ||
  fail "delivery completion is not verified against a persisted successful attempt"
pass "stage results are verified against persisted artifacts"

# 3. Artifacts have a real recording path, in the contract and in Room storage.
grep -q 'fun recordEvidence(eventId: EventId, reference: EvidenceReference)' "$CONTRACTS" ||
  fail "the repository contract cannot record collected evidence"
grep -q 'fun recordDeliveryAttempt(eventId: EventId, information: DeliveryInformation)' "$CONTRACTS" ||
  fail "the repository contract cannot record a delivery attempt"
grep -q 'override fun recordEvidence' "$ROOM_REPO" || fail "Room storage cannot record collected evidence"
grep -q 'override fun recordDeliveryAttempt' "$ROOM_REPO" || fail "Room storage cannot record a delivery attempt"
pass "evidence and delivery artifacts are recordable and persisted"

# 4. A fact the database cannot store is refused, never silently dropped.
grep -q 'persists no metadata keys' "$ROOM_REPO" ||
  fail "Room updateState must reject metadata it cannot persist instead of dropping it"
pass "unpersistable metadata fails closed instead of disappearing"

# 5. Panic is an explicit activation with no counter, delay, cooldown or invented window.
#    The prohibition is checked on code, not prose: the KDoc states the same
#    words to explain what the coordinator must not do. Amendment A-28 (Q-K-8) is the one
#    window the owner named, so a Duration is legal only as that window — built from the
#    named constant and measured against the incident's persisted start. Every other
#    counter, delay or threshold stays forbidden.
[ -s "$PANIC" ] || fail "panic incident coordinator is missing"
PANIC_CODE="$(grep -vE '^[[:space:]]*(\*|//|/\*)' "$PANIC")"
if grep -qiE 'cooldown|attemptThreshold|confirmationDelay|timeWindow|debounce' <<<"$PANIC_CODE"; then
  fail "panic introduced an invented counter, delay or cooldown"
fi
INVENTED_DURATIONS="$(grep -oE 'Duration\.[a-zA-Z]+\([^)]*\)' <<<"$PANIC_CODE" |
  grep -v '^Duration.ofMinutes(PANIC_REUSE_WINDOW_MINUTES)$' |
  grep -v '^Duration.between(event.createdAt, at)$' || true)"
[ -z "$INVENTED_DURATIONS" ] || fail "panic built a Duration outside A-28's named reuse window: $INVENTED_DURATIONS"
if grep -qE 'Thread\.sleep|delay\(' "$PANIC"; then
  fail "panic must confirm immediately, not after a wait"
fi
grep -q 'GuardKind.PANIC' "$PANIC" || fail "panic must be confirmed through the approved guard engine"
# The invariant is "the confirmed event reaches storage before any response work",
# so accept either the original local name or the Panic-tagged one introduced by
# amendment A-7; both persist the event as the first action.
grep -qE 'repository\.save\((event|panicked)\)' "$PANIC" || fail "the panic event must be persisted before any response work"
grep -q 'isTerminal()' "$PANIC" || fail "the incident boundary must stay the event lifecycle, which A-28's window only bounds in time"
if grep -q 'EventPipeline\|InMemoryEventPipeline' "$PANIC"; then
  fail "the panic coordinator must not run pipeline stages that have not been implemented"
fi
pass "panic confirms, persists first, and bounds the incident by its lifecycle plus A-28's window"

# 5b. Amendment A-7: the activation count is durable metadata on the Panic event,
# not a session tally, and it must never be smuggled through the generic metadata
# channel that schema v2 deliberately refuses.
STORE_DURABLE=app/src/main/kotlin/com/shieldra/domain/SecurityEventContracts.kt
ROOM_REPO=app/src/main/kotlin/com/shieldra/storage/room/RoomEventRepository.kt
[ -s "$STORE_DURABLE" ] || fail "the durable Panic activation store is missing"
grep -q 'interface PanicActivationStore' "$STORE_DURABLE" || fail "no durable Panic activation contract exists"
grep -q 'panicActivationCount' "$STORE_DURABLE" || fail "the event does not carry a durable activation count"
grep -q 'PANIC_ACTIVATION' "$STORE_DURABLE" || fail "Panic events are not distinguishable from other security events"
grep -q 'SecurityEventType.PANIC_ACTIVATION' "$PANIC" || fail "a Panic press must only bind to a Panic incident, not any non-terminal event"
grep -q 'recordPanicActivation' "$ROOM_REPO" || fail "Room does not persist Panic activations"
if grep -q 'deferredStage.*activationCount\|activationCount.*deferredStage' "$ROOM_REPO"; then
  fail "the activation count must not ride the generic metadata key"
fi
if grep -qE 'panicActivationCount.*COALESCE|COALESCE.*panicActivationCount' app/src/main/kotlin/com/shieldra/storage/room/StorageDaos.kt && \
   ! grep -q "state NOT IN" app/src/main/kotlin/com/shieldra/storage/room/StorageDaos.kt; then
  fail "the atomic activation increment must refuse a terminal event"
fi
grep -q 'MIGRATION_2_3' app/src/main/kotlin/com/shieldra/storage/room/ShieldraDatabaseMigrations.kt \
  || fail "the v2->v3 explicit migration is missing"
# A real call sets the flag; StorageSchema.requireNoDestructiveFallback() merely
# names the parameter in order to reject it, so match the call, not the word.
if grep -rqE '\.fallbackToDestructiveMigration\(|fallbackToDestructiveMigration[[:space:]]*=[[:space:]]*true' app/src/main/kotlin/; then
  fail "no destructive migration may exist (decision 4-3)"
fi
pass "Panic activation count is durable, Panic-scoped, atomically guarded, and migrated"

# 5c. Amendment A-6: notifications are local, permission-gated, and never claim
# delivery. A local post must never be recorded as a successful delivery, because
# that would advance an event to DELIVERED on the strength of a notification the
# user may never have seen.
NOTIFY=app/src/main/kotlin/com/shieldra/notification/NotificationState.kt
[ -s "$NOTIFY" ] || fail "the notification state model is missing"
grep -q 'enum class NotificationPermissionState' "$NOTIFY" || fail "permission state is not modelled"
grep -q 'sealed interface LocalPostResult' "$NOTIFY" || fail "local posting result is not modelled separately from permission"
# Comment lines are excluded: the KDoc deliberately names DELIVERED to explain
# why a local result must never be called that.
NOTIFY_CODE="$(grep -vE '^[[:space:]]*(\*|//|/\*)' "$NOTIFY")"
if grep -qE '\b(DELIVERED|SENT)\b' <<<"$NOTIFY_CODE"; then
  fail "a local notification result must never be named delivered or sent"
fi
if grep -rqE 'FirebaseMessaging|firebase-messaging|Firebase|Retrofit|OkHttp|smtp|SmtpClient' app/src/main/kotlin/com/shieldra/notification/; then
  fail "Batch E is local notifications only; no remote or external provider may be introduced"
fi
grep -q 'android.permission.POST_NOTIFICATIONS' app/src/main/AndroidManifest.xml \
  || fail "the A-6 notification permission is not declared"
# Amendment A-19 licenses exactly two more permissions, and they belong to the one service that
# carries them. Anything outside this named set (A-6, A-19, and the A-32 network pair) is a new amendment, not a manifest edit.
DECLARED="$(grep -oE 'android:name="android\.permission\.[A-Z_]+"' app/src/main/AndroidManifest.xml \
  | sed 's/.*android\.permission\.//;s/"//' | sort | tr '\n' ' ')"
# Amendment A-32 adds the two install-time network permissions alert delivery needs; A-33/A-34 add
# the protection guards' camera, location, boot, wake-lock, phone-state, battery and exact-alarm set.
# A-35 adds the microphone pair for the short audio clip.
# F-PLAY-1 (2026-11-03): USE_EXACT_ALARM is withheld — Google Play reserves it for alarm-clock and
# calendar apps — so SCHEDULE_EXACT_ALARM is the only exact-alarm permission declared, and the
# countdown falls back to an inexact alarm until the owner grants exact scheduling at runtime.
# A-46 (owner decision 2026-11-10) adds VIBRATE: the snatch proof window is felt, not only heard, and
# the demand notice's channel pattern needs the permission declared.
EXPECTED="ACCESS_COARSE_LOCATION ACCESS_FINE_LOCATION ACCESS_NETWORK_STATE CAMERA FOREGROUND_SERVICE FOREGROUND_SERVICE_CAMERA FOREGROUND_SERVICE_LOCATION FOREGROUND_SERVICE_MICROPHONE FOREGROUND_SERVICE_SPECIAL_USE INTERNET POST_NOTIFICATIONS READ_PHONE_STATE RECEIVE_BOOT_COMPLETED RECORD_AUDIO REQUEST_IGNORE_BATTERY_OPTIMIZATIONS SCHEDULE_EXACT_ALARM VIBRATE WAKE_LOCK "
if [ "$DECLARED" != "$EXPECTED" ]; then
  fail "the manifest declares permissions outside the A-6/A-19/A-32/A-33/A-34/A-35 named set; got [$DECLARED]"
fi
grep -q 'RequestPermission' "$NAVHOST" || fail "the permission is never requested from the UI"
if grep -q 'RequestPermission' "$PANIC"; then
  fail "the permission must never be requested from the Panic path"
fi
# "Never asked about" and "refused" are different answers, and the platform
# reports DENIED for both, so the app has to remember that it asked.
NOTIFIER=app/src/main/kotlin/com/shieldra/notification/LocalEventNotifier.kt
[ -s "$NOTIFIER" ] || fail "the local notifier is missing"
grep -q 'hasBeenRequested()' "$NOTIFIER" \
  || fail "the notifier cannot tell a permission it never asked about from a refusal"
grep -q 'recordPermissionRequest()' "$NAVHOST" \
  || fail "answering the system dialog is never recorded, so silence and refusal look alike"
pass "notifications are local, permission-gated, and never claim delivery"

# 5d. Lock Guard and the snatch lock (owner order 2026-11-07; A-46, owner decision 2026-11-10): the
# failed-unlock signal is the only lock-screen observation the app makes, and after a confirmed snatch
# it holds exactly one lock power: close the screen at once, before anything is photographed. Android
# delivers ACTION_PASSWORD_FAILED to an active admin that declares USES_POLICY_WATCH_LOGIN
# (AOSP DevicePolicyManagerService.reportFailedPasswordAttempt), and locks on demand only for an admin
# that was granted USES_POLICY_FORCE_LOCK. The declaration pins exactly those two policies, lockNow()
# has one caller, and every reset or password power stays forbidden.
#
# P2-3 (owner decision 2026-11-27) added the third and last policy: WIPE_DATA, the owner's remote erase.
# It is admitted here on four conditions, all checked below, so the gate keeps its meaning instead of
# being loosened to "anything goes":
#   1. the declaration asks for it explicitly (no other policy may appear),
#   2. exactly one file in app/src/main calls wipeData(),
#   3. that file is DeviceRemoteWipe.kt,
#   4. that file asks the owner's switch, the plan, the armed flag and the granted power, and it erases
#      only through the confirmation rule in RemoteWipeRequest (ten-minute window, /wipe confirm).
# A second caller, a missing gate, or a wipe that skips the window all fail.
ADMIN_XML=app/src/main/res/xml/device_admin.xml
[ -s "$ADMIN_XML" ] || fail "the Lock Guard lost its device-admin policy declaration"
grep -q '<watch-login' "$ADMIN_XML" \
  || fail "the device-admin declaration no longer asks for watch-login, so Android will not report a wrong unlock"
grep -q '<force-lock' "$ADMIN_XML" \
  || fail "the device-admin declaration lost force-lock, so a confirmed snatch cannot close the screen (A-46)"
grep -q '<wipe-data' "$ADMIN_XML" \
  || fail "the device-admin declaration lost wipe-data, so the owner's remote erase cannot run (P2-3)"
for forbidden in '<reset-password' '<password-quality' 'set-password' '<expire-password' '<limit-password'; do
  if grep -q "$forbidden" "$ADMIN_XML"; then
    fail "the device-admin policy grew '$forbidden'; the app observes wrong unlocks, closes one screen, and erases only on the owner's double confirmation"
  fi
done
# P2-3: every policy in the declaration must be one of the three the app can justify.
DECLARED_POLICIES="$(grep -o '<[a-z-]*[[:space:]]*/>' "$ADMIN_XML" | tr -d '<>/ ' | sort -u || true)"
for policy in $DECLARED_POLICIES; do
  case "$policy" in
    watch-login|force-lock|wipe-data) ;;
    *) fail "the device-admin declaration asks for '$policy', which no owner decision covers" ;;
  esac
done
MANIFEST=app/src/main/AndroidManifest.xml
grep -q 'com.shieldra.protection.LockGuardReceiver' "$MANIFEST" \
  || fail "the manifest no longer registers the receiver that hears a wrong unlock"
grep -q 'android.permission.BIND_DEVICE_ADMIN' "$MANIFEST" \
  || fail "the Lock Guard receiver is not protected by BIND_DEVICE_ADMIN"
grep -q 'android.app.device_admin' "$MANIFEST" \
  || fail "the Lock Guard receiver names no device-admin policy resource"
# A-46: the one lock power in the app has one caller, and it is the object that also reports why a
# lock failed. Every other module stays locked out by this exact-file comparison.
LOCK_CALLERS="$(grep -rl 'lockNow[[:space:]]*(' app/src/main --include='*.kt' || true)"
[ "$LOCK_CALLERS" = "app/src/main/kotlin/com/shieldra/protection/DeviceScreenLock.kt" ] \
  || fail "the only lockNow() caller must be DeviceScreenLock.kt; got [$LOCK_CALLERS]"
LOCK_CALL_COUNT="$(grep -c 'lockNow[[:space:]]*(' app/src/main/kotlin/com/shieldra/protection/DeviceScreenLock.kt || true)"
[ "$LOCK_CALL_COUNT" = "1" ] \
  || fail "DeviceScreenLock must hold exactly one lockNow() call; got [$LOCK_CALL_COUNT]"
grep -q 'hasGrantedPolicy(admin, DeviceAdminInfo.USES_POLICY_FORCE_LOCK)' \
  app/src/main/kotlin/com/shieldra/protection/DeviceScreenLock.kt \
  || fail "the app cannot tell an admin granted before force-lock from one that holds it (NEEDS_REGRANT, A-46)"
ADMIN_POWERS="$(grep -rn 'resetPassword[[:space:]]*(\|setMaximumFailedPasswordsForWipe' app/src/main --include='*.kt' || true)"
[ -z "$ADMIN_POWERS" ] || fail "code gained a destructive device-admin power: $ADMIN_POWERS"
# P2-3: the erase is destructive, so it is allowed only in its one gated file. The gate is checked as
# source, not trusted: the switch, the plan, the armed flag and the granted power must all be asked
# there, and the window must be the published one.
WIPE_CALLERS="$(grep -rl 'wipeData[[:space:]]*(' app/src/main --include='*.kt' || true)"
[ "$WIPE_CALLERS" = "app/src/main/kotlin/com/shieldra/protection/DeviceRemoteWipe.kt" ] \
  || fail "the only wipeData() caller must be DeviceRemoteWipe.kt; got [$WIPE_CALLERS]"
WIPE_SRC=app/src/main/kotlin/com/shieldra/protection/DeviceRemoteWipe.kt
for gate in 'remoteWipeEnabled' 'allowsRemoteWipe' '\.armed' 'DeviceRemoteWipePower.isGranted' \
            'RemoteWipeRequest.decide' 'RemoteWipeRequest.CONFIRM_ARGUMENT'; do
  grep -q "$gate" "$WIPE_SRC" \
    || fail "the erase path no longer asks '$gate', so a gate that closed inside the window still erases the phone"
done
grep -q 'RemoteWipeRequest.WINDOW_MS' app/src/main/kotlin/com/shieldra/protection/RemoteCommandPoller.kt \
  || fail "the poller no longer uses the published wipe window, so the sentence it sends can disagree with it"
if grep -q '"/lock"' app/src/main/kotlin/com/shieldra/protection/RemoteCommandPoller.kt; then
  fail "the retired /lock command came back into the remote poller"
fi
SETTINGS_STORE=app/src/main/kotlin/com/shieldra/protection/ProtectionSettings.kt
grep -q 'lock_enabled' "$SETTINGS_STORE" || fail "the Lock Guard has no stored on/off choice"
grep -q 'lock_threshold' "$SETTINGS_STORE" || fail "the Lock Guard has no stored attempt threshold"
grep -q 'failedAttempts' app/src/main/kotlin/com/shieldra/delivery/SecurityAlert.kt \
  || fail "the alert line cannot carry the failed-attempt count the owner asked to see"
# Owner report 2026-11-08: the signal arrived after every wrong attempt. The capture still runs on
# every later attempt, but one message speaks for one unlock session (LockAlertPolicy). Pinned so the
# stream cannot come back unnoticed.
LOCK_POLICY=app/src/main/kotlin/com/shieldra/protection/LockAlertPolicy.kt
[ -s "$LOCK_POLICY" ] || fail "the lock alert rationing rule is missing, so every attempt announces again"
grep -q 'fun announces(' "$LOCK_POLICY" \
  || fail "the lock alert rationing rule lost its decision"
# The owner decision of 2026-11-08 added a safe-zone gate in front of this call, but only for Motion:
# a wrong unlock is evidence and must never be silenced by a place. The announces call itself stays
# exactly the rationing rule, and the extra condition must name Motion alone.
grep -q 'LockAlertPolicy.announces(type, incidentIsNew, failedAttempts, settings.lockThreshold)' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  || fail "the capture path no longer rations the lock alert; a burst would send a stream of signals again"
grep -A4 'val motionInsideSafeZone = type == SecurityEventType.MOTION_CONFIRMED_EVENT &&' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  | grep -q 'ProtectionRuntime.insideKnownSafeZone(applicationContext)' \
  || fail "a Motion message can leave a known safe zone when the quiet reading is stale (owner correction 2026-12-04)"
grep -A4 'val motionInsideSafeZone = type == SecurityEventType.MOTION_CONFIRMED_EVENT &&' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  | grep -q 'ProtectionRuntime.quietInSafeZone(applicationContext)' \
  || fail "the Motion dispatch no longer consults the safe-zone quiet policy (owner decision 2026-11-08)"
grep -q 'if (!motionInsideSafeZone &&' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  || fail "the safe-zone gate no longer guards the dispatch"
if grep -n 'quietInSafeZone' app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  | grep -Eq 'LOCK_CONFIRMED|SIM_CONFIRMED'; then
  fail "a wrong-unlock or SIM alert was put behind the safe-zone gate; evidence must always send"
fi
# A-47 D7: the receiver counts first, and only the attempt that reaches the owner's own threshold may
# accelerate an open snatch. Earlier attempts do nothing extra; later ones keep the ordinary
# lock-evidence path, so a wrong PIN cannot turn the ladder into a stream.
grep -q 'verdict.count == settings.lockThreshold &&' \
  app/src/main/kotlin/com/shieldra/protection/LockGuardReceiver.kt \
  || fail "a wrong unlock no longer waits for the owner's own threshold before accelerating (A-47 D7)"
grep -q 'SnatchCoordinator.escalateNow(context, verdict.count, settings.lockThreshold)' \
  app/src/main/kotlin/com/shieldra/protection/LockGuardReceiver.kt \
  || fail "the threshold attempt no longer hands the acceleration to the coordinator (A-47 D7)"
grep -q 'if (!SnatchPolicy.acceleratesOnFailedUnlock(incident, failedAttempts, lockThreshold)) return false' \
  app/src/main/kotlin/com/shieldra/protection/SnatchCoordinator.kt \
  || fail "the coordinator accelerates on any attempt again instead of the measured threshold (A-47 D7)"
COUNT_FIRST=$(grep -n 'LockGuardState.counter(settings.lockThreshold).onFailure' \
  app/src/main/kotlin/com/shieldra/protection/LockGuardReceiver.kt | cut -d: -f1)
ESCALATE_AT=$(grep -n 'SnatchCoordinator.escalateNow' \
  app/src/main/kotlin/com/shieldra/protection/LockGuardReceiver.kt | cut -d: -f1)
[ -n "$COUNT_FIRST" ] && [ -n "$ESCALATE_AT" ] && [ "$COUNT_FIRST" -lt "$ESCALATE_AT" ] \
  || fail "the wrong-PIN receiver accelerates before it counts (A-47 D7)"
pass "Lock Guard: watch-login plus one snatch lock, one signal per unlock session, and no wipe/reset power"

# 5e. Motion guard (A-43, narrowed by design B on 2026-11-06 and re-scoped by A-46/A-47): the owner asked
# for the Motion guard to be always on like the SIM guard, so it is on by default, arming and boot start
# it, disarming stops it, and switching it off asks the owner (ProtectionChange). A-46 later restored the
# screen lock, but not *through this file*: the lock belongs to SnatchCoordinator, which runs before the
# owner's response is consulted. So what is pinned here is still the guard and its chosen response — the
# noisy half — and never a lock field, because "SILENT" must keep meaning silent sound.
MOTION_SETTINGS=app/src/main/kotlin/com/shieldra/protection/ProtectionSettings.kt
grep -Eq 'val motionEnabled: Boolean = true' "$MOTION_SETTINGS" \
  || fail "the Motion guard is no longer on by default beside the SIM guard (A-43)"
grep -q 'motionEnabled = prefs.getBoolean(KEY_MOTION_ENABLED, true)' "$MOTION_SETTINGS" \
  || fail "the Motion guard no longer loads as on by default; the retired opt-in key must not decide it (A-43)"
if grep -q 'KEY_MOTION_WITH_ARMING' "$MOTION_SETTINGS"; then
  fail "the retired motion_with_arming opt-in still decides the guard, so an old save keeps Motion off (A-43)"
fi
MOTION_PLAN=app/src/main/kotlin/com/shieldra/protection/MotionResponsePlan.kt
[ -s "$MOTION_PLAN" ] || fail "the pure Motion response plan is missing (A-43)"
for field in 'val sirenNow: Boolean' 'val waitForOwnerUnlock: Boolean' 'val sirenAfterGrace: Boolean'; do
  grep -q "$field" "$MOTION_PLAN" \
    || fail "the Motion response plan lost $field, so a response can no longer be stated without a device (A-43)"
done
RESPONDER=app/src/main/kotlin/com/shieldra/protection/TableModeResponder.kt
grep -q 'MotionResponsePlan.of(settings.motionResponse)' "$RESPONDER" \
  || fail "a confirmed Motion no longer runs the owner's chosen response (A-43)"
grep -q 'ProtectionService.captureForEvent' "$RESPONDER" \
  || fail "a confirmed Motion no longer takes its evidence through the live service (A-43)"
grep -q 'Siren.start' "$RESPONDER" \
  || fail "the loud-siren response no longer sounds (A-43)"
grep -q 'val motionDecision = startMotionIfEnabled(app)' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionRuntime.kt \
  || fail "arming no longer starts the Motion guard (A-43)"
grep -q 'if (!ProtectionSettingsStore(app).load().motionEnabled) return null' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionRuntime.kt \
  || fail "the Motion save path no longer respects a guard the owner switched off (A-43)"
grep -q 'return startMotion(app)' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionRuntime.kt \
  || fail "the Motion save path lost the one start decision arming also uses (A-43)"
grep -q 'MotionRuntime.stopMonitoring(app)' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionRuntime.kt \
  || fail "disarming no longer stops the Motion guard (A-43)"
grep -q 'settings.motionEnabled' app/src/main/kotlin/com/shieldra/protection/BootReceiver.kt \
  || fail "a reboot no longer resumes the Motion guard with the other guards (A-43)"
# Owner report 2026-11-08: the switches on the Protection screen were a draft, and Arm read only the
# stored copy. A Motion toggle flipped there and Arm pressed below it is one instruction, so the draft
# now travels with the arm press and is stored before the guards start.
PROTECTION_RUNTIME=app/src/main/kotlin/com/shieldra/protection/ProtectionRuntime.kt
grep -q 'fun arm(context: Context, choices: ProtectionSettings? = null)' "$PROTECTION_RUNTIME" \
  || fail "arming no longer accepts the choices the owner is looking at (owner report 2026-11-08)"
grep -q 'choices?.let { store.save(it) }' "$PROTECTION_RUNTIME" \
  || fail "arming reads only the stored guard choice, so a toggle flipped before Arm is ignored"
grep -Fq 'ProtectionRuntime.arm(context, visible)' "$NAVHOST" \
  || fail "the Protection screen no longer passes its switches to the arm call"
grep -Fq 'onArmToggle(draft)' app/src/main/kotlin/com/shieldra/app/presentation/screen/settings/ProtectionSetupScreen.kt \
  || fail "the Arm button stopped carrying the screen's draft"
grep -q 'old.motionEnabled && !new.motionEnabled' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionChange.kt \
  || fail "switching the Motion guard off no longer asks the owner (A-43)"
if grep -q 'else if (!motionClaim.claimsProtection)' "$NAVHOST" &&
  grep -q 'ProtectionRuntime.startMotionIfEnabled(context)' "$NAVHOST"; then
  :
else
  fail "saving the Motion guard on no longer starts the running monitor (A-43)"
fi
if grep -A2 'if (!updated.motionEnabled)' "$NAVHOST" | grep -q 'MotionRuntime.stopMonitoring(context)'; then
  :
else
  fail "saving the Motion guard off no longer stops the running monitor (A-43)"
fi
grep -q 'ProtectionRuntime.setMotionEnabled(context, true)' "$NAVHOST" \
  || fail "the dashboard's Motion start no longer records the guard choice (A-43)"
grep -q 'ProtectionRuntime.setMotionEnabled(context, false)' "$NAVHOST" \
  || fail "the dashboard's Motion stop no longer records the guard choice (A-43)"
grep -Fq 'fun `the motion guard is on by default like the SIM guard`' \
  app/src/test/kotlin/com/shieldra/protection/MotionGuardDefaultsTest.kt \
  || fail "the default-on Motion guard test was removed or renamed"
pass "A-43: Motion is on by default, the arm press carries the switches shown, arming and boot start it, and a confirmed lift runs the chosen response and takes evidence"

# 5f. A-44 (2026-11-04): found on the phone during A-43 verification. The protection screen's Save
# wrote its whole snapshot back to storage, including an `armed=false` captured before the owner
# pressed Arm on the same screen. The service then stood down at its next heartbeat while the screen
# still said "Armed" and the Motion service kept running. The armed flag now has one writer
# (setArmed): a Save can change every guard but cannot disarm.
ARMED_WRITERS=$(grep -c 'putBoolean(KEY_ARMED' "$MOTION_SETTINGS" || true)
[ "$ARMED_WRITERS" = "1" ] \
  || fail "the settings save still writes the armed flag, so Save can silently disarm protection (A-44)"
grep -q 'prefs.edit().putBoolean(KEY_ARMED, armed)' "$MOTION_SETTINGS" \
  || fail "setArmed is no longer the single writer of the armed flag (A-44)"
grep -q 'val armed = store.load().armed' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionRuntime.kt \
  || fail "applySettings no longer reads the live armed flag, so a stale save can change protection state (A-44)"
grep -Fq 'incoming.copy(armed = protectionArmed)' "$NAVHOST" \
  || fail "the protection screen's Save no longer carries the live armed state (A-44)"
grep -Fq 'LaunchedEffect(protectionArmed)' "$NAVHOST" \
  || fail "the settings snapshot no longer follows the live armed state (A-44)"
pass "A-44: the armed flag has one writer; a settings Save can no longer disarm a running protection"

# 5g. Design B retired (A-46, owner decision 2026-11-10). The owner restored the real screen lock, so
# the old promise "the app holds no lock power" is gone — but the layer design B deleted stays deleted.
# The A-45 ladder, zone policy, demand-text helper and sample recorder are not resurrected: the new
# response has its own names (SnatchPolicy/SnatchCoordinator/SnatchDemand/SnatchStore) and its own
# checkpoint in 5i. What is pinned here is the shape that survives: the evidence-only Motion path still
# alerts, sirens and captures, and a confirmed Motion outside a safe zone hands the event to the
# coordinator instead of photographing a thief who is running.
LADDER="app/src/main/kotlin/com/shieldra/protection/SnatchLadder.kt"
ZONE_POLICY="app/src/main/kotlin/com/shieldra/protection/ZonePolicy.kt"
DEMAND="app/src/main/kotlin/com/shieldra/protection/TheftDemand.kt"
RECORDER="app/src/androidTest/kotlin/com/shieldra/detection/MotionLiftRecorderInstrumentedTest.kt"
for dead in "$LADDER" "$ZONE_POLICY" "$DEMAND" \
  app/src/main/kotlin/com/shieldra/protection/TheftNoticeText.kt \
  "$RECORDER"; do
  [ -e "$dead" ] && fail "a design-B-deleted file is back: $dead"
done
if grep -Eq 'SnatchLadder|TheftDemand|ZoneResponse' \
  app/src/main/kotlin/com/shieldra/protection/MotionResponsePlan.kt "$RESPONDER"; then
  fail "the Motion response reaches for the retired A-45 ladder, demand notice or zone policy again"
fi
MOTION_SERVICE=app/src/main/kotlin/com/shieldra/detection/MotionMonitoringService.kt
# Owner correction 2026-12-04: the confirmation itself opens the challenge, and every confirmed Motion
# is treated as a possible snatch. The measured signature no longer decides whether the response is the
# challenge or the immediate capture-and-send, and nothing waits for its follow-up window.
grep -Fq 'fun onMotionConfirmed(context: Context, eventId: String)' "$RESPONDER" \
  || fail "the Motion entry point still demands the measured snatch signature before it can lock (2026-12-04)"
if grep -q 'snatchSignature' "$RESPONDER"; then
  fail "the Motion response is still conditional on the measured signature, so a confirmed lift that does not match it sends at once (2026-12-04)"
fi
# Owner decision 2026-12-03 makes the answer three-valued: a refused challenge stops instead of falling
# through to the immediate alert. The lock still comes before the response plan is read (2026-12-01).
grep -Fq 'when (SnatchCoordinator.begin(app, eventId)) {' "$RESPONDER" \
  || fail "a confirmed Motion no longer reaches the snatch lock at once (A-46, 2026-12-01)"
grep -Fq 'SnatchPolicy.BeginOutcome.REFUSED -> {' "$RESPONDER" \
  || fail "a refused snatch challenge can fall through to the immediate alert again (2026-12-03)"
# A-47 D3's rule that only a Motion can reach the challenge stays: SIM, battery, lock or a scheduled job
# that called begin would turn an evidence alert into a lock screen the owner never asked for.
BEGIN_CALLERS=$(grep -rl 'SnatchCoordinator.begin(' app/src/main/kotlin | sort | tr '\n' ' ')
[ "$BEGIN_CALLERS" = "app/src/main/kotlin/com/shieldra/protection/TableModeResponder.kt " ] \
  || fail "a non-Motion guard reaches SnatchCoordinator.begin; only a confirmed Motion may open the challenge (A-47 D3); got [$BEGIN_CALLERS]"
# The service hands the confirmed event to the responder in the same sample. The signature copy and the
# pending question that used to hold that response are gone; the calibration policy and its probe stay
# for measurement, but they no longer gate the owner's response.
grep -Fq 'TableModeResponder.onMotionConfirmed(applicationContext, confirmedEventId)' "$MOTION_SERVICE" \
  || fail "the Motion service no longer hands a confirmed Movement to the response (2026-12-04)"
if grep -Eq 'signatureWindow|pendingSignatureEventId|settleSignature' "$MOTION_SERVICE"; then
  fail "the Motion service still holds the response for the measured signature instead of acting on the confirmation (2026-12-04)"
fi
RESPOND_AT=$(grep -n 'TableModeResponder.onMotionConfirmed(applicationContext, confirmedEventId)' "$MOTION_SERVICE" | head -1 | cut -d: -f1)
REPORT_AT=$(grep -n 'report(confirmation)' "$MOTION_SERVICE" | head -1 | cut -d: -f1)
[ -n "$RESPOND_AT" ] && [ -n "$REPORT_AT" ] && [ "$RESPOND_AT" -lt "$REPORT_AT" ] \
  || fail "the local notification is reached before the response, so the lock waits on notification work (2026-12-04)"
# The strict safe-zone question holds sound and messages back even when the freshness rule would not.
grep -q 'insideKnownSafeZone(context)' "$RESPONDER" \
  || fail "the delayed path can still sound or send inside a known safe zone whose reading is stale (2026-12-04)"
grep -q 'ProtectionRuntime.insideKnownSafeZone(applicationContext) ||' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  || fail "a Motion message can still leave a known safe zone when the quiet reading is stale (2026-12-04)"
# Safe zones stay as the silencer the owner approved (A-47 D2): the sampler feeds the quiet rule,
# and leaving a zone reports nothing — the old A-36 one-shot leave alert is deleted on purpose.
[ -s app/src/main/kotlin/com/shieldra/protection/GeofenceTicker.kt ] \
  || fail "the safe-zone sampler that feeds the quiet rule is missing"
grep -q 'ZoneStateStore(app).write(inside = inside, atMs = nowMs)' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  || fail "the safe-zone reading stopped writing the state the quiet rule reads (A-47 D2)"
if grep -q 'GeofenceLogic.hasLeftSafeZone' app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt; then
  fail "leaving a safe zone still raises a signal; the zone is a silencer, not a trigger (A-47 D2)"
fi
if sed -n '/suspend fun sampleSafeZoneNow/,/^        }/p' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  | grep -q 'AlertRuntime.alert'; then
  fail "the safe-zone sampler reports a crossing instead of staying silent (A-47 D2)"
fi
pass "A-46: the retired A-45 layer stays deleted; the evidence-only Motion path still alerts, sirens and captures, and every confirmed outdoor Motion opens the snatch lock"

# 5h. Safe-zone quieting (owner decision 2026-11-08). The owner asked to restore the quieting that
# design B removed, but drew the line himself: inside a fresh safe zone the noisy layer — the siren,
# the countdown signal, the Motion alert — is nuisance, while a wrong unlock or a SIM change is
# evidence and must always leave the phone. The rule is fail-closed: guard on, a zone defined, a fresh
# reading that says inside. Anything else keeps full strength.
QUIET_POLICY=app/src/main/kotlin/com/shieldra/protection/SafeZoneQuietPolicy.kt
[ -s "$QUIET_POLICY" ] || fail "the safe-zone quiet policy is missing (owner decision 2026-11-08)"
grep -q 'fun isQuiet(' "$QUIET_POLICY" \
  || fail "the safe-zone quiet rule lost its single decision"
grep -q 'geofenceEnabled && hasZones && readingFresh && inside' "$QUIET_POLICY" \
  || fail "the safe-zone quiet rule is no longer the fail-closed conjunction the owner approved"
grep -Fq 'fresh inside with the guard on and a zone defined is quiet' \
  app/src/test/kotlin/com/shieldra/protection/SafeZoneQuietPolicyTest.kt \
  || fail "the safe-zone quiet test was removed or renamed"
grep -Fq 'only one of the sixteen combinations is quiet' \
  app/src/test/kotlin/com/shieldra/protection/SafeZoneQuietPolicyTest.kt \
  || fail "the fail-closed combination test of the safe-zone quiet rule was removed"
RUNTIME=app/src/main/kotlin/com/shieldra/protection/ProtectionRuntime.kt
grep -q 'fun quietInSafeZone(context: Context)' "$RUNTIME" \
  || fail "the runtime no longer exposes the safe-zone quiet decision"
grep -q 'hasZones = store.safeZones().isNotEmpty()' "$RUNTIME" \
  || fail "the quiet decision no longer requires a zone to be inside of"
RESPONDER=app/src/main/kotlin/com/shieldra/protection/TableModeResponder.kt
grep -q 'val quiet = ProtectionRuntime.quietInSafeZone(context)' "$RESPONDER" \
  || fail "the Motion response no longer asks whether the phone is quietly at home"
grep -q 'if (siren && !quiet && !knownSafe)' "$RESPONDER" \
  || fail "the siren is no longer held back inside a safe zone"
grep -q 'if (!quiet && !knownSafe) AlertRuntime.alert(context, AlertKind.MOTION, eventId)' "$RESPONDER" \
  || fail "the fallback Motion message is no longer held back inside a safe zone"
grep -q 'ProtectionService.captureForEvent' "$RESPONDER" \
  || fail "the Motion evidence capture was dropped with the quieting"
grep -A2 'if (ProtectionRuntime.quietInSafeZone(applicationContext)) return' \
  app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  | grep -q 'intrusionTimes.add(now)' \
  || fail "an escalation burst is still counted inside a safe zone, so it can siren on the first step outside"
COUNTDOWN=app/src/main/kotlin/com/shieldra/protection/CountdownReceiver.kt
COUNTDOWN_CHECKS=$(grep -c 'ProtectionRuntime.quietInSafeZone' "$COUNTDOWN" || true)
[ "${COUNTDOWN_CHECKS:-0}" -ge 3 ] \
  || fail "the countdown no longer checks the safe zone at the cycle, the warning and the boot resume"
grep -A2 'if (!ProtectionRuntime.quietInSafeZone(appContext)) {' "$COUNTDOWN" \
  | grep -q 'requestCapture(appContext, SecurityEventType.COUNTDOWN_SIGNAL)' \
  || fail "the countdown capture is no longer held back inside a safe zone"
grep -A3 'if (!com.shieldra.protection.ProtectionRuntime.quietInSafeZone(applicationContext)) {' \
  app/src/main/kotlin/com/shieldra/detection/MotionMonitoringService.kt \
  | grep -q 'postRecordedAlert' \
  || fail "the local Motion notice is no longer held back inside a safe zone"
if grep -A6 'val motionInsideSafeZone' app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  | grep -Eq 'LOCK_CONFIRMED|SIM_CONFIRMED'; then
  fail "the zone gate reached a wrong-unlock or SIM alert; only Motion may be quieted"
fi
pass "safe-zone quieting: siren, countdown and Motion messages stay home; wrong-PIN and SIM still send; leaving a zone sends nothing"

# 5i. Snatch lock (A-46, owner decision 2026-11-10; owner corrections of 2026-12-01). This is the
# checkpoint of the restored real lock: one confirmed Motion outside a fresh safe zone locks the screen
# at once and sends nothing, opens a proof window felt through sound, vibration and a public notice,
# resets everything on proof, and otherwise escalates on its own — slowing to the longest step at the
# owner's 10% battery floor, pausing inside a safe zone, and stopping after six hours. It has to survive
# process death and a reboot, so the state lives in device-protected storage and the tick is an exact
# alarm receiver.
#
# The two corrections of 2026-12-01 are the reason this block pins more than names. The owner reported
# (1) that the lock itself must happen at the first measured snatch, not after his response plan has
# waited, and (2) that nothing may leave the phone at that moment: a thief standing over it learns the
# phone reports, and the channel that should reach the owner later is spent. So the window is no longer
# a fixed ten minutes either — it is the cadence the owner picked for the escalating sends, five to
# thirty minutes in five-minute steps (owner decision 2026-12-03), which is what the settings screen
# says out loud.
SNATCH_POLICY=app/src/main/kotlin/com/shieldra/protection/SnatchPolicy.kt
[ -s "$SNATCH_POLICY" ] || fail "the snatch state machine is missing (A-46)"
for pin in 'const val MIN_INTERVAL_MINUTES = 5' \
  'const val MAX_INTERVAL_MINUTES = 30' \
  'val CHOICES_MINUTES = listOf(5, 10, 15, 20, 25, 30)' \
  'const val BATTERY_FLOOR_PERCENT = 10' \
  'const val INCIDENT_CAP_MS = 6 * 60 * 60_000L' \
  'const val UNLOCK_PROOF_GRACE_MS = 15_000L' \
  'enum class Phase { IDLE, AWAITING_PROOF, ESCALATING }'; do
  # Literal match: the '* ' in the time constants is a multiplication sign, not a regex quantifier.
  grep -qF "$pin" "$SNATCH_POLICY" \
    || fail "the snatch policy no longer states '$pin'"
done
# Owner rule 2026-12-01: the wait before anything leaves is the owner's own cadence, and the incident
# carries the window it began with so a reboot or a later change to the setting cannot rewrite it.
grep -qF 'fun proofWindowMs(configuredMinutes: Int, batteryPercent: Int?, charging: Boolean): Long' "$SNATCH_POLICY" \
  || fail "the proof window is not derived from the owner's cadence, so the settings sentence and the wait can disagree"
grep -qF 'proofWindowMs = proofWindowMs' "$SNATCH_POLICY" \
  || fail "an incident no longer records the window it began with, so a reboot restores a different wait"
grep -qF 'val windowEndMs = incident.startedAtMs + incident.proofWindowMs' "$SNATCH_POLICY" \
  || fail "the early checks run to a fixed ceiling instead of this incident's own window"
SNATCH_TEST=app/src/test/kotlin/com/shieldra/protection/SnatchPolicyTest.kt
grep -Fq 'no proof after the window escalates on its own' "$SNATCH_TEST" \
  || fail "the autonomous-escalation test was removed or renamed"
grep -Fq 'the proof window is the cadence the owner chose' "$SNATCH_TEST" \
  || fail "the owner-cadence proof window test was removed or renamed (owner decision 2026-12-01)"
grep -Fq 'a snatch at the owner'"'"'s five minute cadence waits five minutes before anything leaves' "$SNATCH_TEST" \
  || fail "the five-minute-window test was removed or renamed (owner decision 2026-12-01)"
grep -Fq 'the re-armed vibration is bounded by what is left of the window' "$SNATCH_TEST" \
  || fail "the bounded re-arm test was removed or renamed (owner decision 2026-12-01)"
grep -Fq 'the ladder slows to the longest step at the battery floor' "$SNATCH_TEST" \
  || fail "the 10% battery-floor test was removed or renamed"
grep -Fq 'the cadence is clamped to the offered range' "$SNATCH_TEST" \
  || fail "the cadence-clamp test was removed or renamed"
SNATCH_SIGNATURE_TEST=app/src/test/kotlin/com/shieldra/protection/SnatchSignaturePolicyTest.kt
[ -s "$SNATCH_SIGNATURE_TEST" ] || fail "the snatch signature tests are missing (A-47 D3)"
for name in 'the shipping signature is pinned to the stage three measurement' \
  'a grab from rest followed by running is a snatch' \
  'a grab after a measured calm holds the question until its follow-up window closes' \
  'the latest grab shaped burst sets the deadline' \
  'an untrusted stream is answered at once'; do
  grep -Fq "fun \`$name\`()" "$SNATCH_SIGNATURE_TEST" \
    || fail "the snatch signature test '$name' was removed or renamed (A-47 D3)"
done
# Owner field report 2026-12-02: at the 11 m/s² follow level the phone locked when it was merely carried
# in a pocket. The movement measure must stay a single unbroken stretch — any form that adds the time
# between consecutive strong readings counts a walk of ~120 ms step pulses as a walk-length snatch.
SIGNATURE_POLICY=app/src/main/kotlin/com/shieldra/protection/SnatchSignaturePolicy.kt
grep -q 'followMaxGapMs = 150L' "$SIGNATURE_POLICY" \
  || fail "the follow-up gap limit is no longer 150 ms, so a 330 ms fall between two steps bridges again (2026-12-02 pocket report)"
FOLLOW_BLOCK=$(sed -n '/private fun followMovementMs/,/^    }/p' "$SIGNATURE_POLICY")
[ -n "$FOLLOW_BLOCK" ] || fail "the follow-up movement measure is missing (A-47)"
if printf '%s' "$FOLLOW_BLOCK" | grep -q 'movedMs += '; then
  fail "the follow-up movement is summed again instead of measured as one unbroken stretch; that is what locked the phone in a pocket (2026-12-02)"
fi
printf '%s' "$FOLLOW_BLOCK" | grep -q 'longestMs' \
  || fail "the follow-up movement no longer reports the longest stretch, so the pocket shape cannot be rejected (2026-12-02)"
grep -Fq 'pocket walking at the relaxed follow level stays ordinary' "$SNATCH_SIGNATURE_TEST" \
  || fail "the pocket-carry test was removed or renamed (owner report 2026-12-02)"
grep -Fq 'dropped readings inside a run do not break its stretch' "$SNATCH_SIGNATURE_TEST" \
  || fail "the dropped-readings test was removed, so the pocket fix could be paid for with real snatches (2026-12-02)"
SNATCH_STORE=app/src/main/kotlin/com/shieldra/protection/SnatchStore.kt
grep -q 'createDeviceProtectedStorageContext' "$SNATCH_STORE" \
  || fail "the snatch state no longer survives a locked boot (device-protected storage)"
COORDINATOR=app/src/main/kotlin/com/shieldra/protection/SnatchCoordinator.kt
for pin in 'fun begin(context: Context, eventId: String): SnatchPolicy.BeginOutcome' \
  'fun onTick(context: Context)' \
  'fun confirmOwner(context: Context, reason: String)' \
  'fun confirmOwnerIfUnlocked(context: Context)' \
  'fun resumeLockedBoot(context: Context)' \
  'fun confirmOwnerAfterBoot(context: Context)' \
  'class SnatchReceiver : BroadcastReceiver()'; do
  grep -q "$pin" "$COORDINATOR" \
    || fail "the snatch coordinator lost '$pin'"
done
grep -q 'SnatchPolicy.unlockedSince(incident, nowMs, keyguardLocked(app))' "$COORDINATOR" \
  || fail "the coordinator no longer treats the owner's own unlock as proof"
grep -q 'DeviceScreenLock.now(app)' "$COORDINATOR" \
  || fail "a confirmed snatch no longer asks the one lock object to close the screen"
grep -q 'SnatchPolicy.intervalMs(' "$COORDINATOR" \
  || fail "the ladder ignores the owner's cadence and the battery floor"
grep -q 'BatteryLevel.percent(app)' "$COORDINATOR" \
  || fail "the ladder no longer reads the battery level it slows down for"
grep -q 'ProtectionService.requestCaptureForEvent(' "$COORDINATOR" \
  || fail "an escalation no longer requests full evidence for the incident"
# Owner corrections of 2026-12-01, in the order the owner asked for them.
#
# (1) The lock happens at the grab. A confirmed snatch outside a safe zone must reach the coordinator
# before the owner's response plan is even read, so the grace window cannot stand between the theft
# and a closed screen. Owner decision 2026-12-03 keeps that order for all three answers.
grep -q 'when (SnatchCoordinator.begin(app, eventId)) {' "$RESPONDER" \
  || fail "a confirmed snatch waits for the owner's response plan again instead of closing the screen at once (2026-12-01)"
SNATCH_LOCK_AT=$(grep -n 'SnatchCoordinator.begin(app, eventId)' "$RESPONDER" | head -1 | cut -d: -f1)
PLAN_AT=$(grep -n 'val plan = MotionResponsePlan.of(settings.motionResponse)' "$RESPONDER" | head -1 | cut -d: -f1)
[ -n "$SNATCH_LOCK_AT" ] && [ -n "$PLAN_AT" ] && [ "$SNATCH_LOCK_AT" -lt "$PLAN_AT" ] \
  || fail "the snatch lock is opened after the response plan is read, so a snatch waits out the grace window (2026-12-01)"
# (2) Nothing leaves the phone at that moment. The challenge owns the screen, the demand and the alarm;
# the first message is the escalation, which the elapsed window alone can trigger.
SNATCH_BEGIN_BLOCK=$(sed -n '/fun begin(context: Context, eventId: String): SnatchPolicy.BeginOutcome/,/^    }/p' "$COORDINATOR")
if printf '%s' "$SNATCH_BEGIN_BLOCK" | grep -q 'AlertRuntime.alert('; then
  fail "the snatch still sends an alert the second the screen closes, which tells a thief holding the phone that it reports on him (2026-12-01)"
fi
grep -q 'SnatchPolicy.proofWindowMs(' "$COORDINATOR" \
  || fail "the coordinator computes its own wait instead of asking the owner's cadence (2026-12-01)"
grep -q 'proofWindowMs = proofWindowMs' "$COORDINATOR" \
  || fail "the coordinator does not hand its incident the window it must wait (2026-12-01)"
grep -q 'val proofDueAt = current.startedAtMs + current.proofWindowMs' "$COORDINATOR" \
  || fail "the tick compares against a fixed ceiling instead of the incident's own window (2026-12-01)"
# (3) While the window is open the phone keeps demanding, and only demanding: the alarm and the
# vibration are re-armed at every check, and no check may capture or send.
# The re-arm is bounded by what is left of the window, never by the whole window: posting five
# minutes from a check at minute three would buzz two minutes into the phase that is the real
# theft response. Every re-arm outside `begin` must therefore go through `remainingProofMs`.
SNATCH_TICK_BLOCK=$(sed -n '/fun onTick(context: Context)/,/^    }/p' "$COORDINATOR")
SNATCH_CHECK_BLOCK=$(sed -n '/fun onCheck(context: Context)/,/^    }/p' "$COORDINATOR")
printf '%s' "$SNATCH_TICK_BLOCK" | grep -q 'SnatchAlerts.proofWindow(app' \
  || fail "the proof window is no longer re-armed at the tick, so an owner a few steps away hears one beep (2026-12-01)"
printf '%s' "$SNATCH_TICK_BLOCK" | grep -q 'SnatchPolicy.remainingProofMs(current, nowMs)' \
  || fail "the tick re-arms the vibration for the whole window instead of what is left of it, so the buzz outlives the window it asks for (2026-12-01)"
printf '%s' "$SNATCH_CHECK_BLOCK" | grep -q 'SnatchAlerts.proofWindow(app' \
  || fail "the early checks no longer re-arm the proof window (2026-12-01)"
printf '%s' "$SNATCH_CHECK_BLOCK" | grep -q 'SnatchPolicy.remainingProofMs(current, nowMs)' \
  || fail "an early check re-arms the vibration for the whole window instead of what is left of it (2026-12-01)"
UNBOUNDED_REARM=$(grep -n 'SnatchAlerts.proofWindow(app, current\.proofWindowMs)' "$COORDINATOR" || true)
[ -z "$UNBOUNDED_REARM" ] \
  || fail "a re-arm still posts the whole window instead of what is left of it: $UNBOUNDED_REARM (2026-12-01)"
grep -qF 'fun remainingProofMs(incident: Incident, nowMs: Long): Long' "$SNATCH_POLICY" \
  || fail "the policy cannot say what is left of a window, so every re-arm has to guess (2026-12-01)"
printf '%s' "$SNATCH_CHECK_BLOCK" | grep -q 'soundAlarm(app' \
  || fail "the early checks no longer re-raise the alarm (2026-12-01)"
if printf '%s' "$SNATCH_CHECK_BLOCK" | grep -Eq 'requestCaptureForEvent\(|AlertRuntime.alert\('; then
  fail "an early check captures or sends, which must stay the escalation's decision alone (2026-12-01)"
fi
SNATCH_STORE_WINDOW='putLong(KEY_PROOF_WINDOW, incident.proofWindowMs)'
grep -qF "$SNATCH_STORE_WINDOW" "$SNATCH_STORE" \
  || fail "the incident's own window is not persisted, so a reboot silently restores a different wait (2026-12-01)"
grep -q 'CountdownScheduler.cancel(app)' "$COORDINATOR" \
  || fail "a snatch no longer stops the periodic countdown it replaces"
grep -q 'CountdownScheduler.start(app)' "$COORDINATOR" \
  || fail "proof or expiry no longer gives the periodic countdown its interval back"
grep -A2 'android:name="com.shieldra.protection.SnatchReceiver"' "$MANIFEST" \
  | grep -q 'android:directBootAware="true"' \
  || fail "the snatch tick is not directBootAware, so it dies at the first lock after a reboot"
grep -q 'SnatchCoordinator.resumeLockedBoot' app/src/main/kotlin/com/shieldra/protection/BootReceiver.kt \
  || fail "a reboot before the first unlock no longer re-arms the snatch"
grep -q 'SnatchCoordinator.confirmOwnerAfterBoot' app/src/main/kotlin/com/shieldra/protection/BootReceiver.kt \
  || fail "restarting and unlocking the phone is no longer accepted as proof (BOOT_COMPLETED)"
grep -q 'SnatchCoordinator.confirmOwnerIfUnlocked' app/src/main/kotlin/com/shieldra/app/MainActivity.kt \
  || fail "returning to the app on an unlocked phone is no longer checked for proof"
grep -q 'SnatchCoordinator.cancel(app)' app/src/main/kotlin/com/shieldra/protection/ProtectionRuntime.kt \
  || fail "disarming or switching the snatch lock off no longer closes an open incident"
grep -q 'old.snatchLockEnabled && !new.snatchLockEnabled' app/src/main/kotlin/com/shieldra/protection/ProtectionChange.kt \
  || fail "switching the snatch lock off no longer asks the owner first"
grep -q 'val snatchLockEnabled: Boolean = true' app/src/main/kotlin/com/shieldra/protection/ProtectionSettings.kt \
  || fail "the snatch lock is no longer on by default beside the Motion guard"
grep -q 'KEY_SNATCH_INTERVAL' app/src/main/kotlin/com/shieldra/protection/ProtectionSettings.kt \
  || fail "the owner's snatch cadence has no stored key"
grep -q 'fun percent(context: Context)' app/src/main/kotlin/com/shieldra/protection/BatteryLevel.kt \
  || fail "the ladder cannot read a battery percentage for the 10% agreement"
grep -q 'fun requestCaptureForEvent' app/src/main/kotlin/com/shieldra/protection/ProtectionService.kt \
  || fail "the service cannot attach an escalation to its own incident"
grep -q 'CHANNEL_ID = "shieldra_snatch_v2"' app/src/main/kotlin/com/shieldra/protection/SnatchDemand.kt \
  || fail "the demand uses an old channel whose sound and visibility Android already froze"
grep -q 'setSound(null, null)' app/src/main/kotlin/com/shieldra/protection/SnatchDemand.kt \
  || fail "the demand channel can still sound on its own, so turning the siren off does not silence it (2026-12-03)"
grep -q 'snatchSoundEnabled' app/src/main/kotlin/com/shieldra/protection/SnatchCoordinator.kt \
  || fail "the coordinator ignores the owner's siren switch (2026-12-03)"
grep -q 'R.raw.snatch_siren' app/src/main/kotlin/com/shieldra/protection/Siren.kt \
  || fail "the siren borrows the device's alarm ringtone again instead of the generated tone (2026-12-03)"
grep -q 'VISIBILITY_PUBLIC' app/src/main/kotlin/com/shieldra/protection/SnatchDemand.kt \
  || fail "the demand is no longer readable on the lock screen"
grep -q 'VibratorManager' app/src/main/kotlin/com/shieldra/protection/SnatchAlerts.kt \
  || fail "the proof window can no longer be felt on a current phone"
grep -q 'onConfirmOwner' app/src/main/kotlin/com/shieldra/app/presentation/screen/settings/ProtectionSetupScreen.kt \
  || fail "the Protection screen has no in-app proof button"
grep -q 'SnatchCoordinator.confirmOwner(' app/src/main/kotlin/com/shieldra/app/navigation/ShieldraNavHost.kt \
  || fail "the in-app proof button reaches no coordinator"
grep -q 'DeviceScreenLock.isGranted(context)' app/src/main/kotlin/com/shieldra/app/navigation/ShieldraNavHost.kt \
  || fail "the screen cannot state an admin granted before force-lock (NEEDS_REGRANT)"
# The demand must exist in all three languages of the notice, and French must carry nothing else:
# values-fr returned for one purpose only (A-46), not as a third app locale.
for demand_locale in values values-ar values-fr; do
  grep -q 'snatch_demand_body' "app/src/main/res/$demand_locale/strings.xml" \
    || fail "the lock-screen demand is missing its $demand_locale body"
done
FR_KEYS="$(grep -o 'name="[A-Za-z0-9_]*"' app/src/main/res/values-fr/strings.xml \
  | sed 's/name="//;s/"//' | sort | tr '\n' ' ')"
[ "$FR_KEYS" = "snatch_demand_body snatch_demand_call snatch_demand_channel snatch_demand_channel_desc snatch_demand_contact snatch_demand_escalating snatch_demand_owner_message snatch_demand_title snatch_demand_waiting " ] \
  || fail "values-fr must hold exactly the nine demand keys and nothing else; got [$FR_KEYS]"
pass "A-46: a confirmed snatch locks at once and sends nothing, proves for the owner's 5-30 minutes while the phone keeps demanding, escalates at that cadence, slows at 10% battery, pauses in a safe zone, and survives reboot"

# 6. The dashboard action reaches the real coordinator off the main thread.
grep -q 'PanicIncidentCoordinator(repository' "$NAVHOST" || fail "NavHost does not build the panic coordinator"
grep -q 'coordinator.activate()' "$NAVHOST" || fail "NavHost does not activate the panic coordinator"
if grep -Eq 'onPanic = \{ defer\(\) \}' "$NAVHOST"; then
  fail "NavHost panic action is still a no-op deferral"
fi
pass "the panic button is wired to real persistence off the main thread"

# 7. History labels state what really happened: a state that never delivered is
#    never labelled as sending or delivered.
grep -q 'eventStateLabelRes' "$NAVHOST" || fail "NavHost does not use the honest state label projection"
grep -Eq 'EventState.INITIATED -> .*status_recorded' "$READER" ||
  fail "an INITIATED event must be labelled as recorded, not as sending"
grep -Eq 'EventState.COLLECTING -> .*status_collecting' "$READER" ||
  fail "a COLLECTING event must be labelled as collecting evidence"
pass "event state labels claim only what the state really did"

# 8. The owner's named tests exist.
[ -s app/src/test/kotlin/com/shieldra/domain/PanicIncidentCoordinatorTest.kt ] ||
  fail "panic coordinator tests are missing"
for name in first_panic_creates_exactly_one_real_event_id \
  repeated_panic_within_the_reuse_window_reuses_the_same_event_id \
  a_press_after_the_window_starts_a_new_incident_even_while_the_old_one_is_still_active \
  repeated_panic_does_not_start_duplicate_delivery_or_evidence_work \
  activation_count_and_last_activation_stay_consistent_with_the_presses \
  a_new_panic_after_the_previous_event_is_terminal_creates_a_new_event_id \
  concurrent_panic_presses_cannot_create_two_active_events; do
  grep -q "fun $name" app/src/test/kotlin/com/shieldra/domain/PanicIncidentCoordinatorTest.kt ||
    fail "named panic test is missing: $name"
done
[ -s app/src/androidTest/kotlin/com/shieldra/storage/room/RoomPanicPersistenceInstrumentedTest.kt ] ||
  fail "on-device panic persistence test is missing"
pass "the owner's named panic tests and the on-device persistence test are present"

# 9. Batch F — the Settings screen may not promise a channel that does not exist,
#    and the storage row may not print figures the app cannot read (findings 4/5).
RES=app/src/main/res
for key in settings_delivery_channels demo_delivery_channels settings_storage_summary phase3_demo_disclosure settings_section_delivery; do
  if grep -RIn "name=\"$key\"" "$RES" >/dev/null 2>&1; then
    fail "the fabricated Settings claim $key is back"
  fi
done
if grep -RIn '"12 events\|12 حدث' "$RES" >/dev/null 2>&1; then
  fail "a demo storage figure is being shipped as a real count"
fi
grep -q 'honestSettingsRows(' "$NAVHOST" \
  || fail "the Settings screen is built from demo rows again"
grep -q 'SettingsContent.targetOf(id)' "$NAVHOST" \
  || fail "the notification setting has no honest Settings entry point"
if grep -q '"delivery"' app/src/main/kotlin/com/shieldra/app/presentation/settings/SettingsContent.kt; then
  fail "a Settings row still claims a delivery channel"
fi
grep -q 'val storageRowShowsFigures: Boolean = false' app/src/main/kotlin/com/shieldra/app/presentation/settings/SettingsContent.kt \
  || fail "the storage row must not present figures the app cannot read"
pass "Settings rows claim only channels and counts the app really has"

# 10. Batch F — background execution is a contract, not a claim. Amendment A-19 replaced the flat
#     service/FGS bans with a named allowance: exactly one <service>, the approved Motion monitoring
#     class, the `specialUse` type A-17 chose after reviewing the candidates, and its subtype
#     property. Nothing else may appear, and WorkManager stays banned (directives F3/§17).
# A-34 adds the protection service beside the Motion one: exactly two <service> elements, each named.
SERVICES="$(grep -c '<service' app/src/main/AndroidManifest.xml || true)"
if [ "$SERVICES" -ne 2 ]; then
  fail "A-19/A-34 allow exactly two <service> elements (Motion monitoring and Protection); found $SERVICES"
fi
grep -q 'android:name="com.shieldra.detection.MotionMonitoringService"' app/src/main/AndroidManifest.xml \
  || fail "the Motion monitoring service (A-19) is missing"
grep -q 'android:name="com.shieldra.protection.ProtectionService"' app/src/main/AndroidManifest.xml \
  || fail "the protection service (A-34) is missing"
grep -q 'android:foregroundServiceType="specialUse"' app/src/main/AndroidManifest.xml \
  || fail "A-17 approved specialUse as the Motion service type; the manifest no longer declares it"
grep -q 'android:foregroundServiceType="camera|location|microphone"' app/src/main/AndroidManifest.xml \
  || fail "A-34/A-35 approved camera|location|microphone as the protection service type; the manifest no longer declares it"
grep -q 'android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE' app/src/main/AndroidManifest.xml \
  || fail "the specialUse subtype property A-17 requires for the Play review statement is missing"
# POST_NOTIFICATIONS excluded by the word boundary; the four FOREGROUND_SERVICE* lines are the set.
FGS_PERMS="$(grep -c 'android.permission.FOREGROUND_SERVICE' app/src/main/AndroidManifest.xml || true)"
if [ "$FGS_PERMS" -ne 5 ]; then
  fail "A-19/A-34/A-35 license exactly five foreground-service permissions (base, specialUse, camera, location, microphone); found $FGS_PERMS"
fi
if grep -RIn 'androidx\.work\|WorkManager\.getInstance\|EnqueueWorker\|\.enqueue(' app/src/main/kotlin; then
  fail "WorkManager is being used in app sources; §17 forbids it as a real-time detector"
fi
if grep -RIn 'androidx.work' gradle/libs.versions.toml app/build.gradle.kts; then
  fail "the WorkManager dependency was added; no batch up to F has a use for it"
fi
pass "one named service with the approved type, the A-19 permission set, and no WorkManager detector"

# 11. Batch F — the execution layer must stay separated from detection, events,
#     persistence and notification (directive F2). It owns none of them.
BG=app/src/main/kotlin/com/shieldra/runtime/BackgroundExecution.kt
[ -s "$BG" ] || fail "the background execution contract is missing"
for forbidden in 'com.shieldra.domain' 'com.shieldra.storage' 'com.shieldra.notification' 'SecurityEvent' 'EventRepository'; do
  if grep -q "$forbidden" "$BG"; then
    fail "the background layer reaches into $forbidden; execution is not detection, persistence, or delivery"
  fi
done
grep -q 'StartResult.AlreadyRunning' "$BG" || fail "start is not idempotent"
grep -q 'StopResult.AlreadyStopped' "$BG" || fail "stop is not idempotent"
grep -q 'StartResult.PrerequisitesMissing' "$BG" || fail "a missing prerequisite is not reported honestly"
grep -q 'val claimsProtection: Boolean get() = this == ActiveGuardMonitoring' "$BG" \
  || fail "a protection claim is available without an active detector"
pass "background execution is idempotent, refuses honestly, and cannot claim protection"

# 12. The owner's named Batch F tests exist.
for name in start_with_every_prerequisite_present_brings_the_layer_up_once \
  starting_twice_reports_already_running_and_never_brings_the_layer_up_twice \
  stopping_twice_reports_already_stopped_and_never_tears_the_layer_down_twice \
  start_with_a_missing_prerequisite_is_refused_and_nothing_is_brought_up \
  a_failing_start_leaves_the_layer_stopped_and_carries_the_real_reason \
  a_recreated_controller_reports_stopped_not_monitoring \
  a_running_execution_layer_without_a_detector_is_not_active_monitoring; do
  grep -q "fun $name" app/src/test/kotlin/com/shieldra/runtime/BackgroundExecutionControllerTest.kt ||
    fail "named background execution test is missing: $name"
done
for name in the_settings_rows_have_a_notification_entry_and_no_delivery_entry \
  the_storage_row_reflects_whether_storage_was_actually_installed \
  the_dashboard_disclosure_stops_calling_real_storage_a_presentation_demo; do
  grep -q "fun $name" app/src/test/kotlin/com/shieldra/app/presentation/settings/SettingsContentTest.kt ||
    fail "named Settings honesty test is missing: $name"
done
pass "the owner's named Batch F tests are present"

# 13. Batch F — the first-run screen and the shield may not claim a watch that no
#     detector performs (directives F2/F8: execution is not monitoring, and a check
#     timestamp is evidence of a check).
for claim in 'quietly guarded' 'presentation demo for a future protection'; do
  if grep -RIn "$claim" app/src/main/res >/dev/null 2>&1; then
    fail "a shipped screen claims protection the app does not provide: $claim"
  fi
done
for locale in values values-ar; do
  grep -q 'name="last_check_none"' "app/src/main/res/$locale/strings.xml" \
    || fail "$locale has no honest wording for a check that never happened"
done
grep -q 'fun lastCheckSeconds(state: LockGuardState): Long? = null' \
  app/src/main/kotlin/com/shieldra/app/presentation/guard/LockGuardDecision.kt \
  || fail "the guard decision must report that no check has ever run"
# A-38: a real guard-pass stamp may supply the value; with none, the honest fallback (no check has
# ever run) is still LockGuardDecision's, so the dashboard can never invent a time.
grep -q 'lastCheckSeconds = measuredLastCheckSeconds ?: LockGuardDecision.lastCheckSeconds(state)' \
  app/src/main/kotlin/com/shieldra/app/presentation/guard/LockGuardDashboardFactory.kt \
  || fail "the dashboard is inventing a last-check time again"
pass "no screen claims a check or a guard that does not exist"

# 14. Batch G — Motion judgement is pure until the device proves delivery (A-8). The
#     magnitude thresholds are the owner's (Q-G1), so no shipping default may exist here,
#     and no boot receiver may appear while reboot auto-start is rejected (A-10).
MOTION=app/src/main/kotlin/com/shieldra/detection/MotionDetection.kt
[ -s "$MOTION" ] || fail "the Motion measurement layer is missing"
if grep -q '^import android\.' "$MOTION"; then
  fail "Motion judgement reached into Android; the sensor adapter is a separate file by A-12"
fi
# The judgement file must stay registrable-free: the Android surface is MotionSensorAdapter.kt.
if grep -qE 'SensorManager|registerListener|getDefaultSensor' "$MOTION"; then
  fail "Motion judgement registers sensors itself; the adapter owns registration (A-12)"
fi
for default in 'strongDeltaMs2: Double = ' 'noiseFloorDeltaMs2: Double = ' 'minEpisodeMs: Long = ' 'maxSampleGapMs: Long = '; do
  if grep -q "$default" "$MOTION"; then
    fail "a Motion magnitude threshold has a shipping default value ($default); Q-G1 belongs to the owner"
  fi
done
grep -q 'MotionReading.Unreliable' "$MOTION" \
  || fail "Motion can no longer report unreliable samples instead of a quiet device"
# A-33 relaxed A-10: boot resume is allowed, but only through the protection BootReceiver, which
# starts nothing unless the owner's armed flag is set. The Motion detection sources stay boot-free.
if grep -RIn 'BOOT_COMPLETED' "$MOTION" app/src/main/kotlin/com/shieldra/detection; then
  fail "the Motion detection layer must not reference boot; resume belongs to the protection BootReceiver (A-33)"
fi
for name in a_strong_movement_that_last_longer_than_the_approved_three_seconds_confirms_a_security_event \
  a_burst_shorter_than_the_minimum_episode_is_isolated_noise_and_never_an_occurrence \
  two_strong_bursts_inside_the_repetition_window_confirm_and_a_single_one_does_not \
  two_bursts_eleven_seconds_apart_are_outside_the_approved_window_and_stay_signal_only \
  a_silence_longer_than_the_sampling_limit_is_unreliable_rather_than_a_quiet_device \
  a_non_finite_sample_is_unreliable_and_can_never_confirm \
  no_samples_are_insufficient_and_are_never_reported_as_a_still_device \
  the_same_movement_on_a_phone_turned_on_its_side_measures_the_same \
  values_between_the_noise_floor_and_the_strong_level_start_no_episode \
  a_movement_that_never_settles_reports_the_full_measured_duration_not_zero \
  the_peak_recorded_for_an_episode_is_the_largest_deviation_it_saw; do
  grep -qE "fun $name\(" app/src/test/kotlin/com/shieldra/detection/MotionWindowEvaluatorTest.kt \
    || fail "the Motion test $name was removed or renamed"
done
pass "Motion judgement is pure, injected-calibrated, fail-closed, and covered by the owner's named tests"

# 15. Batch G slice G3 — the adapter and the sampling/quality layer, and only those. Amendment A-12
#     limits this slice to signal data: no Security Event, severity, Panic, notification, storage
#     write, evidence, camera, location, messaging or cloud path may appear in the shipping code,
#     the one-shot tripwire may not be armed from the continuous layer, nothing that was *measured*
#     on RMX3910 may become a constant, and nothing may instantiate the adapter until a monitoring
#     surface exists (A-8). Comment lines are excluded: they are where the measurements are cited.
SIGNAL=app/src/main/kotlin/com/shieldra/detection/MotionSignal.kt
ADAPTER=app/src/main/kotlin/com/shieldra/detection/MotionSensorAdapter.kt
[ -s "$SIGNAL" ] || fail "the Motion sampling/quality layer (G3) is missing"
[ -s "$ADAPTER" ] || fail "the Motion sensor adapter (G3) is missing"
grep -q 'fun normalize(' "$SIGNAL" || fail "the signal layer no longer describes a stream"
grep -q 'MotionSignalQuality.EMPTY' "$SIGNAL" \
  || fail "the signal layer can no longer separate 'nothing measured' from 'device at rest'"
grep -q 'fun startReporting(' "$ADAPTER" || fail "the adapter no longer owns registration"
grep -q 'fun stopReporting(' "$ADAPTER" \
  || fail "the adapter cannot stop, so a stream would outlive whoever started it"

G3_CODE="$(grep -hvE '^[[:space:]]*(/\*|\*|//)' "$SIGNAL" "$ADAPTER")"
if printf '%s\n' "$G3_CODE" | grep -qE 'SecurityEvent|EventId|Panic|Notification|Room|Evidence|Camera|Location|Sms|Mail|firebase|WorkManager|RequestQueue|cool[A-Za-z]*down|confirm'; then
  fail "the G3 signal layer reaches a decision, a channel, or storage; A-12 limits it to signal data"
fi
printf '%s\n' "$G3_CODE" | grep -q 'isFinite' \
  || fail "the signal layer no longer rejects samples that are not finite accelerations"
if ! printf '%s\n' "$G3_CODE" | grep -q 'median'; then
  fail "the sampling interval is no longer measured from delivered timestamps"
fi

# A-12 rule 1: SIGNIFICANT_MOTION may only be looked up, never armed, from this layer.
if grep -RInE 'requestTriggerSensor|cancelTriggerSensor|TriggerEventListener' "$SIGNAL" "$ADAPTER"; then
  fail "G3 armed the one-shot tripwire; it belongs to its own layer, not to continuous sampling (A-12)"
fi
SIG_LINES="$(grep -n 'SIGNIFICANT_MOTION' "$ADAPTER" | grep -vE 'getDefaultSensor|^[0-9]+:[[:space:]]*(/\*|\*|//)' || true)"
[ -z "$SIG_LINES" ] || fail "the tripwire is used beyond an availability lookup in G3: $SIG_LINES"

# A-12 rule 3: numbers measured on one phone are not shipping constants.
for measured in '106' '0\.52' '0\.285' '0\.395' '0\.386' '0\.505' '20_000'; do
  if printf '%s\n' "$G3_CODE" | grep -qE "$measured"; then
    fail "a value measured on RMX3910 in slice G2 became a constant in shipping code ($measured)"
  fi
done
if grep -q 'requestedReportPeriodUs: Int = ' "$ADAPTER"; then
  fail "the adapter ships a default reporting period; the rate is the owner's calibration decision"
fi

# A-19, with A-18 correction (أ): the approved service is the adapter's only owner in the shipping
# app — a second owner would mean two `isReporting` flags and two unregistrations. The boot ban (A-10)
# and the G3 signal-data rules above are untouched by that transition.
SERVICE=app/src/main/kotlin/com/shieldra/detection/MotionMonitoringService.kt
[ -s "$SERVICE" ] || fail "the Motion monitoring service A-19 was written for is missing"
grep -q 'MotionSensorAdapter(' "$SERVICE" \
  || fail "the monitoring service no longer owns the adapter, so nothing registers the accelerometer"
USES="$(grep -RIn 'MotionSensorAdapter(' app/src/main/kotlin --include='*.kt' | grep -v "$ADAPTER" | grep -v "$SERVICE" || true)"
[ -z "$USES" ] || fail "a second Motion adapter owner appeared in the shipping app; A-19 allows the service alone: $USES"
# A-33 relaxed A-10: the manifest may declare boot, but it must be wired to the protection
# BootReceiver and nothing else. A-43 then let that one receiver resume the Motion guard with the
# other guards, so "boot" never means a path of the Motion service's own.
grep -q 'com.shieldra.protection.BootReceiver' app/src/main/AndroidManifest.xml \
  || fail "boot is declared without the A-33 protection BootReceiver to handle it"
grep -q 'MotionRuntime.startMonitoring(appContext, storageInstalled)' \
  app/src/main/kotlin/com/shieldra/protection/BootReceiver.kt \
  || fail "a reboot no longer resumes the Motion guard through the protection BootReceiver (A-43)"

for name in fewer_than_two_samples_is_reported_as_nothing_measured_not_as_a_still_device \
  a_sample_that_is_not_a_finite_acceleration_is_dropped_and_the_stream_is_marked_invalid \
  two_samples_that_share_one_millisecond_are_invalid_because_the_clock_cannot_separate_them \
  the_sampling_rate_is_measured_from_the_timestamps_that_arrived_not_from_what_was_requested \
  a_delivery_that_stops_beyond_the_injected_tolerance_is_irregular_and_reports_the_measured_numbers \
  the_stall_tolerance_has_to_be_a_real_number_above_one; do
  grep -qE "fun $name\(" app/src/test/kotlin/com/shieldra/detection/MotionSignalNormalizerTest.kt \
    || fail "the G3 signal test $name was removed or renamed"
done
for name in starting_reporting_registers_the_accelerometer_and_nothing_else \
  the_adapter_delivers_accelerometer_samples_stamped_by_the_sensor_clock \
  stopping_the_adapter_stops_the_stream \
  the_measured_rate_is_computed_from_delivered_timestamps_not_from_the_request \
  a_device_without_an_accelerometer_is_reported_as_unavailable_and_never_registers; do
  grep -qE "fun $name\(" app/src/androidTest/kotlin/com/shieldra/detection/MotionSensorAdapterInstrumentedTest.kt \
    || fail "the G3 on-device test $name was removed or renamed"
done
pass "the G3 adapter and signal layer stay inside amendment A-12: signal data only, measured rates, no tripwire arming"

# 16. Batch G slice G4-A — a measurement campaign, not a feature. Amendment A-13 allows one extra
#     test-only vehicle and nothing else: it may not gain a wake lock, a battery exemption, a
#     service, an FGS type or a permission, and it must not become a production monitoring path.
#     The four phase windows, the test-only delivery_state rule and the evidence line are pinned so
#     a later edit cannot quietly shorten the campaign or invent a different "stopped" definition.
G4A=app/src/androidTest/kotlin/com/shieldra/detection/MotionBackgroundMeasurementInstrumentedTest.kt
[ -s "$G4A" ] || fail "the G4-A measurement vehicle is missing"
for name in phase_a_baseline_with_the_screen_on_measures_the_reference_rate \
  phase_b_screen_off_sixty_seconds_measures_whether_delivery_survives_the_screen_going_dark \
  phase_c_screen_off_five_minutes_measures_whether_delivery_survives_a_longer_interval \
  phase_d_screen_off_fifteen_minutes_looks_for_degradation_or_cessation_over_a_long_interval; do
  grep -qE "fun $name\(" "$G4A" || fail "the G4-A phase test $name was removed or renamed"
done
for window in 'PHASE_A_WINDOW_MS = 60_000L' 'PHASE_B_WINDOW_MS = 60_000L' \
  'PHASE_C_WINDOW_MS = 300_000L' 'PHASE_D_WINDOW_MS = 900_000L'; do
  grep -q "$window" "$G4A" || fail "G4-A lost an owner-approved phase duration ($window)"
done
for state in 'NO_DATA' 'CONTINUING' 'INTERRUPTED' 'STALL_TOLERANCE_FACTOR = 3.0' 'G4A_JSON=' \
  'clockResolutionDrops' 'screen_off_confirmed_before_window'; do
  grep -q "$state" "$G4A" || fail "the G4-A evidence no longer carries $state"
done

G4A_CODE="$(grep -hvE '^[[:space:]]*(/\*|\*|//)' "$G4A")"
if printf '%s\n' "$G4A_CODE" | grep -qE 'SecurityEvent|EventId|Panic|Notification|Room|Evidence|Camera|Location|Sms|Mail|firebase|WorkManager|RequestQueue|cool[A-Za-z]*down'; then
  fail "the G4-A vehicle reaches a decision, a channel, or storage; A-13 allows measurement only"
fi
# 'confirm' is deliberately not on this list: the vehicle must say whether the screen was *confirmed*
# asleep, and that word is evidence about the experiment, not a security confirmation.

# A-13 required the G4-A measurement to run under unchanged execution conditions. A-33/A-34 now add
# the protection guards, which legitimately hold a short wake lock and ask for a battery exemption —
# but that surface is confined to the protection package and the manifest. It must appear nowhere
# else (the Motion detection layer and the G4-A vehicle in particular stay condition-neutral).
for forbidden in 'WAKE_LOCK' 'WakeLock' 'newWakeLock' 'IGNORE_BATTERY_OPTIMIZATIONS' \
  'requestIgnoreBatteryOptimizations' 'isIgnoringBatteryOptimizations' 'setSustainedPerformanceMode'; do
  HITS="$(grep -RIn "$forbidden" app/src --include='*.kt' --include='*.xml' \
    | grep -v 'app/src/main/kotlin/com/shieldra/protection/' \
    | grep -v 'app/src/main/AndroidManifest.xml' || true)"
  if [ -n "$HITS" ]; then
    fail "$forbidden appeared outside the A-33/A-34 protection package and manifest: $HITS"
  fi
done
# Boot resume (A-33) is confined the same way: the manifest BootReceiver and the protection package.
BOOT_HITS="$(grep -RIn 'BOOT_COMPLETED' app/src --include='*.kt' \
  | grep -v 'app/src/main/kotlin/com/shieldra/protection/' || true)"
if [ -n "$BOOT_HITS" ]; then
  fail "boot handling appeared outside the A-33 protection package: $BOOT_HITS"
fi

# The vehicle stays a vehicle: nothing in the running app may reference it.
MAIN_G4A="$(grep -RIn 'MotionBackgroundMeasurement' app/src/main --include='*.kt' --include='*.xml' || true)"
[ -z "$MAIN_G4A" ] || fail "the G4-A measurement vehicle is wired into production code: $MAIN_G4A"
pass "the G4-A vehicle stays a measurement: four owner phases, fixed evidence rule, no wake lock, no FGS, no production path"

# 17. Onboarding copy must say what the onboarding screens actually do. Owner order 2026-11-28:
#     the notification permission screens were deleted from first launch. The switch now lives only
#     in Alerts & notifications in Settings (the alerts screen carries the permission card). The old
#     step's sentence is gone, because a claim about a screen the owner never sees is a claim about
#     nothing. The protection step must also print each sentence once.
for locale in values values-ar; do
  STRINGS="app/src/main/res/$locale/strings.xml"
  if grep -q 'name="onboarding_notification_reason"' "$STRINGS"; then
    fail "$locale still ships onboarding_notification_reason, a claim about the deleted first-run notification step"
  fi
done
if grep -q 'ONBOARDING_PERMISSIONS\|ONBOARDING_NOTIFICATIONS' app/src/main/kotlin/com/shieldra/app/navigation/ShieldraNavHost.kt app/src/main/kotlin/com/shieldra/app/navigation/ShieldraRoutes.kt; then
  fail "a deleted first-run notification screen is still composed or routed"
fi
grep -q 'navController.navigate(ShieldraRoutes.ONBOARDING_PROTECTION)' \
  app/src/main/kotlin/com/shieldra/app/navigation/ShieldraNavHost.kt \
  || fail "the welcome step no longer leads straight to protection setup"
grep -q 'NotificationPermissionCard(' app/src/main/kotlin/com/shieldra/app/presentation/screen/settings/AlertChannelsScreen.kt \
  || fail "the notification switch has no home in Settings after the first-run screens were deleted"
PROTECTION_STEP=app/src/main/kotlin/com/shieldra/app/presentation/screen/onboarding/ProtectionSetupScreen.kt
if grep -q 'R.string.lock_guard_window' "$PROTECTION_STEP" && grep -q 'R.string.attempt_recording_note' "$PROTECTION_STEP"; then
  fail "the protection step prints one sentence twice (lock_guard_window already contains attempt_recording_note)"
fi
# Since amendment A-19 the build does run continuous Motion monitoring, so the welcome screen may
# not say it does not. Found on the A-19 device pass: the sentence survived the service landing.
for locale in values values-ar; do
  STRINGS="app/src/main/res/$locale/strings.xml"
  welcome_body="$(grep -o 'name="welcome_body">[^<]*' "$STRINGS" | sed 's/^[^>]*>//' || true)"
  [ -n "$welcome_body" ] || fail "$locale has no welcome_body"
  if printf '%s' "$welcome_body" | grep -qE 'not part of this build|ليست جزءًا من هذا الإصدار'; then
    fail "$locale welcome_body denies continuous monitoring that amendment A-19 shipped"
  fi
done
pass "onboarding copy claims only what the onboarding screens really do"

# 18. Batch G slice G4/G5 — the pure validation seam and, since amendment A-19, the service that
#     finally calls it. A-15 recorded the foreground-service architecture and withheld its code; A-17
#     closed Q-G1; A-18 approved the design and its three corrections; A-19 licensed the code with the
#     named gate transition. The seam's contract is unchanged: the stream quality G3 measured still
#     arrives as a required argument, it may only ever lower what the observation claims, and the
#     foreground-service surface may appear in the approved service and manifest and nowhere else.
DETECTION=app/src/main/kotlin/com/shieldra/detection/MotionDetection.kt
RUNTIME=app/src/main/kotlin/com/shieldra/runtime/MotionRuntime.kt
# A-34 adds the protection package as a second licensed carrier of the foreground-service surface,
# beside the Motion service, its runtime handle and the manifest.
FGS_CARRIERS="$(grep -RIn 'startForeground\|FOREGROUND_SERVICE\|foregroundServiceType\|SPECIAL_USE\|specialUse\|<service' app/src/main --include='*.kt' --include='*.xml' | grep -v "$SERVICE" | grep -v "$RUNTIME" | grep -v 'app/src/main/kotlin/com/shieldra/protection/' | grep -v 'app/src/main/AndroidManifest.xml' || true)"
[ -z "$FGS_CARRIERS" ] || fail "the foreground-service surface appeared outside the Motion service, its runtime handle, the protection package and the manifest (A-19/A-34): $FGS_CARRIERS"
grep -q 'streamQuality: MotionSignalQuality' "$DETECTION" \
  || fail "the Motion seam no longer receives what the signal layer measured about the stream, so G3's verdict is dropped on the way to the engine"
if grep -Eq 'streamQuality: MotionSignalQuality[[:space:]]*=' "$DETECTION"; then
  fail "the seam defaults the stream quality: a caller could ask for a judgement without ever saying whether the stream could be believed"
fi
for quality in 'MotionSignalQuality.EMPTY' 'MotionSignalQuality.INVALID' 'MotionSignalQuality.IRREGULAR' 'MotionSignalQuality.USABLE'; do
  grep -q "$quality" "$DETECTION" || fail "the seam no longer names $quality, so that kind of stream would fall through to a default"
done
PIPELINE=app/src/main/kotlin/com/shieldra/detection/MotionGuardPipeline.kt
[ -s "$PIPELINE" ] || fail "the approved Motion pipeline is missing"
SEAM_CALLERS="$(grep -RIn 'MotionGuardObservation' app/src/main --include='*.kt' | grep -v "$DETECTION" | grep -v "$PIPELINE" || true)"
[ -z "$SEAM_CALLERS" ] || fail "the Motion seam is called from outside the approved pipeline (A-19): $SEAM_CALLERS"
for name in a_stream_the_signal_layer_measured_as_irregular_is_never_reported_with_valid_sensor_quality \
  a_stream_the_signal_layer_measured_as_invalid_is_never_reported_with_valid_sensor_quality \
  a_stream_with_nothing_measured_is_reported_as_unavailable_rather_than_as_a_still_device \
  an_untrusted_stream_reports_no_movement_at_all_rather_than_a_movement_it_cannot_believe \
  a_repeated_movement_on_an_untrusted_stream_never_reaches_the_owner_s_repetition_rule \
  three_seconds_of_strong_movement_on_an_untrusted_stream_stays_signal_only \
  the_same_movement_on_a_trusted_stream_still_confirms \
  an_untrusted_stream_is_refused_for_every_injected_calibration \
  changing_the_injected_calibration_changes_the_decision_deterministically \
  a_deviation_below_the_noise_floor_starts_no_episode \
  a_deviation_just_under_the_noise_floor_starts_no_episode \
  a_deviation_between_the_noise_floor_and_the_strong_level_starts_no_episode \
  a_deviation_just_under_the_strong_level_starts_no_episode \
  a_deviation_above_the_strong_level_starts_an_episode; do
  grep -qE "fun $name\(" app/src/test/kotlin/com/shieldra/detection/MotionStreamQualityTest.kt \
    || fail "the G4 stream-quality test $name was removed or renamed"
done
for locale in values values-ar; do
  grep -q 'name="guard_subtitle_inactive">' "app/src/main/res/$locale/strings.xml" \
    || fail "$locale lost the 'not monitoring yet' copy every guard still needs (§9: a guard that is not running says so)"
  grep -q 'name="guard_subtitle_motion_active">' "app/src/main/res/$locale/strings.xml" \
    || fail "$locale has no Motion copy for a service that really reports (A-18)"
done
grep -q 'enum class MonitoringClaim' app/src/main/kotlin/com/shieldra/runtime/BackgroundExecution.kt \
  || fail "MonitoringClaim was removed: §9 keeps measured signal data separate from any monitoring claim"
pass "the G4 seam still refuses a stream the signal layer could not believe, and the FGS surface stays named"

# 19. Batch G slice Q-G1 — the one manual calibration the owner authorized in the A-15 directive. It
#     is a measurement harness and nothing more: it must go through the adapter G3 already verified
#     (A-12 keeps registration there), it must not reach a decision, a channel, storage or a sensor
#     the owner has not approved, it must not move the phone by itself (the owner performs the single
#     deliberate carry), and its aids must be named as probes so no number can be mistaken for the
#     shipping strong-motion level the owner still owes (Q-G1).
Q1=app/src/androidTest/kotlin/com/shieldra/detection/MotionCalibrationInstrumentedTest.kt
[ -s "$Q1" ] || fail "the Q-G1 calibration harness is missing"
grep -q 'MotionSensorAdapter(' "$Q1" \
  || fail "the Q-G1 harness no longer measures through the verified adapter"
if grep -qE 'registerListener|getDefaultSensor' "$Q1"; then
  fail "the Q-G1 harness registers sensors itself; the adapter owns registration (A-12)"
fi
Q1_CODE="$(grep -hvE '^[[:space:]]*(/\*|\*|//)' "$Q1")"
if printf '%s\n' "$Q1_CODE" | grep -qE 'SecurityEvent|EventId|Panic|Notification|Room|Evidence|Camera|Location|Sms|Mail|firebase|WorkManager|startForeground|RequestQueue'; then
  fail "the Q-G1 harness reaches a decision, a channel, storage or an unapproved sensor; §5 allows measurement only"
fi
if printf '%s\n' "$Q1_CODE" | grep -qE 'executeShellCommand|injectEvents|getUiAutomation'; then
  fail "the Q-G1 harness drives the device itself; §5 forbids that — the owner performs the one deliberate carry"
fi
for aid in 'PHASE_REST_MS = 8_000L' 'PHASE_CARRY_MS = 20_000L' 'PHASE_SETTLE_MS = 6_000L' 'PROBE' '"RAW' '"DERIVED'; do
  grep -q "$aid" "$Q1" || fail "the Q-G1 harness no longer carries $aid, so the §5 sequence or the raw/derived split is gone"
done
for field in 'sample_count' 'deviation_max' 'deviation_median' 'deviation_p90' 'deviation_p99' \
  'median_interval_ms' 'longest_gap_ms' 'clock_resolution_drops' 'sensor_quality' \
  'deliberate_movement_identified' 'gravity_deviation' 'screen_interactive_at_end'; do
  grep -q "$field" "$Q1" || fail "the Q-G1 evidence no longer reports $field (§6)"
done
HARNESS_IN_MAIN="$(grep -RIn 'MotionCalibrationInstrumented' app/src/main --include='*.kt' --include='*.xml' || true)"
[ -z "$HARNESS_IN_MAIN" ] || fail "the Q-G1 measurement harness is wired into production code: $HARNESS_IN_MAIN"
pass "the Q-G1 harness stays a test-only measurement: adapter-owned registration, §5 sequence, §6 fields, no device driving"

# 20. Batch G slice G5 — the monitoring surface amendment A-19 licensed. These are the minimum
#     assertions that protect the decisions which came with that transition and nothing more (the
#     owner's «التسريع المنضبط»: no barriers without benefit). The six approved calibration figures
#     are stated once, A-9 fixes the ongoing notice's wording, the notification permission is still
#     asked only from Settings (A-6), and the dashboard's Motion state is derived only from the claim
#     a live service publishes (A-18 corrections أ/ب).
CAL=app/src/main/kotlin/com/shieldra/detection/ApprovedMotionCalibration.kt
[ -s "$CAL" ] || fail "the object that carries the approved Motion calibration is missing"
for approved in 'strongDeltaMs2: Double = 4.6' 'noiseFloorDeltaMs2: Double = 0.8' 'minEpisodeMs: Long = 500L' \
  'maxSampleGapMs: Long = 100L' 'requestedReportPeriodUs: Int = 20_000' 'stallToleranceFactor: Double = 11.0'; do
  grep -q "$approved" "$CAL" || fail "A-17/A-18 lost an approved calibration figure ($approved)"
done
DUPLICATE_FIGURES="$(grep -RIn '4\.6\|0\.8\|20_000\|11\.0\|500L\|100L' app/src/main/kotlin/com/shieldra/detection app/src/main/kotlin/com/shieldra/runtime --include='*.kt' | grep -v "$CAL" || true)"
[ -z "$DUPLICATE_FIGURES" ] || fail "an approved calibration figure was stated outside the named object, so it could drift or a seventh could appear: $DUPLICATE_FIGURES"
# A-9: the exact wording an ongoing notice may carry while this service really runs.
grep -q '<string name="notification_motion_ongoing_title">SHIELDRA protection is active</string>' app/src/main/res/values/strings.xml \
  || fail "the ongoing notice no longer carries A-9's approved English wording"
grep -q '<string name="notification_motion_ongoing_title">حماية SHIELDRA نشِطة</string>' app/src/main/res/values-ar/strings.xml \
  || fail "the ongoing notice no longer carries A-9's approved Arabic wording"
if grep -RIn '24/7\|مضمونة' app/src/main/res --include='strings.xml' | grep '<string'; then
  fail "a shipped string claims permanent or guaranteed protection (A-9)"
fi
# A-6/Q-G5-b: monitoring refuses to start without a visible notice, and asking for the permission
# stays in the notification setup screen — never in the monitoring path and never in Panic.
if grep -RIn 'RequestPermission' app/src/main/kotlin/com/shieldra/detection app/src/main/kotlin/com/shieldra/runtime; then
  fail "the monitoring path asks for POST_NOTIFICATIONS itself; A-6 keeps the request in Settings"
fi
TRUTH=app/src/main/kotlin/com/shieldra/runtime/MotionMonitoringTruth.kt
grep -q 'fun claim(serviceRunning: Boolean, sensorReporting: Boolean)' "$TRUTH" \
  || fail "the monitoring claim no longer reads the two platform facts A-18 (ب) named"
grep -q 'MotionMonitoringPresentation.guardStatus(motionClaim)' \
  app/src/main/kotlin/com/shieldra/app/presentation/guard/LockGuardDashboardFactory.kt \
  || fail "the dashboard no longer derives Motion's state from the published claim"
grep -q 'MotionRuntime.state.collectAsState()' "$NAVHOST" \
  || fail "the running app does not read the monitoring claim it renders"
for name in a_service_that_is_not_running_renders_the_motion_guard_as_disabled \
  a_running_service_without_a_live_sensor_registration_renders_disabled_not_active \
  only_a_live_registration_renders_the_motion_guard_as_active \
  no_claim_ever_renders_a_signal_or_a_locked_guard; do
  grep -q "fun $name" app/src/test/kotlin/com/shieldra/app/presentation/guard/MotionMonitoringPresentationTest.kt ||
    fail "the named Motion projection test is missing: $name"
done
pass "A-19's licensed surface stays named: one calibration object, A-9 wording, no permission ask in monitoring, and a claim-derived dashboard"

# 21. Batch G slice G5 — the four presentation-truth defects found on the A-19 device pass. These are
#     display-path rules only: no threshold, no lifecycle, and no persistence semantics live here.
READER=app/src/main/kotlin/com/shieldra/app/presentation/guard/PersistedEventReader.kt
grep -q 'type = persistedEventTypeOf(this.type)' "$READER" \
  || fail "a persisted row's history type is not read from the row itself, so a Motion event can be filed under another guard (A-19 device pass)"
if grep -q 'val type: EventType' "$READER"; then
  fail "PersistedEventLabels still carries one type for every row, which is the fixed-Panic defect"
fi
for guard_type in CONFIRMED_SECURITY_EVENT PANIC_ACTIVATION MOTION_CONFIRMED_EVENT; do
  grep -q "SecurityEventType.$guard_type" "$READER" \
    || fail "the history-type mapping no longer covers $guard_type, so that row would fall through to a default"
done
grep -q 'MotionEventWrites.record(confirmation)' "$SERVICE" \
  || fail "the monitoring service no longer invalidates the event lists when it writes an event, so a Motion event only appears after a restart"
grep -q 'MotionEventWrites.state.collectAsState()' "$NAVHOST" \
  || fail "the app never reads the Motion write token, so the reload it pins a key on is dead"
grep -Eq 'produceState\(initialValue = emptyList<EventUiModel>\(\)[^)]*motionEventWrites' "$NAVHOST" \
  || fail "the recent-event load has no Motion-write key, so History and the dashboard keep a stale list"
DASHBOARD_SCREEN=app/src/main/kotlin/com/shieldra/app/presentation/screen/dashboard/DashboardScreen.kt
MONITORING_DERIVATIONS="$(grep -c 'val motionMonitoring =' "$DASHBOARD_SCREEN" || true)"
[ "$MONITORING_DERIVATIONS" = "1" ] \
  || fail "the dashboard derives Motion's monitoring state $MONITORING_DERIVATIONS times; one tile, one derivation (A-18)"
grep -Eq 'dashboardMode\(model.storageInstalled, motionMonitoring = motionMonitoring\)' "$DASHBOARD_SCREEN" \
  || fail "the dashboard disclosure does not follow the same Motion truth the tile and the button follow"
for name in a_newly_written_motion_event_raises_the_reload_token \
  a_movement_that_joined_the_open_incident_writes_no_row_so_the_token_stays \
  the_dashboard_disclosure_stops_denying_monitoring_while_motion_is_monitoring; do
  grep -rq "fun $name" app/src/test || fail "the named G5 truthfulness test is missing: $name"
done
pass "the event list shows each row's own guard, reloads on a real Motion write, and the disclosure follows the published claim"

# 22. Batch K Q-K-4/Q-K-7/Q-K-8 — the owner's decision batch. Every rule here is a display-path or
#     reuse-path rule: no threshold, no crypto policy, and no new persistence semantics. The batch
#     fixed wording that claimed facts this build cannot prove (F-K6/F-K7/F-K9/F-K10/F-K11), made
#     onboarding survive a process kill (A-27), and gave Panic the ten-minute reuse window (A-28).
STRINGS_EN=app/src/main/res/values/strings.xml
STRINGS_AR=app/src/main/res/values-ar/strings.xml

# (أ) Q-K-4: the release-facing vocabulary that was withdrawn stays withdrawn. A shipped string is
#     the claim, so only <string> entries are searched, never a comment.
BANNED_CLAIMS="$(grep -RInE 'Policy pending|قيد التحديد|Require authentication|يتطلب المصادقة|Skipped|تم التخطي' "$STRINGS_EN" "$STRINGS_AR" | grep '<string' || true)"
[ -z "$BANNED_CLAIMS" ] || fail "a withdrawn Q-K-4 claim is back in the shipped wording: $BANNED_CLAIMS"
#     The app-lock row must keep the interface matching the policy, not the policy matching the
#     interface: EvidenceKeyPolicy is the one that says no authentication is required (A-26).
grep -Eq 'requireUserAuthentication = false' app/src/main/kotlin/com/shieldra/storage/EvidenceKeyPolicy.kt \
  || fail "EvidenceKeyPolicy no longer states requireUserAuthentication = false; the app-lock wording was written against this fact (A-26)"
# A-39 (2026-10-27, owner-approved): the app lock is real now, so the old "Not enforced in this build"
# sentence is gone. What stays true, and is still pinned, is the SCOPE: the lock is a screen-lock gate in
# front of the app, and the evidence keys are not tied to it (EvidenceKeyPolicy above).
if ! grep -q 'name="settings_app_lock_scope"' "$STRINGS_EN" \
  || ! grep -q 'Evidence encryption keys are not tied to it' "$STRINGS_EN"; then
  fail "the app-lock scope note must keep saying the evidence keys are not tied to the lock (F-K9, A-39)"
fi
if grep -q 'settings_app_lock_not_enforced' "$STRINGS_EN" "$STRINGS_AR"; then
  fail "the withdrawn not-enforced app-lock wording is back although the lock is enforced (A-39)"
fi
# (ب) F-K7: "Offline" is a measurement, so it is reachable only from the state that measured it.
if grep -rn 'networkOk' app/src/main/kotlin app/src/test app/src/androidTest --include='*.kt'; then
  fail "a boolean network field is back; an unmeasured state must not collapse into the offline claim (F-K7)"
fi
OFFLINE_FILES="$(grep -rIl 'status_network_offline' app/src/main/kotlin || true)"
[ -n "$OFFLINE_FILES" ] || fail "nothing reaches the offline wording any more, so the tri-state seam is gone"
if printf '%s\n' "$OFFLINE_FILES" | grep -qvE 'presentation/guard/HonestWording\.kt$|design/components/domain/LiveStatusStrip\.kt$'; then
  fail "the offline wording is referenced outside the network seam and its Offline branch: $OFFLINE_FILES"
fi
grep -q 'NetworkStatus.Offline -> R.string.status_network_offline' \
  app/src/main/kotlin/com/shieldra/app/presentation/guard/HonestWording.kt \
  || fail "the offline label is no longer the only non-null branch of the network seam (F-K7)"
# A-38 (2026-10-26, owner-approved): the dashboard now shows the phone's own measured battery, link
# and last-check. The honest default stays: a caller with no reading renders "not measured", and
# nothing can reach the Offline wording except a reading that measured it.
grep -q 'networkStatus: NetworkStatus = NetworkStatus.Unknown' app/src/main/kotlin/com/shieldra/app/presentation/guard/LockGuardDashboardFactory.kt \
  || fail "the dashboard factory no longer defaults its network state to unmeasured (F-K7, A-38)"
# (ج) F-K11/Q-K-4: an age is a count, so it is a quantity resource in both locales, never a fixed
#     sentence that a number has to decline itself.
for locale_dir in values values-ar; do
  if grep -q 'name="event_age_' "app/src/main/res/$locale_dir/strings.xml"; then
    fail "an event age is a fixed <string> again in $locale_dir, which is how this read \"1 hours ago\" (F-K11)"
  fi
  for age in event_age_days event_age_hours event_age_minutes event_age_seconds; do
    grep -q "plurals name=\"$age\"" "app/src/main/res/$locale_dir/plurals.xml" \
      || fail "$locale_dir lost the $age quantity resource (F-K11)"
  done
done
grep -q 'resources.getQuantityString(ageQuantityRes(parts), count, count)' "$NAVHOST" \
  || fail "the age label no longer goes through the locale's own plural forms (F-K11)"
# (د) A-1's three windows stay the numbers the retention row prints; the row may not invent a fourth.
#
# P1-2: the figures in that row are the owner's setting applied at open
# (EvidenceRetentionPolicy.fromOwnerDays), so the sentence must take both numbers as arguments instead of
# hard-coding the shipped pair. A fixed "90-day / 30-day" line told an owner who chose any other window
# something the sweeper would not do — a false promise about deletion. The gate therefore requires:
#   * the sentence carries %1$d (event window) then %2$d (evidence window), in both locales;
#   * both call sites format it from the policy in force, never from a literal;
#   * the policy still names the shipped windows and still renders them from the owner setting.
POLICY=app/src/main/kotlin/com/shieldra/storage/EvidenceRetentionPolicy.kt
EVENT_DAYS="$(grep -oE 'EVENT_METADATA_RETENTION_DAYS: Long = [0-9]+L' "$POLICY" | grep -oE '[0-9]+' | head -1 || true)"
EVIDENCE_DAYS="$(grep -oE 'EVIDENCE_RETENTION_DAYS: Long = [0-9]+L' "$POLICY" | grep -oE '[0-9]+' | head -1 || true)"
[ -n "$EVENT_DAYS" ] && [ -n "$EVIDENCE_DAYS" ] || fail "the retention policy no longer names its two shipped windows (F-K6)"
grep -q 'fun fromOwnerDays(days: Int)' "$POLICY" \
  || fail "the owner's retention setting no longer reaches the policy (P1-2)"

EN_RETENTION="$(grep '<string name="settings_retention_windows">' "$STRINGS_EN" || true)"
AR_RETENTION="$(grep '<string name="settings_retention_windows">' "$STRINGS_AR" || true)"
case "$EN_RETENTION" in
  *"%1\$d-day events"*"%2\$d-day evidence"*) ;;
  *) fail "the retention row does not take %1\$d-day events then %2\$d-day evidence (P1-2): $EN_RETENTION" ;;
esac
case "$AR_RETENTION" in
  *"الأحداث %1\$d"*"والأدلة %2\$d"*) ;;
  *) fail "the retention row's Arabic text does not take the event then evidence window (P1-2): $AR_RETENTION" ;;
esac

# Both places that render the sentence must format it from a policy, or its arguments would be a lie.
RETENTION_SCREEN="$(grep -l 'fun RetentionScreen(' app/src/main/kotlin/com/shieldra/app/presentation/screen/settings/*.kt || true)"
[ -n "$RETENTION_SCREEN" ] || fail "the retention screen is gone (F-K6)"
ROWS=app/src/main/kotlin/com/shieldra/app/presentation/settings/HonestSettingsRows.kt
for field in eventMetadataRetentionDays evidenceRetentionDays; do
  grep -q "retentionPolicy.$field" "$ROWS" \
    || fail "the Settings retention row does not print the policy's $field (P1-2)"
  grep -q "policy.$field" "$RETENTION_SCREEN" \
    || fail "the retention screen does not print the policy's $field (P1-2)"
done
# (هـ) A-28: the ten-minute window is the owner's number, measured from the incident's own persisted
#     start, and the scan still filters by type so Panic can never bind to another guard's event.
PANIC=app/src/main/kotlin/com/shieldra/domain/PanicIncidentCoordinator.kt
grep -Eq 'const val PANIC_REUSE_WINDOW_MINUTES: Long = 10L' "$PANIC" \
  || fail "Q-K-8's reuse window is no longer ten minutes (A-28)"
grep -q 'withinReuseWindow(it, at)' "$PANIC" \
  || fail "the reuse scan no longer applies the window, so an old ACTIVE incident is open forever (A-28)"
grep -q 'Duration.between(event.createdAt, at)' "$PANIC" \
  || fail "the window is no longer measured from the incident's persisted start, so a restart could extend it (A-28)"
grep -q 'SecurityEventType.PANIC_ACTIVATION' "$PANIC" \
  || fail "the reuse scan dropped its type filter, so Panic can absorb another guard's event (A-7/A-28)"
# (و) A-27: onboarding completion is one app-private boolean, asked of no network, service, or the
#     event store, and read on every cold start.
ONB=app/src/main/kotlin/com/shieldra/app/navigation/OnboardingState.kt
[ -s "$ONB" ] || fail "the onboarding completion seam is missing (A-27)"
grep -q 'getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)' "$ONB" \
  || fail "onboarding completion is no longer app-private preference state (A-27)"
ONB_CODE="$(grep -hvE '^[[:space:]]*(/\*|\*|//)' "$ONB")"
if printf '%s\n' "$ONB_CODE" | grep -qE 'OkHttp|firebase|WorkManager|Connectivity|Service|Room|SecurityEvent|EventId'; then
  fail "onboarding persistence reaches a network, a service or the event store; Q-K-7 forbids that (A-27)"
fi
grep -q 'OnboardingState.startDestination(' app/src/main/kotlin/com/shieldra/app/MainActivity.kt \
  || fail "the cold start no longer reads the recorded completion (A-27)"
# P4-22: the start destination now answers two recorded facts. The completion is still one of them, and
# it is still passed from the record rather than assumed; the tour's fact is passed beside it.
grep -q 'onboardingCompleted = onboarding.isCompleted()' app/src/main/kotlin/com/shieldra/app/MainActivity.kt \
  || fail "the cold start no longer reads the recorded completion (A-27)"
grep -q 'introCardsSeen = introCards.isSeen()' app/src/main/kotlin/com/shieldra/app/MainActivity.kt \
  || fail "the cold start assumes the tour is done instead of reading its record (P4-22)"
grep -q 'onOnboardingCompleted = onboarding::markCompleted' app/src/main/kotlin/com/shieldra/app/MainActivity.kt \
  || fail "nothing records the completion, so onboarding reopens on the next cold start (A-27)"
[ "$(grep -c 'onOnboardingCompleted()' "$NAVHOST")" = "2" ] \
  || fail "onboarding records its completion $(grep -c 'onOnboardingCompleted()' "$NAVHOST") times; both the skip and the protection step must record it (A-27)"
# (ح) F-K12: the onboarding protection step described a Lock Guard rule the build does not run and
#     discarded the number it asked for. The wording is now the truth about the step; whether the
#     step itself stays is an open owner question (Q-K-9), so no flow structure is pinned here.
for removed in lock_guard_threshold lock_guard_window; do
  if grep -RIn "name=\"$removed\"" app/src/main/res --include='strings.xml'; then
    fail "onboarding brought back $removed, which states a Lock Guard rule no code enforces (F-K12)"
  fi
  if grep -RIn "R.string.$removed" app/src/main --include='*.kt'; then
    fail "a production screen still reads $removed (F-K12)"
  fi
done
grep -q 'R.string.protection_step_inert' "$PROTECTION_STEP" \
  || fail "the protection step no longer states what it actually does (F-K12)"
# (ط) The named tests are the contract for everything above; a deleted test is a withdrawn promise.
for name in qk4_an_unmeasured_network_state_never_reaches_the_offline_wording \
  qk4_an_event_that_was_recorded_but_never_offered_for_delivery_is_not_called_skipped \
  qk4_the_three_network_states_are_the_only_thing_the_slot_can_report \
  qk7_a_first_run_starts_at_the_explanation_pages \
  qk7_a_cold_start_after_onboarding_starts_at_the_dashboard \
  a_press_after_the_window_starts_a_new_incident_even_while_the_old_one_is_still_active \
  the_window_is_measured_from_the_incident_start_not_from_the_last_press \
  a_panic_press_never_binds_to_an_open_event_of_another_guard; do
  grep -rq "fun $name" app/src/test || fail "the named Q-K test is missing: $name"
done
pass "Q-K-4/Q-K-7/Q-K-8 hold: no withdrawn claim in the shipped wording, offline reachable only from a measurement, ages as quantities, retention numbers matching the policy, a ten-minute Panic window, and onboarding completion recorded locally"

# 23. Batch K Q-K-9 + F-K13 — the owner's 2026-10-02 directive: a Settings row that offered a guard
#     nobody can turn on is deleted, and a Delivery heading may no longer sit over an empty body.
#     Both rules are display-path rules: no threshold, no crypto policy, no new persistence.
SETTINGS=app/src/main/kotlin/com/shieldra/app/presentation/settings/SettingsContent.kt
SETTINGS_SCREEN=app/src/main/kotlin/com/shieldra/app/presentation/screen/settings/SettingsScreen.kt
MODELS=app/src/main/kotlin/com/shieldra/app/presentation/model/PresentationModels.kt
# Q-K-9: the three strings that made the row a Lock Guard setting stay withdrawn in both locales, so
# the row cannot come back under the same wording.
for withdrawn in settings_protection settings_guards_summary settings_section_security; do
  for locale_dir in values values-ar; do
    if grep -RIn "name=\"$withdrawn\"" "app/src/main/res/$locale_dir"; then
      fail "Q-K-9 brought back $withdrawn in $locale_dir, which is the wording of a setting for a guard this build does not run"
    fi
  done
done
# A-33/A-34 (owner, 2026-10-13) reversed Q-K-9's premise: real guards now run behind a real setup
# screen, so the protection row is allowed — but the invariant Q-K-9 protects is kept and checked
# here: if the row exists it must open the setup screen, never a dead NotAvailable destination.
if grep -q '"protection"' "$SETTINGS"; then
  grep -q 'PROTECTION_ROW_ID -> SettingsRowTarget.ProtectionSetup' "$SETTINGS" \
    || fail "the protection row exists but does not open the setup screen; a row with no destination is not a setting (Q-K-9)"
fi
if grep -Eq 'enum class SettingsSection \{[^}]*[^A-Za-z_]Security[,}]' "$MODELS"; then
  fail "SettingsSection keeps a bare Security group with nothing in it (Q-K-9)"
fi
if grep -q 'settings_section_security)' "$SETTINGS_SCREEN"; then
  fail "the Settings screen still prints a SECURITY group header over an empty group (Q-K-9)"
fi
# F-K13: the card's heading is a claim, so it goes through one pure predicate and only there.
DELIVERY_SEAM=app/src/main/kotlin/com/shieldra/app/presentation/guard/DeliveryCardDecision.kt
DETAIL_SCREEN=app/src/main/kotlin/com/shieldra/app/presentation/screen/eventdetail/EventDetailScreen.kt
[ -s "$DELIVERY_SEAM" ] || fail "the deliveryCardVisible seam is missing (F-K13)"
grep -q 'fun deliveryCardVisible(receipts: List<ChannelReceiptUiModel>): Boolean' "$DELIVERY_SEAM" \
  || fail "deliveryCardVisible no longer decides from the receipts themselves (F-K13)"
grep -q 'if (deliveryCardVisible(model.delivery))' "$DETAIL_SCREEN" \
  || fail "the delivery card is drawn unconditionally again, so a receipt-less event shows a Delivery heading (F-K13)"
if grep -q 'ChannelReceiptUiModel(' app/src/main/kotlin/com/shieldra/app/presentation/guard/PersistedEventReader.kt; then
  fail "the persisted reader manufactures a delivery receipt; only the delivery pipeline records one (F-K13)"
fi
# A-32: receipts now exist because alerts really go out. They are built in exactly one file, and only
# from the attempts the delivery path recorded on the event (`deliveryInformation`).
RECEIPTS=app/src/main/kotlin/com/shieldra/app/presentation/guard/DeliveryReceiptProjection.kt
RECEIPT_BUILDERS="$(grep -RIln 'ChannelReceiptUiModel(' app/src/main/kotlin/com/shieldra/app/presentation/guard app/src/main/kotlin/com/shieldra/app/navigation --include='*.kt' | grep -v "$RECEIPTS" || true)"
[ -z "$RECEIPT_BUILDERS" ] || fail "a delivery receipt is built outside the A-32 projection: $RECEIPT_BUILDERS"
grep -q 'deliveryInformation' "$RECEIPTS" \
  || fail "the receipt projection no longer reads the recorded delivery attempts (A-32)"
for name in the_protection_row_opens_a_real_setup_and_the_row_list_stays_pinned \
  fk13_an_event_with_no_delivery_receipts_shows_no_delivery_card \
  fk13_a_recorded_receipt_still_reaches_the_delivery_card \
  fk13_the_persisted_read_path_produces_a_detail_with_no_delivery_card; do
  grep -rq "fun $name" app/src/test || fail "the named Q-K-9/F-K13 test is missing: $name"
done
pass "Q-K-9 and F-K13 hold: the withdrawn setting strings stay out, and a Delivery section only where a receipt exists"

# B-3 (audit §5.13): "delete all data" is a claim about every store the app writes to, and the claim is
# only as good as the list eraseAll wipes. So the list is compared against the preferences files the
# sources actually declare: a new store that eraseAll forgets fails here, and an entry left behind after
# a store was renamed fails here too. Either way the reset would silently delete less than the privacy
# policy promises, which is a Play-review finding rather than a test failure.
ERASE=app/src/main/kotlin/com/shieldra/storage/LocalStorageFactory.kt
declared_stores="$(
  for source in $(grep -RIl --include='*.kt' 'getSharedPreferences(' app/src/main || true); do
      for key in $(grep -oE 'getSharedPreferences\([A-Za-z_][A-Za-z0-9_]*' "$source" | sed 's/.*(//' || true); do
          grep -hoE "const val $key(: String)? = \"shieldra[a-z0-9_]*\"" "$source" \
              | grep -oE '"shieldra[a-z0-9_]*"' | tr -d '"' || true
      done
      grep -oE 'getSharedPreferences\("shieldra[a-z0-9_]*"' "$source" | sed 's/.*("//' | tr -d '"' || true
  done | sort -u | tr '\n' ' ')"
erased_stores="$( { awk '/OWNER_PREFERENCES = listOf\(/,/^        \)/' "$ERASE";
    awk '/DEVICE_PROTECTED_PREFERENCES = listOf\(/,/^        \)/' "$ERASE"; } | grep -oE '"shieldra[a-z0-9_]*"' \
  | tr -d '"' | sort -u | tr '\n' ' ' || true)"
[ -n "$declared_stores" ] || fail "no preferences store was found to check — the B-3 gate is blind"
[ -n "$erased_stores" ] || fail "eraseAll no longer carries a readable preferences list — the B-3 gate is blind"
for store in $declared_stores; do
    case " $erased_stores " in
        *" $store "*) ;;
        *) fail "eraseAll does not wipe the $store preferences file (B-3)" ;;
    esac
done
for store in $erased_stores; do
    grep -RIq --include='*.kt' "\"$store\"" app/src/main \
        || fail "eraseAll names $store but no preferences store declares it any more"
done
grep -q 'createDeviceProtectedStorageContext' "$ERASE" \
    || fail "eraseAll does not reach device-protected storage, so the Direct Boot flag survives it"
grep -q '"shieldra_boot"' "$ERASE" \
  && grep -q '"shieldra_snatch"' "$ERASE" \
    || fail "eraseAll does not name both device-protected preferences files"
pass "B-3 holds: eraseAll accounts for every preferences store, including the device-protected one"

# Settings responsiveness (owner report 2026-12-02): "many buttons on the Settings page are static".
# The Protection form was the worst of them — Save was lit on an untouched form, so the press
# re-stored an identical record and the screen answered with silence, which reads as a broken
# button; the host then said nothing even when the write did happen. The rule pinned here is the one
# the owner asked for: a press either changes something the owner can see, or is unavailable, and a
# press that fails says so. Retention's "clean up now" is the other press on that page that failed in
# silence, so it is pinned beside the form.
PROTECTION_FORM=app/src/main/kotlin/com/shieldra/app/presentation/screen/settings/ProtectionSetupScreen.kt
grep -q 'val dirty = draft != openedWith' "$PROTECTION_FORM" \
  || fail "the Protection form no longer compares its draft to what is stored, so Save is offered where it cannot change anything (owner report 2026-12-02)"
for control in 'protection_save' 'action_cancel'; do
  block="$(grep -A 8 "text = stringResource(R.string.$control)," "$PROTECTION_FORM" || true)"
  case "$control" in
    protection_save)
      case "$block" in
        *'enabled = dirty'*) ;;
        *) fail "the Protection form draws Save without a dirty check, so it offers a press that cannot act (owner report 2026-12-02)" ;;
      esac ;;
    action_cancel)
      case "$block" in
        *'enabled ='*)
          fail "Cancel is gated on the dirty flag, but this form has no top back arrow, so an untouched form would have no visible way out (owner report 2026-12-02)" ;;
      esac ;;
  esac
done
grep -q 'openedWith = draft' "$PROTECTION_FORM" \
  || fail "a save no longer resets the form's baseline, so Save stays lit after the write and looks dead again (owner report 2026-12-02)"
for key in protection_saved protection_unsaved_note retention_run_failed; do
  for locale in values values-ar values-de values-es values-fr-rCA values-hi; do
    grep -q "name=\"$key\"" "app/src/main/res/$locale/strings.xml" \
      || fail "$key is missing from $locale, so Android would fall back to English (owner report 2026-12-02)"
  done
done
grep -q 'snackbarHostState.showSnackbar(protectionSavedMessage)' "$NAVHOST" \
  || fail "the Protection save is applied and not confirmed, so a completed write is indistinguishable from a dead button (owner report 2026-12-02)"
grep -q 'snackbarHostState.showSnackbar(retentionRunFailedMessage)' "$NAVHOST" \
  || fail "a manual cleanup that returned nothing is swallowed, so the press reads as one that did nothing (owner report 2026-12-02)"
grep -q 'the protection form tells whether the draft differs from what is stored' app/src/test/kotlin/com/shieldra/app/docs/SettingsResponsivenessTruthTest.kt \
  || fail "the Settings responsiveness truth test is missing (owner report 2026-12-02)"
pass "Settings responsiveness holds: a press that cannot act is unavailable, a save is confirmed, and a failed cleanup is stated"

git diff --check
pass "git diff check"

if (( failures > 0 )); then
    echo "G4-B LOCAL REVIEW FAILED with $failures finding(s): see every FAIL line above." >&2
    exit 1
fi
echo "G4-B LOCAL REVIEW PASS — runtime/device evidence still required"
