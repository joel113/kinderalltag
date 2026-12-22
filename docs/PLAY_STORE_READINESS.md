# Kinderalltag Google Play launch and monetization review

**Decision on 2026-12-22 — hold public release.** Every installation connects to one manually provisioned household. An unrelated family can sign in but cannot start using the app independently. Resolve household isolation, onboarding, account deletion and release signing before inviting external families to use their own data.

The proposed first market is Germany, with adult parents and caregivers as users and Europe/Berlin as the household timezone. The current feature set is sufficient to test demand. Billing can wait until families have demonstrated repeat use.

This review records the repository and policy checks made on the review date. Play Console, deployed Firebase settings and legal compliance were not independently verified. Recheck the linked policies before submission.

## Public launch blockers

| Priority | Evidence | Completion check |
| --- | --- | --- |
| 1. Household isolation | [FamilyRepository](../app/src/main/java/de/kinderalltag/data/FamilyRepository.kt#L73) and [Firestore rules](../firebase/firestore.rules#L4) use the fixed path `households/family`. | Two unrelated households can use the same release independently. Rules tests verify that neither can read or change the other's records. |
| 2. Onboarding | The [access screen](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L213) shows a UID for [manual provisioning](SETUP.md#3-provision-the-family). | A new parent can create a household, add a child and save a routine without administrator help. Another caregiver can join by invitation. |
| 3. Privacy and deletion | The [Impressum](../app/src/main/java/de/kinderalltag/ui/ImpressumDialog.kt) provides contact details. The repository has [sign-out](../app/src/main/java/de/kinderalltag/data/FamilyRepository.kt#L616). No dedicated privacy policy or account-deletion flow was found. | Users can read the policy before sign-in and in settings, request deletion in the app or on the web, and receive confirmation. Test users still awaiting household access. |
| 4. Distribution | The local release bundle built but signature verification reported it was unsigned. | Upload a signed bundle to internal testing and verify a Play-installed build with Google sign-in, sync and reminders. |
| 5. Review access and listing | Manual provisioning prevents a reviewer from independently exercising the product. Store artwork and screenshots were not found in the repository. | Supply reusable review access with fictional data, complete declarations and verify the localized listing in Play Console. |

### Household and account lifecycle

Use a distinct household ID for each family. A possible model is `users/{uid}` for profile and membership discovery, `households/{householdId}/members/{uid}` for authorization, household-specific subcollections for family data, and a backend-managed `subscriptions/{householdId}` entitlement. Keep household access restricted throughout migration.

- Migrate the current family with a tested backup and rollback plan. Preserve revision IDs, immutable acknowledgements, tomorrow-effective schedule changes and Berlin time.
- Support invitation acceptance, decline, expiry and revocation. Define member removal, leaving, ownership transfer, last-member deletion and recovery after a phone change.
- Test switching accounts and households with cached records, pending writes, calendar imports and alarms. Preserve legitimate offline work while isolating each family's data. Follow the [security review](SECURITY.md) and [two-phone checks](TESTING.md).
- Extend the existing rules suite with independent households and lifecycle transitions. Run it only against `demo-kinderalltag`. The earlier 57 passing tests covered the existing single-household design.

### Privacy and retention

[Google sign-in](../app/src/main/java/de/kinderalltag/MainActivity.kt#L109) creates a [Firebase account on first successful authentication](https://firebase.google.com/docs/auth/android/google-signin), even before household admission. Include a deletion path on the waiting screen. Publish a web request page usable without reinstalling the app. Follow [Play's account deletion requirements](https://support.google.com/googleplay/android-developer/answer/13327111) and [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311).

Inventory identity data, children's profiles, routines, appointments, locations, free-text notes, imported calendars, activity history and service-provider processing. Document purposes, lawful bases, retention, access and export requests, processor agreements, storage locations and international transfers. Review any new diagnostic SDK before updating the Data safety form.

Decide how account deletion affects shared records, historical attribution, backups, offline copies and subscriptions. Document any justified retention. Obtain qualified advice on the [GDPR](https://eur-lex.europa.eu/eli/reg/2016/679/oj/eng), especially Article 9 where notes or appointments reveal health information. These are review questions for the operator and counsel.

## Technical release evidence

| Check | Result at review |
| --- | --- |
| `./gradlew --offline :app:bundleRelease` | Passed, including required release lint checks |
| `app/build/outputs/bundle/release/app-release.aab` | Approximately 16 MB locally. Download size varies by device. |
| `jarsigner -verify` on the generated bundle | Unsigned. Local `keystore.properties` was absent. |
| [Build configuration](../app/build.gradle.kts) | `de.kinderalltag`, version 1.0.0, code 1, minimum API 26, target API 36 |
| Native libraries | Inspected 64-bit ELF load segments were aligned to 16 KB. Final packaging and runtime behavior remain unverified. |
| Firebase | Local configuration present. Production configuration and Play-distributed authentication remain unverified. |

Configure a protected upload key and [Play App Signing](https://developer.android.com/studio/publish/app-signing). Register the Play app-signing certificate fingerprints with Firebase. Keep keys, passwords and local Firebase configuration untracked. Automate version-code increments and fail production builds if required signing or Firebase configuration is missing. Check the [target API requirement](https://support.google.com/googleplay/android-developer/answer/11926878) and [16 KB compatibility](https://developer.android.com/guide/practices/page-sizes) on the delivered build.

## Play Console checklist

The following items require confirmation in the publisher's account.

- [ ] Verify developer identity, contact details, account type and production access. For personal accounts created after 13 November 2023, [Google's testing rule](https://support.google.com/googleplay/android-developer/answer/14151465) requires at least 12 testers continuously opted in for 14 days before applying for production access. Recruit 15–20 to allow for dropouts.
- [ ] Provide [reviewer access](https://support.google.com/googleplay/android-developer/answer/15748846) with English instructions, reusable credentials and an isolated demonstration household. Keep credentials out of Git.
- [ ] Submit the privacy and deletion URLs, [Data safety form](https://support.google.com/googleplay/android-developer/answer/10787469), [Health apps declaration](https://support.google.com/googleplay/android-developer/answer/14738291), [ads declaration and content rating](https://support.google.com/googleplay/android-developer/answer/9859455). Check requirements before closed testing.
- [ ] Confirm the [target audience](https://support.google.com/googleplay/android-developer/answer/9867159) matches actual use and the listing's illustrations and wording. Reassess before adding child accounts or child-directed features.
- [ ] Assess [user-generated content obligations](https://support.google.com/googleplay/android-developer/answer/9876937) for shared notes, lists and appointments. Document terms, reporting and member controls.
- [ ] Prepare localized descriptions, a 512 × 512 icon, a 1024 × 500 feature graphic and screenshots using fictional families. Follow [Play's asset specifications](https://support.google.com/googleplay/android-developer/answer/9866151).

## Product and operational priorities

1. **First use.** Aim for a first saved routine within two minutes. Offer optional morning, school, bedtime and packing templates. Let a single parent start independently and invite a caregiver later.
2. **Customer experience.** Replace Firebase setup instructions and raw infrastructure errors with plain-language recovery steps. Group account, household, invitations, notification privacy, appearance, help and legal settings clearly. Apply the [UI review](UI_REVIEW.md), starting with calendar readability and home screen density.
3. **Reliability.** Existing [family activity notices](SETUP.md) depend on a running, connected process. Keep local reminders for offline use. If closed-app updates are a selling point, validate backend-triggered push notifications, device removal, token cleanup and private previews before advertising them.
4. **Operations.** Separate development, staging and production Firebase projects. Establish crash reporting with privacy safeguards, budget alerts, support ownership, backup restoration tests and incident response. Evaluate App Check. Use a trusted backend for privileged lifecycle and billing operations.
5. **Cost control.** The [JVM benchmark](PERFORMANCE.md) measured overview calculations growing from 5.4 ms with no history to 161.7 ms with 3,600 events. Measure actual phone performance, Firestore reads, storage and support cost per active household before forecasting margins.

### Suggested German listing

**Kinderalltag – Familienplaner**

> Aufgaben, Termine und Routinen für eure Kinder gemeinsam organisieren.

Lead with shared responsibility and visible completion history. Show the home screen, child profiles, task confirmation, recurring routines, appointments, shopping, statistics and themes. Publish a website with product information, pricing, support, FAQs, privacy, deletion, Impressum and terms.

## Monetization proposal

Test a free core with one optional **Kinderalltag Plus** subscription per household. A shared purchase removes the need for a second caregiver to pay before joining. Advertising adds privacy and trust costs. A one-time purchase provides less predictable support for recurring cloud expenses. Decide the download model before release because [Play restricts changing a free listing to paid](https://support.google.com/googleplay/android-developer/answer/6334373).

| Plan | Proposed price | Candidate features |
| --- | ---: | --- |
| Free | €0 | Two parents, child profiles, shared tasks, recurring routines, appointments, local reminders, shopping, offline access, basic history and standard design |
| Plus monthly | €2.99 | Additional themes, advanced statistics, extended history browsing, reusable templates, calendar tools and notification preferences |
| Plus annual | €24.99 | Same benefits, about €2.08 per month and 30% below twelve monthly payments |

Additional caregivers, multiple households and printable reports are future candidates. The proposed tiers are unimplemented. Preserve access to existing records after expiry and keep privacy controls, deletion, personal data rights and essential synchronization free. Decide how to protect early adopters before moving existing functionality into Plus.

[FamilyWall's German pricing](https://www.familywall.com/de/premium.html) advertised €39.99 annually at review time. This is one market reference. Test willingness to pay with Kinderalltag households before committing to prices.

### Billing work before charging customers

No Play Billing integration was found in the build. Follow the [Play Payments policy](https://support.google.com/googleplay/android-developer/answer/10281818) and [billing security guidance](https://developer.android.com/google/play/billing/security). Verify purchases on a trusted backend and synchronize household entitlements. Test restoration, renewal, cancellation, grace periods, billing failures, refunds, revocation and departure of the paying parent. Provide subscription management and explain what happens when an account is deleted.

### Illustrative annual sales

Assume one €24.99 annual purchase per paying household and apply a simplified [15% auto-renewing subscription service fee](https://support.google.com/googleplay/android-developer/answer/112622). Figures are rounded to whole euros and exclude VAT adjustments, refunds, infrastructure, acquisition, support, operating expenses and income taxes. They are scenarios, not forecasts or expected payouts.

| Paying households | Gross sales | After illustrative fee |
| ---: | ---: | ---: |
| 100 | €2,499 | €2,124 |
| 500 | €12,495 | €10,621 |
| 1,000 | €24,990 | €21,242 |
| 2,500 | €62,475 | €53,104 |
| 5,000 | €124,950 | €106,208 |
| 10,000 | €249,900 | €212,415 |

| Active households | 3% paying | 5% paying | 10% paying |
| ---: | ---: | ---: | ---: |
| 1,000 | 30 | 50 | 100 |
| 5,000 | 150 | 250 | 500 |
| 10,000 | 300 | 500 | 1,000 |
| 50,000 | 1,500 | 2,500 | 5,000 |
| 100,000 | 3,000 | 5,000 | 10,000 |

At 10,000 active households and an assumed 5% conversion rate, annual gross sales would be €12,495. Measure retention, conversion and operating costs before setting an acquisition budget.

## Proposed rollout

Planning estimates assume one experienced full-time developer, overlapping work where practical and continued use of the current Android stack. Elapsed ranges start at project kickoff. Legal review, account verification and Play approval may extend them.

| Milestone | Estimated elapsed time | Decision criteria |
| --- | --- | --- |
| Internal testing | 3–6 weeks | Household isolation, migration and onboarding work with synthetic data. |
| Closed family beta | 6–10 weeks | Privacy, deletion, signed distribution and support are ready. Recruit 10–20 independent families. |
| Free production release | 8–14 weeks | Production access approved, store checks complete, families onboard unaided and core workflows are reliable. |
| Optional Plus release | 10–18 weeks | Repeat use and willingness to pay justify billing. Purchase, recovery and expiry paths pass testing. |

During beta, track first routine creation, caregiver invitations accepted, repeat use by both parents, support requests, willingness to pay and cost per household. Defer iOS, a web client, AI scheduling, chat, tracking, child accounts, gamification and additional themes until these results guide investment.
