# Kinderalltag layout and UI review

Reviewed on 2026-12-22. **Start with the calendar, then simplify the home screen and make the secondary menu easier to discover.** Keep the four primary destinations, family illustrations, child icons and consistent yellow creation buttons.

This review covers Compose source, layout calculations and all eight theme palettes. No configured emulator or saved screenshots were available. The measurements below are estimates from code. Clipping, effective touch targets, screen-reader behavior and ease of navigation still need device checks. All recommendations are open.

## Calendar readability and touch targets

The [calendar grid](../app/src/main/java/de/kinderalltag/ui/CalendarOverviewCard.kt#L188) divides the available width into seven columns. Month cells show one preview and week cells show up to two. Titles use 9 sp text on one line and additional counts use 8 sp. Even before truncation, little room remains for German titles.

| Available width | Width per calendar day | Width per home add button |
| ---: | ---: | ---: |
| 320 dp | 35 dp | 139 dp |
| 360 dp | 41 dp | 159 dp |
| 390 dp | 45 dp | 174 dp |
| 412 dp | 49 dp | 175 dp |

Calendar estimates subtract 40 dp of list padding, 20 dp of card padding and six 2 dp gaps before dividing by seven. The [home button row](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L595) uses [screen width minus 32 dp, capped at 360 dp](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L405), then splits the space after a 10 dp gap. Figures exclude internal button and preview padding.

Month cells have a minimum height of 40 dp and week cells 48 dp. Compare actual touch areas with [Android’s 48 × 48 dp recommendation](https://developer.android.com/guide/topics/ui/accessibility/apps). At 320 dp even seven adjacent 48 dp columns would exceed the screen width. Increasing height alone cannot solve this.

- In month view, use counts or dots with an accessible count. Show full titles and times in an agenda below the selected date.
- Give weekly entries more vertical space. Offer the detailed day view as an easy alternative on narrow screens.
- Preserve the existing spoken date, count and selection state. Check adjacent-day taps and TalkBack focus on crowded weeks.

## Contrast across themes

The [calendar preview](../app/src/main/java/de/kinderalltag/ui/CalendarOverviewCard.kt#L250) uses the foreground color at 12% opacity over the background. Two combinations fall below the [WCAG normal-text reference of 4.5:1](https://www.w3.org/WAI/WCAG22/Understanding/contrast-minimum.html). They are **Garten appointment previews** and **Tierwelt task previews**.

| Theme | Primary on background | Accent on background | Appointment preview | Task preview |
| --- | ---: | ---: | ---: | ---: |
| Garten | 5.14 | 6.31 | **4.36** | 5.32 |
| Spielwelt | 5.70 | 5.75 | 4.83 | 4.88 |
| Weltraum | 6.03 | 5.30 | 5.10 | 4.53 |
| Tierwelt | 5.66 | 5.19 | 4.81 | **4.43** |
| Fahrzeuge | 5.65 | 5.71 | 4.80 | 4.86 |
| Natur | 5.91 | 5.39 | 5.00 | 4.58 |
| Bauernhof | 5.70 | 5.41 | 4.84 | 4.61 |
| Zauberwelt | 5.73 | 5.56 | 4.86 | 4.72 |

Values are ratios to 1, rounded to two decimals. For each [theme palette](../app/src/main/java/de/kinderalltag/ui/AppTheme.kt), blend 12% primary for appointments or 12% accent for tasks with 88% background per sRGB channel, then calculate relative luminance contrast against the foreground. This models unselected previews. Use dedicated darker text colors on tinted surfaces and test the unrounded ratios automatically. Check selected, disabled, completed and overdue states separately.

## Home screen and navigation

| Priority | Finding | Recommended change |
| --- | --- | --- |
| High | The [daily summary](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L1130), filters and notices can push the first task below the fold. | Keep the date, active filters and a compact summary above the next actionable item. Preserve access to the full task, appointment and shopping lists. |
| High | Two [extended add buttons](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L2782) share a fixed row. The checklist reserves 100 dp at the bottom. | Use actual container width and font scale. Where both labels cannot fit, offer one “Hinzufügen” menu with “Aufgabe” and “Termin”. Reserve space based on measured button height. |
| Medium | The [illustrated menu](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L434) has an accessibility label but no conventional visible menu symbol. | Add a chevron or menu icon beside the illustration. Check whether new users can find Geschenkideen, Packlisten, Verlauf, Statistik and Papierkorb without prompting. |
| Medium | [Child filters](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L715) scroll horizontally. A selected profile can leave the viewport. | Bring the selected chip into view and indicate when more profiles are available. Test long names and five or more children. |
| Medium | [Sync and import notices](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L646) can stack above the scrolling list. | Use a compact indicator for pending writes, a short offline strip and a review card for imports. Keep errors and retry actions visible. |
| Medium | [Empty task and appointment groups](../app/src/main/java/de/kinderalltag/ui/KinderApp.kt#L1213) show full progress bars. | Replace each empty bar with “Heute keine Aufgaben geplant.” or “Heute keine Termine.” Use date-neutral wording on other days. |
| Medium | Appointment progress uses elapsed end times. The [German label](../app/src/main/res/values/plurals.xml) “absolviert” suggests confirmed attendance. | Use “2 von 3 Termine beendet” for elapsed appointments and retain “3 von 5 Aufgaben erledigt” for confirmed tasks. |

A possible compact home layout, shown as a design sketch:

```text
☰  Kinderalltag                         ⚙
‹  Heute · Dienstag, 22. Dezember       ›
[Alle] [Ferdinand] [Johann]

3 von 5 Aufgaben erledigt
2 von 3 Termine beendet

Als Nächstes
08:00   Rucksack packen · Ferdinand     ○
14:30   Kinderarzt · Johann

Weitere Aufgaben

[+ Aufgabe]                  [+ Termin]
Heute     Aufgaben     Termine     Einkauf
```

## Implementation order and validation

1. Simplify the month grid, improve touch targets and correct preview contrast.
2. Compact the home summary, expose the secondary menu and adapt creation buttons. Check empty days, busy days and access to the last list item.
3. Refine sync notices and filter scrolling. Reuse the [adaptive dialog actions](../app/src/main/java/de/kinderalltag/ui/ItemDetails.kt#L218) pattern and preserve [accessible list reordering](../app/src/main/java/de/kinderalltag/ui/ListReordering.kt#L183).
4. Trial a centered layout at 600–839 dp and a two-pane calendar or list/detail view at 840 dp and above. Treat these breakpoints as proposals. Consider dark palettes after the compact layouts are verified.

Extend the [existing previews](../app/src/main/java/de/kinderalltag/ui/ThemePreviews.kt#L91) to include the full screen with navigation, banners and floating buttons. Capture before-and-after screenshots for UI changes and run the [acceptance checks](TESTING.md).

| Test | What to verify |
| --- | --- |
| 320, 360, 390 and 412 dp widths, portrait and landscape | Date controls, labels, first actionable item and last row remain reachable. |
| 600 and 840 dp widths | Cards have readable line lengths and resizing preserves selection. |
| German and English at 100%, 150% and 200% font scale | Buttons, dialogs, dates and bottom navigation remain legible. |
| All eight themes | Text contrast, selected dates and status cues remain distinguishable without relying on color alone. |
| Five or more children, offline writes and a queued calendar import | Active filters, retry controls and list content stay accessible together. |
| TalkBack and touch input | Verify menu discovery, day selection, focus order, progress announcements and non-drag reordering. |
