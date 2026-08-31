# Known Windows-control requirements

This is the curated current list of operations that CMA and its repository tools cannot safely perform without interactive Windows or browser control. A task occurring before Minecraft launches is not automatically Windows-only.

## Current exemptions

### Interactive account authentication and consent

- **Phase:** launcher / pre-launch
- **Why:** Microsoft/Minecraft authentication, MFA, CAPTCHA, account consent, and credential entry require an interactive trusted UI. CMA deliberately does not collect or automate launcher credentials.
- **Structured alternatives checked:** Prism command-line launch can reuse an already authenticated account but cannot complete a new interactive identity challenge.
- **Windows action:** The user completes the official authentication/consent flow.
- **Last verified package:** `0.15.0-dev+skill.1`
- **Future coverage:** None for credential entry, MFA, or CAPTCHA. CMA may improve detection and handoff messaging.

### Operating-system security confirmation

- **Phase:** pre-launch / client-startup
- **Why:** Windows security, firewall, SmartScreen, elevation, or equivalent consent prompts intentionally require the local user's decision.
- **Structured alternatives checked:** CMA and Prism scripts run without bypassing operating-system security policy.
- **Windows action:** The user reviews and accepts or rejects the operating-system prompt.
- **Last verified package:** `0.15.0-dev+skill.1`
- **Future coverage:** Detection may improve; CMA must not bypass the confirmation.

## Not exemptions

The following already have structured routes and should not use Windows control merely because they occur before or during startup:

- Discovering, resolving, and launching Prism instances.
- Selecting an exact configured instance.
- Installing a verified CMA JAR while the client is stopped.
- Waiting for the Minecraft process, window, runtime registry, bridge, or exact world.
- Reading semantic screens, worlds, servers, inventory, chat, players, or render state after CMA starts.

New exemptions require an accepted record in `windows-control-gaps.jsonl` or a linked reviewed GitHub report. Prefer implementing a bounded CMA/script capability when it can be done safely.
