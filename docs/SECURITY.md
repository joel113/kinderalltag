# Kinderalltag security review

Reviewed on 2026-12-22 for the single-household deployment. The recommendations below remain open. The first priorities are to keep unsaved calendar imports private across account changes and decide how long a device may rely on cached membership.

## Evidence and scope

All **57 existing Firestore rules tests passed** against the local `demo-kinderalltag` emulator. The [test suite](../firebase/tests/rules.test.mjs) covers membership restrictions, authenticated authors, immutable revisions and acknowledgements, atomic changes and version checks. Clients cannot grant membership under the [repository rules](../firebase/firestore.rules#L249).

The [Android manifest](../app/src/main/AndroidManifest.xml) disables backup and restricts the calendar file provider. Calendar imports have size limits and require review before saving. Reminder taps use immutable pending intents. A tracked-filename check found no local Firebase configuration or signing keys. This check did not scan file contents or Git history for secrets.

The review covered source code and local configuration. Production rules, Firebase Console settings, Google Cloud IAM, dependency advisories, release signing and runtime behavior were outside the verified scope. The shared-device and offline scenarios below still need device testing.

## Findings in recommended implementation order

### 1. Medium priority — isolate pending calendar imports

[CalendarInbox](../app/src/main/java/de/kinderalltag/data/CalendarInbox.kt#L34) stores a single pending file and queue position in private app storage. [Sign-out](../app/src/main/java/de/kinderalltag/data/FamilyRepository.kt#L616) does not associate that queue with an account or clear it. Another authorized parent using the device may see an appointment before the original parent decides to share it.

Associate signed-in imports with the account that received them. Keep imports received before sign-in separate until the user confirms which account should review them. Expire abandoned imports and preserve manual confirmation before saving.

**Check** that parent B cannot preview parent A's unfinished import after sign-out, account switching or a process restart. Also test importing before sign-in.

### 2. Medium priority — define offline access after membership changes

The [membership listener](../app/src/main/java/de/kinderalltag/data/FamilyRepository.kt#L116) accepts an existing cached membership document. [Reminder delivery](../app/src/main/java/de/kinderalltag/notifications/Reminders.kt#L318) also accepts fully loaded cached state after waiting for synchronization. [Firestore documents that cached data may be stale](https://firebase.google.com/docs/firestore/manage-data/enable-offline). A disconnected device cannot immediately learn that membership was revoked.

Document how long cached authorization should remain valid for viewing data and delivering reminders. Track the last server-confirmed membership per account if an expiry is adopted. Preserve legitimate offline acknowledgements and clear sensitive presentation state and reminders when revocation is confirmed.

**Check** access while offline, after a cold start and after reconnecting following membership removal. Separately verify that a continuing member's queued acknowledgements synchronize correctly.

### 3. Medium priority — distinguish authenticated identity from display names

[Event rules](../firebase/firestore.rules#L335) bind the author UID to the authenticated user. The [completion display](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L1418) uses names supplied with the event. Those labels alone do not establish who recorded or received credit for the action.

Use UIDs for attribution and statistics. Resolve current names from the household roster where appropriate, preserve immutable historical labels and distinguish the recording parent from the credited parent.

**Check** delegated completion, correction, renamed parents and missing roster entries without rewriting audit history.

### 4. Low priority — offer generic notifications

[Reminders](../app/src/main/java/de/kinderalltag/notifications/Reminders.kt#L395) and [activity notifications](../app/src/main/java/de/kinderalltag/notifications/ActivityNotifications.kt#L169) use [Android private visibility](https://developer.android.com/reference/android/app/Notification#VISIBILITY_PRIVATE). Visible notifications can still contain names and appointment or task details.

Offer a generic notification option such as “Kinderalltag — Eine Erinnerung ist fällig.” Check both notification types on locked and unlocked devices with different system preview settings.

### 5. Low priority — clean up calendar exports

[Calendar sharing](../app/src/main/java/de/kinderalltag/ui/CalendarSharing.kt#L20) grants temporary read access and removes files older than seven days only on a subsequent export. The last export can remain in the private cache longer.

Run cleanup independently of future exports, for example at startup. Verify that expired files disappear and recent shares still open.

### 6. Low priority — review release diagnostics

[Authentication](../app/src/main/java/de/kinderalltag/MainActivity.kt#L116) and [synchronization](../app/src/main/java/de/kinderalltag/data/FamilyRepository.kt#L125) log exceptions. The review did not establish that sensitive data appears in release logs.

Prefer error codes and restrict detailed exception logging in release builds. Exercise sign-in failures and rejected writes using synthetic data, then check logs for tokens, names and appointment details.

## Regression checks

Follow the [backend test instructions](../README.md#backend-tests) using only the demo emulator and the [two-phone acceptance checks](TESTING.md). Repeat the account and offline checks when implementing the [performance recommendations](PERFORMANCE.md), especially incremental Firestore updates and reminder scheduling. Discard work from a previous account before publishing results or registering alarms.
