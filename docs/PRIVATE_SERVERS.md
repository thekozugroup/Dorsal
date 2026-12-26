# Connect a private model server

## Start with the address that works on your phone

1. Connect Tailscale. Confirm the phone and model server are online. If you use app-based split tunneling, include Dorsal in the VPN.
2. On the same phone, open the server’s model list in a browser. For example, use `https://studio-box.example-tailnet.ts.net:8080/v1/models`. Replace the name, port and prefix with the values for your server. A JSON response is useful. An HTML login page usually means you have the web interface.
3. In Dorsal, leave demo mode. Open **Settings → Assistant → Custom**. Paste the model list URL, API base or full inference URL. Dorsal shows where requests will go. Use the server’s exact model ID if you have it. Leave the API key empty when the server uses no key.
4. Tap **Next** from the address field or **Done** after entering the key. **Refresh models** starts a new lookup. Tap **Browse models**, search and choose an ID. If the server has no listing API, enter the ID manually.
5. Tap **Save** in the heading or **Save settings** below the form. With large text the top button is a checkmark. This saves the configuration even if the server is offline. Choose a model that supports OpenAI function calls.

| Pasted path | Model list | Inference |
| --- | --- | --- |
| `/v1`, `/v1/models` or `/v1/chat/completions` | `GET /v1/models` | `POST /v1/chat/completions` |
| `/gateway/v1/responses` | `GET /gateway/v1/models` | `POST /gateway/v1/responses` |

A typed model ID bypasses the need for a list. It cannot correct a network, authentication or certificate problem.

If discovery is taking too long, tap the stop icon beside **Looking for models**. Your model ID stays in place. **Refresh models** starts over. On private and loopback servers, Dorsal allows up to 30 seconds for the catalog and 65 seconds for a model call, including time to load weights. The connection timeout stays at 10 seconds. The stop button in chat and **Cancel** in Forge can end a request early.

![A private certificate prompt and manual model entry when a test server has no models](private.png)

## HTTP over Tailscale

For a model server listening on port 80, try `http://studio-box/v1/models` in the phone browser. In **Custom**, enter `http://studio-box/v1` and tap **Next** to discover models. Replace `studio-box` with your MagicDNS name. If the server listens on another port, include it, for example `http://studio-box:8080/v1`. Dorsal never downgrades HTTPS automatically.

HTTP itself does not encrypt prompts or keys. Use a trusted VPN: Dorsal checks for an active Android VPN, not which app provides it. Outside phone loopback, HTTP requires a short machine name, a `.ts.net` name or a Tailscale IP. Only addresses in `100.64.0.0/10` or `fd7a:115c:a1e0::/48` are eligible. DNS and sockets use the VPN without a direct network fallback. Use HTTPS for other hosts.

## Check that the model can use a tool

Model discovery checks the list of available IDs. To test a real model call without connecting a Flipper, open the hammer tab. The templates run offline, so use the request field at the top.

1. Under **What would you like to make?** type “Make an LG TV remote named Lounge with only the Power button.”
2. Confirm that the field says **Sends this request to Custom**. If it shows a different provider, save your Custom settings and exit demo mode.
3. Tap the arrow. Look for **Drafting with Custom…** and then a blueprint with LG and Power selected. Scroll down and expand **File preview** to check the contents. Nothing is sent to the Flipper.
4. If you see **Prepared on this phone**, the phone created the file locally. The accompanying message describes the provider problem. If you administer the server, its request log can confirm which inference route answered. Avoid logging keys or prompt contents.

![A request in Forge, the model call in progress and the file preview on Android 15](private-forge.png)

## Names and certificates

[MagicDNS](https://tailscale.com/docs/features/magicdns) lets you use a short name. A server may need its full name to select the right HTTPS certificate. [Tailscale HTTPS certificates](https://tailscale.com/docs/how-to/set-up-https-certificates) cover the machine’s full DNS name. Copy it from Tailscale and keep the HTTPS port and API path that your server exposes. When Android reports one tailnet search domain, Dorsal can offer **Use** with that full name after a failed lookup. Switching hosts clears the previous key. Re-enter it only for the intended server.

Dorsal uses Android’s normal certificate validation first. If you manage a private HTTPS server with its own certificate, **Review certificate** can appear after verification fails. Dorsal reads the certificate in a separate failed TLS handshake. It sends no HTTP request or key during that review.

* Compare all 32 bytes of the SHA-256 fingerprint with your server’s certificate using another trusted channel. For instance, on the server run `openssl x509 -in server.crt -noout -fingerprint -sha256` against the leaf certificate your HTTPS service actually uses. If a reverse proxy terminates HTTPS, check its certificate.
* If the values differ or you cannot verify them, tap **Cancel**. A certificate warning can indicate the wrong server.
* **Fingerprints match** immediately retries discovery with the verified certificate and the key, if entered. **Save** remembers that choice only for the exact endpoint. Other providers, including the updater, retain normal Android trust.
* An expired certificate cannot be accepted. A replacement needs a fresh review. After confirming the change with the server owner, tap **Forget server certificate** in Settings. This also clears the draft key. Verify the new certificate, re-enter the key if needed and save. Discarding changes restores your saved configuration.

Certificate review is available for a single-label machine name, a `.ts.net` host, a Tailscale-range address or phone loopback over HTTPS. A suffix or address alone does not prove who owns a server. Ordinary public hosts require a valid certificate and matching name.

## If Refresh models fails

| What you see | What to try |
| --- | --- |
| Server name not found | Check MagicDNS and the VPN on this phone. Use the full DNS name. If Tailscale reconnected, tap the circular refresh arrow. Dorsal checks the current VPN again and keeps the saved ID. |
| Connection refused or timed out | Check the port, server listener, Tailscale access and the device’s connectivity. Retry after changing Wi-Fi or cellular networks. |
| HTTPS error with no certificate to review | Check the public-facing protocol and use the full DNS name. For an HTTP-only model service, configure an HTTPS front end such as [Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve) and use the HTTPS address it provides. Alternatively, use HTTP over Tailscale as described above. |
| API key requested | Enter a provider key in the key field. Keep it out of the URL and model ID. |
| HTML, no list or empty list | Check the API path. Load a model on the server, try again or type the model ID. |
| Listed model cannot answer a request | Check that its API supports the selected Chat Completions or Responses format, non-streaming replies and function calls. |

Model listing sends a GET to the server. It accepts OpenAI-style `data`, common local `models` arrays and bare arrays of IDs. Chat and Forge use the same endpoint, network selection and certificate choice. Discovery never sends a prompt. Dorsal only sends a provider key when the field contains one.
