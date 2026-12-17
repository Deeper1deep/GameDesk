# GameDesk Cyber — Windows x64 Test Package

This is an early evaluation build, not a production installer and not approved for a live shop.

## Included
- Server/: local API server and SQLite persistence.
- Manager/: cashier/owner desktop application.
- Agent/: background PC agent binaries.
- Launcher/: customer-facing launcher binaries.
- Start-Demo.ps1: starts the local server, creates a first-run owner account, and opens Manager.

All components are published self-contained for Windows x64. A separate .NET runtime installation should not be needed.

## Quick test — one Windows PC
1. Extract the ZIP to a normal folder, for example C:\GameDeskCyberTest.
2. Open PowerShell in that folder.
3. Run: powershell -ExecutionPolicy Bypass -File .\Start-Demo.ps1
4. The script starts the server on loopback and opens Manager.
5. On first run it prints a generated owner password. Save it. The username is owner.
6. Keep the PowerShell window open while testing. Closing it stops the demo server.
7. In Manager, select **Generate PC pairing code**.
8. Open a second PowerShell window in the extracted folder and run:
   `powershell -ExecutionPolicy Bypass -File .\Configure-Agent-Demo.ps1`
9. Enter the six-digit code. Keep the suggested loopback URL for this same-PC demo.
10. The Agent runs in the foreground and should appear in Manager as an Online PC. Keep its PowerShell window open.

Run the Agent script under the same Windows account that will run the Agent. Its device credential is protected with Windows DPAPI CurrentUser.

## Important limitations
- This package is for single-PC local evaluation. The server binds to 127.0.0.1:5180 by default.
- It is not yet configured for LAN/multi-PC operation. Do not expose the server over plain HTTP.
- Agent pairing can be exercised on the same Windows PC with Configure-Agent-Demo.ps1. The script runs the Agent in the foreground; it does not install a Windows service or configure production deployment.
- Wine is not a supported test environment for WPF, Windows DPAPI, or Windows Service behavior. Use a real Windows 10/11 x64 machine for UI and Agent verification.
- No real games, customer data, payment data, or production credentials should be used.
- The current 50-PC check is a simulated API test, not proof of 50 physical PCs under load.
- Back up the extracted folder before experimenting. This test build is not a migration or upgrade installer.
