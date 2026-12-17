# Contributing

Thanks for helping! Roku Terminal is GPL-3.0-or-later; by contributing you agree your work is
licensed the same way.

* **Bugs:** use the issue templates. Include server version (`roku-terminal-server version`),
  OS, Roku model + Roku OS version, and the relevant part of `<home>/logs/server.0.log`
  (remove anything private; the pairing password is never logged).
* **TV compatibility reports** are very valuable — use the *Compatibility report* template and
  the physical test plan in docs/TESTING.md.
* **Code:** fork, branch, keep changes focused. Before a pull request:
  `scripts/build-all.sh` and `python3 tools/e2e_test.py` must pass; Roku code must validate with
  `bsc`. Update docs (REQUIREMENTS.md status, NETWORK_PROTOCOL.md for protocol changes,
  CHANGELOG.md).
* **Dependencies:** only open-source, GPL-3.0-compatible ones, and only when the JDK / Roku OS
  cannot do the job. Explain why in the pull request. No services that require accounts or
  subscriptions.
* **Never claim something works on a TV unless it was tested on one** — say what you tested.
* Style: Java 17, 4-space indent, no wildcard imports; BrightScript: remember identifiers are
  case-insensitive. Keep the UI free of unnecessary animation.
* Security issues: please report privately (GitHub security advisory).
