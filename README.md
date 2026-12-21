# Private Cloud Storage

Self-hosted private cloud storage with a Master/Slave storage-node cluster and a desktop sync agent.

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

The Master applies persisted IP block rules to incoming TCP connections. With no block rule, connections remain allowed. An authenticated administrator can manage rules using:

- `GET /api/v1/admin/firewall`
- `POST /api/v1/admin/firewall` with `{"ipAddress":"203.0.113.10","reason":"..."}`
- `DELETE /api/v1/admin/firewall?ip=203.0.113.10`

Protect these management requests with the administrator's bearer token and TLS.

TCP uploads require a short-lived authorization grant from the Master. The grant is bound to the Agent's access token, file, version, and selected storage node; all cluster nodes must share the same `cluster.secret`. Upgrade the Master, Slaves, and sync Agent together because the binary upload protocol now carries this grant.
