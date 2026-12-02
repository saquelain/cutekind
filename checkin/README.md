# Check-in

An Android app that checks you in on RazorpayX Payroll every work day, so forgetting stops costing
attendance.

| First run | Looking for the office | Checked in |
|---|---|---|
| ![First run](screenshots/01_first_run.png) | ![Looking](screenshots/03_looking.png) | ![Checked in](screenshots/02_checked_in.png) |

## What it does each work day

1. **9:30** It starts looking for the office: every 5 minutes it takes one location fix.
2. **As soon as you're within 300 m of the office** it checks you in.
3. **10:08** If you still aren't checked in, it checks you in wherever you are. You can turn this
   off in Schedule, and then it only reminds you.
4. You get a notification either way: "Checked in at 9:41" or "Couldn't check you in. Tap to do it
   yourself" (opens Razorpay inside the app).

All times, the radius, the work days and the poll interval can be changed in the app. **Skip today**
is on the home screen, for holidays and leave.

## How the check-in works

There is no public Razorpay API for employee attendance, so the app does what you would do: it opens
`payroll.razorpay.com` in a WebView that isn't shown on screen, and:

- **Logs in** with the email and password you saved. The password is encrypted with a key held in
  the phone's Android keystore and is only ever typed into pages on `razorpay.com`.
- **Types the OTP**. Razorpay emails a 6-digit code. The app reads it from the Gmail notification
  (notification access), so it needs no Google sign-in. An SMS OTP would work the same way.
- **Taps "Check in"**, found by its label rather than Razorpay's internal markup, then confirms any
  dialog and waits until the page shows you as checked in.

The login cookies are kept, so most mornings it skips the login and OTP completely.

## Setup (one time)

1. Install the APK (from the GitHub Actions run, artifact `checkin-debug-apk`).
2. Open it and work through **Finish setting up**:
   - Razorpay email and password.
   - **I'm at the office**: tap it once while you're at your desk.
   - Notifications, Location → **Allow all the time**, battery → **Don't restrict**.
   - **Notification access** for reading the OTP. Android 13+ blocks this for apps not installed from
     the Play Store: if it's greyed out, open *App info → ⋮ → Allow restricted settings*, then try again.
3. Make sure Gmail notifies you for Razorpay's OTP email. Gmail sometimes files it under *Updates*,
   which doesn't notify by default. Add a Gmail filter: from `noreply@razorpay.com`, subject
   `One Time Password`, *Categorise as: Primary*.
4. Tap **Test run**. It logs in, finds the check-in button and outlines it in red **without tapping
   it**, and shows each step. If it can't find the button, the log lists the buttons it saw. Put the
   right label in *Schedule → Advanced → Check-in button says*, or try *Use the desktop site*.

## Code

- `data/Plan.kt` holds the schedule (when to wake, what to do) and the OTP parser, as pure functions with unit tests.
- `auto/CheckInService.kt` is woken by the alarm. It checks location, runs the check-in and posts notifications.
- `auto/Automator.kt` + `auto/Script.kt` drive the Razorpay page.
- `auto/OtpListener.kt` reads the OTP from notifications.
- `auto/Scheduler.kt` keeps one exact alarm set. The deadline uses an alarm-clock alarm so Doze can't delay it.

```
./gradlew :checkin:assembleDebug          # APK in checkin/build/outputs/apk/debug
./gradlew :checkin:recordRoborazziDebug   # tests + screenshots in checkin/screenshots
```
