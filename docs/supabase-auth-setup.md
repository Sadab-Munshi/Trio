# Supabase Auth setup for Trio Android

The Android client uses Supabase Auth's PKCE flow. The app callback is exactly
`trio://oauth/callback`; it is distinct from the HTTPS callback that Google
returns to Supabase.

## Supabase Dashboard

1. Enable Google under **Authentication → Sign In / Providers**. In the Google
   Cloud OAuth client, add Supabase's HTTPS callback shown by the dashboard
   (normally `https://<project-ref>.supabase.co/auth/v1/callback`) as an
   authorized redirect URI.
2. Add `trio://oauth/callback` under **Authentication → URL Configuration →
   Redirect URLs**. Keep the full path; the Android manifest handles only
   `trio://oauth/callback`.
3. To send six-digit email codes, configure both the **Confirm signup** and
   **Magic Link** email templates to render `{{ .Token }}`. A template that
   renders only `{{ .ConfirmationURL }}` sends a link instead of the code that
   the app asks the user to enter.
4. Configure a production SMTP provider (for example Resend or Brevo) before
   inviting public users. Supabase's default email sender is rate-limited and
   intended for testing. The default OTP request limit is one request per 60
   seconds; Trio enables the resend button after 30 seconds as requested, so a
   resend inside the server window may be rejected. The app surfaces that
   failure and the user can retry after the server's cooldown.

## Android build configuration

Set the project's **public** URL and publishable/anon key as Gradle properties
or environment variables. The GitHub Actions workflow reads repository
variables with these names:

- `SUPABASE_URL` — project URL, e.g. `https://<project-ref>.supabase.co`
- `SUPABASE_PUBLISHABLE_KEY` — the publishable key (or legacy anon key)

For a local build, pass `-PSUPABASE_URL=... -PSUPABASE_PUBLISHABLE_KEY=...` to
Gradle, or export the matching environment variables. Do **not** put a
service-role key in the Android app or in either build variable. When both
values are absent, the Auth entry flow stays disabled and the existing app launch
flow remains available. A partial or invalid configuration stays gated and shows
a secure Auth initialization error rather than bypassing sign-in.
