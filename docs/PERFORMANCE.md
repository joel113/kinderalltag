# Kinderalltag performance review

Reviewed on 2026-12-22. These recommendations are open. Only the scheduling calculations were benchmarked.

**Start with the task overview.** With 20 daily tasks and six months of synthetic completions, its scheduling calculations took a median of 162 ms on the development machine. The same workload with empty history took 5.4 ms. The overview runs this work during Compose rendering, before pagination.

## Local JVM benchmark

| Completion events | Days of history | Task overview | Single day |
| ---: | ---: | ---: | ---: |
| 0 | 0 | 5.4 ms | 0.02 ms |
| 600 | 30 | 34.2 ms | 0.13 ms |
| 3,600 | 180 | 161.7 ms | 0.72 ms |

The temporary JUnit test ran on JDK 21 with the debug unit test configuration. To reconstruct the workload:

1. Set the clock to 07:00 on 2026-12-22 in Europe/Berlin. Create 20 active daily tasks due at 08:00, each effective and starting 400 days earlier. Use no item operations.
2. Generate one completion with a task snapshot for every task on each preceding day in the sample. Exclude fixture generation from timing.
3. For the unfiltered overview, call `ManagedTasks.definitions` twice with paused tasks included and once with them excluded. Pass the active task IDs to `taskOverviewTimings` with no period filter. Separately time one call to `ManagedTasks.occurrences` for today.
4. Run a five-day sample first, then the table rows in order. For each calculation and sample, discard the first two of nine runs and report the median of the remaining seven.

The test was removed after the review. These timings isolate domain logic and exclude rendering, calendar previews, Firestore and Android system calls. No Android device or emulator was connected. Frame drops, cold startup, memory use and battery impact remain unmeasured.

## Findings and recommended order of work

### 1. High priority — reuse scheduling calculations

[TaskList](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L1497) requests definitions repeatedly. [Overview timings](../app/src/main/java/de/kinderalltag/domain/TaskOverview.kt#L11) request them again and look up future occurrences per task. [Future occurrence lookup](../app/src/main/java/de/kinderalltag/domain/ItemOperations.kt#L378) rebuilds the household schedule for candidate dates before filtering by task. Each date rebuilds [historical completion snapshots](../app/src/main/java/de/kinderalltag/domain/ItemOperations.kt#L114).

Compute definitions once and share results for identical dates within each calculation. Group events by occurrence ID once per event change and reuse [completion reduction](../app/src/main/java/de/kinderalltag/domain/Schedule.kt#L244) across the overview, checklist and [reminder planner](../app/src/main/java/de/kinderalltag/domain/FamilyReminders.kt#L103). Preserve retractions, additional completions, moved occurrences and the identity of confirmed slots.

### 2. High priority — move overview calculations off the UI thread

[TaskList](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L1480) calculates calendar previews, definitions and timings before selecting the displayed page. A 60 Hz display allows about 16.7 ms per frame, so synchronous work of this scale risks visible stalls.

Compute the overview on `Dispatchers.Default` from an immutable snapshot in the ViewModel. Publish only the latest result when a filter, account or schedule changes. Verify that navigation and scrolling stay responsive with the largest fixture.

### 3. High priority — reconcile reminders only when needed

[Application state collection](../app/src/main/java/de/kinderalltag/KinderApplication.kt#L19) runs on the main thread. Even a shopping-list update can trigger completion cancellation and, when enabled, a full [reminder update](../app/src/main/java/de/kinderalltag/notifications/Reminders.kt#L112). That path checks completions again, serializes records and registers up to 300 reminders plus a daily alarm.

Observe only inputs that affect reminders, plan in the background and apply alarm changes in order. Keep immediate cancellation for completed tasks and revoked access. Preserve full restoration after reboot and daily refresh. Verify that an unrelated list edit causes no alarm registrations.

### 4. High priority — process Firestore changes incrementally

[Collection listeners](../app/src/main/java/de/kinderalltag/data/FamilyRepository.kt#L274) include metadata updates. [Event and revision handlers](../app/src/main/java/de/kinderalltag/data/FamilyRepository.kt#L173) decode entire snapshots, so even one changed event can cause all historical events to be decoded again.

Apply document changes to an indexed local representation off the UI thread. Maintain snapshot ordering, pending writes, server timestamps and cache status. Measure initial loading separately because incremental updates still require an initial snapshot. Consider paging display-only history after verifying which records scheduling and offline use require. Preserve immutable audit records and membership checks.

### 5. Medium priority — narrow clock-driven recomposition

The [ViewModel clock](../app/src/main/java/de/kinderalltag/ui/FamilyViewModel.kt#L65) updates every 30 seconds. [KinderApp](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L199) passes the changing instant to the task overview, which can repeat expensive calculations while idle.

Separate live time labels from schedule calculations. Invalidate time-sensitive results at due times and household day boundaries. Test midnight, daylight-saving transitions and tomorrow-effective edits in Europe/Berlin.

### 6. Low priority — evaluate release optimization

[Release minification](../app/build.gradle.kts) is disabled. Compare APK size and cold startup with R8 enabled. Verify Firebase decoding, notifications and offline behavior in a signed release build before adopting the change.

## Validation plan

- Repeat the JVM workload after each scheduling change. Check occurrence IDs, ordering and completion state against the original results.
- Run the domain tests and [two-phone acceptance checks](TESTING.md), including simultaneous edits, offline completion, retraction, reconnect and access loss.
- On the same Android device and build type, compare cold startup, frame times, memory and alarm registrations before and after each change. Exercise the task overview, calendar, checklist and an unrelated shopping-list edit with the same household history.
