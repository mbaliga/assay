# Home screen widgets

Six widgets for the Android console. They show counts and states from what Assay has already read. They never read GitHub, start an audit or ask for a permission.

| Widget | Shows | A press opens |
|---|---|---|
| Release check | How many apps are not ready, not checked, or were ready | The release check; with one app, that app's |
| Needs you | The Bench's list: fixes to decide, failed or partial audits, new findings, stale fixes | The Bench |
| Open findings | Open findings by severity, and how many block a release | With one app, its findings; otherwise the Bench |
| Since last run | New and resolved findings since the previous complete run | With one app, only its new findings; otherwise the Bench |
| Audits | Audits running, waiting and finished | Runs |
| Quick start | Scan APK, New audit, Results | The file picker, Runs, the release check |

All resize both ways, from 110 x 40 dp up. All follow light and dark, large text and a screen reader.

## What a widget may claim

- **Never "Ready".** A widget is read long after it is drawn, and the code can move. It says "Was ready", with the day. This is the rule the console follows for a kept result.
- **Every time has its day.** A widget is not redrawn at midnight.
- **Zero is not shown alone** when a scanner did not run, the engine was too old, or an app was not counted. It says "Incomplete".
- **Resolved is "not known"** when either run was not complete.
- **Audits are "when last read".** Assay does not follow a run by itself, so neither does the widget.
- Open findings and Since last run are dated by when the check finished. The others are dated by when Assay read them. With several apps, the oldest date is shown.
- Findings hidden on this phone still count as open, as in the release check. Since last run leaves them out, as the Bench does.

## Where it comes from

- `widget/WidgetFacts.kt` turns the console's state into counts. The verdicts are `ReleaseVerdicts`' own.
- `AssayWidgets.follow` writes them to one file while the console is open, and redraws the widgets if something changed. There is no timer.
- The file is `no_backup/widgets/assay.json`. It holds app names, counts and times. It holds no finding, rule, file name, message or token.
- `widget-kit` in Shared-Libraries-asoc does the drawing.
- A press carries one word from the list in `WidgetOpen.kt`. Any other word does nothing.

## Privacy

App names stay hidden until **Show apps** is pressed on that widget. Finding titles are never shown. The widgets are for the home screen, not the lock screen.

The receivers are not exported. `NetworkPolicyTest` allows these six and no others, and fails if widget code or a widget press can reach the network.

The scan on this phone is not in any widget, because Assay does not keep its report.

## Checked, and not

The pictures come from Shared-Libraries-asoc's `widget-bench`, on an emulator with made-up apps. NEEDS-DEVICE-VALIDATION: each press on a real launcher, the file picker from a closed app, and the redraw after a real read.
