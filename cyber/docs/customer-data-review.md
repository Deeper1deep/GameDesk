# Per-game customer-data review

GameDesk treats customer-data isolation as a per-game, per-PC launch prerequisite.
A newly configured installation and every existing installation migrated from an
older version start unreviewed. The Manager cannot grant a customer launch simply
because the game is installed or enabled.

## What the review means

The review is an operator attestation about one exact game installation on one
specific PC. It records where that build stores saves, settings, caches, temporary
files, and relevant registry values. It is not a Windows sandbox and does not, by
itself, prevent a process from writing to another location when Windows ACLs allow
that write.

A review is valid only for the current executable path, working directory, launch
arguments, and currently installed Game Depot build. Changing any launch setting
clears the review. A successful Game Depot deployment also clears the review for
that PC, because the new build may change its storage behavior. A failed deployment
does not clear the review for the still-installed previous build.

## Review procedure

Perform the review on the target PC, against the exact version that is installed:

1. Confirm the game and its launcher are installed in the intended shared,
   read/execute-only installation directory. Do not run the game or launcher as
   Administrator for this test.
2. Start a disposable customer session and exercise first launch, sign-in where
   applicable, settings changes, save/load, normal exit, and a second launch.
3. Inspect file-system and registry writes made by both the game and any platform
   launcher or child process. Keep a record of the exact build/version and PC.
4. Confirm that customer-specific writes are confined to that disposable account's
   `%USERPROFILE%`, `%APPDATA%`, `%LOCALAPPDATA%`, temporary directories, and
   `HKCU` hive.
5. Treat writes to `%ProgramData%`, `C:\Users\Public`, another Windows user's
   profile, shared Documents folders, the game installation directory, removable
   drives, network shares, or machine-wide registry locations as a failed review
   unless a separate, tested per-session redirection or cleanup policy exists.
6. If any location is shared between customers or could contain shop-owner data,
   leave the installation unreviewed and disabled for customer launch. Do not
   approve it by assuming that deleting the disposable Windows profile will remove
   the external data.
7. Only after the checks pass, tick **Customer data privacy reviewed** in the
   Manager and enter a short evidence note (30–500 characters) describing the
   locations checked and the exact build tested. The server stores the review time.

The review must be repeated after a successful game update or any change to the
executable path, working directory, or launch arguments. The Agent independently
rejects a launch grant that is not marked reviewed; the server also omits unreviewed
installations from the customer's game list.

## Review note template

Use a note that is specific and auditable, for example:

> Build 1.4.2 checked on PC SHOP-03: saves under AppData\Local\Studio\Title,
> settings under HKCU, caches under LocalAppData; no writes to ProgramData,
> Public folders, other profiles, or the install directory observed.

Do not put passwords, access tokens, customer personal data, or complete private
paths containing another customer's information into the review note.

## Production limitation

This gate prevents an unreviewed title from starting through GameDesk. It does
not create a kernel-enforced file-system boundary around an approved title.
Games that require machine-wide writes need a title-specific isolation mechanism,
such as a proven redirection into a session-owned directory or a restricted
per-session ACL design. Do not mark such games verified until that mechanism has
been implemented and tested on the supported Windows editions.

A real shop-PC validation is still required for every supported game/launcher
combination. CI can verify the approval state machine and the disposable profile
lifecycle, but it cannot observe every third-party game's behavior.
