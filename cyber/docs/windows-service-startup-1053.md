# GameDeskCyberServer does not start as a Windows service (SCM error 1053)

Status: open. The installer no longer blocks on it (see "What ships in the meantime"), but the
service path is still the intended production path and this has to be fixed properly.

## Symptom

On the clean Windows CI runner (windows-latest), right after a successful silent install:

```
sc.exe start GameDeskCyberServer
[SC] StartService FAILED 1053:
The service did not respond to the start or control request in a timely fashion.
```

The failure comes back in about four seconds, so the process is not hanging until the SCM's
30-second timeout: it starts and exits (or never reaches the SCM), and the SCM reports 1053 for a
service that never reported `SERVICE_RUNNING`.

Immediately afterwards:

```
sc.exe queryex GameDeskCyberServer
        STATE              : 1  STOPPED
        WIN32_EXIT_CODE    : 0  (0x0)
        PID                : 0
```

`STOPPED` with exit code 0 and no PID: the service was never left running, and the SCM has no
process handle for it.

## What is already ruled out (verified on a clean runner)

- `builder.Host.UseWindowsService(options => options.ServiceName = "GameDeskCyberServer")` is called
  (`cyber/src/GameDesk.Cyber.Server/Program.cs`).
- `ContentRootPath` is set explicitly to `AppContext.BaseDirectory` in `WebApplicationOptions`, so the
  service is not depending on `C:\Windows\System32` as its working directory.
- The executable exists at the path in the service's `binPath`
  (`C:\Program Files\GameDesk Cyber\Server\GameDesk.Cyber.Server.exe`) and is a self-contained
  win-x64 publish.
- `SERVICE_START_NAME` is `NT AUTHORITY\LocalService`, and the service SID is registered
  (`sc.exe sidtype GameDeskCyberServer unrestricted`).
- Both `NT AUTHORITY\LocalService` (S-1-5-19) and `NT SERVICE\GameDeskCyberServer` have read access to
  the HTTPS certificate's private key, and modify access to `C:\ProgramData\GameDesk`.
- No startup exception reached the Windows event log or the server's own
  `C:\ProgramData\GameDesk\Cyber\Logs\service-startup.log`, which is written from a
  `FirstChanceException` handler installed on the first line of `Program.cs`.

## What that combination points at

The diagnostics are installed before the host builder runs, so an exception thrown anywhere in
`Program.cs` - including TLS certificate loading, database creation and URL binding - should have been
written to `service-startup.log`. An empty log plus a STOPPED service with exit code 0 suggests one of:

1. The process never gets far enough to execute the first statement (loader or host activation
   failure), so nothing in the app could log it.
2. The process starts, the host fails before the first request, and the failure is swallowed by the
   service lifetime, which exits 0.
3. The SCM never actually launched the process (image path, account right, or a policy blocking the
   binary under a service account), which also shows up as 1053 with PID 0.

## Next diagnostic steps (in order, cheapest first)

1. Add an unconditional first-line file append (not behind the exception handler) that records
   `Environment.ProcessId`, `Environment.UserName`, `Environment.CurrentDirectory` and the args. If
   that line never appears when the service is started, the process is not running at all and the
   problem is 3; if it appears and nothing follows, it is 1 or 2.
2. Capture stdout/stderr of the service. A Windows service has no console; write the same early log to
   `server-service-stdout.log` from a `Console.SetOut` redirect at the top of `Program.cs`.
3. Run the exact published binary interactively as `LocalService` (for example with a one-off
   scheduled task as SYSTEM with `SERVICE_START_NAME`'s environment) and compare against running it as
   an administrator. A difference isolates the account from the code.
4. Check the Application event log for `Application Error` / `.NET Runtime` entries at the same
   timestamp as `sc.exe start`; the SCM's own 1053 carries no detail, but a crash usually leaves one.
5. Compare against the Agent, which runs as `LocalSystem` with the same hosting model. If
   `GameDeskCyberAgent` starts as a service while the server does not, the difference is in the
   server's account (`LocalService`) or its ASP.NET Core host, not in the shared publishing setup.

## What ships in the meantime

`Installer.EnsureComponentRunning` still tries the Windows service first. If the component does not
come up within 45 seconds, the installer:

- logs the service state, the `sc.exe start` output and `sc.exe queryex` to the setup log,
- sets the broken service to `start= demand` so Windows stops retrying it at every boot,
- registers a scheduled task (`GameDeskCyberServerAtStartup` / `GameDeskCyberAgentAtStartup`) that runs
  the component as `SYSTEM` at machine startup, with the same configuration the service environment
  carried, written to `<component>\start-at-machine-startup.cmd`,
- starts that task immediately and waits for the port (server) or the process (agent),
- writes the path it used to `C:\ProgramData\GameDesk\Cyber\startup-paths.json` and logs
  `STARTUP-PATH server=<service|startup-task>`.

The fallback exists so the product can be proven end to end (owner bootstrap, device enrollment,
session start/stop) while the service failure is still open. It is not a replacement for fixing the
service: a scheduled task has no SCM restart semantics, no `sc.exe` control surface, and nothing to
report to the Manager's service health checks.
