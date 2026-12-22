# Private Cloud Storage

Self-hosted private cloud storage with a Master/Slave storage-node cluster and a desktop sync agent.

## Running the Application

### Prerequisites

- **Java Development Kit (JDK) 22** or newer installed on the host machine.
- On Windows, double-clicking a `.jar` file requires associating `.jar` with **`OpenJDK Platform binary`** (`javaw.exe`).

### Starting a Storage Node (Master / Slave)

1. **Standard GUI launch (Automatic Firewall setup):**
   - Double-click `cloud-storage-node-1.0-SNAPSHOT.jar` (or run `javaw -jar cloud-storage-node-1.0-SNAPSHOT.jar`).
   - On Windows, the application automatically prompts for **Administrator (UAC)** privileges, opens the required inbound Windows Defender Firewall rules for the configured role (`MASTER`: TCP `8080`, TCP `9000`, UDP `8888`; `SLAVE`: TCP `9000`, UDP `8888`), and removes those rules automatically when the application exits.
   - On first launch (when `cloud-node-data/node.properties` does not exist), a setup wizard opens to configure the node role (`MASTER` or `SLAVE`), ports, and storage directory.

2. **First-time Master initialization (Viewing the initial `admin` password):**
   - Because `javaw.exe` runs without a console window, start the Master from an **Administrator Command Prompt** on the very first run to view the generated `admin` password:
     ```powershell
     cd C:\(\path\to\folder\)
     chcp 65001
     java -jar cloud-storage-node-1.0-SNAPSHOT.jar
     ```
   - Copy and save the printed `admin` password before closing the terminal. Subsequent launches can be started by double-clicking the `.jar` file directly.

3. **Headless mode (Server / CLI only):**
   - To run a Storage Node without the Swing desktop dashboard:
     ```powershell
     java -jar cloud-storage-node-1.0-SNAPSHOT.jar --headless
     ```

### Starting the Desktop Sync Agent

1. Double-click `cloud-sync-agent-1.0-SNAPSHOT.jar`, or launch it via terminal:
   ```powershell
   java -jar cloud-sync-agent-1.0-SNAPSHOT.jar
   ```
2. Sign in using your Master server address (or discover it automatically on the same LAN) and your user account credentials. The Sync Agent connects outbound only and does not require Administrator privileges or inbound firewall rules.

## Security configuration

On a new Master database, the initial `admin` password is generated randomly and printed once in the Master console. Save it securely before linking Slave nodes or logging into the Web API; the application does not retain a recoverable copy.

### TLS

TLS can be enabled for both the embedded Web server and the binary TCP server. Before enabling it, create a PKCS#12 keystore whose certificate Subject Alternative Name (SAN) includes every hostname/IP clients use:

```powershell
keytool -genkeypair -alias private-cloud -keyalg RSA -keysize 3072 -storetype PKCS12 `
  -keystore node.p12 -validity 365 -ext "SAN=DNS:your-hostname,IP:127.0.0.1"
keytool -exportcert -alias private-cloud -keystore node.p12 -rfc -file node.crt
keytool -importcert -alias private-cloud -file node.crt -keystore cloud-trust.p12 -storetype PKCS12
```

In each Storage Node's `cloud-node-data/node.properties`, configure:

```properties
tls.enabled=true
tls.keystore.path=C:/path/to/node.p12
tls.keystore.password=<keystore-password>
tls.truststore.path=C:/path/to/cloud-trust.p12
tls.truststore.password=<truststore-password>
```

In the sync Agent's `cloud-agent-data/agent.properties`, configure the matching client settings:

```properties
tls.enabled=true
tls.truststore.path=C:/path/to/cloud-trust.p12
tls.truststore.password=<truststore-password>
```

Install the certificate for every node the Agent or other nodes connect to in the relevant truststore. Keep keystores, truststores, and configuration files readable only by the service account. TLS is disabled by default for compatibility; do not expose Web/TCP ports to untrusted networks until TLS is enabled and certificates are verified. When enabled, the Web endpoint is HTTPS and the same configured TCP port requires TLS.

### Web authentication and two-factor authentication

Web login is available at `POST /api/v1/auth/login`; send a `LoginRequest` JSON body including a stable `deviceId`. Use the returned access token as `Authorization: Bearer <token>` for protected endpoints. Share-link creation checks the authenticated account and only allows sharing items owned by that account; the client-supplied `X-User-Id` header is not trusted.

To enable TOTP-based 2FA, authenticate and call:

1. `POST /api/v1/auth/2fa/setup` to receive the enrollment secret and `otpauth://` URI.
2. `POST /api/v1/auth/2fa/confirm` with `{"code":"123456"}` to verify and enable it.

Logins for accounts with 2FA enabled must include the current `twoFactorCode`. Disable 2FA with `POST /api/v1/auth/2fa/disable` and a valid current code.

### Firewall rules

The Master applies persisted IP block rules to incoming TCP connections. The Node desktop dashboard includes a **Tường lửa IP** tab to block/unblock addresses and view reasons; the rules apply to Private Cloud connections only and do not create or edit Windows Defender Firewall rules. With no block rule, connections remain allowed. An authenticated administrator can also manage rules using:

- `GET /api/v1/admin/firewall`
- `POST /api/v1/admin/firewall` with `{"ipAddress":"203.0.113.10","reason":"..."}`
- `DELETE /api/v1/admin/firewall?ip=203.0.113.10`

Protect these management requests with the administrator's bearer token and TLS.

#### Windows Defender Firewall (LAN demo)

Run PowerShell **as Administrator** on each Windows node. These operating-system rules are separate from the application's IP block list above. The examples restrict inbound access to the local subnet; replace ports if `node.properties` uses custom ports.

On the **Master**, allow the Web UI/API (TCP 8080), cluster connections (TCP 9000), and LAN discovery (UDP 8888):

```powershell
New-NetFirewallRule -DisplayName "Private Cloud Master Web (TCP 8080)" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 8080 -RemoteAddress LocalSubnet -Profile Any
New-NetFirewallRule -DisplayName "Private Cloud Master Cluster (TCP 9000)" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 9000 -RemoteAddress LocalSubnet -Profile Any
New-NetFirewallRule -DisplayName "Private Cloud Master Discovery (UDP 8888)" -Direction Inbound -Action Allow -Protocol UDP -LocalPort 8888 -RemoteAddress LocalSubnet -Profile Any
```

On each **Slave**, allow cluster connections. Allow UDP discovery as well only if other nodes need to discover or send discovery requests to that Slave:

```powershell
New-NetFirewallRule -DisplayName "Private Cloud Slave Cluster (TCP 9000)" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 9000 -RemoteAddress LocalSubnet -Profile Any
New-NetFirewallRule -DisplayName "Private Cloud Slave Discovery (UDP 8888)" -Direction Inbound -Action Allow -Protocol UDP -LocalPort 8888 -RemoteAddress LocalSubnet -Profile Any
```

The desktop Sync Agent connects outward to the Master and normally does not need inbound firewall rules. UDP discovery may still be blocked by hotspot/client-isolation settings even when these rules exist; enter the Master IP and TCP port manually in the Slave setup if discovery does not find it. Do not expose these ports to the Internet for a LAN demo.

The Master must allow **inbound UDP 8888** to answer LAN scans. The Agent sends UDP broadcasts from an ephemeral local port to destination port 8888; its response returns to that ephemeral port, so it does not need an inbound UDP 8888 rule. Windows Firewall permits return traffic for an allowed outbound request by default. If outbound traffic is restricted, allow outbound UDP from the Agent to the LAN broadcast address on destination port 8888. The Slave's inbound UDP 8888 rule is not required for an Agent to find the Master.

`cluster.secret` is the shared cluster credential: Slaves use it to authenticate to the Master, and the Master and storage nodes use it to validate cluster handshakes and authorize chunk transfers. Keep the same strong, private value in the `node.properties` of every Master and Slave; a mismatch prevents cluster communication and chunk transfers. The Sync Agent uses its own account/device access token and does not need this secret. It is not a user password, does not configure a firewall, and does not encrypt network traffic or stored files. Protect it like a password and use TLS when traffic needs confidentiality. If rotating it, update every cluster node together and restart them.

When reconfiguring a Slave without changing its saved Master address, the Node setup dialog can reuse the stored cluster binding instead of asking for the Master administrator password again. Selecting a different Master address requires authenticating to that Master.

TCP uploads require a short-lived authorization grant from the Master. The grant is bound to the Agent's access token, file, version, and selected storage node; after the chunks are acknowledged, the Agent commits the file metadata to the Master so it appears in the Web file list. Upgrade the Master, storage nodes, and Sync Agent together when changing the binary protocol.

### Browser file management

Open the Master Web address in a browser to sign in and manage your private files. The browser UI supports folder navigation, folder creation, file upload/download, preview of supported safe formats, file-version history with historical downloads, rename, and soft deletion. Uploads are sent as raw request bodies and routed by the Master to an available storage node. Account quota is checked before accepting an upload. Deleted items appear in the Web Trash, can be restored, and are permanently removed after 90 days; permanent deletion can also be requested manually. Deleting a folder applies to its descendants. Historical file data remains available while an item is in Trash.

The desktop Sync Agent synchronizes changes in both directions. Local deletes move cloud items to Trash; Web deletes are moved to a per-item local Agent trash on other devices. Restoring an item in the Web UI restores it on connected Agents, while permanent deletion (manual or after 90 days) removes its local copies. Agents keep a local manifest to detect edits and deletions made while offline. When both the cloud and a device changed the same file while offline, the Agent preserves the local version as a conflict copy and downloads the current cloud version. Keep the Master Web API reachable on TCP 8080 (the Agent currently assumes this port) as well as the Agent's cluster TCP connection (default 9000). Upgrade the Master, all storage nodes, and Agents together; storage nodes must support the authenticated cluster-only storage-delete packet used for permanent cleanup. The Agent pairs local file and folder moves from filesystem delete/create events. For files, the Master verifies matching content and device identity; for synced folders, it updates the existing folder and descendant paths in place, avoiding duplicate cloud items.

The Node desktop dashboard can disable or re-enable accounts from **Quản lý Tài khoản & Quota**. Disabling an account blocks new logins, revokes its device tokens, and denies further authenticated Agent requests; account data is retained. The last enabled administrator cannot be disabled.

The corresponding authenticated endpoints are:

- `GET /api/v1/files?parentId=<folder-id>` (omit `parentId` for the root)
- `POST /api/v1/files/folders` with `{"parentId":"<folder-id-or-null>","name":"Documents"}`
- `PUT /api/v1/files/upload?parentId=<folder-id>&name=<file-name>` with raw file bytes as the request body; the server determines MIME type from the filename and ignores client-supplied content types
- `GET /api/v1/files/<item-id>/download`
- `PUT /api/v1/files/<item-id>` with `{"name":"new-name"}`
- `DELETE /api/v1/files/<item-id>`

All endpoints except login require the account's bearer token. New files are stored in the cluster and downloaded through the Master, including files stored on Slave nodes.

### Secure file sharing

Use the **Chia sẻ** action on a file to create a public link or a password-protected link. Links expire after 7 days by default; choose a lifetime up to 365 days. Passwords must be at least 8 characters and are stored using PBKDF2-HMAC-SHA256. After five incorrect attempts from the same IP, password access is locked for 15 minutes. Share links are bearer credentials: send them only to intended recipients and use HTTPS whenever the server is reachable over an untrusted network.

- `POST /api/v1/shares` with `{"itemId":"<file-id>","rawPassword":"optional-password","permission":"VIEW_ONLY","expiresAt":<unix-milliseconds>}`; `rawPassword` may be `null`, and permission is `VIEW_ONLY` or `DOWNLOAD`.
- `GET /api/v1/shares` lists the authenticated user's links.
- `DELETE /api/v1/shares/<link-id>` revokes a link.
- Recipients open the returned `/share/<token>` page. Passwords are submitted in the `X-Share-Password` header, never in the URL.
- Share downloads are proxied through the Master even when the file is stored on a Slave. Link access stops when it expires, is revoked, or the underlying file is deleted.
