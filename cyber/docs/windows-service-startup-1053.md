# Why GameDeskCyberServer failed to start (SCM error 1053): the installer broke its own database folder

Status: fixed. This file records the real cause so nobody chases the Service Control Manager again.

## What the symptom looked like

On a clean Windows runner, right after a successful silent install:

```
sc.exe start GameDeskCyberServer
[SC] StartService FAILED 1053:
The service did not respond to the start or control request in a timely fashion.
```

It came back in about four seconds, and `sc.exe queryex` then showed `STOPPED`, `WIN32_EXIT_CODE 0`,
`PID 0`. Nothing reached the Windows event log or the server's own startup log, which is written from a
`FirstChanceException` handler on the first line of `Program.cs`. That combination pointed at the SCM
and cost hours.

## What it actually was

The process started and exited during EF Core migration, because it could not open the SQLite database:

```
Unhandled exception. Microsoft.Data.Sqlite.SqliteException (0x80004005): SQLite Error 14: 'unable to open database file'.
   at Microsoft.EntityFrameworkCore.Sqlite.Storage.Internal.SqliteDatabaseCreator.Create()
   at Microsoft.EntityFrameworkCore.Migrations.Internal.Migrator.MigrateAsync(String targetMigration, CancellationToken cancellationToken)
   at Program.<Main>$(String[] args) in cyber/src/GameDesk.Cyber.Server/Program.cs:line 246
```

The database path is `C:\ProgramData\GameDesk\Cyber\gamedesk-cyber.db`. The exception is thrown from
top-level statements, so it never passed through the startup diagnostic handler, and a Windows service
has no console, so it vanished. The SCM only knew the process had gone, which it reports as 1053.

The cause was the installer's own ACL hardening of the shared data folder:

```
icacls "C:\ProgramData\GameDesk" /inheritance:r /grant:r *S-1-5-18:(OI)(CI)F *S-1-5-32-544:(OI)(CI)F
       *S-1-5-19:(OI)(CI)M "NT SERVICE\GameDeskCyberServer:(OI)(CI)M" /T /C
```

The recursive rewrite (`/T /C`) left the folder tree, including the database file and the `Logs`
folder, unopenable for every account, Administrators included. The proof was in the same run: the
same administrator that could open and migrate that database before the install could not open it
afterwards, and the CI report step could not read `setup-*.log` or `service-startup.log` at all.

## The proof that separated binary from launcher

Running the published server straight from the package folder, with no SCM and no task scheduler:

- alive after 20 seconds, listening on `http://localhost:5180`
- `Application started`, database "already up to date"
- complete self-contained publish: `hostfxr.dll`, `hostpolicy.dll`, `coreclr.dll`, 173 `System.*.dll`

The same binary run from `C:\Program Files\GameDesk Cyber\Server` after the install died in under 20
seconds with exit code `-532462766` (`0xE0434352`) and the SQLite error above. Same bytes, different
folder permissions.

## The fix

`Installer.InstallServerService` now changes inheritance on the root folder only, without `/T` and
without `/C`, so every child inherits the same four grants instead of being rewritten one by one:

```csharp
Run("icacls.exe",
    $"\"{programDataGameDesk}\" /inheritance:r /grant:r *S-1-5-18:(OI)(CI)F *S-1-5-32-544:(OI)(CI)F *S-1-5-19:(OI)(CI)M \"NT SERVICE\\{ServerService}:(OI)(CI)M\"");
```

The installer also creates `Cyber\Logs` before that step and logs `icacls` output for the folder, the
`Cyber` folder and `Logs` both before and after it, so a regression is visible in the setup log
instead of looking like a service problem.

With that change the server starts as a Windows service on a clean machine, and the end-to-end run
passes owner bootstrap, device enrollment, device listing, a session start and stop, session cleanup,
and a clean uninstall.

## What to keep in mind

- A 1053 with `STOPPED`, exit code 0 and no PID, arriving in seconds rather than 30, is not an SCM
  timeout. Treat it as "the process exited" and go find its stdout/stderr, not its service config.
- Windows services have no console. Anything the server writes to stdout is lost unless it is
  redirected somewhere, which is why the machine-startup fallback script redirects to
  `Logs\server-task-startup.log`.
- The startup diagnostic handler could not report this failure because the folder it writes to,
  `Logs`, was made unreadable by the same ACL rewrite. Once the folder was healthy the handler did
  capture the SQLite exception, so the handler works; a log that stays empty is itself evidence that
  the log folder is not writable.

## The machine-startup fallback

The installer keeps a second path for a component that will not start as a service: it logs the
service state and the `sc start` output, sets the service to manual, registers a SYSTEM boot task
(`GameDeskCyberServerAtStartup` / `GameDeskCyberAgentAtStartup`) with the same configuration the
service environment carried, starts it, and records which path it used in
`C:\ProgramData\GameDesk\Cyber\startup-paths.json`. It is not needed on a healthy install: the
current end-to-end run reports `server=service agent=service`.
