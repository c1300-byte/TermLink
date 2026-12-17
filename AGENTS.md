# Notes for AI coding agents and automation

Read docs/REQUIREMENTS.md first: it separates CONFIRMED requirements (owner), PROPOSED
decisions and UNDECIDED questions. Do not turn undecided items into confirmed ones.

Rules that apply to every change:
1. Do not invent Roku APIs. Check https://developer.roku.com documentation (or the API data in
   the BrighterScript package) and validate with `bsc` (scripts/build-roku.sh).
2. No fake or simulated terminal output in the product. Test-only fixtures stay out of `roku/`
   runtime folders and out of `dist/`.
3. Never mark a TV-side feature as working unless it was tested on a physical Roku; say what was
   tested (docs/TESTING.md).
4. Dependencies: open source, GPL-3.0-compatible, justified. Prefer the JDK / Roku OS.
5. Keep docs in sync (REQUIREMENTS status, ARCHITECTURE, NETWORK_PROTOCOL, CHANGELOG).
6. Run `python3 tools/e2e_test.py` after server changes.

Gotchas: BrightScript identifiers are case-insensitive; sockets only in Task nodes; server JSON
must stay ASCII; the simulator (brs-engine) cannot test Task networking or Roku TLS.
