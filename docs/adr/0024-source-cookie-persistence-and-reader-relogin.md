# ADR-0024: Durable per-source cookies and reader-time re-login

- Status: Accepted
- Date: 2026-12-01
- Related task: U-41

## Context

zero搬运网 signs in through Discuz's HTTP form flow. The site's session is carried by cookies; the
source script itself stores no token in `saveData`. After every app restart the reader reported that
the chapter required login until the user pressed「重新登录」in the source settings.

Upstream Venera persists each source's cookie jar in SQLite. Our `PerSourceCookieJarRegistry` only
kept an `InMemoryCookieJar`, so process death always dropped the session. The source logout path was
also incomplete: zero搬运网 calls `Network.deleteCookies`, which our JavaScript host did not expose
and the host allow list did not include.

The user additionally asked for a fallback: when reading really returns a login-required response
and the source already has saved login credentials, log in and retry instead of showing the error.

## Decisions

- Persist one cookie snapshot per source through `SourcePrivateSettingsStore`, using the existing
  Android Keystore AES-GCM key with a dedicated `cookies` authenticated-data purpose and a separate
  `_cookies` preference key. The cap is 64 KiB. The payload is opaque JSON owned by
  `:source:network`; `:app` adapts the settings store to a `SourceCookieStore`.
- Save the snapshot after every `Set-Cookie` response and after explicit set/delete cookie calls.
  Load it lazily on the jar's first use, drop expired persistent cookies, and keep session cookies
  across process restart. Session cookies use OkHttp's year-9999 expiry sentinel, so expiry is only
  evaluated when `persistent` is true.
- `PerSourceCookieJarRegistry.clear` erases both the in-memory jar and its snapshot. A cleared jar is
  disabled so an in-flight response cannot resurrect the cookies after the source was uninstalled,
  disabled, or a probe was disposed.
- Add allow-listed host methods `http.setCookies` and `http.deleteCookies`, plus the matching
  `Network.setCookies` / `Network.deleteCookies` bindings. Requests require an HTTPS URL, and a set
  request accepts at most 64 cookies with non-blank name and domain. This restores the upstream
  logout contract for cookie-based sources; WebView login and cookie import remain unsupported.
- The reader's page load may recover once from a login-required failure. Only a
  `SourceRuntimeError.ScriptExecution` whose message matches known login wording is considered;
  transport, timeout, engine, and capability failures never trigger a login. Recovery calls
  `SourceRepository.relogin`, which uses the already saved encrypted credentials. The page call is
  retried exactly once. A per-source 30-second cooldown prevents retry storms and repeated failed
  logins while still allowing a later attempt after the user changes the account.

## Consequences

- Cookie-based logins survive restarts and app updates. The user no longer needs to press
  「重新登录」after every launch.
- Existing installs need one interactive login after upgrading to seed the cookie snapshot; later
  restarts reuse it.
- Cookies are credentials on disk. They are encrypted, source-scoped, and never logged. They remain
  until explicit logout, source disable/uninstall, app data removal, or Keystore loss.
- Disabling a source now discards its persisted cookies; re-enabling requires login again. This
  matches the existing runtime/session teardown.
- Detecting login-required by message text is a compatibility heuristic: an untranslated or unusual
  source message will not auto-recover, and a source that throws an unrelated message containing one
  of the markers could trigger one unnecessary login attempt. The retry is bounded to one call and
  subject to the cooldown.
- Automatic re-login can consume a source site's login rate limit. The cooldown limits this, and a
  failed re-login surfaces the original reading error rather than replacing it with a login error.

## References

- ADR-0016: installed source settings and login credentials
- ADR-0020: remembered re-login credentials
- ADR-0003: Host API network bridge
- ADR-0008: async Host transport
