# v0.4.0 tracker dashboard test plan

- Add a GIF-family tracker, give it a name, and verify its alert/stop toggle and physical button events.
- Turn Bluetooth off for 10 seconds, then on; leave the application visible. Expect automatic rediscovery, connection, listener registration, battery read, and signal updates. Allow multiple 90-second scan windows, since advertising is intermittent.
- Repeat by carrying the tag out of radio range and returning. Close and reopen the app; confirm the saved name remains.
- Add a second tag. Verify IDs differ and each alert and button event belongs to the selected device. If IDs collide or the advertised identity changes, do not rely on automatic matching; collect logs for investigation.
- Forget one tag; ensure it no longer reconnects. Pause/resume if needed.

Identity uses the candidate six-byte manufacturer-data field (company 0x0105, eleven-byte payload) for observed GIF-family tags. The manufacturer field is unverified across device resets and multiple units; address fallback cannot follow rotated addresses. Names are local aliases. Neither identifier is authenticated. Scan/reconnect is foreground-only for this release. Phone-finder audio and background operation are future work; no network permission is added. Alert state is based on the last locally accepted command, not remote confirmation.
