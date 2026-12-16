# ADR 0001 — Windows and server language choice

- Status: Accepted
- Date: 2026-12-16

## Decision

Use C# on .NET 10 LTS for the GameDesk Cyber server and the Windows-specific applications and background services.

Use:
- ASP.NET Core for the dedicated local server and versioned HTTP APIs.
- .NET Worker Service / Windows Service hosting for the dedicated server and PC Agent.
- WPF with MVVM for the Windows Manager and customer-facing Launcher.
- Kotlin and Jetpack Compose for the existing Android application.

Do not introduce Rust into the initial product implementation.

## Context

GameDesk Cyber is primarily a Windows operations product. Its most difficult integration points are Windows service hosting, interactive Windows sessions, process launching, kiosk policies, installer/updater behavior, local IPC, and supportability on shop PCs. The first target is 50 client PCs, which is not a scale that requires a lower-level language to meet performance goals.

## Why C#/.NET

- The same supported runtime and language can cover ASP.NET Core, Windows Services, WPF, Windows process and service APIs, installers, diagnostics, and test tooling.
- The Microsoft-supported .NET 10 LTS line is active and supported through November 14, 2028. Keep production dependencies on current servicing patches.
- Fewer language and runtime boundaries reduce operational complexity for installation, diagnostics, and maintenance.
- The current server foundation has already restored, built with zero warnings/errors, applied its SQLite migration, and passed a readiness smoke test in Windows CI.

## Why not Rust for the initial system

Rust is technically capable of calling Windows APIs and building services. It is not being rejected as unsuitable. However, using Rust for the server/Agent while retaining C# or another technology for the desktop UI would add a second toolchain and interoperability boundary without a demonstrated performance or reliability need at the 50-PC target.

Rust may be reconsidered for a clearly isolated, measured, performance-sensitive component later. It must not be introduced speculatively.

## Consequences

- Keep the existing .NET server foundation; do not rewrite it in Rust.
- Use .NET 10 LTS and update to supported monthly patches.
- Use a separate Windows Service and interactive Launcher process; do not attempt to show UI from Session 0.
- Keep Android in Kotlin.
- Validate throughput and resource use with load tests at 5, 10, 20, and 50 clients instead of assuming performance.
