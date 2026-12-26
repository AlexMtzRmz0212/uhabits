# My Habits server

One small server with two jobs:

- **Sync.** The phone and desktop apps send their sync files here instead of to a shared folder. They
  are kept in Postgres. Backups are unchanged: the apps still export those to Google Drive.
- **Claude.** An MCP server at `/mcp`: read habits, check them off, add, change and archive them. It
  has no delete tools. What it reads is sent to Claude.

## Put it online (Vercel and Neon)

1. In [Neon](https://neon.tech), make a database and copy its **pooled** connection string (the host
   contains `-pooler`).
2. In Vercel, add a new project from this repository, with `mine` as its production branch. Vercel
   finds `Dockerfile.vercel` by itself.
3. Set these environment variables, then deploy:

   | Name | Value |
   | --- | --- |
   | `DATABASE_URL` | The Neon connection string |
   | `MYHABITS_PASSWORD` | A password of at least 12 characters, used by the apps and by Claude's sign-in |
   | `SESSION_SECRET` | At least 32 random characters |
   | `PUBLIC_URL` | Optional. Only if Claude cannot connect: `https://<name>.vercel.app` |
   | `MYHABITS_TZ` | Your time zone, such as `America/Mexico_City` |

To make a `SESSION_SECRET` in PowerShell:

```powershell
$bytes = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes); [Convert]::ToBase64String($bytes)
```

## Move the apps over

Make a backup on the phone first (Settings > Export full backup).

- **Phone:** Settings > Sync through my server, then the address and password.
- **Desktop:** menu > My server…

Switch every device, one after the other. The first one uploads everything it has, and the rest merge
with it. To go back, choose the sync folder again.

## Connect Claude

1. In [Claude's connector settings](https://claude.ai/customize/connectors), add a custom connector
   with the URL `https://<name>.vercel.app/mcp`.
2. Press **Connect**, type the password, and allow it.

**How it is protected.** Every address needs the password or a token made with it, apart from the
sign-in pages. Only Claude (claude.ai, or Claude Code on your own computer) can be connected. Access
tokens last an hour, and changing the password disconnects Claude. A wrong password is answered
slowly, but there is no lockout, so make it long.

## Run it on this computer

With no `DATABASE_URL`, the server reads a sync folder, listens to this computer only and asks for no
password:

```powershell
$env:MYHABITS_SYNC_FOLDER = "<a copy of your sync folder>"; .\gradlew :uhabits-mcp:run
```

## Tests

```powershell
.\gradlew :uhabits-mcp:test
```

`HostedTest` starts a real Postgres on this computer and runs the whole hosted server against it.
